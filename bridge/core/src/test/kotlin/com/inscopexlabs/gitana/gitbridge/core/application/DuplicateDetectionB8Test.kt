package com.inscopexlabs.gitana.gitbridge.core.application

import com.inscopexlabs.gitana.gitbridge.contracts.authz.Principal
import com.inscopexlabs.gitana.gitbridge.contracts.authz.TransportKind
import com.inscopexlabs.gitana.gitbridge.contracts.envelope.RequestEnvelope
import com.inscopexlabs.gitana.gitbridge.contracts.error.BridgeError
import com.inscopexlabs.gitana.gitbridge.contracts.error.ErrorCategory
import com.inscopexlabs.gitana.gitbridge.contracts.error.ErrorCode
import com.inscopexlabs.gitana.gitbridge.contracts.error.ExecutionState
import com.inscopexlabs.gitana.gitbridge.contracts.lifecycle.RequestState
import com.inscopexlabs.gitana.gitbridge.contracts.tool.CreateBranchArgs
import com.inscopexlabs.gitana.gitbridge.contracts.tool.CreatePullRequestArgs
import com.inscopexlabs.gitana.gitbridge.contracts.tool.DeleteFileArgs
import com.inscopexlabs.gitana.gitbridge.contracts.tool.ReadFileArgs
import com.inscopexlabs.gitana.gitbridge.contracts.tool.ToolOperation
import com.inscopexlabs.gitana.gitbridge.contracts.tool.ToolResult
import com.inscopexlabs.gitana.gitbridge.contracts.tool.WriteFileArgs
import com.inscopexlabs.gitana.gitbridge.contracts.version.ContractVersion
import com.inscopexlabs.gitana.gitbridge.core.approval.ApprovalGate
import com.inscopexlabs.gitana.gitbridge.core.approval.ApprovalResult
import com.inscopexlabs.gitana.gitbridge.core.limits.ResourceLimits
import com.inscopexlabs.gitana.gitbridge.core.policy.BranchRules
import com.inscopexlabs.gitana.gitbridge.core.policy.ConfirmationLevel
import com.inscopexlabs.gitana.gitbridge.core.policy.ConfirmationRule
import com.inscopexlabs.gitana.gitbridge.core.policy.ConfirmationRules
import com.inscopexlabs.gitana.gitbridge.core.policy.PolicyConfig
import com.inscopexlabs.gitana.gitbridge.core.policy.PolicyDecision
import com.inscopexlabs.gitana.gitbridge.core.policy.PolicyEngine
import com.inscopexlabs.gitana.gitbridge.core.policy.PolicyEngineImpl
import com.inscopexlabs.gitana.gitbridge.core.policy.ProtectedPaths
import com.inscopexlabs.gitana.gitbridge.core.policy.RepositoryAllowList
import com.inscopexlabs.gitana.gitbridge.core.policy.RepositoryAllowListEntry
import com.inscopexlabs.gitana.gitbridge.core.ports.ClockPort
import com.inscopexlabs.gitana.gitbridge.core.ports.InMemoryRequestStore
import com.inscopexlabs.gitana.gitbridge.core.ports.RequestRecord
import com.inscopexlabs.gitana.gitbridge.core.ports.RequestStorageException
import com.inscopexlabs.gitana.gitbridge.core.ports.RequestStorePort
import com.inscopexlabs.gitana.gitbridge.core.ports.TestClock
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

@OptIn(ExperimentalCoroutinesApi::class)
class DuplicateDetectionB8Test {

    private companion object {
        const val WINDOW_24H_MILLIS = 86_400_000L
    }

