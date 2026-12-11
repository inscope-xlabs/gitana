package com.inscopexlabs.gitana.gitbridge.core.application

import com.inscopexlabs.gitana.gitbridge.contracts.authz.Principal
import com.inscopexlabs.gitana.gitbridge.contracts.authz.TransportKind
import com.inscopexlabs.gitana.gitbridge.contracts.envelope.RequestEnvelope
import com.inscopexlabs.gitana.gitbridge.contracts.error.BridgeError
import com.inscopexlabs.gitana.gitbridge.contracts.error.ErrorCode
import com.inscopexlabs.gitana.gitbridge.contracts.lifecycle.RequestState
import com.inscopexlabs.gitana.gitbridge.contracts.tool.CreateBranchArgs
import com.inscopexlabs.gitana.gitbridge.contracts.tool.CreatePullRequestArgs
import com.inscopexlabs.gitana.gitbridge.contracts.tool.DeleteFileArgs
import com.inscopexlabs.gitana.gitbridge.contracts.tool.ToolOperation
import com.inscopexlabs.gitana.gitbridge.contracts.tool.ToolResult
import com.inscopexlabs.gitana.gitbridge.contracts.tool.WriteFileArgs
import com.inscopexlabs.gitana.gitbridge.contracts.version.ContractVersion
import com.inscopexlabs.gitana.gitbridge.core.approval.ApprovalGate
import com.inscopexlabs.gitana.gitbridge.core.approval.ApprovalResult
import com.inscopexlabs.gitana.gitbridge.core.policy.PolicyDecision
import com.inscopexlabs.gitana.gitbridge.core.policy.PolicyEngine
import com.inscopexlabs.gitana.gitbridge.core.ports.BranchTipState
import com.inscopexlabs.gitana.gitbridge.core.ports.FileState
import com.inscopexlabs.gitana.gitbridge.core.ports.GitHubReadBackPort
import com.inscopexlabs.gitana.gitbridge.core.ports.InMemoryRequestStore
import com.inscopexlabs.gitana.gitbridge.core.ports.PullRequestState
import com.inscopexlabs.gitana.gitbridge.core.ports.ReadBackObservation
import com.inscopexlabs.gitana.gitbridge.core.ports.RequestRecord
import com.inscopexlabs.gitana.gitbridge.core.ports.RequestStorePort
import com.inscopexlabs.gitana.gitbridge.core.ports.TestClock
import com.inscopexlabs.gitana.gitbridge.contracts.audit.AuditEvent
import com.inscopexlabs.gitana.gitbridge.core.audit.AuditEmitter
import com.inscopexlabs.gitana.gitbridge.core.audit.PipelineAuditSink
import com.inscopexlabs.gitana.gitbridge.core.audit.ValidatingAuditSink
import com.inscopexlabs.gitana.gitbridge.core.ports.AuditSinkPort
import com.inscopexlabs.gitana.gitbridge.core.ports.atomicStorageStep
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger

@OptIn(ExperimentalCoroutinesApi::class)
class OutcomeReconciliationB9Test {

    private class RecordingRequestStore(
        private val delegate: InMemoryRequestStore = InMemoryRequestStore(),
    ) : RequestStorePort by delegate {
        val transitions = mutableListOf<Pair<RequestState, RequestState>>()

        override suspend fun compareAndSetState(
            requestId: String,
            expectedState: RequestState,
            nextState: RequestState,
            atMillis: Long,
            completedAtMillis: Long?,
            terminalError: BridgeError?,
        ): Boolean {
            val applied = delegate.compareAndSetState(
                requestId,
                expectedState,
                nextState,
                atMillis,
                completedAtMillis,
                terminalError,
            )
            if (applied) {
                transitions += expectedState to nextState
            }
            return applied
        }
    }

    private class FakeReadBackPort : GitHubReadBackPort {
        val callCount = AtomicInteger(0)
        var branchTipHandler: suspend (String, String) -> ReadBackObservation<BranchTipState> =
            { _, _ -> ReadBackObservation.Missing }
        var commitShaHandler: suspend (String, String) -> ReadBackObservation<String> =
            { _, _ -> ReadBackObservation.Missing }
        var fileStateHandler: suspend (String, String, String) -> ReadBackObservation<FileState> =
            { _, _, _ -> ReadBackObservation.Missing }
        var openPullsHandler: suspend (String, String, String) -> ReadBackObservation<List<PullRequestState>> =
            { _, _, _ -> ReadBackObservation.Found(emptyList()) }
        var pullRequestHandler: suspend (String, Int) -> ReadBackObservation<PullRequestState> =
            { _, _ -> ReadBackObservation.Missing }

        override suspend fun readBranchTip(repository: String, branch: String): ReadBackObservation<BranchTipState> {
            callCount.incrementAndGet()
            return branchTipHandler(repository, branch)
        }

        override suspend fun readCommitSha(repository: String, ref: String): ReadBackObservation<String> {
            callCount.incrementAndGet()
            return commitShaHandler(repository, ref)
        }

        override suspend fun readFileState(repository: String, path: String, ref: String): ReadBackObservation<FileState> {
            callCount.incrementAndGet()
            return fileStateHandler(repository, path, ref)
        }

        override suspend fun findOpenPullRequests(
            repository: String,
            head: String,
            base: String,
        ): ReadBackObservation<List<PullRequestState>> {
            callCount.incrementAndGet()
            return openPullsHandler(repository, head, base)
        }

        override suspend fun readPullRequest(repository: String, pullRequestNumber: Int): ReadBackObservation<PullRequestState> {
            callCount.incrementAndGet()
            return pullRequestHandler(repository, pullRequestNumber)
        }
    }

