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
import com.inscopexlabs.gitana.gitbridge.core.ports.atomicStorageStep
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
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
}