    @Test
    fun `canonical operation fingerprint normalizes repo case, paths, and branches without exposing raw bodies`() {
        val clock = TestClock(10_000L)
        val detector = DuplicateDetector(InMemoryDuplicateRecordStore(), WINDOW_24H_MILLIS, clock::nowMillis)
        val secretContent = "SECRET_WRITE_CONTENT_B8"
        val secretPrBody = "SECRET_PR_BODY_B8"

        val writeVariantA = writeRequest("req-1", repo = "Example-Org/Sandbox", path = "src/./sub/../doc.md", branch = "refs/heads/feature/b8", content = secretContent)
        val writeVariantB = writeRequest("req-2", repo = "example-org/sandbox", path = "src/doc.md", branch = "feature/b8", content = secretContent)
        assertEquals(detector.fingerprint(writeVariantA), detector.fingerprint(writeVariantB))
        assertFalse(detector.fingerprint(writeVariantA).contains(secretContent))

        val writeDifferentContent = writeRequest("req-2", content = "DIFFERENT_CONTENT")
        assertNotEquals(detector.fingerprint(writeVariantA), detector.fingerprint(writeDifferentContent))

        val branchA = RequestEnvelope(
            contractVersion = ContractVersion.CURRENT,
            requestId = "req-branch-a",
            issuedAtMillis = 10_000L,
            expiresAtMillis = 60_000L,
            principal = Principal("local-agent", TransportKind.LOCALHOST),
            operation = ToolOperation.CREATE_BRANCH,
            arguments = CreateBranchArgs("Example-Org/Sandbox", "refs/heads/main", "refs/heads/feature/topic"),
        )
        val branchB = branchA.copy(
            requestId = "req-branch-b",
            arguments = CreateBranchArgs("example-org/sandbox", "main", "feature/topic"),
        )
        assertEquals(detector.fingerprint(branchA), detector.fingerprint(branchB))

        val prA = RequestEnvelope(
            contractVersion = ContractVersion.CURRENT,
            requestId = "req-pr-a",
            issuedAtMillis = 10_000L,
            expiresAtMillis = 60_000L,
            principal = Principal("local-agent", TransportKind.LOCALHOST),
            operation = ToolOperation.CREATE_PULL_REQUEST,
            arguments = CreatePullRequestArgs("Example-Org/Sandbox", "refs/heads/feature/topic", "refs/heads/main", "Title", secretPrBody),
        )
        val prB = prA.copy(
            requestId = "req-pr-b",
            arguments = CreatePullRequestArgs("example-org/sandbox", "feature/topic", "main", "Title", secretPrBody),
        )
        assertEquals(detector.fingerprint(prA), detector.fingerprint(prB))
        val prChangedBody = prB.copy(
            arguments = CreatePullRequestArgs("example-org/sandbox", "feature/topic", "main", "Title", "other-body"),
        )
        assertNotEquals(detector.fingerprint(prA), detector.fingerprint(prChangedBody))
    }

    @Test
    fun `replay after SUCCEEDED returns original filtered result without second approval or GitHub call`() =
        runTest(UnconfinedTestDispatcher()) {
            val clock = TestClock(10_000L)
            val approvalCalls = AtomicInteger(0)
            val dispatchCalls = AtomicInteger(0)
            val service = BridgeService(
                pipeline = pipeline(
                    requiresApproval = true,
                    clock = clock,
                    onApproval = {
                        approvalCalls.incrementAndGet()
                        ApprovalResult.APPROVED
                    },
                    onDispatch = { req ->
                        dispatchCalls.incrementAndGet()
                        ToolResult.FileWritten("docs/note.md", "commit-sha-${req.requestId}")
                    },
                ),
                clock = clock,
            )

            val original = writeRequest("req-replay-success", expiresAtMillis = 50_000L)
            val first = service.submit(original, guardFor("owner-a"))
            assertEquals(RequestState.SUCCEEDED, first.state)
            assertEquals(ToolResult.FileWritten("docs/note.md", "commit-sha-req-replay-success"), first.result)
            assertEquals(1, approvalCalls.get())
            assertEquals(1, dispatchCalls.get())

            // Advance time within 24h retention window (past original envelope expiry) and replay with canonical equivalence.
            clock.set(60_000L)
            val canonicalRetry = original.copy(
                arguments = (original.arguments as WriteFileArgs).copy(
                    repo = "Example-Org/Sandbox",
                    path = "docs/./note.md",
                    branch = "refs/heads/feature/test",
                ),
            )
            val replay = service.submit(canonicalRetry, guardFor("owner-a"))
            assertEquals(RequestState.SUCCEEDED, replay.state)
            assertEquals(first.result, replay.result)
            assertNull(replay.error)
            assertEquals(1, approvalCalls.get())
            assertEquals(1, dispatchCalls.get())
        }