    private suspend fun seedUnknown(
        store: RequestStorePort,
        requestId: String,
        operation: ToolOperation,
        repo: String = "example-org/sandbox",
        path: String? = "docs/note.md",
        branch: String? = "feature/b9",
        atMillis: Long = 1_000L,
    ) {
        store.insert(
            RequestRecord(
                requestId = requestId,
                fingerprint = "fp-$requestId",
                state = RequestState.OUTCOME_UNKNOWN,
                operation = operation.wireName,
                repo = repo,
                targetPath = path,
                branch = branch,
                owner = "owner-1",
                createdAtMillis = atMillis,
                updatedAtMillis = atMillis,
            ),
        )
    }

    @Test
    fun `B11 caller cancelled while the verdict is being persisted still resolves the record`() =
        runTest(UnconfinedTestDispatcher()) {
            val entered = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            val backing = InMemoryRequestStore()
            val store = object : RequestStorePort by backing {
                override suspend fun compareAndSetState(
                    requestId: String,
                    expectedState: RequestState,
                    nextState: RequestState,
                    atMillis: Long,
                    completedAtMillis: Long?,
                    terminalError: BridgeError?,
                ): Boolean = atomicStorageStep {
                    if (nextState == RequestState.SUCCEEDED) {
                        entered.complete(Unit)
                        release.await()
                    }
                    backing.compareAndSetState(requestId, expectedState, nextState, atMillis, completedAtMillis, terminalError)
                }
            }
            val readBack = FakeReadBackPort().apply {
                commitShaHandler = { _, _ -> ReadBackObservation.Found("base-commit-111") }
                branchTipHandler = { _, _ ->
                    ReadBackObservation.Found(BranchTipState("refs/heads/feature/b9", "base-commit-111"))
                }
            }
            seedUnknown(store, "req-b11-verdict", ToolOperation.CREATE_BRANCH, path = null)
            val reconciler = OutcomeReconciler(store, readBack, TestClock(10_000L))

            val job = launch {
                reconciler.reconcile(
                    "req-b11-verdict",
                    ReconciliationTarget.CreateBranch("example-org/sandbox", baseRef = "main", newBranch = "feature/b9"),
                )
            }
            entered.await()
            job.cancel()
            release.complete(Unit)
            job.join()

            assertEquals(RequestState.SUCCEEDED, backing.find("req-b11-verdict")?.state)
        }

    @Test
    fun `expected branch exists and matches resolves OUTCOME_UNKNOWN to SUCCEEDED per A3`() =
        runTest(UnconfinedTestDispatcher()) {
            val clock = TestClock(10_000L)
            val store = RecordingRequestStore()
            val readBack = FakeReadBackPort().apply {
                commitShaHandler = { _, ref ->
                    assertEquals("main", ref)
                    ReadBackObservation.Found("base-commit-111")
                }
                branchTipHandler = { _, branch ->
                    assertEquals("feature/b9", branch)
                    ReadBackObservation.Found(BranchTipState("refs/heads/feature/b9", "base-commit-111"))
                }
            }
            seedUnknown(store, "req-branch-ok", ToolOperation.CREATE_BRANCH, path = null, branch = "feature/b9")
            val reconciler = OutcomeReconciler(store, readBack, clock)

            val result = reconciler.reconcile(
                "req-branch-ok",
                ReconciliationTarget.CreateBranch("example-org/sandbox", baseRef = "main", newBranch = "feature/b9"),
            )

            assertEquals(
                ReconciliationResult.ResolvedSucceeded(ToolResult.BranchCreated("refs/heads/feature/b9", "base-commit-111")),
                result,
            )
            assertEquals(
                listOf(
                    RequestState.OUTCOME_UNKNOWN to RequestState.RECONCILING,
                    RequestState.RECONCILING to RequestState.SUCCEEDED,
                ),
                store.transitions,
            )
            assertEquals(RequestState.SUCCEEDED, store.find("req-branch-ok")?.state)
        }

    @Test
    fun `expected file blob sha matches resolves to SUCCEEDED without storing content`() =
        runTest(UnconfinedTestDispatcher()) {
            val clock = TestClock(10_000L)
            val store = RecordingRequestStore()
            val secretContent = "SECRET_BODY_CONTENT_DO_NOT_PERSIST"
            val expectedBlobSha = GitObjectHash.blobSha1(secretContent)
            val readBack = FakeReadBackPort().apply {
                fileStateHandler = { _, path, ref ->
                    assertEquals("docs/note.md", path)
                    assertEquals("feature/b9", ref)
                    ReadBackObservation.Found(FileState(path, expectedBlobSha, secretContent.length.toLong()))
                }
                branchTipHandler = { _, _ ->
                    ReadBackObservation.Found(BranchTipState("refs/heads/feature/b9", "commit-xyz"))
                }
            }
            val writeReq = writeRequest("req-file-ok", secretContent)
            val target = ReconciliationTarget.fromRequest(writeReq, canonicalPath = "docs/note.md")!!
            assertFalse(target.toString().contains(secretContent))

            seedUnknown(store, "req-file-ok", ToolOperation.WRITE_FILE)
            val reconciler = OutcomeReconciler(store, readBack, clock)
            val result = reconciler.reconcile("req-file-ok", target)

            assertEquals(
                ReconciliationResult.ResolvedSucceeded(ToolResult.FileWritten("docs/note.md", "commit-xyz")),
                result,
            )
            assertEquals(RequestState.SUCCEEDED, store.find("req-file-ok")?.state)
        }

