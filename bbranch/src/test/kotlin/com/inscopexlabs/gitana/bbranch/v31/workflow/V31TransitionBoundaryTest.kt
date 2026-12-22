package com.inscopexlabs.gitana.bbranch.v31.workflow

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.inscopexlabs.gitana.bbranch.application.CreateTaskCommand
import com.inscopexlabs.gitana.bbranch.application.RoomTaskTransitionBoundary
import com.inscopexlabs.gitana.bbranch.contract.sha256Hex
import com.inscopexlabs.gitana.bbranch.data.database.BuildBranchDatabase
import com.inscopexlabs.gitana.bbranch.di.V31Adapters
import com.inscopexlabs.gitana.bbranch.di.V31Graph
import com.inscopexlabs.gitana.bbranch.domain.AttemptState
import com.inscopexlabs.gitana.bbranch.domain.AttemptStateTransitions
import com.inscopexlabs.gitana.bbranch.domain.AttemptTransitionContext
import com.inscopexlabs.gitana.bbranch.domain.BranchState
import com.inscopexlabs.gitana.bbranch.domain.DeliveryLifecycleState
import com.inscopexlabs.gitana.bbranch.domain.OperationState
import com.inscopexlabs.gitana.bbranch.domain.TaskPhase
import com.inscopexlabs.gitana.bbranch.domain.TaskProfile
import com.inscopexlabs.gitana.bbranch.domain.TransitionActor
import com.inscopexlabs.gitana.bbranch.domain.TransitionError
import com.inscopexlabs.gitana.bbranch.domain.TransitionResult
import com.inscopexlabs.gitana.bbranch.github.FakeGitHubPort
import com.inscopexlabs.gitana.bbranch.ledger.RoomAuditLedger
import com.inscopexlabs.gitana.bbranch.model.RepositoryRef
import com.inscopexlabs.gitana.bbranch.provision.FileOperationJournal
import com.inscopexlabs.gitana.bbranch.provision.OperationDisposition
import com.inscopexlabs.gitana.bbranch.v31.Budgets
import com.inscopexlabs.gitana.bbranch.v31.V31
import com.inscopexlabs.gitana.bbranch.v31.contract.Btc12Contract
import com.inscopexlabs.gitana.bbranch.v31.delivery.SecretScanStatus
import com.inscopexlabs.gitana.bbranch.v31.delivery.StructuralAcceptanceRunner
import com.inscopexlabs.gitana.bbranch.v31.github.GitHubDeliveryBranchCommitter
import com.inscopexlabs.gitana.bbranch.v31.github.GitHubOperatorIdentityVerifier
import com.inscopexlabs.gitana.bbranch.v31.github.GitHubPullRequestClient
import com.inscopexlabs.gitana.bbranch.v31.github.GitHubTargetBranchReader
import com.inscopexlabs.gitana.bbranch.v31.github.GitHubTaskHeadReader
import com.inscopexlabs.gitana.bbranch.v31.github.GitHubTransferCommitter
import com.inscopexlabs.gitana.bbranch.v31.response.ResponseState
import com.inscopexlabs.gitana.bbranch.v31.transfer.FileOperatorDirectory
import com.inscopexlabs.gitana.bbranch.v31.transfer.SignOffDecision
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException
import java.time.Instant
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * End-to-end verification that the v3.1 (`dossier`) workflow routes every lifecycle change
 * through [RoomTaskTransitionBoundary], preserves state across simulated Room restarts,
 * enforces profile and workflow gates (DEL-1, ATT-3, LIF-4), and pauses delivery on a stale
 * base branch until an operator authorizes a rebuild (STA-4).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class V31TransitionBoundaryTest {

    @get:Rule
    val folder = TemporaryFolder()

    private lateinit var context: Context
    private val dbName = "v31-transition-boundary-test.db"
    private val dbExecutors = mutableMapOf<BuildBranchDatabase, Pair<ExecutorService, ExecutorService>>()

    private val repo = RepositoryRef("acme", "dossier-app")
    private val baseSha = "a".repeat(40)
    private val movedMainSha = "b".repeat(40)
    private val taskId = "task-d0ss1er123"
    private val assignmentId = "asgn-d0ss1er123"
    private val operatorToken = "tok-v31-secret-operator-999"
    private val creatorToken = "tok-v31-secret-creator-888"

    private var clockMillis = 1_700_000_000_000L

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        context.deleteDatabase(dbName)
        clockMillis = 1_700_000_000_000L
    }

    @After
    fun tearDown() {
        dbExecutors.keys.toList().forEach { closeDatabaseSimulatingRestart(it) }
        context.deleteDatabase(dbName)
    }

    private fun openDiskDb(): BuildBranchDatabase {
        val txExecutor = Executors.newSingleThreadExecutor()
        val queryExecutor = Executors.newSingleThreadExecutor()
        return Room.databaseBuilder(context, BuildBranchDatabase::class.java, dbName)
            .addMigrations(BuildBranchDatabase.MIGRATION_1_2, BuildBranchDatabase.MIGRATION_2_3)
            .setTransactionExecutor(txExecutor)
            .setQueryExecutor(queryExecutor)
            .allowMainThreadQueries()
            .build()
            .also { dbExecutors[it] = txExecutor to queryExecutor }
    }

    private fun closeDatabaseSimulatingRestart(db: BuildBranchDatabase) {
        val executors = dbExecutors.remove(db)
        if (executors != null) {
            val (txExecutor, queryExecutor) = executors
            txExecutor.shutdown()
            queryExecutor.shutdown()
            txExecutor.awaitTermination(5, TimeUnit.SECONDS)
            queryExecutor.awaitTermination(5, TimeUnit.SECONDS)
        }
        db.close()
    }

    private fun boundaryOf(db: BuildBranchDatabase) =
        RoomTaskTransitionBoundary(
            database = db,
            clock = { clockMillis++ },
            extraSecretsProvider = { listOf(operatorToken, creatorToken) },
        )

    private fun ledgerOf(db: BuildBranchDatabase) =
        RoomAuditLedger(
            ledger = db.auditLedgerDao(),
            events = db.taskEventDao(),
            clock = { clockMillis++ },
            database = db,
            extraSecretsProvider = { listOf(operatorToken, creatorToken) },
        )

    private fun newGitHub(): FakeGitHubPort = FakeGitHubPort(isolateRepositories = true).apply {
        authenticatedUser = "operator"
        authenticatedUserId = "9876543"
        seedBranch(repo, "main", baseSha)
        seedCommitFile(repo, baseSha, "README.md", "baseline\n", branch = "main")
    }

    private fun buildGraph(
        gitHub: FakeGitHubPort,
        journalDir: File,
        recordsDir: File,
        operatorsFile: File,
        boundary: RoomTaskTransitionBoundary,
        secretScan: V31SecretScan? = PatternSecretScanner(),
    ): V31Graph {
        val journal = FileOperationJournal(journalDir)
        val directory = FileOperatorDirectory(operatorsFile)
        return V31Graph(
            gitHub = gitHub,
            journal = journal,
            rootDirectory = recordsDir,
            adapters = V31Adapters(
                taskHeads = GitHubTaskHeadReader(gitHub = gitHub),
                transferCommitter = GitHubTransferCommitter(gitHub = gitHub, journal = journal),
                targetHeads = GitHubTargetBranchReader(gitHub = gitHub),
                deliveryCommitter = GitHubDeliveryBranchCommitter(gitHub = gitHub, journal = journal),
                pullRequests = GitHubPullRequestClient(gitHub = gitHub),
                operatorVerifier = GitHubOperatorIdentityVerifier(gitHub = gitHub),
                operatorDirectory = directory,
                secretScan = secretScan,
                acceptanceRunner = StructuralAcceptanceRunner { Instant.parse("2026-12-12T12:00:00Z") },
            ),
            transitionBoundary = boundary,
        )
    }

    @Test
    fun `dossier happy path persists through transition boundary across restart without secret leaks`() = runBlocking {
        val fake = newGitHub()
        val journalDir = folder.newFolder("journal-happy")
        val recordsDir = folder.newFolder("records-happy")
        val operatorsFile = File(folder.newFolder("ops-happy"), "operators.json")
        val artifactPath = "bbranch/src/main/kotlin/Happy.kt"
        val dossier = taskDossier(artifactPath)
        val contractSha = Btc12Contract.parse(dossier.contractText).contractSha

        val db1 = openDiskDb()
        val boundary1 = boundaryOf(db1)
        val graph1 = buildGraph(fake, journalDir, recordsDir, operatorsFile, boundary1)

        assertTrue(graph1.workflow.grantOperator(operatorToken, null).ok)
        val frozen = graph1.workflow.freeze(repo, dossier.contractText, dossier.files, operatorToken)
        assertTrue(frozen.messages.joinToString(), frozen.ok)

        val afterFreeze = boundary1.getSnapshot(taskId)!!
        assertEquals(TaskProfile.DOSSIER, afterFreeze.profile)
        assertEquals(TaskPhase.ACTIVE, afterFreeze.phase)
        assertEquals(BranchState.PRESENT, afterFreeze.branch?.state)
        assertEquals(OperationState.SUCCEEDED, afterFreeze.operations.single().state)

        val issued = graph1.workflow.issueResponse(repo, taskId, "claude-code-cli", assignmentId)
        assertTrue(issued.messages.joinToString(), issued.ok)
        val responseId = issued.data.getValue("response_id")
        val afterIssue = boundary1.getSnapshot(taskId, V31TransitionAdapter.responseBranchRole(responseId))!!
        assertEquals(AttemptState.ISSUED, afterIssue.attempts.single { it.attemptId == responseId }.state)
        assertEquals(BranchState.PRESENT, afterIssue.branch?.state)

        val submitted = graph1.workflow.submitResponse(
            repository = repo,
            taskId = taskId,
            responseId = responseId,
            files = submissionFiles(
                responseId = responseId,
                contractSha = contractSha,
                issueBaseSha = fake.branchHead(repo, V31.taskBranch(taskId))!!,
                artifactPath = artifactPath,
                artifactClassName = "Happy",
            ),
        )
        assertTrue(submitted.messages.joinToString(), submitted.ok)
        val afterSubmit = boundary1.getSnapshot(taskId)!!
        assertEquals(TaskPhase.COLLECTING, afterSubmit.phase)
        assertEquals(AttemptState.VALIDATED, afterSubmit.attempts.single { it.attemptId == responseId }.state)

        val signed = graph1.workflow.signOff(taskId, responseId, operatorToken, SignOffDecision.ACCEPT)
        assertTrue(signed.messages.joinToString(), signed.ok)
        assertEquals(
            AttemptState.SIGNED_OFF,
            boundary1.getSnapshot(taskId)!!.attempts.single { it.attemptId == responseId }.state,
        )

        closeDatabaseSimulatingRestart(db1)

        // Process run 2 after simulated restart
        val db2 = openDiskDb()
        val boundary2 = boundaryOf(db2)
        val graph2 = buildGraph(fake, journalDir, recordsDir, operatorsFile, boundary2)

        val transferred = graph2.workflow.transfer(repo, taskId, responseId)
        assertTrue(transferred.messages.joinToString(), transferred.ok)
        assertEquals(
            AttemptState.TRANSFERRED,
            boundary2.getSnapshot(taskId)!!.attempts.single { it.attemptId == responseId }.state,
        )

        val delivered = graph2.workflow.deliver(repo, taskId)
        assertTrue(delivered.messages.joinToString(), delivered.ok)

        val finalSnapshot = boundary2.getSnapshot(taskId, V31TransitionAdapter.DELIVERY_BRANCH_ROLE)!!
        assertEquals(TaskPhase.COMPLETE, finalSnapshot.phase)
        assertEquals(DeliveryLifecycleState.DELIVERED, finalSnapshot.latestDelivery?.state)
        assertEquals(BranchState.PRESENT, finalSnapshot.branch?.state)
        assertEquals(BranchState.PRESENT, boundary2.getSnapshot(taskId)?.branch?.state)

        val ledger = ledgerOf(db2)
        val verification = ledger.verify(taskId)
        assertNull("Audit ledger broken: $verification", verification.brokenAtSequence)
        val serializedLedger = ledger.entries(taskId).joinToString("\n") { "${it.summary} ${it.detail} ${it.actor}" }
        assertFalse(serializedLedger.contains(operatorToken))
        assertFalse(serializedLedger.contains(creatorToken))
    }

    @Test
    fun `follow-up response after transfer returns collecting to active and delivers both`() = runBlocking {
        val fake = newGitHub()
        val journalDir = folder.newFolder("journal-followup")
        val recordsDir = folder.newFolder("records-followup")
        val operatorsFile = File(folder.newFolder("ops-followup"), "operators.json")
        val artifact1 = "bbranch/src/main/kotlin/First.kt"
        val artifact2 = "bbranch/src/main/kotlin/Second.kt"
        val dossier = taskDossier(artifact1)
        val contractSha = Btc12Contract.parse(dossier.contractText).contractSha

        val db = openDiskDb()
        val boundary = boundaryOf(db)
        val graph = buildGraph(fake, journalDir, recordsDir, operatorsFile, boundary)

        assertTrue(graph.workflow.grantOperator(operatorToken, null).ok)
        assertTrue(graph.workflow.freeze(repo, dossier.contractText, dossier.files, operatorToken).ok)

        // Response 1 -> TRANSFERRED (phase is COLLECTING)
        val r1 = graph.workflow.issueResponse(repo, taskId, "claude-code-cli", assignmentId).data.getValue("response_id")
        assertTrue(
            graph.workflow.submitResponse(
                repo, taskId, r1,
                submissionFiles(r1, contractSha, fake.branchHead(repo, V31.taskBranch(taskId))!!, artifact1, "First"),
            ).ok,
        )
        assertTrue(graph.workflow.signOff(taskId, r1, operatorToken, SignOffDecision.ACCEPT).ok)
        assertTrue(graph.workflow.transfer(repo, taskId, r1).ok)
        assertEquals(TaskPhase.COLLECTING, boundary.getSnapshot(taskId)!!.phase)

        // Response 2 -> returns COLLECTING -> ACTIVE, then COLLECTING -> DELIVERING -> COMPLETE
        val r2 = graph.workflow.issueResponse(repo, taskId, "claude-code-cli", assignmentId)
        assertTrue(r2.messages.joinToString(), r2.ok)
        val r2Id = r2.data.getValue("response_id")
        assertEquals(TaskPhase.ACTIVE, boundary.getSnapshot(taskId)!!.phase)
        assertTrue(
            graph.workflow.submitResponse(
                repo, taskId, r2Id,
                submissionFiles(r2Id, contractSha, fake.branchHead(repo, V31.taskBranch(taskId))!!, artifact2, "Second"),
            ).ok,
        )
        assertTrue(graph.workflow.signOff(taskId, r2Id, operatorToken, SignOffDecision.ACCEPT).ok)
        assertTrue(graph.workflow.transfer(repo, taskId, r2Id).ok)

        val delivered = graph.workflow.deliver(repo, taskId)
        assertTrue(delivered.messages.joinToString(), delivered.ok)

        val snap = boundary.getSnapshot(taskId)!!
        assertEquals(TaskPhase.COMPLETE, snap.phase)
        assertEquals(
            setOf(AttemptState.TRANSFERRED),
            snap.attempts.map { it.state }.toSet(),
        )
        assertEquals(2, snap.attempts.size)
        assertNotNull(fake.fileContent(repo, V31.deliveryBranch(taskId), artifact1))
        assertNotNull(fake.fileContent(repo, V31.deliveryBranch(taskId), artifact2))
    }

    @Test
    fun `gates cannot be skipped and operator reject terminates attempt as cancelled`() = runBlocking {
        val fake = newGitHub()
        val journalDir = folder.newFolder("journal-gates")
        val recordsDir = folder.newFolder("records-gates")
        val operatorsFile = File(folder.newFolder("ops-gates"), "operators.json")
        val artifact1 = "bbranch/src/main/kotlin/GateA.kt"
        val artifact2 = "bbranch/src/main/kotlin/GateB.kt"
        val dossier = taskDossier(artifact1)
        val contractSha = Btc12Contract.parse(dossier.contractText).contractSha

        val db = openDiskDb()
        val boundary = boundaryOf(db)

        // Missing secret scanner refuses freeze and writes nothing to boundary
        val noScanGraph = buildGraph(fake, journalDir, recordsDir, operatorsFile, boundary, secretScan = null)
        assertTrue(noScanGraph.workflow.grantOperator(operatorToken, null).ok)
        val refusedNoScan = noScanGraph.workflow.freeze(repo, dossier.contractText, dossier.files, operatorToken)
        assertFalse(refusedNoScan.ok)
        assertNull(boundary.getSnapshot(taskId))

        // Unverified / wrong-creator operator refuses freeze and writes nothing to boundary
        val graph = buildGraph(fake, journalDir, recordsDir, operatorsFile, boundary)
        fake.authenticatedUser = "stranger"
        fake.authenticatedUserId = "1111111"
        val refusedWrongOperator = graph.workflow.freeze(repo, dossier.contractText, dossier.files, operatorToken)
        assertFalse(refusedWrongOperator.ok)
        assertNull(boundary.getSnapshot(taskId))

        // Issuing before freeze refuses
        assertFalse(graph.workflow.issueResponse(repo, taskId, "claude-code-cli", assignmentId).ok)
        assertNull(boundary.getSnapshot(taskId))

        // Freeze with the actual creator
        fake.authenticatedUser = "operator"
        fake.authenticatedUserId = "9876543"
        assertTrue(graph.workflow.freeze(repo, dossier.contractText, dossier.files, operatorToken).ok)

        // Transferring a VALIDATED (unsigned) attempt refuses
        val r1 = graph.workflow.issueResponse(repo, taskId, "claude-code-cli", assignmentId).data.getValue("response_id")
        assertTrue(
            graph.workflow.submitResponse(
                repo, taskId, r1,
                submissionFiles(r1, contractSha, fake.branchHead(repo, V31.taskBranch(taskId))!!, artifact1, "GateA"),
            ).ok,
        )
        assertFalse(graph.workflow.transfer(repo, taskId, r1).ok)
        assertEquals(AttemptState.VALIDATED, boundary.getSnapshot(taskId)!!.attempts.single { it.attemptId == r1 }.state)

        // Operator REJECT transitions VALIDATED -> CANCELLED (ATT-2 immutable terminal) while ledger records REJECTED
        val rejected = graph.workflow.signOff(taskId, r1, operatorToken, SignOffDecision.REJECT, "Out of scope")
        assertTrue(rejected.messages.joinToString(), rejected.ok)
        assertEquals(ResponseState.REJECTED, graph.workflow.view(taskId).responses.single { it.responseId == r1 }.state)
        assertEquals(AttemptState.CANCELLED, boundary.getSnapshot(taskId)!!.attempts.single { it.attemptId == r1 }.state)
        assertFalse(graph.workflow.transfer(repo, taskId, r1).ok)

        // Deliver with a second unresolved VALIDATED response refuses and returns DELIVERING -> COLLECTING
        val r2 = graph.workflow.issueResponse(repo, taskId, "claude-code-cli", assignmentId).data.getValue("response_id")
        assertTrue(
            graph.workflow.submitResponse(
                repo, taskId, r2,
                submissionFiles(r2, contractSha, fake.branchHead(repo, V31.taskBranch(taskId))!!, artifact2, "GateB"),
            ).ok,
        )
        assertTrue(graph.workflow.signOff(taskId, r2, operatorToken, SignOffDecision.ACCEPT).ok)
        assertTrue(graph.workflow.transfer(repo, taskId, r2).ok)

        val r3 = graph.workflow.issueResponse(repo, taskId, "claude-code-cli", assignmentId).data.getValue("response_id")
        assertTrue(
            graph.workflow.submitResponse(
                repo, taskId, r3,
                submissionFiles(r3, contractSha, fake.branchHead(repo, V31.taskBranch(taskId))!!, artifact1, "GateA"),
            ).ok,
        )
        val blockedDelivery = graph.workflow.deliver(repo, taskId)
        assertFalse(blockedDelivery.ok)
        assertEquals(TaskPhase.COLLECTING, boundary.getSnapshot(taskId)!!.phase)
        assertTrue(db.taskEventDao().listByTask(taskId).any { it.kind == "task_attention" && it.payloadJson.contains("DELIVERY_REFUSED") })
    }

    @Test
    fun `single_branch profile is rejected by v31 workflow and ATT-3 transition rules`() = runBlocking {
        val fake = newGitHub()
        val journalDir = folder.newFolder("journal-profile")
        val recordsDir = folder.newFolder("records-profile")
        val operatorsFile = File(folder.newFolder("ops-profile"), "operators.json")
        val dossier = taskDossier("bbranch/src/main/kotlin/Profile.kt")

        val db = openDiskDb()
        val boundary = boundaryOf(db)
        val created = boundary.createTask(
            CreateTaskCommand(
                taskId = taskId,
                profile = TaskProfile.SINGLE_BRANCH,
                title = "Single branch task",
                repositorySlug = repo.fullName,
                baseSha = baseSha,
                actor = TransitionActor.OPERATOR,
                creatorSubject = "github:9876543:operator",
            ),
        )
        assertTrue(created is TransitionResult.Applied)

        val graph = buildGraph(fake, journalDir, recordsDir, operatorsFile, boundary)
        assertTrue(graph.workflow.grantOperator(operatorToken, null).ok)

        assertFalse(graph.workflow.freeze(repo, dossier.contractText, dossier.files, operatorToken).ok)
        assertFalse(graph.workflow.issueResponse(repo, taskId, "claude-code-cli", assignmentId).ok)
        assertFalse(graph.workflow.submitResponse(repo, taskId, "resp-0001-01234567", emptyMap()).ok)
        assertFalse(graph.workflow.signOff(taskId, "resp-0001-01234567", operatorToken, SignOffDecision.ACCEPT).ok)
        assertFalse(graph.workflow.transfer(repo, taskId, "resp-0001-01234567").ok)
        assertFalse(graph.workflow.deliver(repo, taskId).ok)
        assertFalse(graph.workflow.authorizeRebuild(taskId, movedMainSha, operatorToken, "moved").ok)

        // Domain ATT-3 check: SINGLE_BRANCH cannot enter QUEUED or TRANSFERRED
        val singleCtx = AttemptTransitionContext(
            profile = TaskProfile.SINGLE_BRANCH,
            taskPhase = TaskPhase.COLLECTING,
            gateTPassed = true,
        )
        assertTrue(
            AttemptStateTransitions.validate(AttemptState.SIGNED_OFF, AttemptState.QUEUED, TransitionActor.SYSTEM, singleCtx)
                is TransitionError.ProfileNotPermitted,
        )
        assertTrue(
            AttemptStateTransitions.validate(AttemptState.QUEUED, AttemptState.TRANSFERRED, TransitionActor.SYSTEM, singleCtx)
                is TransitionError.ProfileNotPermitted,
        )
    }

    @Test
    fun `stale base pauses delivery until rebuild is authorized across restart`() = runBlocking {
        val fake = newGitHub()
        val journalDir = folder.newFolder("journal-stale")
        val recordsDir = folder.newFolder("records-stale")
        val operatorsFile = File(folder.newFolder("ops-stale"), "operators.json")
        val artifactPath = "bbranch/src/main/kotlin/Stale.kt"
        val dossier = taskDossier(artifactPath)
        val contractSha = Btc12Contract.parse(dossier.contractText).contractSha

        val db1 = openDiskDb()
        val boundary1 = boundaryOf(db1)
        val graph1 = buildGraph(fake, journalDir, recordsDir, operatorsFile, boundary1)

        assertTrue(graph1.workflow.grantOperator(operatorToken, null).ok)
        assertTrue(graph1.workflow.freeze(repo, dossier.contractText, dossier.files, operatorToken).ok)
        val responseId = graph1.workflow.issueResponse(repo, taskId, "claude-code-cli", assignmentId).data.getValue("response_id")
        assertTrue(
            graph1.workflow.submitResponse(
                repo, taskId, responseId,
                submissionFiles(responseId, contractSha, fake.branchHead(repo, V31.taskBranch(taskId))!!, artifactPath, "Stale"),
            ).ok,
        )
        assertTrue(graph1.workflow.signOff(taskId, responseId, operatorToken, SignOffDecision.ACCEPT).ok)
        assertTrue(graph1.workflow.transfer(repo, taskId, responseId).ok)

        // Advance main so delivery sees a stale base (STA-4)
        fake.seedBranch(repo, "main", movedMainSha)
        fake.seedCommitFile(repo, movedMainSha, "README.md", "baseline\nupdated\n", branch = "main")

        val paused = graph1.workflow.deliver(repo, taskId)
        assertFalse(paused.ok)
        assertTrue(paused.messages.joinToString(), paused.messages.joinToString().contains("moved"))
        val pausedSnap = boundary1.getSnapshot(taskId)!!
        assertEquals(TaskPhase.COLLECTING, pausedSnap.phase)
        assertEquals(DeliveryLifecycleState.PAUSED_STALE_BASE, pausedSnap.latestDelivery?.state)
        assertTrue(db1.taskEventDao().listByTask(taskId).any { it.kind == "task_attention" && it.payloadJson.contains("STALE_MAIN_PAUSED") })

        // Retrying deliver without rebuild authorization stays PAUSED_STALE_BASE
        val stillPaused = graph1.workflow.deliver(repo, taskId)
        assertFalse(stillPaused.ok)
        assertEquals(DeliveryLifecycleState.PAUSED_STALE_BASE, boundary1.getSnapshot(taskId)!!.latestDelivery?.state)

        // Operator authorizes rebuild on the moved main SHA
        val authorized = graph1.workflow.authorizeRebuild(taskId, movedMainSha, operatorToken, "Rebased on new main")
        assertTrue(authorized.messages.joinToString(), authorized.ok)
        assertEquals(DeliveryLifecycleState.AUTHORIZED, boundary1.getSnapshot(taskId)!!.latestDelivery?.state)

        closeDatabaseSimulatingRestart(db1)

        // Restart and deliver
        val db2 = openDiskDb()
        val boundary2 = boundaryOf(db2)
        val graph2 = buildGraph(fake, journalDir, recordsDir, operatorsFile, boundary2)
        val delivered = graph2.workflow.deliver(repo, taskId)
        assertTrue(delivered.messages.joinToString(), delivered.ok)

        val finalSnap = boundary2.getSnapshot(taskId)!!
        assertEquals(TaskPhase.COMPLETE, finalSnap.phase)
        assertEquals(DeliveryLifecycleState.DELIVERED, finalSnap.latestDelivery?.state)
        assertNull(ledgerOf(db2).verify(taskId).brokenAtSequence)
    }

    @Test
    fun `provision failure during freeze leaves task frozen with unknown operation disposition restart`() = runBlocking {
        val fake = newGitHub()
        val journalDir = folder.newFolder("journal-fail")
        val recordsDir = folder.newFolder("records-fail")
        val operatorsFile = File(folder.newFolder("ops-fail"), "operators.json")
        val dossier = taskDossier("bbranch/src/main/kotlin/Fail.kt")

        val failingGitHub = object : com.inscopexlabs.gitana.bbranch.github.BBranchGitHubPort by fake {
            override suspend fun createBranch(repository: RepositoryRef, branch: String, baseSha: String) =
                throw IOException("Simulated GitHub outage")
            override suspend fun createBlob(repository: RepositoryRef, content: ByteArray) =
                throw IOException("Simulated GitHub outage")
            override suspend fun createTree(
                repository: RepositoryRef,
                baseTreeSha: String,
                entries: List<com.inscopexlabs.gitana.bbranch.github.TreeEntry>,
            ) = throw IOException("Simulated GitHub outage")
            override suspend fun createCommit(
                repository: RepositoryRef,
                message: String,
                treeSha: String,
                parents: List<String>,
            ) = throw IOException("Simulated GitHub outage")
            override suspend fun updateRef(repository: RepositoryRef, branch: String, sha: String) =
                throw IOException("Simulated GitHub outage")
        }
        val db = openDiskDb()
        val boundary = boundaryOf(db)
        val journal = FileOperationJournal(journalDir)
        val directory = FileOperatorDirectory(operatorsFile)
        val graph = V31Graph(
            gitHub = failingGitHub,
            journal = journal,
            rootDirectory = recordsDir,
            adapters = V31Adapters(
                taskHeads = GitHubTaskHeadReader(gitHub = failingGitHub),
                transferCommitter = GitHubTransferCommitter(gitHub = failingGitHub, journal = journal),
                targetHeads = GitHubTargetBranchReader(gitHub = failingGitHub),
                deliveryCommitter = GitHubDeliveryBranchCommitter(gitHub = failingGitHub, journal = journal),
                pullRequests = GitHubPullRequestClient(gitHub = failingGitHub),
                operatorVerifier = GitHubOperatorIdentityVerifier(gitHub = failingGitHub),
                operatorDirectory = directory,
                secretScan = PatternSecretScanner(),
                acceptanceRunner = StructuralAcceptanceRunner { Instant.parse("2026-12-12T12:00:00Z") },
            ),
            transitionBoundary = boundary,
        )

        assertTrue(graph.workflow.grantOperator(operatorToken, null).ok)

        val result = graph.workflow.freeze(repo, dossier.contractText, dossier.files, operatorToken)
        assertFalse(result.ok)

        val snap = boundary.getSnapshot(taskId)!!
        assertEquals(TaskPhase.FROZEN, snap.phase)
        val op = snap.operations.single()
        assertEquals(OperationState.OUTCOME_UNKNOWN, op.state)
        assertEquals(OperationDisposition.RESTART, op.disposition)
        assertTrue(db.taskEventDao().listByTask(taskId).any { it.kind == "task_attention" && it.payloadJson.contains("DOSSIER_PROVISION_FAILED") })
        assertNull(ledgerOf(db).verify(taskId).brokenAtSequence)
    }

    private data class DossierFixture(val contractText: String, val files: Map<String, ByteArray>)

    private fun taskDossier(artifactPath: String): DossierFixture {
        val spec = "# Specification\n\nDeliver $artifactPath in ${repo.fullName}.\n"
        val instructions = "# Instructions\n\nWork only on the assigned response branch.\n"
        val policy = "# Policy\n\nDo not alter protected paths.\n"
        val contextText = "repository: ${repo.fullName}\n"
        val handoff = "# Handoff\n\nImplement $artifactPath.\n"

        fun bytes(text: String) = text.toByteArray(Charsets.UTF_8)
        fun sha(text: String) = sha256Hex(bytes(text))

        val manifest = """
            manifest_version: 1
            entries:
              - id: "ctx-001"
                kind: "file"
                resolution: "captured"
                required: true
                path: ".build-branch/dossier/context/files/repo.yaml"
                sha256: "${sha(contextText)}"
                size_bytes: ${bytes(contextText).size}
                rationale: "Repository metadata for $taskId."
        """.trimIndent() + "\n"

        val contract = """
            contract:
              name: "build-task"
              version: "1.3"
              created_by: "github:9876543:operator"
              created_at: "2026-12-12T10:00:00Z"
              profile: "dossier"
            task:
              task_id: "$taskId"
              title: "Implement $artifactPath"
              objective: "Deliver $artifactPath cleanly."
              description: "Transition boundary test task for ${repo.fullName}."
              success_criteria:
                - "The delivery adds $artifactPath."
            repository:
              provider: "github"
              repository: "${repo.fullName}"
              repository_id: "github:${repo.fullName.hashCode().and(0x7fffffff)}"
              branch: "${V31.taskBranch(taskId)}"
              base_sha: "$baseSha"
              target_branch: "main"
              template_revision: "build-branch-dossier/3.1"
            inputs:
              - id: "ctx-001"
                path: ".build-branch/dossier/context/files/repo.yaml"
                media_type: "text/yaml"
                trust: "untrusted"
                digest: "${sha(contextText)}"
            policy:
              approved_write_paths:
                - "bbranch/src/main/kotlin/"
              denied_paths:
                - ".git/"
                - ".github/workflows/"
                - ".bbranch/"
                - ".build-branch/"
              protected_actions:
                - "merge"
                - "bypass_checks"
                - "change_policy"
            execution:
              max_duration_seconds: 7200
              max_attempts: 3
            delivery:
              mode: "pull_request"
              transport:
                allowed: ["unified_diff_v1"]
                preferred: "unified_diff_v1"
                fallback_order: ["unified_diff_v1"]
              reports_schema: "exit-report/v1"
              required_artifacts:
                - path: "$artifactPath"
                  media_type: "text/x-kotlin"
                  required: true
              limits:
                max_total_bytes: 10485760
                max_patch_bytes: 2097152
                max_patch_files: 40
              archive_before_cleanup: true
            dependencies:
              requires: []
            budgets:
              dossier_bytes_total: ${Budgets.DEFAULT.dossierBytesTotal}
              spec_bytes: ${Budgets.DEFAULT.specBytes}
              instructions_bytes: ${Budgets.DEFAULT.instructionsBytes}
              policy_bytes: ${Budgets.DEFAULT.policyBytes}
              invariants_bytes: ${Budgets.DEFAULT.invariantsBytes}
              context_bytes_total: ${Budgets.DEFAULT.contextBytesTotal}
              context_entry_bytes_max: ${Budgets.DEFAULT.contextEntryBytesMax}
              context_entries_max: ${Budgets.DEFAULT.contextEntriesMax}
              handoff_tokens: ${Budgets.DEFAULT.handoffTokens}
              handoff_bytes_max: ${Budgets.DEFAULT.handoffBytesMax}
              report_bytes_max: ${Budgets.DEFAULT.reportBytesMax}
              deliverables_bytes: ${Budgets.DEFAULT.deliverablesBytes}
            dossier:
              namespace: ".build-branch/dossier/"
              categories:
                spec:
                  status: "applicable"
                  files:
                    - path: ".build-branch/dossier/spec/spec.md"
                      sha256: "${sha(spec)}"
                      size_bytes: ${bytes(spec).size}
                invariants_checkable:
                  status: "not_applicable"
                invariants_prose:
                  status: "not_applicable"
                instructions:
                  status: "applicable"
                  files:
                    - path: ".build-branch/dossier/instructions/instructions.md"
                      sha256: "${sha(instructions)}"
                      size_bytes: ${bytes(instructions).size}
                policy:
                  status: "applicable"
                  files:
                    - path: ".build-branch/dossier/policy/policy.md"
                      sha256: "${sha(policy)}"
                      size_bytes: ${bytes(policy).size}
                context:
                  status: "applicable"
                  manifest_path: ".build-branch/dossier/context/MANIFEST.yaml"
            context:
              self_contained: true
            acceptance:
              checkable_invariants: []
              criteria:
                - "The delivery adds $artifactPath."
              target_paths:
                - "bbranch/src/main/kotlin/"
        """.trimIndent() + "\n"

        val handoffDigest = sha(handoff) + "  $assignmentId.md\n"
        val files = mapOf(
            ".build-branch/dossier/spec/spec.md" to bytes(spec),
            ".build-branch/dossier/instructions/instructions.md" to bytes(instructions),
            ".build-branch/dossier/policy/policy.md" to bytes(policy),
            ".build-branch/dossier/context/MANIFEST.yaml" to bytes(manifest),
            ".build-branch/dossier/context/files/repo.yaml" to bytes(contextText),
            ".build-branch/dossier/handoff/$assignmentId.md" to bytes(handoff),
            ".build-branch/dossier/handoff/$assignmentId.sha256" to bytes(handoffDigest),
        )
        return DossierFixture(contract, files)
    }

    private fun submissionFiles(
        responseId: String,
        contractSha: String,
        issueBaseSha: String,
        artifactPath: String,
        artifactClassName: String,
    ): Map<String, ByteArray> {
        val deliverablePath = ".build-branch/response/deliverables/change.patch"
        val patch = """
            diff --git a/$artifactPath b/$artifactPath
            new file mode 100644
            --- /dev/null
            +++ b/$artifactPath
            @@ -0,0 +1,1 @@
            +class $artifactClassName
        """.trimIndent() + "\n"
        val exitReport = """
            report_version: 1
            task_id: "$taskId"
            response_id: "$responseId"
            assignment_id: "$assignmentId"
            contract_sha: "$contractSha"
            issue_base_sha: "$issueBaseSha"
            transport: "unified_diff_v1"
            status: "complete"
            deliverables:
              - deliverable_path: "$deliverablePath"
            summary: "Deliverable for $taskId ($artifactPath)."
            generated_at: "2026-12-12T11:00:00Z"
        """.trimIndent() + "\n"
        return mapOf(
            deliverablePath to patch.toByteArray(Charsets.UTF_8),
            V31.REPORTS_ROOT + "exit.yaml" to exitReport.toByteArray(Charsets.UTF_8),
        )
    }
}