    @Test
    fun `idempotency key does not bypass authorization, owner check, or policy evaluation`() =
        runTest(UnconfinedTestDispatcher()) {
            val clock = TestClock(10_000L)
            val policyAllowed = AtomicBoolean(true)
            val guardCheckAllowed = AtomicBoolean(true)
            val admitCalls = AtomicInteger(0)
            val dispatchCalls = AtomicInteger(0)

            val service = BridgeService(
                pipeline = pipeline(
                    clock = clock,
                    onPolicy = {
                        if (policyAllowed.get()) {
                            PolicyDecision(allowed = true, requiresApproval = false)
                        } else {
                            PolicyDecision(allowed = false, reason = "Repo removed", errorCode = ErrorCode.POLICY_DENIED)
                        }
                    },
                    onDispatch = {
                        dispatchCalls.incrementAndGet()
                        ToolResult.FileWritten("docs/note.md", "sha-1")
                    },
                ),
                clock = clock,
            )

            val ownerGuard = object : RequestGuard {
                override val owner: String = "owner-a"
                override fun check(request: RequestEnvelope, canonicalPath: String?): GuardDecision =
                    if (guardCheckAllowed.get()) GuardDecision.Permit() else GuardDecision.Deny(ErrorCode.SESSION_SUSPENDED, "Suspended")
                override fun admit(request: RequestEnvelope): GuardDecision {
                    admitCalls.incrementAndGet()
                    return GuardDecision.Permit()
                }
                override fun filter(result: ToolResult): ToolResult = result
            }

            val req = writeRequest("req-auth-check")
            assertEquals(RequestState.SUCCEEDED, service.submit(req, ownerGuard).state)
            assertEquals(1, admitCalls.get())
            assertEquals(1, dispatchCalls.get())

            // Different owner cannot replay cached result (`RTB-45`).
            val wrongOwner = service.submit(req, guardFor("owner-b"))
            assertEquals(RequestState.REJECTED, wrongOwner.state)
            assertEquals(ErrorCode.FORBIDDEN, wrongOwner.error?.code)
            assertNull(wrongOwner.result)

            // Suspended session guard cannot replay cached result.
            guardCheckAllowed.set(false)
            val suspendedReply = service.submit(req, ownerGuard)
            assertEquals(RequestState.REJECTED, suspendedReply.state)
            assertEquals(ErrorCode.SESSION_SUSPENDED, suspendedReply.error?.code)
            assertNull(suspendedReply.result)
            guardCheckAllowed.set(true)

            // Denied policy cannot replay cached result.
            policyAllowed.set(false)
            val policyDenied = service.submit(req, ownerGuard)
            assertEquals(RequestState.REJECTED, policyDenied.state)
            assertEquals(ErrorCode.POLICY_DENIED, policyDenied.error?.code)
            assertNull(policyDenied.result)

            // Re-enabling authorization succeeds on replay without consuming additional mutation quota or dispatching.
            policyAllowed.set(true)
            val authorizedReplay = service.submit(req, ownerGuard)
            assertEquals(RequestState.SUCCEEDED, authorizedReplay.state)
            assertEquals(ToolResult.FileWritten("docs/note.md", "sha-1"), authorizedReplay.result)
            assertEquals(1, admitCalls.get())
            assertEquals(1, dispatchCalls.get())
        }