    @Test
    fun `expected pull request exists and matches resolves to SUCCEEDED`() =
        runTest(UnconfinedTestDispatcher()) {
            val clock = TestClock(10_000L)
            val store = RecordingRequestStore()
            val readBack = FakeReadBackPort().apply {
                openPullsHandler = { _, head, base ->
                    assertEquals("feature/b9", head)
                    assertEquals("main", base)
                    ReadBackObservation.Found(
                        listOf(
                            PullRequestState(
                                number = 77,
                                url = "https://github.com/example-org/sandbox/pull/77",
                                state = "open",
                                headRef = "feature/b9",
                                baseRef = "main",
                                title = "Publish notes",
                            ),
                        ),
                    )
                }
            }
            seedUnknown(store, "req-pr-ok", ToolOperation.CREATE_PULL_REQUEST, path = null, branch = "feature/b9")
            val reconciler = OutcomeReconciler(store, readBack, clock)
            val result = reconciler.reconcile(
                "req-pr-ok",
                ReconciliationTarget.CreatePullRequest("example-org/sandbox", "feature/b9", "main", expectedTitle = "Publish notes"),
            )

            assertEquals(
                ReconciliationResult.ResolvedSucceeded(
                    ToolResult.PullRequestCreated(77, "https://github.com/example-org/sandbox/pull/77"),
                ),
                result,
            )
            assertEquals(RequestState.SUCCEEDED, store.find("req-pr-ok")?.state)
        }

    @Test
    fun `delete_file verified absent on existing branch resolves to SUCCEEDED and still present resolves to FAILED`() =
        runTest(UnconfinedTestDispatcher()) {
            val clock = TestClock(10_000L)
            val store = RecordingRequestStore()
            val readBack = FakeReadBackPort().apply {
                fileStateHandler = { _, path, _ ->
                    if (path == "docs/deleted.md") {
                        ReadBackObservation.Missing
                    } else {
                        ReadBackObservation.Found(FileState(path, "prior-sha-1"))
                    }
                }
                branchTipHandler = { _, _ ->
                    ReadBackObservation.Found(BranchTipState("refs/heads/feature/b9", "tip-after-delete"))
                }
            }
            val reconciler = OutcomeReconciler(store, readBack, clock)

            seedUnknown(store, "req-del-ok", ToolOperation.DELETE_FILE, path = "docs/deleted.md")
            val deleted = reconciler.reconcile(
                "req-del-ok",
                ReconciliationTarget.DeleteFile("example-org/sandbox", "docs/deleted.md", "feature/b9", priorBlobSha = "prior-sha-0"),
            )
            assertEquals(
                ReconciliationResult.ResolvedSucceeded(ToolResult.FileDeleted("docs/deleted.md", "tip-after-delete")),
                deleted,
            )

            seedUnknown(store, "req-del-fail", ToolOperation.DELETE_FILE, path = "docs/still-there.md")
            val stillPresent = reconciler.reconcile(
                "req-del-fail",
                ReconciliationTarget.DeleteFile("example-org/sandbox", "docs/still-there.md", "feature/b9", priorBlobSha = "prior-sha-1"),
            )
            assertTrue(stillPresent is ReconciliationResult.ResolvedFailed)
            assertEquals(RequestState.FAILED, store.find("req-del-fail")?.state)
        }

    @Test
    fun `target absent failure conditions resolve to FAILED`() =
        runTest(UnconfinedTestDispatcher()) {
            val clock = TestClock(10_000L)
            val store = RecordingRequestStore()
            val readBack = FakeReadBackPort()
            val reconciler = OutcomeReconciler(store, readBack, clock)

            seedUnknown(store, "req-branch-missing", ToolOperation.CREATE_BRANCH, path = null)
            val branchRes = reconciler.reconcile(
                "req-branch-missing",
                ReconciliationTarget.CreateBranch("example-org/sandbox", "main", "feature/b9"),
            )
            assertTrue(branchRes is ReconciliationResult.ResolvedFailed)
            assertEquals(RequestState.FAILED, store.find("req-branch-missing")?.state)

            seedUnknown(store, "req-file-missing", ToolOperation.WRITE_FILE)
            val fileRes = reconciler.reconcile(
                "req-file-missing",
                ReconciliationTarget.WriteFile("example-org/sandbox", "docs/note.md", "feature/b9", expectedBlobSha = "blob-1"),
            )
            assertTrue(fileRes is ReconciliationResult.ResolvedFailed)
            assertEquals(RequestState.FAILED, store.find("req-file-missing")?.state)

            seedUnknown(store, "req-pr-missing", ToolOperation.CREATE_PULL_REQUEST, path = null)
            val prRes = reconciler.reconcile(
                "req-pr-missing",
                ReconciliationTarget.CreatePullRequest("example-org/sandbox", "feature/b9", "main"),
            )
            assertTrue(prRes is ReconciliationResult.ResolvedFailed)
            assertEquals(RequestState.FAILED, store.find("req-pr-missing")?.state)
        }

