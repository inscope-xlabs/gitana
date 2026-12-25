package com.inscopexlabs.gitana.bbranch.application.recovery

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.inscopexlabs.gitana.bbranch.application.CreateDeliveryCommand
import com.inscopexlabs.gitana.bbranch.application.CreateTaskCommand
import com.inscopexlabs.gitana.bbranch.application.PhaseTransitionEvidence
import com.inscopexlabs.gitana.bbranch.application.RecordOperationCommand
import com.inscopexlabs.gitana.bbranch.application.RoomTaskTransitionBoundary
import com.inscopexlabs.gitana.bbranch.application.TransitionBranchCommand
import com.inscopexlabs.gitana.bbranch.application.TransitionDeliveryCommand
import com.inscopexlabs.gitana.bbranch.application.TransitionPhaseCommand
import com.inscopexlabs.gitana.bbranch.data.database.BuildBranchDatabase
import com.inscopexlabs.gitana.bbranch.domain.BranchState
import com.inscopexlabs.gitana.bbranch.domain.BranchTransitionContext
import com.inscopexlabs.gitana.bbranch.domain.DeliveryLifecycleState
import com.inscopexlabs.gitana.bbranch.domain.DeliveryTransitionContext
import com.inscopexlabs.gitana.bbranch.domain.OperationState
import com.inscopexlabs.gitana.bbranch.domain.TaskPhase
import com.inscopexlabs.gitana.bbranch.domain.TaskProfile
import com.inscopexlabs.gitana.bbranch.domain.TransitionActor
import com.inscopexlabs.gitana.bbranch.domain.TransitionResult
import com.inscopexlabs.gitana.bbranch.github.FakeGitHubPort
import com.inscopexlabs.gitana.bbranch.github.GitHubPullRequest
import com.inscopexlabs.gitana.bbranch.ledger.RoomAuditLedger
import com.inscopexlabs.gitana.bbranch.model.RepositoryRef
import com.inscopexlabs.gitana.bbranch.provision.InMemoryOperationJournal
import com.inscopexlabs.gitana.bbranch.provision.OperationDisposition
import com.inscopexlabs.gitana.bbranch.v31.github.GitHubDeliveryBranchCommitter
import com.inscopexlabs.gitana.bbranch.v31.github.GitHubTransferCommitter
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * End-to-end Room-backed tests for [TaskRecoveryCoordinator]: crash before intent (PLANNED),
 * crash after intent / during call (STARTED -> OUTCOME_UNKNOWN), death before commit on PR
 * delivery, terminal tasks with unfinished operations (RCV-3), mismatch blocking (RCV-1/2),
 * lost-work reporting (RCV-4), audited operator resolution (RCV-5), and committer safety.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class TaskRecoveryCoordinatorTest {

    private lateinit var context: Context
    private val dbName = "task-recovery-coordinator-test.db"
    private val dbExecutors = mutableMapOf<BuildBranchDatabase, Pair<ExecutorService, ExecutorService>>()
    private val repo = RepositoryRef("acme", "widgets")
    private val baseSha = "a".repeat(40)
    private val headSha = "b".repeat(40)
    private val foreignSha = "f".repeat(40)
    private var clockMillis = 1_700_000_000_000L

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        context.deleteDatabase(dbName)
        clockMillis = 1_700_000_000_000L
    }

    @After
    fun tearDown() {
        dbExecutors.keys.toList().forEach { closeDb(it) }
        context.deleteDatabase(dbName)
    }

    private fun openDb(): BuildBranchDatabase {
        val tx = Executors.newSingleThreadExecutor()
        val query = Executors.newSingleThreadExecutor()
        return Room.databaseBuilder(context, BuildBranchDatabase::class.java, dbName)
            .addMigrations(BuildBranchDatabase.MIGRATION_1_2, BuildBranchDatabase.MIGRATION_2_3)
            .setTransactionExecutor(tx)
            .setQueryExecutor(query)
            .allowMainThreadQueries()
            .build()
            .also { dbExecutors[it] = tx to query }
    }

    private fun closeDb(db: BuildBranchDatabase) {
        val pair = dbExecutors.remove(db)
        if (pair != null) {
            pair.first.shutdown()
            pair.second.shutdown()
            pair.first.awaitTermination(5, TimeUnit.SECONDS)
            pair.second.awaitTermination(5, TimeUnit.SECONDS)
        }
        db.close()
    }

    private fun boundary(db: BuildBranchDatabase) =
        RoomTaskTransitionBoundary(database = db, clock = { clockMillis++ })

    private fun ledger(db: BuildBranchDatabase) =
        RoomAuditLedger(db.auditLedgerDao(), db.taskEventDao(), clock = { clockMillis++ }, database = db)

    private fun appliedVersion(result: TransitionResult<com.inscopexlabs.gitana.bbranch.application.TransitionOutcome<*>>): Long =
        when (result) {
            is TransitionResult.Applied -> result.value.recordVersion
            is TransitionResult.Rejected -> throw AssertionError("Expected Applied but got Rejected: ${result.error}")
        }

    @Test
    fun `planned operation stays planned while started transitions to unknown and adopts matching branch`() = runBlocking {
        val fake = FakeGitHubPort(isolateRepositories = true).apply {
            seedBranch(repo, "bbranch/task-adopt", baseSha)
        }
        val db1 = openDb()
        val b1 = boundary(db1)
        var v = appliedVersion(
            b1.createTask(
                CreateTaskCommand("task-adopt", TaskProfile.SINGLE_BRANCH, "Adopt", repo.fullName, baseSha = baseSha, creatorSubject = "github:1:op"),
            ),
        )
        v = appliedVersion(
            b1.recordOperation(
                RecordOperationCommand("task-adopt", v, "op-planned", "write_file", OperationState.PLANNED, intentRecorded = false),
            ),
        )
        appliedVersion(
            b1.recordOperation(
                RecordOperationCommand("task-adopt", v, "op-started", "create_branch", OperationState.STARTED, intentRecorded = true),
            ),
        )
        closeDb(db1)

        // Simulate restart
        val db2 = openDb()
        val b2 = boundary(db2)
        val coordinator = TaskRecoveryCoordinator(b2, OperationReconciler(fake))
        val report = coordinator.reconcileOnStart(
            targetResolver = { snap, opId ->
                if (opId == "op-started") {
                    ReconciliationTarget.CreateBranch(opId, snap.taskId, repo, "bbranch/task-adopt", baseSha)
                } else {
                    null
                }
            },
        )

        assertEquals(1, report.startedToUnknownCount)
        val snap = b2.getSnapshot("task-adopt")!!
        assertEquals(OperationState.PLANNED, snap.operations.single { it.operationId == "op-planned" }.state)
        val startedOp = snap.operations.single { it.operationId == "op-started" }
        assertEquals(OperationState.SUCCEEDED, startedOp.state)
        assertEquals(OperationDisposition.ADOPTED, startedOp.disposition)
        assertEquals(BranchState.PRESENT, snap.branch?.state)
        assertNull(ledger(db2).verify("task-adopt").brokenAtSequence)
    }

    @Test
    fun `mismatch blocks branch and raises attention while absent marks failed safe to retry`() = runBlocking {
        val fake = FakeGitHubPort(isolateRepositories = true).apply {
            seedBranch(repo, "bbranch/task-mis", foreignSha)
        }
        val db = openDb()
        val b = boundary(db)

        // Mismatched branch task
        var v1 = appliedVersion(
            b.createTask(CreateTaskCommand("task-mis", TaskProfile.SINGLE_BRANCH, "Mis", repo.fullName, baseSha = baseSha, creatorSubject = "github:1:op")),
        )
        v1 = appliedVersion(
            b.transitionBranch(
                TransitionBranchCommand(
                    "task-mis", v1, "task", repositorySlug = repo.fullName, fullName = "bbranch/task-mis", baseSha = baseSha,
                    expectedState = BranchState.ABSENT, targetState = BranchState.UNKNOWN, actor = TransitionActor.SYSTEM,
                    evidence = BranchTransitionContext(reason = "crash"),
                ),
            ),
        )
        appliedVersion(
            b.recordOperation(RecordOperationCommand("task-mis", v1, "op-mis", "create_branch", OperationState.STARTED, intentRecorded = true)),
        )

        // Absent branch task (safe to retry)
        val v2 = appliedVersion(
            b.createTask(CreateTaskCommand("task-abs", TaskProfile.SINGLE_BRANCH, "Abs", repo.fullName, baseSha = baseSha, creatorSubject = "github:1:op")),
        )
        appliedVersion(
            b.recordOperation(RecordOperationCommand("task-abs", v2, "op-abs", "create_branch", OperationState.STARTED, intentRecorded = true)),
        )

        val coordinator = TaskRecoveryCoordinator(b, OperationReconciler(fake))
        val report = coordinator.reconcileOnStart(
            targetResolver = { snap, opId ->
                ReconciliationTarget.CreateBranch(opId, snap.taskId, repo, "bbranch/${snap.taskId}", baseSha)
            },
        )

        assertEquals(2, report.startedToUnknownCount)
        val misSnap = b.getSnapshot("task-mis")!!
        assertEquals(OperationState.OUTCOME_UNKNOWN, misSnap.operations.single().state)
        assertEquals(BranchState.MISMATCH, misSnap.branch?.state)
        assertTrue(db.taskEventDao().listByTask("task-mis").any { it.payloadJson.contains(TaskRecoveryCoordinator.ATTENTION_MISMATCH) })

        val absSnap = b.getSnapshot("task-abs")!!
        assertEquals(OperationState.FAILED, absSnap.operations.single().state)
        assertEquals(OperationDisposition.OBSERVED, absSnap.operations.single().disposition)
    }

    @Test
    fun `unconfirmed pull request delivery reconciles to delivered and terminal delete task runs per RCV-3`() = runBlocking {
        val fake = FakeGitHubPort(isolateRepositories = true).apply {
            seedBranch(repo, "delivery/task-pr", headSha)
            seedBranch(repo, "main", baseSha)
            openedPullRequests += repo to GitHubPullRequest(
                number = 77,
                url = "https://github.com/acme/widgets/pull/77",
                headSha = headSha,
                baseSha = baseSha,
                state = "open",
                headRef = "delivery/task-pr",
                baseRef = "main",
            )
        }
        val db = openDb()
        val b = boundary(db)

        // Task 1: PUBLISHED_UNVERIFIED PR delivery with STARTED open_pull_request op
        var v = appliedVersion(
            b.createTask(CreateTaskCommand("task-pr", TaskProfile.DOSSIER, "PR", repo.fullName, baseSha = baseSha, creatorSubject = "github:1:op")),
        )
        v = appliedVersion(
            b.transitionPhase(
                TransitionPhaseCommand(
                    "task-pr", TaskPhase.DRAFT, v, TaskPhase.FROZEN, TransitionActor.OPERATOR,
                    PhaseTransitionEvidence(contractValidated = true, contractRevision = 1, contractDigest = "d1", dossierGateF1Passed = true, operatorMatchesCreator = true, operatorSubject = "github:1:op"),
                ),
            ),
        )
        v = appliedVersion(
            b.createDelivery(CreateDeliveryCommand("task-pr", v, "del-1", "pull_request", "main", baseSha)),
        )
        v = appliedVersion(
            b.transitionDelivery(
                TransitionDeliveryCommand("task-pr", v, "del-1", DeliveryLifecycleState.NOT_STARTED, DeliveryLifecycleState.AUTHORIZED, TransitionActor.OPERATOR, DeliveryTransitionContext(acceptedWorkExists = true, dependenciesSatisfied = true)),
            ),
        )
        v = appliedVersion(
            b.transitionDelivery(
                TransitionDeliveryCommand("task-pr", v, "del-1", DeliveryLifecycleState.AUTHORIZED, DeliveryLifecycleState.PUBLISHING, TransitionActor.SYSTEM, DeliveryTransitionContext(intentJournalled = true)),
            ),
        )
        v = appliedVersion(
            b.transitionDelivery(
                TransitionDeliveryCommand("task-pr", v, "del-1", DeliveryLifecycleState.PUBLISHING, DeliveryLifecycleState.PUBLISHED_UNVERIFIED, TransitionActor.SYSTEM, DeliveryTransitionContext(providerCallReturned = true)),
            ),
        )
        appliedVersion(
            b.recordOperation(RecordOperationCommand("task-pr", v, "op-pr", "open_pull_request", OperationState.STARTED, intentRecorded = true)),
        )

        // Task 2: Terminal COMPLETE task with unfinished delete_branch op (must still be recovered per RCV-3)
        var vt = appliedVersion(
            b.createTask(CreateTaskCommand("task-term", TaskProfile.SINGLE_BRANCH, "Term", repo.fullName, baseSha = baseSha, creatorSubject = "github:1:op")),
        )
        vt = appliedVersion(
            b.transitionPhase(
                TransitionPhaseCommand("task-term", TaskPhase.DRAFT, vt, TaskPhase.FROZEN, TransitionActor.OPERATOR, PhaseTransitionEvidence(contractValidated = true, contractRevision = 1, contractDigest = "d2", operatorSubject = "github:1:op")),
            ),
        )
        vt = appliedVersion(
            b.transitionPhase(
                TransitionPhaseCommand("task-term", TaskPhase.FROZEN, vt, TaskPhase.ACTIVE, TransitionActor.SYSTEM, PhaseTransitionEvidence(workspaceVerified = true, provisioningOperationIds = listOf("p1"), branchHeadSha = baseSha)),
            ),
        )
        vt = appliedVersion(
            b.transitionPhase(
                TransitionPhaseCommand("task-term", TaskPhase.ACTIVE, vt, TaskPhase.COLLECTING, TransitionActor.SYSTEM, PhaseTransitionEvidence(submissionId = "s1")),
            ),
        )
        vt = appliedVersion(
            b.transitionPhase(
                TransitionPhaseCommand("task-term", TaskPhase.COLLECTING, vt, TaskPhase.DELIVERING, TransitionActor.OPERATOR, PhaseTransitionEvidence(acceptedWorkExists = true, dependenciesSatisfied = true, deliveryAuthorizationId = "d2")),
            ),
        )
        vt = appliedVersion(
            b.transitionPhase(
                TransitionPhaseCommand("task-term", TaskPhase.DELIVERING, vt, TaskPhase.COMPLETE, TransitionActor.SYSTEM, PhaseTransitionEvidence(deliveryConfirmed = true, deliveryRecordId = "d2")),
            ),
        )
        vt = appliedVersion(
            b.transitionBranch(
                TransitionBranchCommand("task-term", vt, "task", repositorySlug = repo.fullName, fullName = "bbranch/task-term", baseSha = baseSha, expectedState = BranchState.ABSENT, targetState = BranchState.UNKNOWN, actor = TransitionActor.SYSTEM, evidence = BranchTransitionContext(reason = "deleting")),
            ),
        )
        appliedVersion(
            b.recordOperation(RecordOperationCommand("task-term", vt, "op-del", "delete_branch", OperationState.STARTED, intentRecorded = true)),
        )

        // Task 3: Clean terminal COMPLETE task with NO unfinished ops (must be skipped per RCV-3)
        var vc = appliedVersion(
            b.createTask(CreateTaskCommand("task-clean", TaskProfile.SINGLE_BRANCH, "Clean", repo.fullName, baseSha = baseSha, creatorSubject = "github:1:op")),
        )
        vc = appliedVersion(
            b.transitionPhase(
                TransitionPhaseCommand("task-clean", TaskPhase.DRAFT, vc, TaskPhase.FROZEN, TransitionActor.OPERATOR, PhaseTransitionEvidence(contractValidated = true, contractRevision = 1, contractDigest = "d3", operatorSubject = "github:1:op")),
            ),
        )
        vc = appliedVersion(
            b.transitionPhase(
                TransitionPhaseCommand("task-clean", TaskPhase.FROZEN, vc, TaskPhase.ACTIVE, TransitionActor.SYSTEM, PhaseTransitionEvidence(workspaceVerified = true, provisioningOperationIds = listOf("p2"), branchHeadSha = baseSha)),
            ),
        )
        vc = appliedVersion(
            b.transitionPhase(
                TransitionPhaseCommand("task-clean", TaskPhase.ACTIVE, vc, TaskPhase.COLLECTING, TransitionActor.SYSTEM, PhaseTransitionEvidence(submissionId = "s2")),
            ),
        )
        vc = appliedVersion(
            b.transitionPhase(
                TransitionPhaseCommand("task-clean", TaskPhase.COLLECTING, vc, TaskPhase.DELIVERING, TransitionActor.OPERATOR, PhaseTransitionEvidence(acceptedWorkExists = true, dependenciesSatisfied = true, deliveryAuthorizationId = "d3")),
            ),
        )
        appliedVersion(
            b.transitionPhase(
                TransitionPhaseCommand("task-clean", TaskPhase.DELIVERING, vc, TaskPhase.COMPLETE, TransitionActor.SYSTEM, PhaseTransitionEvidence(deliveryConfirmed = true, deliveryRecordId = "d3")),
            ),
        )

        val coordinator = TaskRecoveryCoordinator(b, OperationReconciler(fake))
        val report = coordinator.reconcileOnStart(
            targetResolver = { snap, opId ->
                when (opId) {
                    "op-pr" -> ReconciliationTarget.OpenPullRequest(opId, snap.taskId, repo, "del-1", "delivery/task-pr", "main", headSha, baseSha)
                    "op-del" -> ReconciliationTarget.DeleteBranch(opId, snap.taskId, repo, "bbranch/task-term", headSha)
                    else -> null
                }
            },
        )

        assertEquals(setOf("task-pr", "task-term"), report.taskReports.map { it.taskId }.toSet())
        val prSnap = b.getSnapshot("task-pr")!!
        assertEquals(DeliveryLifecycleState.DELIVERED, prSnap.latestDelivery?.state)
        assertEquals(77, prSnap.latestDelivery?.pullRequestNumber)
        assertEquals(OperationState.SUCCEEDED, prSnap.operations.single().state)

        val termSnap = b.getSnapshot("task-term")!!
        assertEquals(OperationState.SUCCEEDED, termSnap.operations.single().state)
        assertEquals(BranchState.DELETED, termSnap.branch?.state)
    }

    @Test
    fun `offline recovery preserves unknown and operator resolution audits identity reason and basis`() = runBlocking {
        val offline = FakeGitHubPort(isolateRepositories = true).apply { failure = IOException("offline") }
        val db = openDb()
        val b = boundary(db)
        val v = appliedVersion(
            b.createTask(CreateTaskCommand("task-op", TaskProfile.SINGLE_BRANCH, "Op", repo.fullName, baseSha = baseSha, creatorSubject = "github:1:op")),
        )
        appliedVersion(
            b.recordOperation(RecordOperationCommand("task-op", v, "op-1", "create_branch", OperationState.STARTED, intentRecorded = true)),
        )

        val coordinator = TaskRecoveryCoordinator(b, OperationReconciler(offline))
        coordinator.reconcileOnStart(
            targetResolver = { snap, opId -> ReconciliationTarget.CreateBranch(opId, snap.taskId, repo, "bbranch/task-op", baseSha) },
        )
        assertTrue(db.taskEventDao().listByTask("task-op").any { it.payloadJson.contains(TaskRecoveryCoordinator.ATTENTION_UNRESOLVED) })

        val snapBefore = b.getSnapshot("task-op")!!
        // Missing reason/basis refused (RCV-5)
        assertTrue(
            coordinator.resolveByOperator(
                OperatorResolutionRequest("task-op", "op-1", OperatorResolutionDecision.ABANDON, "github:1:op", "", "Checked GitHub UI", snapBefore.recordVersion),
            ) is TransitionResult.Rejected,
        )

        val resolved = coordinator.resolveByOperator(
            OperatorResolutionRequest(
                taskId = "task-op",
                operationId = "op-1",
                decision = OperatorResolutionDecision.ABANDON,
                operatorSubject = "github:1:operator",
                reason = "Duplicate attempt abandoned",
                observationBasis = "Verified ref absent in GitHub web UI",
                expectedRecordVersion = snapBefore.recordVersion,
            ),
        )
        assertTrue(resolved is TransitionResult.Applied)
        val finalOp = b.getSnapshot("task-op")!!.operations.single()
        assertEquals(OperationState.ABANDONED, finalOp.state)
        assertEquals(OperationDisposition.OPERATOR_RESOLVED, finalOp.disposition)
        val auditText = ledger(db).entries("task-op").joinToString("\n") { "${it.summary} ${it.detail}" }
        assertTrue(auditText.contains("github:1:operator"))
        assertTrue(auditText.contains("Duplicate attempt abandoned"))
        assertTrue(auditText.contains("Verified ref absent in GitHub web UI"))
        assertNull(ledger(db).verify("task-op").brokenAtSequence)
    }

    @Test
    fun `transfer and delivery committers ignore failed journal entries instead of reusing stale detail`() = runBlocking {
        val fake = FakeGitHubPort(isolateRepositories = true)
        val journal = InMemoryOperationJournal()
        journal.recordFailure("op-fail-1", "the delivery was committed as $headSha")

        val transfer = GitHubTransferCommitter(fake, journal)
        val transferEx = try {
            transfer.commit(repo, "task-x", emptyMap(), emptyList(), "msg", baseSha, "op-fail-1")
            null
        } catch (e: IllegalStateException) {
            e
        }
        // Fails because branch is absent — proves it did NOT return the FAILED entry's cached SHA!
        assertTrue(transferEx != null && transferEx.message!!.contains("does not exist"))

        val delivery = GitHubDeliveryBranchCommitter(fake, journal)
        val deliverySha = delivery.commit(repo, "task-x", "delivery/task-x", baseSha, emptyMap(), emptyMap(), emptyList(), "msg", "op-fail-1")
        // Created a real commit (createBranchIfMissing = true) rather than short-circuiting to FAILED entry's headSha.
        assertFalse("Must not reuse stale FAILED journal SHA", deliverySha == headSha)
    }
}