    @Test
    fun `same requestId with different operation fingerprint is rejected with REPLAY_DETECTED 409 without overwriting record`() =
        runTest(UnconfinedTestDispatcher()) {
            val clock = TestClock(5_000L)
            val dispatchCalls = AtomicInteger(0)
            val service = BridgeService(
                pipeline = pipeline(
                    clock = clock,
                    onDispatch = {
                        dispatchCalls.incrementAndGet()
                        ToolResult.FileWritten("docs/note.md", "sha-orig")
                    },
                ),
                clock = clock,
            )

            val original = writeRequest("req-conflict-fp", content = "alpha")
            val first = service.submit(original, guardFor("owner-a"))
            assertEquals(RequestState.SUCCEEDED, first.state)
            val origRecord = service.getRecordForTest("req-conflict-fp")
            assertNotNull(origRecord)

            // Different content -> different fingerprint with same requestId.
            val mutatedPayload = writeRequest("req-conflict-fp", content = "beta")
            val mismatch = service.submit(mutatedPayload, guardFor("owner-a"))
            assertEquals(RequestState.REJECTED, mismatch.state)
            assertNull(mismatch.result)
            assertNotNull(mismatch.error)
            assertEquals(ErrorCode.REPLAY_DETECTED, mismatch.error!!.code)
            assertEquals(ErrorCategory.VALIDATION, mismatch.error!!.category)
            assertEquals(409, mismatch.error!!.httpStatus)
            assertFalse(mismatch.error!!.retryable)
            assertEquals(ExecutionState.NOT_STARTED, mismatch.error!!.executionState)

            // Different operation with same requestId.
            val diffOp = RequestEnvelope(
                contractVersion = ContractVersion.CURRENT,
                requestId = "req-conflict-fp",
                issuedAtMillis = 5_000L,
                expiresAtMillis = Long.MAX_VALUE,
                principal = Principal("local-agent", TransportKind.LOCALHOST),
                operation = ToolOperation.DELETE_FILE,
                arguments = DeleteFileArgs("example-org/sandbox", "docs/note.md", "feature/test", "del"),
            )
            val diffOpResp = service.submit(diffOp, guardFor("owner-a"))
            assertEquals(RequestState.REJECTED, diffOpResp.state)
            assertEquals(ErrorCode.REPLAY_DETECTED, diffOpResp.error?.code)

            // Original record and cached result remain intact.
            assertEquals(origRecord!!.fingerprint, service.getRecordForTest("req-conflict-fp")?.fingerprint)
            assertEquals(RequestState.SUCCEEDED, service.submit(original, guardFor("owner-a")).state)
            assertEquals(1, dispatchCalls.get())
        }

    @Test
    fun `concurrent identical requests produce at most one upstream mutation and reject active duplicate cleanly`() =
        runTest(UnconfinedTestDispatcher()) {
            val clock = TestClock(1_000L)
            val dispatchEntered = CompletableDeferred<Unit>()
            val releaseDispatch = CompletableDeferred<Unit>()
            val dispatchCalls = AtomicInteger(0)
            val service = BridgeService(
                pipeline = pipeline(
                    clock = clock,
                    onDispatch = {
                        dispatchCalls.incrementAndGet()
                        dispatchEntered.complete(Unit)
                        releaseDispatch.await()
                        ToolResult.FileWritten("docs/note.md", "sha-concurrent")
                    },
                ),
                clock = clock,
                maxInFlight = 4,
            )

            val req = writeRequest("req-concurrent-dup")
            val first = async { service.submit(req, guardFor("owner-a")) }
            dispatchEntered.await()

            val inFlightDup = service.submit(req, guardFor("owner-a"))
            assertEquals(RequestState.REJECTED, inFlightDup.state)
            assertEquals(ErrorCode.CONFLICT, inFlightDup.error?.code)
            assertEquals(ExecutionState.NOT_STARTED, inFlightDup.error?.executionState)
            assertNull(inFlightDup.result)

            releaseDispatch.complete(Unit)
            val firstResponse = first.await()
            assertEquals(RequestState.SUCCEEDED, firstResponse.state)
            assertEquals(1, dispatchCalls.get())
            assertEquals(RequestState.SUCCEEDED, service.getStatus("req-concurrent-dup"))

            // Replay once SUCCEEDED returns the cached result cleanly.
            val postSuccessReplay = service.submit(req, guardFor("owner-a"))
            assertEquals(RequestState.SUCCEEDED, postSuccessReplay.state)
            assertEquals(firstResponse.result, postSuccessReplay.result)
            assertEquals(1, dispatchCalls.get())
        }