    @Test
    fun `target exists but differs and unavailable or ambiguous read-back move to MANUAL_REVIEW`() =
        runTest(UnconfinedTestDispatcher()) {
            val clock = TestClock(10_000L)
            val store = RecordingRequestStore()
            val readBack = FakeReadBackPort()
            val reconciler = OutcomeReconciler(store, readBack, clock)

            // 1. Conflicting branch tip SHA
            readBack.branchTipHandler = { _, _ ->
                ReadBackObservation.Found(BranchTipState("refs/heads/feature/b9", "different-commit"))
            }
            readBack.commitShaHandler = { _, _ -> ReadBackObservation.Found("expected-base-commit") }
            seedUnknown(store, "req-diff-branch", ToolOperation.CREATE_BRANCH, path = null)
            val diffBranch = reconciler.reconcile(
                "req-diff-branch",
                ReconciliationTarget.CreateBranch("example-org/sandbox", "main", "feature/b9"),
            )
            assertTrue(diffBranch is ReconciliationResult.NeedsManualReview)
            assertTrue((diffBranch as ReconciliationResult.NeedsManualReview).observedMismatch)
            assertEquals(RequestState.MANUAL_REVIEW, store.find("req-diff-branch")?.state)

            // 2. Conflicting file blob SHA
            readBack.fileStateHandler = { _, path, _ ->
                ReadBackObservation.Found(FileState(path, "unrelated-blob-sha"))
            }
            seedUnknown(store, "req-diff-file", ToolOperation.WRITE_FILE)
            val diffFile = reconciler.reconcile(
                "req-diff-file",
                ReconciliationTarget.WriteFile("example-org/sandbox", "docs/note.md", "feature/b9", expectedBlobSha = "expected-blob-sha"),
            )
            assertTrue(diffFile is ReconciliationResult.NeedsManualReview)
            assertTrue((diffFile as ReconciliationResult.NeedsManualReview).observedMismatch)
            assertEquals(RequestState.MANUAL_REVIEW, store.find("req-diff-file")?.state)

            // 3. Rate-limited / unavailable read-back
            readBack.fileStateHandler = { _, _, _ ->
                ReadBackObservation.Unavailable("Rate limited", ErrorCode.RATE_LIMITED, retryable = true)
            }
            seedUnknown(store, "req-rate-limited", ToolOperation.WRITE_FILE)
            val rateLimited = reconciler.reconcile(
                "req-rate-limited",
                ReconciliationTarget.WriteFile("example-org/sandbox", "docs/note.md", "feature/b9", expectedBlobSha = "expected-blob-sha"),
            )
            assertTrue(rateLimited is ReconciliationResult.NeedsManualReview)
            assertEquals(ErrorCode.RATE_LIMITED, (rateLimited as ReconciliationResult.NeedsManualReview).error.code)
            assertEquals(RequestState.MANUAL_REVIEW, store.find("req-rate-limited")?.state)

            // 4. Incomplete / ambiguous read-back response
            readBack.fileStateHandler = { _, _, _ ->
                ReadBackObservation.Ambiguous("Target path is a directory")
            }
            seedUnknown(store, "req-ambiguous", ToolOperation.WRITE_FILE)
            val ambiguous = reconciler.reconcile(
                "req-ambiguous",
                ReconciliationTarget.WriteFile("example-org/sandbox", "docs/note.md", "feature/b9", expectedBlobSha = "expected-blob-sha"),
            )
            assertTrue(ambiguous is ReconciliationResult.NeedsManualReview)
            assertEquals(RequestState.MANUAL_REVIEW, store.find("req-ambiguous")?.state)
        }

    @Test
    fun `repeated reconciliation is idempotent on terminal states and resolves cleanly from MANUAL_REVIEW`() =
        runTest(UnconfinedTestDispatcher()) {
            val clock = TestClock(10_000L)
            val store = RecordingRequestStore()
            var recoverUpstream = false
            val expectedSha = GitObjectHash.blobSha1("recovered-content")
            val readBack = FakeReadBackPort().apply {
                fileStateHandler = { _, path, _ ->
                    if (!recoverUpstream) {
                        ReadBackObservation.Unavailable("Temporary 503", ErrorCode.UPSTREAM_UNAVAILABLE, retryable = true)
                    } else {
                        ReadBackObservation.Found(FileState(path, expectedSha))
                    }
                }
                branchTipHandler = { _, _ -> ReadBackObservation.Found(BranchTipState("refs/heads/feature/b9", "commit-99")) }
            }
            val reconciler = OutcomeReconciler(store, readBack, clock)
            val target = ReconciliationTarget.WriteFile("example-org/sandbox", "docs/note.md", "feature/b9", expectedBlobSha = expectedSha)

            seedUnknown(store, "req-repeat", ToolOperation.WRITE_FILE)
            val first = reconciler.reconcile("req-repeat", target)
            assertTrue(first is ReconciliationResult.NeedsManualReview)
            assertEquals(RequestState.MANUAL_REVIEW, store.find("req-repeat")?.state)

            // Retry while still unavailable stays MANUAL_REVIEW.
            val second = reconciler.reconcile("req-repeat", target)
            assertTrue(second is ReconciliationResult.NeedsManualReview)
            assertEquals(RequestState.MANUAL_REVIEW, store.find("req-repeat")?.state)

            // Upstream read-back recovers -> MANUAL_REVIEW -> SUCCEEDED (A3).
            recoverUpstream = true
            val third = reconciler.reconcile("req-repeat", target)
            assertEquals(ReconciliationResult.ResolvedSucceeded(ToolResult.FileWritten("docs/note.md", "commit-99")), third)
            assertEquals(RequestState.SUCCEEDED, store.find("req-repeat")?.state)

            val callsAfterResolved = readBack.callCount.get()
            // Repeating once terminal makes zero upstream read-back calls and returns AlreadyTerminal.
            val fourth = reconciler.reconcile("req-repeat", target)
            assertEquals(ReconciliationResult.AlreadyTerminal(RequestState.SUCCEEDED), fourth)
            assertEquals(callsAfterResolved, readBack.callCount.get())
        }

