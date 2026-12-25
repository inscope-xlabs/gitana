package com.inscopexlabs.gitana.bbranch.v31.workflow

import com.inscopexlabs.gitana.bbranch.application.CreateTaskCommand
import com.inscopexlabs.gitana.bbranch.application.InMemoryTaskTransitionBoundary
import com.inscopexlabs.gitana.bbranch.application.IssueAttemptCommand
import com.inscopexlabs.gitana.bbranch.application.PhaseTransitionEvidence
import com.inscopexlabs.gitana.bbranch.application.RecordOperationCommand
import com.inscopexlabs.gitana.bbranch.application.TransitionAttemptCommand
import com.inscopexlabs.gitana.bbranch.application.TransitionOperationCommand
import com.inscopexlabs.gitana.bbranch.application.TransitionPhaseCommand
import com.inscopexlabs.gitana.bbranch.contract.JsonValue
import com.inscopexlabs.gitana.bbranch.contract.jsonObject
import com.inscopexlabs.gitana.bbranch.di.V31Graph
import com.inscopexlabs.gitana.bbranch.domain.AttemptState
import com.inscopexlabs.gitana.bbranch.domain.AttemptTransitionContext
import com.inscopexlabs.gitana.bbranch.domain.OperationState
import com.inscopexlabs.gitana.bbranch.domain.OperationTransitionContext
import com.inscopexlabs.gitana.bbranch.domain.TaskPhase
import com.inscopexlabs.gitana.bbranch.domain.TaskProfile
import com.inscopexlabs.gitana.bbranch.domain.TransitionActor
import com.inscopexlabs.gitana.bbranch.domain.TransitionResult
import com.inscopexlabs.gitana.bbranch.github.BBranchGitHubPort
import com.inscopexlabs.gitana.bbranch.github.InMemoryGitHubPort
import com.inscopexlabs.gitana.bbranch.model.RepositoryRef
import com.inscopexlabs.gitana.bbranch.provision.InMemoryOperationJournal
import com.inscopexlabs.gitana.bbranch.provision.OperationDisposition
import com.inscopexlabs.gitana.bbranch.v31.V31Fixture
import com.inscopexlabs.gitana.bbranch.v31.delivery.SecretScanStatus
import com.inscopexlabs.gitana.bbranch.v31.provision.DossierProvisioner
import com.inscopexlabs.gitana.bbranch.v31.records.FileTrustedRecordStore
import com.inscopexlabs.gitana.bbranch.v31.records.InMemoryTrustedRecordStore
import com.inscopexlabs.gitana.bbranch.v31.response.ResponseBranchProvisioner
import com.inscopexlabs.gitana.bbranch.v31.response.ResponseIntake
import com.inscopexlabs.gitana.bbranch.v31.transfer.FileOperatorDirectory
import com.inscopexlabs.gitana.bbranch.v31.transfer.FileTransferLock
import com.inscopexlabs.gitana.bbranch.v31.transfer.InMemoryOperatorIdentityVerifier
import com.inscopexlabs.gitana.bbranch.v31.transfer.InMemoryTransferLock
import com.inscopexlabs.gitana.bbranch.v31.transfer.OperatorIdentity
import com.inscopexlabs.gitana.bbranch.v31.transfer.OperatorRole
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.time.Instant
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Tests P4.3 concurrency and durable exclusion requirements (`CNC-1..5`, `PIR-007`).
 */
class V31ConcurrencyAndDurableLockTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val repository = RepositoryRef("inscope-xlabs", "gitana")
    private val creatorToken = "tok-creator"
    private val creator = OperatorIdentity.ofGithub("octocat", "9876543", "2026-12-09T09:00:00Z")

    private class HookedGitHubPort(
        private val delegate: BBranchGitHubPort,
        private val onReadBranchHead: (repository: RepositoryRef, branch: String) -> Unit,
    ) : BBranchGitHubPort by delegate {
        override suspend fun readBranchHead(repository: RepositoryRef, branch: String): String? {
            onReadBranchHead(repository, branch)
            return delegate.readBranchHead(repository, branch)
        }
    }

    private fun contractFor(taskId: String): String =
        V31Fixture.contractText().replace(V31Fixture.TASK_ID, taskId)

    private fun dossierFor(taskId: String): Map<String, ByteArray> =
        V31Fixture.dossierContent().mapValues { (_, bytes) ->
            String(bytes, Charsets.UTF_8).replace(V31Fixture.TASK_ID, taskId).toByteArray(Charsets.UTF_8)
        }

    @Test
    fun distinctTasksOnSameRepositoryRunConcurrently() = runBlocking {
        val bothEntered = CountDownLatch(2)
        val rawPort = InMemoryGitHubPort().apply { hexCommitShas = true }
        val hookedPort = HookedGitHubPort(rawPort) { _, _ ->
            bothEntered.countDown()
            assertTrue(
                "Distinct tasks on the same repository must enter readBranchHead concurrently (no global mutex).",
                bothEntered.await(3, TimeUnit.SECONDS),
            )
        }
        val store = InMemoryTrustedRecordStore()
        val journal = InMemoryOperationJournal()
        val idCounter = AtomicInteger(0)
        val service = V31WorkflowService(
            gitHub = hookedPort,
            store = store,
            dossierProvisioner = DossierProvisioner(rawPort, journal),
            responseBranchProvisioner = ResponseBranchProvisioner(rawPort),
            responseIntake = ResponseIntake(rawPort, journal),
            signOffAuthority = null,
            rebuildAuthority = null,
            transferExecutor = null,
            deliveryManager = null,
            secretScan = V31SecretScan { SecretScanStatus.CLEAN },
            operatorVerifier = InMemoryOperatorIdentityVerifier(mapOf(creatorToken to creator)),
            clock = { Instant.parse("2026-12-09T10:00:00Z") },
            ids = { idCounter.incrementAndGet().toString().padStart(32, '0') },
        )

        val taskA = "task-k9m2p4q7aa"
        val taskB = "task-k9m2p4q7bb"
        val freezeA = service.freeze(repository, contractFor(taskA), dossierFor(taskA), creatorToken)
        assertTrue("Freeze A failed: ${freezeA.messages}", freezeA.ok)
        val freezeB = service.freeze(repository, contractFor(taskB), dossierFor(taskB), creatorToken)
        assertTrue("Freeze B failed: ${freezeB.messages}", freezeB.ok)

        val results = listOf(
            async(Dispatchers.IO) { service.issueResponse(repository, taskA, "agent-a", V31Fixture.ASSIGNMENT_ID) },
            async(Dispatchers.IO) { service.issueResponse(repository, taskB, "agent-b", "asgn-abcdefghij12") },
        ).awaitAll()

        assertTrue("Task A issueResponse failed: ${results[0].messages}", results[0].ok)
        assertTrue("Task B issueResponse failed: ${results[1].messages}", results[1].ok)
    }

    @Test
    fun commandsOnSameTaskAreSerialized() = runBlocking {
        val active = AtomicInteger(0)
        val maxObserved = AtomicInteger(0)
        val rawPort = InMemoryGitHubPort().apply { hexCommitShas = true }
        val hookedPort = HookedGitHubPort(rawPort) { _, _ ->
            val current = active.incrementAndGet()
            maxObserved.accumulateAndGet(current, Math::max)
            try {
                Thread.sleep(60)
            } finally {
                active.decrementAndGet()
            }
        }
        val store = InMemoryTrustedRecordStore()
        val journal = InMemoryOperationJournal()
        val idCounter = AtomicInteger(0)
        val service = V31WorkflowService(
            gitHub = hookedPort,
            store = store,
            dossierProvisioner = DossierProvisioner(rawPort, journal),
            responseBranchProvisioner = ResponseBranchProvisioner(rawPort),
            responseIntake = ResponseIntake(rawPort, journal),
            signOffAuthority = null,
            rebuildAuthority = null,
            transferExecutor = null,
            deliveryManager = null,
            secretScan = V31SecretScan { SecretScanStatus.CLEAN },
            operatorVerifier = InMemoryOperatorIdentityVerifier(mapOf(creatorToken to creator)),
            clock = { Instant.parse("2026-12-09T10:00:00Z") },
            ids = { idCounter.incrementAndGet().toString().padStart(32, '0') },
        )

        val taskId = V31Fixture.TASK_ID
        assertTrue(service.freeze(repository, V31Fixture.contractText(), V31Fixture.dossierContent(), creatorToken).ok)

        val results = (1..4).map { idx ->
            async(Dispatchers.IO) {
                service.issueResponse(repository, taskId, "agent-$idx", "asgn-abcdefghij0$idx")
            }
        }.awaitAll()

        assertEquals("Commands on the same task must never overlap.", 1, maxObserved.get())
        assertTrue("All serialized calls should succeed: ${results.map { it.messages }}", results.all { it.ok })
    }

    @Test
    fun durableFileTransferLockRefusesSecondTransferAfterRestart() {
        val rootDir = tempFolder.newFolder("v31-root")
        val lockDir = File(rootDir, "locks")
        val taskId = "task/with/../special"

        val beforeRestart = FileTransferLock(lockDir)
        assertTrue(beforeRestart.tryAcquire(taskId, "transfer:1", "2026-12-09T10:00:00Z"))
        // Lock file must live strictly inside lockDir (sanitized digest name).
        val files = lockDir.listFiles().orEmpty()
        assertEquals(1, files.size)
        assertEquals(lockDir.canonicalPath, files.single().parentFile?.canonicalPath)

        // Fresh instances simulate process restart reading the same rootDirectory.
        val afterRestart = FileTransferLock(lockDir)
        assertEquals("transfer:1", afterRestart.holderOf(taskId))
        assertFalse(afterRestart.tryAcquire(taskId, "transfer:2", "2026-12-09T10:01:00Z"))
        assertTrue("Same holder stays re-entrant for safe retry.", afterRestart.tryAcquire(taskId, "transfer:1", "2026-12-09T10:01:00Z"))

        // Fresh V31Graph defaults to durable FileTransferLock on rootDirectory/locks.
        val restartedGraph = V31Graph(
            gitHub = InMemoryGitHubPort(),
            journal = InMemoryOperationJournal(),
            rootDirectory = rootDir,
        )
        assertFalse(restartedGraph.transferLock.tryAcquire(taskId, "transfer:3", "2026-12-09T10:02:00Z"))
        assertFalse(afterRestart.release(taskId, "transfer:2"))
        assertTrue(afterRestart.release(taskId, "transfer:1"))
        assertNull(afterRestart.holderOf(taskId))
        assertTrue(restartedGraph.transferLock.tryAcquire(taskId, "transfer:3", "2026-12-09T10:03:00Z"))
    }

    @Test
    fun corruptTransferLockFileFailsClosed() {
        val lockDir = tempFolder.newFolder("corrupt-locks")
        val lock = FileTransferLock(lockDir)
        assertTrue(lock.tryAcquire("task-1", "holder-a", "2026-12-09T10:00:00Z"))
        lockDir.listFiles().orEmpty().single().writeText("{corrupt")

        val restarted = FileTransferLock(lockDir)
        assertEquals(FileTransferLock.CORRUPT_LOCK_HOLDER, restarted.holderOf("task-1"))
        assertFalse(restarted.tryAcquire("task-1", "holder-a", "2026-12-09T10:01:00Z"))
        assertFalse(restarted.tryAcquire("task-1", "holder-b", "2026-12-09T10:01:00Z"))
        assertFalse(restarted.release("task-1", "holder-a"))
    }

    @Test
    fun unfinishedTransferOrDeliveryOperationBlocksSecondAttemptAfterRestart() = runBlocking {
        val boundary = InMemoryTaskTransitionBoundary(clock = { 1_000L })
        val taskId = "task-durable-excl"
        val baseSha = "a".repeat(40)
        val created = (boundary.createTask(
            CreateTaskCommand(
                taskId = taskId,
                profile = TaskProfile.DOSSIER,
                title = "Durable exclusion",
                repositorySlug = repository.fullName,
                baseSha = baseSha,
                actor = TransitionActor.OPERATOR,
                creatorSubject = creator.subject,
            ),
        ) as TransitionResult.Applied).value
        val frozen = (boundary.transitionPhase(
            TransitionPhaseCommand(
                taskId = taskId,
                expectedPhase = TaskPhase.DRAFT,
                expectedRecordVersion = created.recordVersion,
                targetPhase = TaskPhase.FROZEN,
                actor = TransitionActor.OPERATOR,
                context = PhaseTransitionEvidence(
                    contractValidated = true,
                    contractRevision = 1,
                    contractDigest = "d".repeat(64),
                    dossierGateF1Passed = true,
                    operatorMatchesCreator = true,
                    operatorSubject = creator.subject,
                    reason = "freeze",
                ),
            ),
        ) as TransitionResult.Applied).value
        val active = (boundary.transitionPhase(
            TransitionPhaseCommand(
                taskId = taskId,
                expectedPhase = TaskPhase.FROZEN,
                expectedRecordVersion = frozen.recordVersion,
                targetPhase = TaskPhase.ACTIVE,
                actor = TransitionActor.SYSTEM,
                context = PhaseTransitionEvidence(
                    workspaceVerified = true,
                    provisioningOperationIds = listOf("prov-1"),
                    branchHeadSha = baseSha,
                    reason = "activated",
                ),
            ),
        ) as TransitionResult.Applied).value
        val issued = (boundary.issueAttempt(
            IssueAttemptCommand(
                taskId = taskId,
                expectedRecordVersion = active.recordVersion,
                attemptId = "resp-1",
                contractRevision = 1,
                contractDigest = "d".repeat(64),
                issueBaseSha = baseSha,
                assuranceLevel = "W3",
                handoffEvidenceId = "cred-1",
                actor = TransitionActor.SYSTEM,
            ),
        ) as TransitionResult.Applied).value
        val collecting = (boundary.transitionPhase(
            TransitionPhaseCommand(
                taskId = taskId,
                expectedPhase = TaskPhase.ACTIVE,
                expectedRecordVersion = issued.recordVersion,
                targetPhase = TaskPhase.COLLECTING,
                actor = TransitionActor.SYSTEM,
                context = PhaseTransitionEvidence(submissionId = "c".repeat(40), reason = "submitted"),
            ),
        ) as TransitionResult.Applied).value
        var version = collecting.recordVersion
        val steps = listOf(
            AttemptState.ISSUED to AttemptState.IN_PROGRESS to AttemptTransitionContext(TaskProfile.DOSSIER, TaskPhase.COLLECTING, progressReportId = "p1", reason = "start"),
            AttemptState.IN_PROGRESS to AttemptState.SUBMITTED to AttemptTransitionContext(TaskProfile.DOSSIER, TaskPhase.COLLECTING, submissionId = "c".repeat(40), reason = "submit"),
            AttemptState.SUBMITTED to AttemptState.VALIDATED to AttemptTransitionContext(TaskProfile.DOSSIER, TaskPhase.COLLECTING, appValidationId = "v1", reason = "valid"),
            AttemptState.VALIDATED to AttemptState.SIGNED_OFF to AttemptTransitionContext(TaskProfile.DOSSIER, TaskPhase.COLLECTING, operatorSubject = creator.subject, boundCommitSha = "c".repeat(40), reason = "accept"),
        )
        for ((pair, ctx) in steps) {
            val applied = (boundary.transitionAttempt(
                TransitionAttemptCommand(
                    taskId = taskId,
                    expectedRecordVersion = version,
                    attemptId = "resp-1",
                    expectedState = pair.first,
                    targetState = pair.second,
                    actor = if (pair.second == AttemptState.SIGNED_OFF) TransitionActor.OPERATOR else TransitionActor.SYSTEM,
                    evidence = ctx,
                ),
            ) as TransitionResult.Applied).value
            version = applied.recordVersion
        }

        // Persist a STARTED transfer operation and simulate restart with a fresh adapter.
        val started = (boundary.recordOperation(
            RecordOperationCommand(
                taskId = taskId,
                expectedRecordVersion = version,
                operationId = "tx-1",
                operationType = "transfer_response",
                initialState = OperationState.STARTED,
                intentRecorded = true,
                actor = TransitionActor.SYSTEM,
                detail = "in flight",
            ),
        ) as TransitionResult.Applied).value
        version = started.recordVersion

        val restartedAdapter = V31TransitionAdapter(boundary)
        assertNotNull(restartedAdapter.checkTransferReady(taskId, "resp-1"))
        val txRefused = restartedAdapter.beginTransfer(taskId, "resp-1", "c".repeat(40))
        assertTrue(txRefused is V31TransitionAdapter.TransferPrep.Refused)
        val delRefused = restartedAdapter.beginDelivery(taskId, "main", baseSha, rebuildAuthorized = false)
        assertTrue(delRefused is V31TransitionAdapter.DeliveryPrep.Refused)

        // Transitioning to OUTCOME_UNKNOWN still blocks new transfer/delivery.
        val unknown = (boundary.transitionOperation(
            TransitionOperationCommand(
                taskId = taskId,
                expectedRecordVersion = version,
                operationId = "tx-1",
                expectedState = OperationState.STARTED,
                targetState = OperationState.OUTCOME_UNKNOWN,
                actor = TransitionActor.SYSTEM,
                evidence = OperationTransitionContext(restartOrUnconfirmable = true, reason = "restart"),
                disposition = OperationDisposition.RESTART,
            ),
        ) as TransitionResult.Applied).value
        version = unknown.recordVersion

        assertTrue(restartedAdapter.beginTransfer(taskId, "resp-1", "c".repeat(40)) is V31TransitionAdapter.TransferPrep.Refused)
        assertTrue(restartedAdapter.beginDelivery(taskId, "main", baseSha, rebuildAuthorized = false) is V31TransitionAdapter.DeliveryPrep.Refused)

        // Reconciling to FAILED unblocks transfer/delivery.
        boundary.transitionOperation(
            TransitionOperationCommand(
                taskId = taskId,
                expectedRecordVersion = version,
                operationId = "tx-1",
                expectedState = OperationState.OUTCOME_UNKNOWN,
                targetState = OperationState.FAILED,
                actor = TransitionActor.SYSTEM,
                evidence = OperationTransitionContext(reconciledWithProvider = true, confirmedFailure = true, reason = "not applied"),
                disposition = OperationDisposition.OPERATOR_RESOLVED,
            ),
        )
        assertNull(restartedAdapter.checkTransferReady(taskId, "resp-1"))
    }

    @Test
    fun inMemoryAndFileLocksAndStoresAreThreadSafe() = runBlocking {
        val workers = 8
        val pool = Executors.newFixedThreadPool(workers)
        try {
            // 1. InMemoryTransferLock + FileTransferLock mutual exclusion under contention.
            val memLock = InMemoryTransferLock()
            val fileLockDir = tempFolder.newFolder("stress-locks")
            for (round in 1..20) {
                val start = CountDownLatch(1)
                val memWinners = AtomicInteger(0)
                val fileWinners = AtomicInteger(0)
                val done = CountDownLatch(workers)
                repeat(workers) { idx ->
                    pool.submit {
                        val holder = "h-$round-$idx"
                        start.await()
                        if (memLock.tryAcquire("t-mem", holder, "2026-12-09T10:00:00Z")) {
                            memWinners.incrementAndGet()
                            memLock.release("t-mem", holder)
                        }
                        val instance = FileTransferLock(fileLockDir)
                        if (instance.tryAcquire("t-file", holder, "2026-12-09T10:00:00Z")) {
                            fileWinners.incrementAndGet()
                            instance.release("t-file", holder)
                        }
                        done.countDown()
                    }
                }
                start.countDown()
                assertTrue(done.await(5, TimeUnit.SECONDS))
                assertTrue("At least one thread should win mem lock in round $round", memWinners.get() >= 1)
                assertTrue("At least one thread should win file lock in round $round", fileWinners.get() >= 1)
                assertNull(memLock.holderOf("t-mem"))
                assertNull(FileTransferLock(fileLockDir).holderOf("t-file"))
            }

            // 2. Concurrent FileTrustedRecordStore appends keep intact hash chain.
            val storeFile = File(tempFolder.newFolder("records"), "trusted-records.jsonl")
            val perThread = 5
            val storeDone = CountDownLatch(workers)
            val errors = java.util.concurrent.ConcurrentLinkedQueue<Throwable>()
            repeat(workers) { t ->
                pool.submit {
                    val store = FileTrustedRecordStore(storeFile)
                    try {
                        repeat(perThread) { i ->
                            store.append(
                                kind = "concurrent-test",
                                payload = jsonObject("thread" to JsonValue.Text("$t"), "seq" to JsonValue.Text("$i")),
                                recordedAt = "2026-12-09T10:00:00Z",
                            )
                        }
                    } catch (err: Throwable) {
                        errors.add(err)
                    } finally {
                        storeDone.countDown()
                    }
                }
            }
            assertTrue(storeDone.await(10, TimeUnit.SECONDS))
            assertTrue("Unexpected store errors: $errors", errors.isEmpty())
            val finalStore = FileTrustedRecordStore(storeFile)
            assertEquals(workers * perThread, finalStore.all().size)
            assertTrue("Hash chain must stay intact: ${finalStore.verifyChain()}", finalStore.verifyChain().isEmpty())

            // 3. Concurrent FileOperatorDirectory grants lose zero updates.
            val dirFile = File(tempFolder.newFolder("operators"), "operators.json")
            val grantJobs = (1..16).map { i ->
                async(Dispatchers.IO) {
                    val directory = FileOperatorDirectory(dirFile, Dispatchers.IO)
                    directory.grant("github:$i:op$i", OperatorRole.SIGNER)
                    directory.grant("github:$i:op$i", OperatorRole.RESOLVER)
                }
            }
            grantJobs.awaitAll()
            val reader = FileOperatorDirectory(dirFile, Dispatchers.IO)
            for (i in 1..16) {
                assertEquals(
                    setOf(OperatorRole.SIGNER, OperatorRole.RESOLVER),
                    reader.rolesOf("github:$i:op$i"),
                )
            }
        } finally {
            pool.shutdownNow()
        }
    }
}