    @Test
    fun `OUTCOME_UNKNOWN is never blindly replayed or evicted past 24h retention window`() =
        runTest(UnconfinedTestDispatcher()) {
            val clock = TestClock(1_000L)
            val unknownDispatchCalls = AtomicInteger(0)
            val store = InMemoryRequestStore()
            val service = BridgeService(
                pipeline = pipeline(
                    clock = clock,
                    onDispatch = { req ->
                        if (req.requestId == "req-unknown-no-replay") {
                            unknownDispatchCalls.incrementAndGet()
                            throw IOException("Lost upstream acknowledgement")
                        }
                        ToolResult.FileContent("README.md", "main", "sha", "aGVsbG8=")
                    },
                ),
                clock = clock,
                requestStore = store,
            )

            val req = writeRequest("req-unknown-no-replay")
            val first = service.submit(req, guardFor("owner-a"))
            assertEquals(RequestState.OUTCOME_UNKNOWN, first.state)
            assertEquals(ErrorCode.OUTCOME_UNKNOWN, first.error?.code)
            assertEquals(1, unknownDispatchCalls.get())

            // Retry immediately: must report OUTCOME_UNKNOWN, never SUCCEEDED and never re-dispatch.
            val immediateRetry = service.submit(req, guardFor("owner-a"))
            assertEquals(RequestState.OUTCOME_UNKNOWN, immediateRetry.state)
            assertEquals(ErrorCode.OUTCOME_UNKNOWN, immediateRetry.error?.code)
            assertNull(immediateRetry.result)
            assertEquals(1, unknownDispatchCalls.get())

            // Advance clock beyond 24h retention window and trigger retention pruning via another request.
            clock.set(1_000L + WINDOW_24H_MILLIS + 60_000L)
            val otherReq = readRequest("req-trigger-prune")
            assertEquals(RequestState.SUCCEEDED, service.submit(otherReq, guardFor("owner-a")).state)

            // OUTCOME_UNKNOWN record must survive retention pruning and still block blind replay.
            assertEquals(RequestState.OUTCOME_UNKNOWN, service.getStatus("req-unknown-no-replay"))
            val postRetentionRetry = service.submit(req, guardFor("owner-a"))
            assertEquals(RequestState.OUTCOME_UNKNOWN, postRetentionRetry.state)
            assertEquals(ErrorCode.OUTCOME_UNKNOWN, postRetentionRetry.error?.code)
            assertEquals(1, unknownDispatchCalls.get())
        }

    @Test
    fun `terminal non-success records reject retries within 24h and expired SUCCEEDED records follow retention semantics`() =
        runTest(UnconfinedTestDispatcher()) {
            val clock = TestClock(10_000L)
            val dispatchCalls = AtomicInteger(0)
            val service = BridgeService(
                pipeline = pipeline(
                    clock = clock,
                    onDispatch = { req ->
                        val count = dispatchCalls.incrementAndGet()
                        if (req.requestId == "req-fail-terminal") {
                            throw IOException("failure")
                        }
                        ToolResult.FileContent("README.md", "main", "sha-$count", "aGVsbG8=")
                    },
                ),
                clock = clock,
            )

            // Failed read must not re-dispatch on same requestId within 24h.
            val failedRead = readRequest("req-fail-terminal")
            assertEquals(RequestState.FAILED, service.submit(failedRead, guardFor("owner-a")).state)
            val failedRetry = service.submit(failedRead, guardFor("owner-a"))
            assertEquals(RequestState.REJECTED, failedRetry.state)
            assertEquals(ErrorCode.CONFLICT, failedRetry.error?.code)
            assertEquals(1, dispatchCalls.get())

            // Succeeded request just before 24h window still replays cached result.
            val succeededReq = readRequest("req-ttl-test")
            assertEquals(RequestState.SUCCEEDED, service.submit(succeededReq, guardFor("owner-a")).state)
            assertEquals(2, dispatchCalls.get())

            clock.set(10_000L + WINDOW_24H_MILLIS - 1L)
            val beforeExpiry = service.submit(succeededReq, guardFor("owner-a"))
            assertEquals(RequestState.SUCCEEDED, beforeExpiry.state)
            assertEquals(2, dispatchCalls.get())

            // At/past 24h retention window, expired record is pruned and no longer blocked as duplicate.
            clock.set(10_000L + WINDOW_24H_MILLIS)
            val afterExpiry = service.submit(succeededReq, guardFor("owner-a"))
            assertEquals(RequestState.SUCCEEDED, afterExpiry.state)
            assertEquals(3, dispatchCalls.get())
        }