    @Test
    fun `cancellation during RECONCILING marks MANUAL_REVIEW and rethrows CancellationException`() =
        runTest(UnconfinedTestDispatcher()) {
            val clock = TestClock(10_000L)
            val store = RecordingRequestStore()
            val enteredReadBack = CompletableDeferred<Unit>()
            val gate = CompletableDeferred<Unit>()
            val readBack = FakeReadBackPort().apply {
                fileStateHandler = { _, _, _ ->
                    enteredReadBack.complete(Unit)
                    gate.await()
                    ReadBackObservation.Missing
                }
            }
            seedUnknown(store, "req-cancel-reconcile", ToolOperation.WRITE_FILE)
            val reconciler = OutcomeReconciler(store, readBack, clock)
            var cancelled = false

            val job = launch {
                try {
                    reconciler.reconcile(
                        "req-cancel-reconcile",
                        ReconciliationTarget.WriteFile("example-org/sandbox", "docs/note.md", "feature/b9", "sha"),
                    )
                } catch (e: CancellationException) {
                    cancelled = true
                    throw e
                }
            }
            enteredReadBack.await()
            assertEquals(RequestState.RECONCILING, store.find("req-cancel-reconcile")?.state)

            job.cancel()
            job.join()

            assertTrue(cancelled)
            assertEquals(RequestState.MANUAL_REVIEW, store.find("req-cancel-reconcile")?.state)
        }

    @Test
    fun `BridgeService routes OUTCOME_UNKNOWN to OutcomeReconciler without blind replay`() =
        runTest(UnconfinedTestDispatcher()) {
            val clock = TestClock(5_000L)
            val store = RecordingRequestStore()
            val dispatchCalls = AtomicInteger(0)
            val secretBody = "write-payload-for-b9"
            val expectedBlobSha = GitObjectHash.blobSha1(secretBody)
            var upstreamApplied = true
            var readBackAvailable = true

            val readBack = FakeReadBackPort().apply {
                fileStateHandler = { _, path, _ ->
                    if (!readBackAvailable) {
                        ReadBackObservation.Unavailable("Upstream timeout", ErrorCode.TIMEOUT, retryable = false)
                    } else if (upstreamApplied) {
                        ReadBackObservation.Found(FileState(path, expectedBlobSha))
                    } else {
                        ReadBackObservation.Missing
                    }
                }
                branchTipHandler = { _, _ ->
                    ReadBackObservation.Found(BranchTipState("refs/heads/feature/b9", "commit-reconciled"))
                }
            }
            val reconciler = OutcomeReconciler(store, readBack, clock)
            val service = BridgeService(
                pipeline = RequestPipeline(
                    policyEngine = object : PolicyEngine {
                        override suspend fun evaluate(request: RequestEnvelope, canonicalPath: String?): PolicyDecision =
                            PolicyDecision(allowed = true, requiresApproval = false, reason = "ok")
                    },
                    approvalGate = object : ApprovalGate {
                        override suspend fun requestApproval(request: RequestEnvelope, reason: String): ApprovalResult =
                            ApprovalResult.APPROVED
                    },
                    githubAdapter = object : GitHubAdapter {
                        override suspend fun dispatch(request: RequestEnvelope, canonicalPath: String?): ToolResult {
                            dispatchCalls.incrementAndGet()
                            throw IOException("Lost HTTP response after commit")
                        }
                    },
                    auditSink = object : AuditSink {
                        override suspend fun record(request: RequestEnvelope, result: ToolResult) = Unit
                    },
                    writeCoordinator = InMemoryWriteCoordinator(),
                    clock = clock,
                ),
                clock = clock,
                requestStore = store,
                outcomeReconciler = reconciler,
            )

            // Case 1: Lost ACK, read-back finds matching commit/blob -> SUCCEEDED, then replay returns cached result with 1 dispatch.
            val reqSuccess = writeRequest("req-b1-b9-ok", secretBody)
            val resSuccess = service.submit(reqSuccess, OpenGuard)
            assertEquals(RequestState.SUCCEEDED, resSuccess.state)
            assertEquals(ToolResult.FileWritten("docs/note.md", "commit-reconciled"), resSuccess.result)
            assertEquals(1, dispatchCalls.get())
            assertTrue(
                store.transitions.contains(RequestState.EXECUTING to RequestState.OUTCOME_UNKNOWN) &&
                    store.transitions.contains(RequestState.OUTCOME_UNKNOWN to RequestState.RECONCILING) &&
                    store.transitions.contains(RequestState.RECONCILING to RequestState.SUCCEEDED),
            )

            val replay = service.submit(reqSuccess, OpenGuard)
            assertEquals(RequestState.SUCCEEDED, replay.state)
            assertEquals(resSuccess.result, replay.result)
            assertEquals(1, dispatchCalls.get())

            // Case 2: Lost ACK, read-back unavailable -> MANUAL_REVIEW, zero second dispatch on retry!
            readBackAvailable = false
            val reqManual = writeRequest("req-b1-b9-manual", secretBody)
            val resManual = service.submit(reqManual, OpenGuard)
            assertEquals(RequestState.MANUAL_REVIEW, resManual.state)
            assertEquals(2, dispatchCalls.get())

            val retryManual = service.submit(reqManual, OpenGuard)
            assertEquals(RequestState.OUTCOME_UNKNOWN, retryManual.state)
            assertEquals(ErrorCode.OUTCOME_UNKNOWN, retryManual.error?.code)
            assertEquals(2, dispatchCalls.get())

            // Explicit service.reconcile once read-back becomes available resolves MANUAL_REVIEW -> SUCCEEDED with 0 extra dispatches.
            readBackAvailable = true
            val deferredReconcile = service.reconcile("req-b1-b9-manual")
            assertEquals(
                ReconciliationResult.ResolvedSucceeded(ToolResult.FileWritten("docs/note.md", "commit-reconciled")),
                deferredReconcile,
            )
            assertEquals(2, dispatchCalls.get())
            val replayAfterReconcile = service.submit(reqManual, OpenGuard)
            assertEquals(RequestState.SUCCEEDED, replayAfterReconcile.state)
            assertEquals(2, dispatchCalls.get())
        }

