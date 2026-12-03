package com.inscopexlabs.gitana.gitbridge.core.limits

import com.inscopexlabs.gitana.gitbridge.contracts.authz.Principal
import com.inscopexlabs.gitana.gitbridge.contracts.authz.TransportKind
import com.inscopexlabs.gitana.gitbridge.contracts.envelope.RequestEnvelope
import com.inscopexlabs.gitana.gitbridge.contracts.error.BridgeError
import com.inscopexlabs.gitana.gitbridge.contracts.error.ErrorCategory
import com.inscopexlabs.gitana.gitbridge.contracts.error.ErrorCode
import com.inscopexlabs.gitana.gitbridge.contracts.error.ExecutionState
import com.inscopexlabs.gitana.gitbridge.contracts.lifecycle.RequestState
import com.inscopexlabs.gitana.gitbridge.contracts.tool.ReadFileArgs
import com.inscopexlabs.gitana.gitbridge.contracts.tool.ToolOperation
import com.inscopexlabs.gitana.gitbridge.contracts.tool.ToolResult
import com.inscopexlabs.gitana.gitbridge.contracts.tool.WriteFileArgs
import com.inscopexlabs.gitana.gitbridge.contracts.version.ContractVersion
import com.inscopexlabs.gitana.gitbridge.core.application.AuditSink
import com.inscopexlabs.gitana.gitbridge.core.application.BridgeService
import com.inscopexlabs.gitana.gitbridge.core.application.DuplicateClaim
import com.inscopexlabs.gitana.gitbridge.core.application.DuplicateDetector
import com.inscopexlabs.gitana.gitbridge.core.application.DuplicateRecord
import com.inscopexlabs.gitana.gitbridge.core.application.DuplicateRecordStore
import com.inscopexlabs.gitana.gitbridge.core.application.DuplicateStatus
import com.inscopexlabs.gitana.gitbridge.core.application.GitHubAdapter
import com.inscopexlabs.gitana.gitbridge.core.application.InMemoryWriteCoordinator
import com.inscopexlabs.gitana.gitbridge.core.application.OpenGuard
import com.inscopexlabs.gitana.gitbridge.core.application.RequestPipeline
import com.inscopexlabs.gitana.gitbridge.core.application.RequestPipeline.PipelineResult
import com.inscopexlabs.gitana.gitbridge.core.approval.ApprovalGate
import com.inscopexlabs.gitana.gitbridge.core.approval.ApprovalResult
import com.inscopexlabs.gitana.gitbridge.core.policy.PolicyConfig
import com.inscopexlabs.gitana.gitbridge.core.policy.PolicyDecision
import com.inscopexlabs.gitana.gitbridge.core.policy.PolicyEngine
import com.inscopexlabs.gitana.gitbridge.core.ports.RequestRecord
import com.inscopexlabs.gitana.gitbridge.core.ports.RequestStorePort
import com.inscopexlabs.gitana.gitbridge.core.ports.TestClock
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ResourceLimitsB10Test {

    @Test
    fun `authoritative Appendix D defaults match specification and PolicyConfig`() {
        val limits = ResourceLimits.DEFAULT
        assertEquals(2_097_152L, limits.maxRequestBytes)
        assertEquals(4_194_304L, limits.maxResponseBytes)
        assertEquals(1_048_576, limits.maxFrameBytes)
        assertEquals(2, limits.maxInFlightOperations)
        assertEquals(8, limits.maxLocalHttpConcurrency)
        assertEquals(30, limits.localRateLimitPerMinute)
        assertEquals(15_000L, limits.connectTimeoutMillis)
        assertEquals(45_000L, limits.githubRequestTimeoutMillis)
        assertEquals(60_000L, limits.localRequestTimeoutMillis)
        assertEquals(300_000L, limits.relayApprovalWindowMillis)
        assertEquals(600_000L, limits.localApprovalWindowMillis)
        assertEquals(120_000L, limits.executionTimeoutMillis)
        assertEquals(420_000L, limits.relayEndToEndDeadlineMillis)
        assertEquals(720_000L, limits.localEndToEndDeadlineMillis)
        assertEquals(1_000L, limits.backoffInitialMillis)
        assertEquals(60_000L, limits.backoffMaxMillis)
        assertEquals(2.0, limits.backoffMultiplier, 0.0)
        assertEquals(5, limits.backoffMaxAttempts)
        assertEquals(limits, PolicyConfig.default().resourceLimits)
    }

    @Test
    fun `invalid DefaultResourceLimits bounds fail fast`() {
        val invalidBuilders = listOf(
            { DefaultResourceLimits(maxRequestBytes = 0L) },
            { DefaultResourceLimits(maxResponseBytes = -1L) },
            { DefaultResourceLimits(maxFrameBytes = 0) },
            { DefaultResourceLimits(maxInFlightOperations = 0) },
            { DefaultResourceLimits(backoffInitialMillis = 5_000L, backoffMaxMillis = 4_999L) },
            { DefaultResourceLimits(backoffMultiplier = 1.0) },
            { DefaultResourceLimits(backoffMaxAttempts = 0) },
        )
        for (builder in invalidBuilders) {
            try {
                builder()
                fail("Expected IllegalArgumentException for invalid ResourceLimits")
            } catch (_: IllegalArgumentException) {
                // Expected fail-fast validation.
            }
        }
    }

    @Test
    fun `request exactly at 2 MiB succeeds while 1 byte over rejects before duplicate hashing storage or dispatch`() = runTest {
        val clock = TestClock(1_000_000L)
        val duplicateReads = AtomicInteger(0)
        val storeWrites = AtomicInteger(0)
        val policyCalls = AtomicInteger(0)
        val dispatchCalls = AtomicInteger(0)

        val duplicateStore = object : DuplicateRecordStore {
            private val entries = HashMap<String, DuplicateRecord>()
            override fun claim(candidate: DuplicateRecord, nowMillis: Long, retentionWindowMillis: Long): DuplicateClaim {
                duplicateReads.incrementAndGet()
                val existing = entries[candidate.requestId] ?: run {
                    entries[candidate.requestId] = candidate
                    return DuplicateClaim.Claimed
                }
                return existing.result?.let(DuplicateClaim::ExistingSucceeded) ?: DuplicateClaim.ExistingInProgress
            }
            override fun complete(requestId: String, fingerprint: String, result: ToolResult, nowMillis: Long, retentionWindowMillis: Long): Boolean {
                val old = entries[requestId] ?: return false
                entries[requestId] = old.copy(createdAtMillis = nowMillis, status = DuplicateStatus.SUCCEEDED, result = result)
                return true
            }
            override fun markOutcomeUnknown(requestId: String, fingerprint: String, nowMillis: Long): Boolean = true
            override fun findSucceededResult(requestId: String, fingerprint: String, nowMillis: Long, retentionWindowMillis: Long): ToolResult? {
                duplicateReads.incrementAndGet()
                return entries[requestId]?.result
            }
            override fun releaseBeforeDispatch(requestId: String, fingerprint: String): Boolean = entries.remove(requestId) != null
        }

        val trackingStore = object : RequestStorePort {
            private val backing = HashMap<String, RequestRecord>()
            override suspend fun find(requestId: String): RequestRecord? {
                storeWrites.incrementAndGet()
                return backing[requestId]
            }
            override suspend fun insert(record: RequestRecord): Boolean {
                storeWrites.incrementAndGet()
                backing[record.requestId] = record
                return true
            }
            override suspend fun compareAndSetState(
                requestId: String,
                expectedState: RequestState,
                nextState: RequestState,
                atMillis: Long,
                completedAtMillis: Long?,
                terminalError: BridgeError?,
            ): Boolean {
                storeWrites.incrementAndGet()
                val cur = backing[requestId] ?: return false
                if (cur.state != expectedState) return false
                backing[requestId] = cur.copy(state = nextState, updatedAtMillis = atMillis, completedAtMillis = completedAtMillis, terminalError = terminalError)
                return true
            }
            override suspend fun updateState(requestId: String, state: RequestState, atMillis: Long) {
                storeWrites.incrementAndGet()
                val cur = backing[requestId] ?: return
                backing[requestId] = cur.copy(state = state, updatedAtMillis = atMillis)
            }
            override suspend fun pruneExpiredTerminalRecords(olderThanMillis: Long): Int = 0
            override suspend fun cancelOwnedInStates(owner: String, states: Set<RequestState>, atMillis: Long): List<RequestRecord> = emptyList()
        }

        val pipeline = RequestPipeline(
            policyEngine = object : PolicyEngine {
                override suspend fun evaluate(request: RequestEnvelope, canonicalPath: String?): PolicyDecision {
                    policyCalls.incrementAndGet()
                    return PolicyDecision(allowed = true, requiresApproval = false, reason = "ok")
                }
            },
            approvalGate = object : ApprovalGate {
                override suspend fun requestApproval(request: RequestEnvelope, reason: String): ApprovalResult = ApprovalResult.APPROVED
            },
            githubAdapter = object : GitHubAdapter {
                override suspend fun dispatch(request: RequestEnvelope, canonicalPath: String?): ToolResult {
                    dispatchCalls.incrementAndGet()
                    return ToolResult.FileWritten(canonicalPath ?: "docs/a.txt", "sha-1")
                }
            },
            auditSink = object : AuditSink {
                override suspend fun record(request: RequestEnvelope, result: ToolResult) = Unit
            },
            writeCoordinator = InMemoryWriteCoordinator(),
            clock = clock,
        )

        val service = BridgeService(
            pipeline = pipeline,
            clock = clock,
            requestStore = trackingStore,
            duplicateDetector = DuplicateDetector(duplicateStore, clock = clock),
        )

        val oversized = writeRequest(
            id = "req-over-2mib",
            content = "a".repeat(2_097_153),
            nowMillis = clock.nowMillis(),
        )
        val rejected = service.submit(oversized, OpenGuard)
        assertEquals(RequestState.REJECTED, rejected.state)
        assertEquals(ErrorCode.PAYLOAD_TOO_LARGE, rejected.error?.code)
        assertEquals(ErrorCategory.RESOURCE_LIMIT, rejected.error?.category)
        assertEquals(413, rejected.error?.httpStatus)
        assertEquals(ExecutionState.NOT_STARTED, rejected.error?.executionState)
        assertEquals(0, duplicateReads.get())
        assertEquals(0, storeWrites.get())
        assertEquals(0, policyCalls.get())
        assertEquals(0, dispatchCalls.get())

        val exact = writeRequest(
            id = "req-exact-2mib",
            content = "a".repeat(2_097_152),
            nowMillis = clock.nowMillis(),
        )
        val succeeded = service.submit(exact, OpenGuard)
        assertEquals(RequestState.SUCCEEDED, succeeded.state)
        assertEquals(1, dispatchCalls.get())
    }

    @Test
    fun `response exactly at 4 MiB succeeds while 1 byte over fails with PAYLOAD_TOO_LARGE`() = runTest {
        val clock = TestClock(1_000_000L)
        var nextPayload = "b".repeat(4_194_304)
        val pipeline = RequestPipeline(
            policyEngine = object : PolicyEngine {
                override suspend fun evaluate(request: RequestEnvelope, canonicalPath: String?) =
                    PolicyDecision(allowed = true, requiresApproval = false, reason = "ok")
            },
            approvalGate = object : ApprovalGate {
                override suspend fun requestApproval(request: RequestEnvelope, reason: String) = ApprovalResult.APPROVED
            },
            githubAdapter = object : GitHubAdapter {
                override suspend fun dispatch(request: RequestEnvelope, canonicalPath: String?): ToolResult =
                    ToolResult.FileContent("README.md", "main", "sha", nextPayload)
            },
            auditSink = object : AuditSink {
                override suspend fun record(request: RequestEnvelope, result: ToolResult) = Unit
            },
            writeCoordinator = InMemoryWriteCoordinator(),
            clock = clock,
        )

        val exactResult = pipeline.executeChecked(readRequest("req-resp-exact", nowMillis = clock.nowMillis()), OpenGuard) {
            RequestPipeline.TransitionOutcome.APPLIED
        }
        assertTrue(exactResult is PipelineResult.Success)

        nextPayload = "b".repeat(4_194_305)
        val oversizedResult = pipeline.executeChecked(readRequest("req-resp-over", nowMillis = clock.nowMillis()), OpenGuard) {
            RequestPipeline.TransitionOutcome.APPLIED
        }
        assertTrue(oversizedResult is PipelineResult.Fail)
        val failResult = oversizedResult as PipelineResult.Fail
        assertEquals(ErrorCode.PAYLOAD_TOO_LARGE, failResult.errorCode)
        assertEquals(413, failResult.error?.httpStatus)
        assertEquals(ExecutionState.FAILED, failResult.error?.executionState)
    }

    @Test
    fun `default in-flight limit of 2 accepts 2 concurrent operations and rejects 3rd with RATE_LIMITED`() = runTest {
        val clock = TestClock(1_000_000L)
        val firstEntered = CompletableDeferred<Unit>()
        val secondEntered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val activeDispatches = AtomicInteger(0)

        val pipeline = RequestPipeline(
            policyEngine = object : PolicyEngine {
                override suspend fun evaluate(request: RequestEnvelope, canonicalPath: String?) =
                    PolicyDecision(allowed = true, requiresApproval = false, reason = "ok")
            },
            approvalGate = object : ApprovalGate {
                override suspend fun requestApproval(request: RequestEnvelope, reason: String) = ApprovalResult.APPROVED
            },
            githubAdapter = object : GitHubAdapter {
                override suspend fun dispatch(request: RequestEnvelope, canonicalPath: String?): ToolResult {
                    when (activeDispatches.incrementAndGet()) {
                        1 -> firstEntered.complete(Unit)
                        2 -> secondEntered.complete(Unit)
                    }
                    release.await()
                    return ToolResult.FileContent("README.md", "main", "sha", "ok")
                }
            },
            auditSink = object : AuditSink {
                override suspend fun record(request: RequestEnvelope, result: ToolResult) = Unit
            },
            writeCoordinator = InMemoryWriteCoordinator(),
            clock = clock,
        )

        val service = BridgeService(pipeline = pipeline, clock = clock)

        val job1 = async { service.submit(readRequest("req-inflight-1", nowMillis = clock.nowMillis()), OpenGuard) }
        firstEntered.await()
        val job2 = async { service.submit(readRequest("req-inflight-2", nowMillis = clock.nowMillis()), OpenGuard) }
        secondEntered.await()

        val third = service.submit(readRequest("req-inflight-3", nowMillis = clock.nowMillis()), OpenGuard)
        assertEquals(RequestState.REJECTED, third.state)
        assertEquals(ErrorCode.RATE_LIMITED, third.error?.code)
        assertEquals(429, third.error?.httpStatus)
        assertEquals(ExecutionState.NOT_STARTED, third.error?.executionState)

        release.complete(Unit)
        assertEquals(RequestState.SUCCEEDED, job1.await().state)
        assertEquals(RequestState.SUCCEEDED, job2.await().state)

        // Slots released cleanly, so a subsequent request is admitted.
        val fourth = service.submit(readRequest("req-inflight-4", nowMillis = clock.nowMillis()), OpenGuard)
        assertEquals(RequestState.SUCCEEDED, fourth.state)
    }

    @Test
    fun `relay 420s and local 720s end-to-end deadlines consume approval time and cap execution deadline`() = runTest {
        val relayDeadlineObserved = AtomicLong(-1L)
        val localDeadlineObserved = AtomicLong(-1L)
        val clock = TestClock(10_000_000L)

        var approvalAdvanceMillis = 0L
        var observedAdapterDeadline = relayDeadlineObserved
        val pipeline = RequestPipeline(
            policyEngine = object : PolicyEngine {
                override suspend fun evaluate(request: RequestEnvelope, canonicalPath: String?) =
                    PolicyDecision(allowed = true, requiresApproval = true, reason = "approval needed")
            },
            approvalGate = object : ApprovalGate {
                override suspend fun requestApproval(request: RequestEnvelope, reason: String) =
                    ApprovalResult.APPROVED
                override suspend fun requestApproval(
                    request: RequestEnvelope,
                    reason: String,
                    acceptedAtMillis: Long,
                    sessionExpiresAtMillis: Long?,
                ): ApprovalResult {
                    clock.advance(approvalAdvanceMillis)
                    return ApprovalResult.APPROVED
                }
            },
            githubAdapter = object : GitHubAdapter {
                override suspend fun dispatch(request: RequestEnvelope, canonicalPath: String?): ToolResult =
                    error("expected deadline overload")

                override suspend fun dispatch(
                    request: RequestEnvelope,
                    canonicalPath: String?,
                    deadlineMillis: Long,
                ): ToolResult {
                    observedAdapterDeadline.set(deadlineMillis)
                    return ToolResult.FileWritten(canonicalPath ?: "docs/a.txt", "sha")
                }
            },
            auditSink = object : AuditSink {
                override suspend fun record(request: RequestEnvelope, result: ToolResult) = Unit
            },
            writeCoordinator = InMemoryWriteCoordinator(),
            clock = clock,
        )

        // Relay: accepted=10_000_000, approval takes 300s (to 10_300_000), request expires far out (+900s).
        // Effective E2E = 10_420_000 (+420s), execution gets 120s -> 10_420_000.
        approvalAdvanceMillis = 300_000L
        observedAdapterDeadline = relayDeadlineObserved
        val relayReq = writeRequest(
            id = "req-relay-e2e-ok",
            content = "ok",
            nowMillis = clock.nowMillis(),
            lifetimeMillis = 900_000L,
            transport = TransportKind.RELAY,
        )
        val relayOk = pipeline.executeChecked(relayReq, OpenGuard) { RequestPipeline.TransitionOutcome.APPLIED }
        assertTrue(relayOk is PipelineResult.Success)
        assertEquals(10_000_000L + 420_000L, relayDeadlineObserved.get())

        // Relay: if approval consumes full 420s E2E budget, execution fails with TIMEOUT before dispatch.
        val clockRelayTimeout = TestClock(20_000_000L)
        val relayDispatches = AtomicInteger(0)
        val pipelineRelayTimeout = RequestPipeline(
            policyEngine = object : PolicyEngine {
                override suspend fun evaluate(request: RequestEnvelope, canonicalPath: String?) =
                    PolicyDecision(allowed = true, requiresApproval = true, reason = "approval needed")
            },
            approvalGate = object : ApprovalGate {
                override suspend fun requestApproval(request: RequestEnvelope, reason: String) = ApprovalResult.APPROVED
                override suspend fun requestApproval(
                    request: RequestEnvelope,
                    reason: String,
                    acceptedAtMillis: Long,
                    sessionExpiresAtMillis: Long?,
                ): ApprovalResult {
                    clockRelayTimeout.advance(420_000L)
                    return ApprovalResult.APPROVED
                }
            },
            githubAdapter = object : GitHubAdapter {
                override suspend fun dispatch(request: RequestEnvelope, canonicalPath: String?): ToolResult {
                    relayDispatches.incrementAndGet()
                    return ToolResult.FileWritten("docs/a.txt", "sha")
                }
            },
            auditSink = object : AuditSink {
                override suspend fun record(request: RequestEnvelope, result: ToolResult) = Unit
            },
            writeCoordinator = InMemoryWriteCoordinator(),
            clock = clockRelayTimeout,
        )
        val relayTimeout = pipelineRelayTimeout.executeChecked(
            writeRequest(
                id = "req-relay-e2e-expired",
                content = "ok",
                nowMillis = clockRelayTimeout.nowMillis(),
                lifetimeMillis = 900_000L,
                transport = TransportKind.RELAY,
            ),
            OpenGuard,
        ) { RequestPipeline.TransitionOutcome.APPLIED }
        assertTrue(relayTimeout is PipelineResult.Fail)
        assertEquals(ErrorCode.TIMEOUT, (relayTimeout as PipelineResult.Fail).errorCode)
        assertEquals(0, relayDispatches.get())

        // Local: accepted=30_000_000, approval takes 650s (leaving 70s of 720s E2E window).
        // Execution deadline must be capped at accepted + 720s (70s remaining), NOT execStart + 120s.
        val localClock = TestClock(30_000_000L)
        val localPipeline = RequestPipeline(
            policyEngine = object : PolicyEngine {
                override suspend fun evaluate(request: RequestEnvelope, canonicalPath: String?) =
                    PolicyDecision(allowed = true, requiresApproval = true, reason = "approval needed")
            },
            approvalGate = object : ApprovalGate {
                override suspend fun requestApproval(request: RequestEnvelope, reason: String) = ApprovalResult.APPROVED
                override suspend fun requestApproval(
                    request: RequestEnvelope,
                    reason: String,
                    acceptedAtMillis: Long,
                    sessionExpiresAtMillis: Long?,
                ): ApprovalResult {
                    localClock.advance(650_000L)
                    return ApprovalResult.APPROVED
                }
            },
            githubAdapter = object : GitHubAdapter {
                override suspend fun dispatch(request: RequestEnvelope, canonicalPath: String?) = error("unused")
                override suspend fun dispatch(request: RequestEnvelope, canonicalPath: String?, deadlineMillis: Long): ToolResult {
                    localDeadlineObserved.set(deadlineMillis)
                    return ToolResult.FileWritten("docs/a.txt", "sha")
                }
            },
            auditSink = object : AuditSink {
                override suspend fun record(request: RequestEnvelope, result: ToolResult) = Unit
            },
            writeCoordinator = InMemoryWriteCoordinator(),
            clock = localClock,
        )
        val localResult = localPipeline.executeChecked(
            writeRequest(
                id = "req-local-e2e",
                content = "ok",
                nowMillis = localClock.nowMillis(),
                lifetimeMillis = 1_200_000L,
                transport = TransportKind.LOCALHOST,
            ),
            OpenGuard,
        ) { RequestPipeline.TransitionOutcome.APPLIED }
        assertTrue(localResult is PipelineResult.Success)
        assertEquals(30_000_000L + 720_000L, localDeadlineObserved.get())
    }

    @Test
    fun `live execution timeout returns TIMEOUT before dispatch and OUTCOME_UNKNOWN for dispatched mutation`() = runTest {
        val clock = TestClock(1_000_000L)
        val tightLimits = DefaultResourceLimits(
            executionTimeoutMillis = 40L,
            relayEndToEndDeadlineMillis = 200L,
            localEndToEndDeadlineMillis = 200L,
        )
        val mutatingTimeoutPipeline = RequestPipeline(
            policyEngine = object : PolicyEngine {
                override suspend fun evaluate(request: RequestEnvelope, canonicalPath: String?) =
                    PolicyDecision(allowed = true, requiresApproval = false, reason = "ok")
            },
            approvalGate = object : ApprovalGate {
                override suspend fun requestApproval(request: RequestEnvelope, reason: String) = ApprovalResult.APPROVED
            },
            githubAdapter = object : GitHubAdapter {
                override suspend fun dispatch(request: RequestEnvelope, canonicalPath: String?): ToolResult {
                    delay(500L)
                    return ToolResult.FileWritten("docs/a.txt", "sha")
                }
            },
            auditSink = object : AuditSink {
                override suspend fun record(request: RequestEnvelope, result: ToolResult) = Unit
            },
            writeCoordinator = InMemoryWriteCoordinator(),
            clock = clock,
            resourceLimits = tightLimits,
        )
        val unknownResult = mutatingTimeoutPipeline.executeChecked(
            writeRequest("req-mutating-timeout", "ok", clock.nowMillis()),
            OpenGuard,
        ) { RequestPipeline.TransitionOutcome.APPLIED }
        assertTrue(unknownResult is PipelineResult.OutcomeUnknown)

        val readTimeoutResult = mutatingTimeoutPipeline.executeChecked(
            readRequest("req-read-timeout", clock.nowMillis()),
            OpenGuard,
        ) { RequestPipeline.TransitionOutcome.APPLIED }
        assertTrue(readTimeoutResult is PipelineResult.Fail)
        val fail = readTimeoutResult as PipelineResult.Fail
        assertEquals(ErrorCode.TIMEOUT, fail.errorCode)
        assertEquals(504, fail.error?.httpStatus)
        assertEquals(ExecutionState.FAILED, fail.error?.executionState)
    }

    @Test
    fun `cancellation during dispatch is never mapped to TIMEOUT or FAILED`() = runTest {
        val clock = TestClock(1_000_000L)
        val enteredDispatch = CompletableDeferred<Unit>()
        val store = com.inscopexlabs.gitana.gitbridge.core.ports.InMemoryRequestStore()
        val pipeline = RequestPipeline(
            policyEngine = object : PolicyEngine {
                override suspend fun evaluate(request: RequestEnvelope, canonicalPath: String?) =
                    PolicyDecision(allowed = true, requiresApproval = false, reason = "ok")
            },
            approvalGate = object : ApprovalGate {
                override suspend fun requestApproval(request: RequestEnvelope, reason: String) = ApprovalResult.APPROVED
            },
            githubAdapter = object : GitHubAdapter {
                override suspend fun dispatch(request: RequestEnvelope, canonicalPath: String?): ToolResult {
                    enteredDispatch.complete(Unit)
                    CompletableDeferred<ToolResult>().await()
                    return ToolResult.FileContent("README.md", "main", "sha", "ok")
                }
            },
            auditSink = object : AuditSink {
                override suspend fun record(request: RequestEnvelope, result: ToolResult) = Unit
            },
            writeCoordinator = InMemoryWriteCoordinator(),
            clock = clock,
        )

        // 1. Direct pipeline cancellation during execution propagates CancellationException cleanly (never Fail/TIMEOUT).
        var pipelineResult: PipelineResult? = null
        var pipelineCancel: CancellationException? = null
        val pipelineJob = launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                pipelineResult = pipeline.executeChecked(readRequest("req-pipe-cancel", clock.nowMillis()), OpenGuard) {
                    RequestPipeline.TransitionOutcome.APPLIED
                }
            } catch (e: CancellationException) {
                pipelineCancel = e
                throw e
            }
        }
        enteredDispatch.await()
        pipelineJob.cancel()
        pipelineJob.join()
        assertNotNull(pipelineCancel)
        assertNull(pipelineResult)

        // 2. Service-level cancellation during dispatch rethrows CancellationException and never records TIMEOUT.
        val serviceDispatchEntered = CompletableDeferred<Unit>()
        val servicePipeline = RequestPipeline(
            policyEngine = object : PolicyEngine {
                override suspend fun evaluate(request: RequestEnvelope, canonicalPath: String?) =
                    PolicyDecision(allowed = true, requiresApproval = false, reason = "ok")
            },
            approvalGate = object : ApprovalGate {
                override suspend fun requestApproval(request: RequestEnvelope, reason: String) = ApprovalResult.APPROVED
            },
            githubAdapter = object : GitHubAdapter {
                override suspend fun dispatch(request: RequestEnvelope, canonicalPath: String?): ToolResult {
                    serviceDispatchEntered.complete(Unit)
                    CompletableDeferred<ToolResult>().await()
                    return ToolResult.FileContent("README.md", "main", "sha", "ok")
                }
            },
            auditSink = object : AuditSink {
                override suspend fun record(request: RequestEnvelope, result: ToolResult) = Unit
            },
            writeCoordinator = InMemoryWriteCoordinator(),
            clock = clock,
        )
        val service = BridgeService(pipeline = servicePipeline, clock = clock, requestStore = store)

        var caughtCancel: CancellationException? = null
        var returned = false
        val job = launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                service.submit(readRequest("req-cancel-not-timeout", clock.nowMillis()), OpenGuard)
                returned = true
            } catch (e: CancellationException) {
                caughtCancel = e
                throw e
            }
        }
        serviceDispatchEntered.await()
        job.cancel()
        job.join()

        assertNotNull(caughtCancel)
        assertEquals(false, returned)
        assertTrue(store.find("req-cancel-not-timeout")?.terminalError?.code != ErrorCode.TIMEOUT)
    }

    private fun readRequest(
        id: String,
        nowMillis: Long,
        lifetimeMillis: Long = 300_000L,
        transport: TransportKind = TransportKind.LOCALHOST,
    ): RequestEnvelope = RequestEnvelope(
        contractVersion = ContractVersion.CURRENT,
        requestId = id,
        issuedAtMillis = nowMillis,
        expiresAtMillis = nowMillis + lifetimeMillis,
        principal = Principal("agent", transport),
        operation = ToolOperation.READ_FILE,
        arguments = ReadFileArgs("Example-Org/Sandbox", "README.md", "main"),
    )

    private fun writeRequest(
        id: String,
        content: String,
        nowMillis: Long,
        lifetimeMillis: Long = 300_000L,
        transport: TransportKind = TransportKind.LOCALHOST,
    ): RequestEnvelope = RequestEnvelope(
        contractVersion = ContractVersion.CURRENT,
        requestId = id,
        issuedAtMillis = nowMillis,
        expiresAtMillis = nowMillis + lifetimeMillis,
        principal = Principal("agent", transport),
        operation = ToolOperation.WRITE_FILE,
        arguments = WriteFileArgs("Example-Org/Sandbox", "docs/a.txt", content, "agent/b10", "update"),
    )
}