    @Test
    fun `storage failure fails closed before approval or GitHub dispatch`() =
        runTest(UnconfinedTestDispatcher()) {
            val clock = TestClock(5_000L)
            val approvalCalls = AtomicInteger(0)
            val dispatchCalls = AtomicInteger(0)
            val failingStore = object : RequestStorePort {
                override suspend fun insert(record: RequestRecord): Boolean = throw RequestStorageException("Disk I/O error")
                override suspend fun find(requestId: String): RequestRecord? = throw RequestStorageException("Disk I/O error")
                override suspend fun compareAndSetState(
                    requestId: String,
                    expectedState: RequestState,
                    nextState: RequestState,
                    atMillis: Long,
                    completedAtMillis: Long?,
                    terminalError: BridgeError?,
                ): Boolean = throw RequestStorageException("Disk I/O error")
                override suspend fun updateState(requestId: String, state: RequestState, atMillis: Long) =
                    throw RequestStorageException("Disk I/O error")
                override suspend fun pruneExpiredTerminalRecords(olderThanMillis: Long): Int =
                    throw RequestStorageException("Disk I/O error")
                override suspend fun cancelOwnedInStates(
                    owner: String,
                    states: Set<RequestState>,
                    atMillis: Long,
                ): List<RequestRecord> = throw RequestStorageException("Disk I/O error")
            }

            val service = BridgeService(
                pipeline = pipeline(
                    requiresApproval = true,
                    clock = clock,
                    onApproval = {
                        approvalCalls.incrementAndGet()
                        ApprovalResult.APPROVED
                    },
                    onDispatch = {
                        dispatchCalls.incrementAndGet()
                        ToolResult.FileWritten("docs/note.md", "sha")
                    },
                ),
                clock = clock,
                requestStore = failingStore,
            )

            val response = service.submit(writeRequest("req-storage-fail"), guardFor("owner-a"))
            assertEquals(RequestState.REJECTED, response.state)
            assertEquals(ErrorCode.INTERNAL, response.error?.code)
            assertEquals(ExecutionState.NOT_STARTED, response.error?.executionState)
            assertEquals(0, approvalCalls.get())
            assertEquals(0, dispatchCalls.get())
        }

    @Test
    fun `DuplicateDetector honors 24h default retention, redacts toString, retains OUTCOME_UNKNOWN and handles clock rollback`() {
        assertEquals(WINDOW_24H_MILLIS, DuplicateDetector.DEFAULT_RETENTION_WINDOW_MILLIS)

        val clock = TestClock(100_000L)
        val detector = DuplicateDetector(clock = clock)
        val secretContent = "SECRET_TOOL_RESULT_TOKEN"
        val writeReq = writeRequest("req-standalone-1", content = secretContent)
        val unknownReq = writeRequest("req-standalone-unknown", content = secretContent)

        val claim1 = detector.check(writeReq)
        assertTrue(claim1 is DuplicateDecision.NewRequest)
        val fp1 = (claim1 as DuplicateDecision.NewRequest).fingerprint
        val result = ToolResult.FileContent("docs/note.md", "main", "sha1", secretContent)
        assertTrue(detector.recordSuccess(writeReq.requestId, fp1, result))

        val record = DuplicateRecord(writeReq.requestId, fp1, clock.nowMillis(), DuplicateStatus.SUCCEEDED, result)
        assertFalse(record.toString().contains(secretContent))

        val claimUnknown = detector.check(unknownReq) as DuplicateDecision.NewRequest
        assertTrue(detector.markOutcomeUnknown(unknownReq.requestId, claimUnknown.fingerprint))
        assertTrue(detector.check(unknownReq) is DuplicateDecision.OutcomeUnknown)

        // Clock rollback retains entries (fail closed).
        clock.set(50_000L)
        assertTrue(detector.check(writeReq) is DuplicateDecision.Replay)

        // Advance beyond 24h window: SUCCEEDED expires, OUTCOME_UNKNOWN survives pruning.
        clock.set(100_000L + DuplicateDetector.DEFAULT_RETENTION_WINDOW_MILLIS + 1L)
        assertTrue(detector.check(unknownReq) is DuplicateDecision.OutcomeUnknown)
        assertTrue(detector.check(writeReq) is DuplicateDecision.NewRequest)
    }