    @Test
    fun `write_file priorBlobSha delete_file edge cases and PR conflict checks obey B9 rules`() =
        runTest(UnconfinedTestDispatcher()) {
            val clock = TestClock(10_000L)
            val store = RecordingRequestStore()
            val readBack = FakeReadBackPort()
            val reconciler = OutcomeReconciler(store, readBack, clock, maxCachedTargets = 2)

            // 1. WriteFile: observed == priorBlobSha proves write did not apply -> FAILED
            readBack.fileStateHandler = { _, path, _ -> ReadBackObservation.Found(FileState(path, "prior-sha")) }
            seedUnknown(store, "req-wf-prior", ToolOperation.WRITE_FILE)
            val wfPrior = reconciler.reconcile(
                "req-wf-prior",
                ReconciliationTarget.WriteFile("example-org/sandbox", "docs/note.md", "feature/b9", "new-sha", priorBlobSha = "prior-sha"),
            )
            assertTrue(wfPrior is ReconciliationResult.ResolvedFailed)
            assertEquals(RequestState.FAILED, store.find("req-wf-prior")?.state)

            // 2. WriteFile: observed != priorBlobSha and != expectedBlobSha -> MANUAL_REVIEW
            readBack.fileStateHandler = { _, path, _ -> ReadBackObservation.Found(FileState(path, "concurrent-sha")) }
            seedUnknown(store, "req-wf-concurrent", ToolOperation.WRITE_FILE)
            val wfConc = reconciler.reconcile(
                "req-wf-concurrent",
                ReconciliationTarget.WriteFile("example-org/sandbox", "docs/note.md", "feature/b9", "new-sha", priorBlobSha = "prior-sha"),
            )
            assertTrue(wfConc is ReconciliationResult.NeedsManualReview)
            assertTrue((wfConc as ReconciliationResult.NeedsManualReview).observedMismatch)
            assertEquals(RequestState.MANUAL_REVIEW, store.find("req-wf-concurrent")?.state)

            // 3. DeleteFile: file missing AND branch missing -> MANUAL_REVIEW (cannot prove clean delete)
            readBack.fileStateHandler = { _, _, _ -> ReadBackObservation.Missing }
            readBack.branchTipHandler = { _, _ -> ReadBackObservation.Missing }
            seedUnknown(store, "req-del-nobranch", ToolOperation.DELETE_FILE)
            val delNoBranch = reconciler.reconcile(
                "req-del-nobranch",
                ReconciliationTarget.DeleteFile("example-org/sandbox", "docs/note.md", "feature/b9"),
            )
            assertTrue(delNoBranch is ReconciliationResult.NeedsManualReview)
            assertEquals(RequestState.MANUAL_REVIEW, store.find("req-del-nobranch")?.state)

            // 4. DeleteFile: file exists with modified blob hash != priorBlobSha -> MANUAL_REVIEW
            readBack.fileStateHandler = { _, path, _ -> ReadBackObservation.Found(FileState(path, "modified-sha")) }
            seedUnknown(store, "req-del-mod", ToolOperation.DELETE_FILE)
            val delMod = reconciler.reconcile(
                "req-del-mod",
                ReconciliationTarget.DeleteFile("example-org/sandbox", "docs/note.md", "feature/b9", priorBlobSha = "prior-sha"),
            )
            assertTrue(delMod is ReconciliationResult.NeedsManualReview)
            assertTrue((delMod as ReconciliationResult.NeedsManualReview).observedMismatch)

            // 5. CreatePullRequest: multiple open PRs, mismatched title, or non-open/wrong-base PR -> MANUAL_REVIEW
            readBack.openPullsHandler = { _, _, _ ->
                ReadBackObservation.Found(
                    listOf(
                        PullRequestState(1, "https://github.com/example-org/sandbox/pull/1", "open", "feature/b9", "h1", "main", "T1"),
                        PullRequestState(2, "https://github.com/example-org/sandbox/pull/2", "open", "feature/b9", "h2", "main", "T1"),
                    ),
                )
            }
            seedUnknown(store, "req-pr-multi", ToolOperation.CREATE_PULL_REQUEST, path = null)
            val prMulti = reconciler.reconcile(
                "req-pr-multi",
                ReconciliationTarget.CreatePullRequest("example-org/sandbox", "feature/b9", "main", expectedTitle = "T1"),
            )
            assertTrue(prMulti is ReconciliationResult.NeedsManualReview)
            assertTrue((prMulti as ReconciliationResult.NeedsManualReview).observedMismatch)

            readBack.openPullsHandler = { _, _, _ ->
                ReadBackObservation.Found(
                    listOf(
                        PullRequestState(3, "https://github.com/example-org/sandbox/pull/3", "open", "feature/b9", "h1", "main", "Different"),
                    ),
                )
            }
            seedUnknown(store, "req-pr-title", ToolOperation.CREATE_PULL_REQUEST, path = null)
            val prTitle = reconciler.reconcile(
                "req-pr-title",
                ReconciliationTarget.CreatePullRequest("example-org/sandbox", "feature/b9", "main", expectedTitle = "T1"),
            )
            assertTrue(prTitle is ReconciliationResult.NeedsManualReview)

            readBack.pullRequestHandler = { _, _ ->
                ReadBackObservation.Found(
                    PullRequestState(4, "https://github.com/example-org/sandbox/pull/4", "closed", "feature/b9", "h1", "main", "T1"),
                )
            }
            seedUnknown(store, "req-pr-closed", ToolOperation.CREATE_PULL_REQUEST, path = null)
            val prClosed = reconciler.reconcile(
                "req-pr-closed",
                ReconciliationTarget.CreatePullRequest("example-org/sandbox", "feature/b9", "main", expectedTitle = "T1", pullRequestNumber = 4),
            )
            assertTrue(prClosed is ReconciliationResult.NeedsManualReview)
            assertTrue((prClosed as ReconciliationResult.NeedsManualReview).observedMismatch)

            // 6. Bounded target cache evicts oldest remembered target once maxCachedTargets (=2) is reached.
            reconciler.rememberTarget(
                "req-cache-1",
                ReconciliationTarget.CreatePullRequest("example-org/sandbox", "b1", "main", "PR1"),
            )
            reconciler.rememberTarget(
                "req-cache-2",
                ReconciliationTarget.CreatePullRequest("example-org/sandbox", "b2", "main", "PR2"),
            )
            reconciler.rememberTarget(
                "req-cache-3",
                ReconciliationTarget.CreatePullRequest("example-org/sandbox", "b3", "main", "PR3"),
            )
            // req-cache-1 was evicted -> falls back to metadata-only create_pull_request -> MANUAL_REVIEW without calling openPullsHandler.
            readBack.openPullsHandler = { _, _, _ -> error("should not query PRs after target eviction") }
            seedUnknown(store, "req-cache-1", ToolOperation.CREATE_PULL_REQUEST, path = null, branch = "b1")
            assertTrue(reconciler.reconcile("req-cache-1") is ReconciliationResult.NeedsManualReview)
        }