    @Test
    fun `BridgeService accept handles duplicate replay and REPLAY_DETECTED cleanly while duplicate-store failures fail closed`() =
        runTest(UnconfinedTestDispatcher()) {
            val clock = TestClock(1_000L)
            val dispatchCalls = AtomicInteger(0)
            val serviceScope = kotlinx.coroutines.CoroutineScope(
                kotlinx.coroutines.SupervisorJob() + UnconfinedTestDispatcher(testScheduler),
            )
            try {
                val service = BridgeService(
                    pipeline = pipeline(
                        clock = clock,
                        onDispatch = {
                            dispatchCalls.incrementAndGet()
                            ToolResult.FileWritten("docs/note.md", "sha-accept")
                        },
                    ),
                    clock = clock,
                    scope = serviceScope,
                )

                val req = writeRequest("req-accept-dup")
                val accepted = service.accept(req, guardFor("owner-a"))
                assertTrue(accepted is BridgeService.Acceptance.Accepted)
                assertEquals(RequestState.SUCCEEDED, service.getStatus(req.requestId))
                assertEquals(1, dispatchCalls.get())

                val replayed = service.accept(req, guardFor("owner-a"))
                assertTrue(replayed is BridgeService.Acceptance.Completed)
                val replayedResp = (replayed as BridgeService.Acceptance.Completed).response
                assertEquals(RequestState.SUCCEEDED, replayedResp.state)
                assertEquals(ToolResult.FileWritten("docs/note.md", "sha-accept"), replayedResp.result)

                val conflict = service.accept(writeRequest("req-accept-dup", content = "mutated"), guardFor("owner-a"))
                assertTrue(conflict is BridgeService.Acceptance.Completed)
                val conflictResp = (conflict as BridgeService.Acceptance.Completed).response
                assertEquals(RequestState.REJECTED, conflictResp.state)
                assertEquals(ErrorCode.REPLAY_DETECTED, conflictResp.error?.code)
                assertEquals(1, dispatchCalls.get())

                // CapacityExceeded in DuplicateRecordStore fails closed before dispatch.
                val boundedDetector = DuplicateDetector(InMemoryDuplicateRecordStore(maxEntries = 1), clock = clock)
                val boundedDispatch = AtomicInteger(0)
                val boundedService = BridgeService(
                    pipeline = pipeline(
                        clock = clock,
                        onDispatch = {
                            boundedDispatch.incrementAndGet()
                            ToolResult.FileWritten("docs/note.md", "sha")
                        },
                    ),
                    clock = clock,
                    duplicateDetector = boundedDetector,
                )
                assertEquals(RequestState.SUCCEEDED, boundedService.submit(writeRequest("req-cap-1"), guardFor("owner-a")).state)
                val capExceeded = boundedService.submit(writeRequest("req-cap-2"), guardFor("owner-a"))
                assertEquals(RequestState.REJECTED, capExceeded.state)
                assertEquals(ErrorCode.RATE_LIMITED, capExceeded.error?.code)
                assertEquals(1, boundedDispatch.get())
            } finally {
                serviceScope.cancel()
            }
        }

    private fun guardFor(ownerId: String): RequestGuard = object : RequestGuard {
        override val owner: String = ownerId
        override fun check(request: RequestEnvelope, canonicalPath: String?): GuardDecision = GuardDecision.Permit()
        override fun admit(request: RequestEnvelope): GuardDecision = GuardDecision.Permit()
        override fun filter(result: ToolResult): ToolResult = result
    }


    @Test
    fun `blank requestId is refused and capacity exceeded fails closed without claiming`() {
        val clock = TestClock(1_000L)
        val detector = DuplicateDetector(InMemoryDuplicateRecordStore(maxEntries = 2), WINDOW_24H_MILLIS, clock::nowMillis)

        try {
            detector.check(writeRequest(" "))
            org.junit.Assert.fail("Expected blank requestId to be refused")
        } catch (expected: IllegalArgumentException) {
            assertTrue(expected.message!!.contains("request_id"))
        }

        val first = detector.check(writeRequest("cap-1"))
        assertTrue(first is DuplicateDecision.NewRequest)
        val second = detector.check(writeRequest("cap-2", content = "other"))
        assertTrue(second is DuplicateDecision.NewRequest)

        val third = detector.check(writeRequest("cap-3", content = "third"))
        assertEquals(DuplicateDecision.CapacityExceeded, third)

        // Existing claims remain intact and replayable after capacity rejection.
        assertTrue(detector.recordSuccess("cap-1", (first as DuplicateDecision.NewRequest).fingerprint,
            ToolResult.FileContent("docs/note.md", "feature/test", "sha", "aGVsbG8=")))
        assertTrue(detector.check(writeRequest("cap-1")) is DuplicateDecision.Replay)
    }

    @Test
    fun `list_branches fingerprint is stable under repo case and ignores unrelated operation fields`() {
        val detector = DuplicateDetector(InMemoryDuplicateRecordStore(), WINDOW_24H_MILLIS, TestClock(1_000L)::nowMillis)
        val a = RequestEnvelope(
            contractVersion = ContractVersion.CURRENT,
            requestId = "lb-1",
            issuedAtMillis = 1_000L,
            expiresAtMillis = 60_000L,
            principal = Principal("local-agent", TransportKind.LOCALHOST),
            operation = ToolOperation.LIST_BRANCHES,
            arguments = com.inscopexlabs.gitana.gitbridge.contracts.tool.ListBranchesArgs(
                repo = "Example-Org/Sandbox",
                page = 1,
                perPage = 30,
            ),
        )
        val b = RequestEnvelope(
            contractVersion = ContractVersion.CURRENT,
            requestId = "lb-2",
            issuedAtMillis = 1_000L,
            expiresAtMillis = 60_000L,
            principal = Principal("local-agent", TransportKind.LOCALHOST),
            operation = ToolOperation.LIST_BRANCHES,
            arguments = com.inscopexlabs.gitana.gitbridge.contracts.tool.ListBranchesArgs(
                repo = "example-org/sandbox",
                page = 1,
                perPage = 30,
            ),
        )
        assertEquals(detector.fingerprint(a), detector.fingerprint(b))
        val differentPage = RequestEnvelope(
            contractVersion = ContractVersion.CURRENT,
            requestId = "lb-3",
            issuedAtMillis = 1_000L,
            expiresAtMillis = 60_000L,
            principal = Principal("local-agent", TransportKind.LOCALHOST),
            operation = ToolOperation.LIST_BRANCHES,
            arguments = com.inscopexlabs.gitana.gitbridge.contracts.tool.ListBranchesArgs(
                repo = "example-org/sandbox",
                page = 2,
                perPage = 30,
            ),
        )
        assertNotEquals(detector.fingerprint(a), detector.fingerprint(differentPage))
    }

    private fun readRequest(id: String): RequestEnvelope = RequestEnvelope(
        contractVersion = ContractVersion.CURRENT,
        requestId = id,
        issuedAtMillis = 1_000L,
        expiresAtMillis = Long.MAX_VALUE,
        principal = Principal("local-agent", TransportKind.LOCALHOST),
        operation = ToolOperation.READ_FILE,
        arguments = ReadFileArgs("example-org/sandbox", "README.md", "main"),
    )

    private fun writeRequest(
        id: String,
        repo: String = "example-org/sandbox",
        path: String = "docs/note.md",
        branch: String = "feature/test",
        content: String = "aGVsbG8=",
        expiresAtMillis: Long = Long.MAX_VALUE,
    ): RequestEnvelope = RequestEnvelope(
        contractVersion = ContractVersion.CURRENT,
        requestId = id,
        issuedAtMillis = 1_000L,
        expiresAtMillis = expiresAtMillis,
        principal = Principal("local-agent", TransportKind.LOCALHOST),
        operation = ToolOperation.WRITE_FILE,
        arguments = WriteFileArgs(
            repo = repo,
            path = path,
            content = content,
            branch = branch,
            message = "update",
        ),
    )

    private fun pipeline(
        requiresApproval: Boolean = false,
        clock: ClockPort = TestClock(1_000L),
        onPolicy: suspend (RequestEnvelope) -> PolicyDecision = {
            PolicyDecision(allowed = true, requiresApproval = requiresApproval, reason = "test")
        },
        onApproval: suspend () -> ApprovalResult = { ApprovalResult.APPROVED },
        onDispatch: suspend (RequestEnvelope) -> ToolResult = {
            ToolResult.FileContent("README.md", "main", "abc", "aGVsbG8=")
        },
    ): RequestPipeline = RequestPipeline(
        policyEngine = object : PolicyEngine {
            override suspend fun evaluate(request: RequestEnvelope, canonicalPath: String?): PolicyDecision =
                onPolicy(request)
        },
        approvalGate = object : ApprovalGate {
            override suspend fun requestApproval(request: RequestEnvelope, reason: String): ApprovalResult =
                onApproval()
        },
        githubAdapter = object : GitHubAdapter {
            override suspend fun dispatch(request: RequestEnvelope, canonicalPath: String?): ToolResult =
                onDispatch(request)
        },
        auditSink = object : AuditSink {
            override suspend fun record(request: RequestEnvelope, result: ToolResult) = Unit
        },
        writeCoordinator = InMemoryWriteCoordinator(),
        clock = clock,
    )
}