    @Test
    fun `BridgeService reconciles create_branch delete_file create_pull_request and mid-dispatch cancellation with audit trail`() =
        runTest(UnconfinedTestDispatcher()) {
            val clock = TestClock(20_000L)
            val store = RecordingRequestStore()
            val dispatchCalls = AtomicInteger(0)
            val auditEvents = mutableListOf<AuditEvent>()
            val auditSink = object : AuditSinkPort {
                override suspend fun record(event: AuditEvent) {
                    auditEvents += event
                }
            }
            val auditEmitter = AuditEmitter(ValidatingAuditSink(auditSink), clock)

            var branchExists = true
            var fileExists = false
            var prAvailable = false
            val gateEntered = CompletableDeferred<Unit>()
            val gateRelease = CompletableDeferred<Unit>()
            var blockDispatch = false

            val readBack = FakeReadBackPort().apply {
                commitShaHandler = { _, _ -> ReadBackObservation.Found("0123456789abcdef0123456789abcdef01234567") }
                branchTipHandler = { _, branch ->
                    if (branchExists) {
                        ReadBackObservation.Found(BranchTipState("refs/heads/$branch", "0123456789abcdef0123456789abcdef01234567"))
                    } else {
                        ReadBackObservation.Missing
                    }
                }
                fileStateHandler = { _, path, _ ->
                    if (fileExists) {
                        ReadBackObservation.Found(FileState(path, GitObjectHash.blobSha1("cancelled-write-body")))
                    } else {
                        ReadBackObservation.Missing
                    }
                }
                openPullsHandler = { _, _, _ ->
                    if (!prAvailable) {
                        ReadBackObservation.Unavailable("Upstream unavailable", ErrorCode.UPSTREAM_UNAVAILABLE, retryable = true)
                    } else {
                        ReadBackObservation.Found(
                            listOf(
                                PullRequestState(
                                    number = 88,
                                    url = "https://github.com/example-org/sandbox/pull/88",
                                    state = "open",
                                    headRef = "feature/b9",
                                    baseRef = "main",
                                    title = "Add docs",
                                ),
                            ),
                        )
                    }
                }
            }
            val reconciler = OutcomeReconciler(store, readBack, clock)
            val service = BridgeService(
                pipeline = RequestPipeline(
                    policyEngine = object : PolicyEngine {
                        override suspend fun evaluate(request: RequestEnvelope, canonicalPath: String?): PolicyDecision =
                            PolicyDecision(allowed = true, requiresApproval = false, reason = "ok")
                    },
                    approvalGate = object : ApprovalGate {
                        override suspend fun requestApproval(request: RequestEnvelope, reason: String): ApprovalResult =
                            ApprovalResult.APPROVED
                    },
                    githubAdapter = object : GitHubAdapter {
                        override suspend fun dispatch(request: RequestEnvelope, canonicalPath: String?): ToolResult {
                            dispatchCalls.incrementAndGet()
                            if (blockDispatch) {
                                gateEntered.complete(Unit)
                                awaitCancellation()
                            }
                            throw IOException("Lost HTTP ACK after upstream mutation")
                        }
                    },
                    auditSink = PipelineAuditSink(auditEmitter),
                    writeCoordinator = InMemoryWriteCoordinator(),
                    clock = clock,
                ),
                clock = clock,
                requestStore = store,
                audit = auditEmitter,
                outcomeReconciler = reconciler,
            )

            // 1. CreateBranch -> SUCCEEDED + cached replay (1 dispatch)
            val cbReq = createBranchRequest("req-cb-ok")
            val cbRes = service.submit(cbReq, OpenGuard)
            assertEquals(RequestState.SUCCEEDED, cbRes.state)
            assertEquals(ToolResult.BranchCreated("refs/heads/feature/b9", "0123456789abcdef0123456789abcdef01234567"), cbRes.result)
            assertEquals(RequestState.SUCCEEDED, service.submit(cbReq, OpenGuard).state)
            assertEquals(1, dispatchCalls.get())
            assertEquals("succeeded", auditEvents.last { it.requestId == "req-cb-ok" }.outcome)

            // 2. CreateBranch -> FAILED (branch absent): terminal FAILED rejects same requestId with CONFLICT, releases dup slot
            branchExists = false
            val cbFailReq = createBranchRequest("req-cb-fail", newBranch = "feature/absent")
            val cbFailRes = service.submit(cbFailReq, OpenGuard)
            assertEquals(RequestState.FAILED, cbFailRes.state)
            assertEquals(2, dispatchCalls.get())
            val cbRetrySameId = service.submit(cbFailReq, OpenGuard)
            assertEquals(RequestState.REJECTED, cbRetrySameId.state)
            assertEquals(ErrorCode.CONFLICT, cbRetrySameId.error?.code)
            assertEquals(2, dispatchCalls.get())
            assertEquals("failed", auditEvents.last { it.requestId == "req-cb-fail" }.outcome)

            // 3. DeleteFile -> SUCCEEDED (missing on existing branch)
            branchExists = true
            fileExists = false
            val delReq = deleteFileRequest("req-del-ok")
            val delRes = service.submit(delReq, OpenGuard)
            assertEquals(RequestState.SUCCEEDED, delRes.state)
            assertEquals(ToolResult.FileDeleted("docs/note.md", "0123456789abcdef0123456789abcdef01234567"), delRes.result)
            assertEquals(3, dispatchCalls.get())

            // 4. CreatePullRequest -> MANUAL_REVIEW, then deferred service.reconcile() -> SUCCEEDED + audit PR #88
            val prReq = createPullRequest("req-pr-deferred")
            val prManual = service.submit(prReq, OpenGuard)
            assertEquals(RequestState.MANUAL_REVIEW, prManual.state)
            assertEquals(4, dispatchCalls.get())
            assertEquals("manual_review", auditEvents.last { it.requestId == "req-pr-deferred" }.outcome)

            prAvailable = true
            val prResolved = service.reconcile("req-pr-deferred")
            assertEquals(
                ReconciliationResult.ResolvedSucceeded(
                    ToolResult.PullRequestCreated(88, "https://github.com/example-org/sandbox/pull/88"),
                ),
                prResolved,
            )
            val prFinalAudit = auditEvents.last { it.requestId == "req-pr-deferred" }
            assertEquals("succeeded", prFinalAudit.outcome)
            assertEquals(88, prFinalAudit.pullRequestNumber)
            assertEquals(RequestState.SUCCEEDED, service.submit(prReq, OpenGuard).state)
            assertEquals(4, dispatchCalls.get())

            // 5. Cancellation mid-dispatch transitions to OUTCOME_UNKNOWN, remembers content-free target,
            //    and deferred service.reconcile() resolves to SUCCEEDED without re-dispatch.
            blockDispatch = true
            fileExists = true
            val cancelledWrite = writeRequest("req-cancel-mid", "cancelled-write-body")
            val job = launch(start = CoroutineStart.UNDISPATCHED) {
                service.submit(cancelledWrite, OpenGuard)
            }
            gateEntered.await()
            job.cancel()
            gateRelease.complete(Unit)
            job.join()

            assertEquals(RequestState.OUTCOME_UNKNOWN, store.find("req-cancel-mid")?.state)
            val afterCancel = service.reconcile("req-cancel-mid")
            assertEquals(
                ReconciliationResult.ResolvedSucceeded(ToolResult.FileWritten("docs/note.md", "0123456789abcdef0123456789abcdef01234567")),
                afterCancel,
            )
            assertEquals(5, dispatchCalls.get())
            assertEquals("succeeded", auditEvents.last { it.requestId == "req-cancel-mid" }.outcome)
        }

    private fun writeRequest(requestId: String, content: String = "hello"): RequestEnvelope = RequestEnvelope(
        contractVersion = ContractVersion.CURRENT,
        requestId = requestId,
        issuedAtMillis = 1_000L,
        expiresAtMillis = 100_000L,
        principal = Principal("local-agent", TransportKind.LOCALHOST),
        operation = ToolOperation.WRITE_FILE,
        arguments = WriteFileArgs(
            repo = "Example-Org/Sandbox",
            path = "docs/note.md",
            content = content,
            branch = "feature/b9",
            message = "Update note",
        ),
    )

    private fun createBranchRequest(requestId: String, newBranch: String = "feature/b9"): RequestEnvelope = RequestEnvelope(
        contractVersion = ContractVersion.CURRENT,
        requestId = requestId,
        issuedAtMillis = 1_000L,
        expiresAtMillis = 100_000L,
        principal = Principal("local-agent", TransportKind.LOCALHOST),
        operation = ToolOperation.CREATE_BRANCH,
        arguments = CreateBranchArgs(
            repo = "Example-Org/Sandbox",
            base = "main",
            newBranch = newBranch,
        ),
    )

    private fun deleteFileRequest(requestId: String): RequestEnvelope = RequestEnvelope(
        contractVersion = ContractVersion.CURRENT,
        requestId = requestId,
        issuedAtMillis = 1_000L,
        expiresAtMillis = 100_000L,
        principal = Principal("local-agent", TransportKind.LOCALHOST),
        operation = ToolOperation.DELETE_FILE,
        arguments = DeleteFileArgs(
            repo = "Example-Org/Sandbox",
            path = "docs/note.md",
            branch = "feature/b9",
            message = "Delete note",
        ),
    )

    private fun createPullRequest(requestId: String): RequestEnvelope = RequestEnvelope(
        contractVersion = ContractVersion.CURRENT,
        requestId = requestId,
        issuedAtMillis = 1_000L,
        expiresAtMillis = 100_000L,
        principal = Principal("local-agent", TransportKind.LOCALHOST),
        operation = ToolOperation.CREATE_PULL_REQUEST,
        arguments = CreatePullRequestArgs(
            repo = "Example-Org/Sandbox",
            head = "feature/b9",
            base = "main",
            title = "Add docs",
            body = "PR_BODY_NEVER_PERSISTED",
        ),
    )
}
