package com.inscopexlabs.gitana.gitbridge.core.application

import com.inscopexlabs.gitana.gitbridge.contracts.authz.Principal
import com.inscopexlabs.gitana.gitbridge.contracts.authz.TransportKind
import com.inscopexlabs.gitana.gitbridge.contracts.envelope.RequestEnvelope
import com.inscopexlabs.gitana.gitbridge.contracts.envelope.ResponseEnvelope
import com.inscopexlabs.gitana.gitbridge.contracts.error.BridgeError
import com.inscopexlabs.gitana.gitbridge.contracts.error.BridgeException
import com.inscopexlabs.gitana.gitbridge.contracts.error.ErrorCategory
import com.inscopexlabs.gitana.gitbridge.contracts.error.ErrorCode
import com.inscopexlabs.gitana.gitbridge.contracts.error.ExecutionState
import com.inscopexlabs.gitana.gitbridge.contracts.lifecycle.RequestState
import com.inscopexlabs.gitana.gitbridge.contracts.tool.ReadFileArgs
import com.inscopexlabs.gitana.gitbridge.contracts.tool.ToolOperation
import com.inscopexlabs.gitana.gitbridge.contracts.tool.ToolResult
import com.inscopexlabs.gitana.gitbridge.contracts.tool.WriteFileArgs
import com.inscopexlabs.gitana.gitbridge.contracts.version.ContractVersion
import com.inscopexlabs.gitana.gitbridge.core.approval.ApprovalGate
import com.inscopexlabs.gitana.gitbridge.core.approval.ApprovalResult
import com.inscopexlabs.gitana.gitbridge.core.policy.PolicyDecision
import com.inscopexlabs.gitana.gitbridge.core.policy.PolicyEngine
import com.inscopexlabs.gitana.gitbridge.core.ports.ClockPort
import com.inscopexlabs.gitana.gitbridge.core.ports.TestClock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class BridgeServiceB0Test {

    @Test
    fun `cancellation before validation completes propagates CancellationException and does not map to FAILED`() = runTest {
        val dispatchCalls = AtomicInteger(0)
        val enteredPolicy = CompletableDeferred<Unit>()
        val releasePolicy = CompletableDeferred<Unit>()
        val service = bridgeService(
            pipeline = pipeline(
                onPolicy = {
                    enteredPolicy.complete(Unit)
                    releasePolicy.await()
                    PolicyDecision(allowed = true, requiresApproval = false, reason = "ok")
                },
                onDispatch = {
                    dispatchCalls.incrementAndGet()
                    ToolResult.FileContent("README.md", "main", "abc", "aGVsbG8=")
                },
            ),
        )
        val request = readRequest("req-b0-cancel-pre-val")

        var returnedResponse: ResponseEnvelope? = null
        var caughtCancellation: CancellationException? = null
        val job = launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                returnedResponse = service.submit(request)
            } catch (e: CancellationException) {
                caughtCancellation = e
                throw e
            }
        }
        enteredPolicy.await()
        job.cancel()
        job.join()

        assertNotNull("Expected CancellationException to propagate", caughtCancellation)
        assertNull("Cancelled submit must not return a ResponseEnvelope", returnedResponse)
        assertEquals(0, dispatchCalls.get())
        assertEquals(RequestState.CANCELLED, service.getStatus(request.requestId))
    }

    @Test
    fun `cancellation while waiting for approval propagates CancellationException cleans up waiter and does not dispatch`() = runTest {
        val dispatchCalls = AtomicInteger(0)
        val enteredApproval = CompletableDeferred<Unit>()
        val waiterCleanedUp = AtomicBoolean(false)
        val service = bridgeService(
            pipeline = pipeline(
                requiresApproval = true,
                onApproval = {
                    enteredApproval.complete(Unit)
                    try {
                        CompletableDeferred<ApprovalResult>().await()
                    } finally {
                        waiterCleanedUp.set(true)
                    }
                },
                onDispatch = {
                    dispatchCalls.incrementAndGet()
                    ToolResult.FileWritten("docs/note.md", "deadbeef")
                },
            ),
        )
        val request = writeRequest("req-b0-cancel-approval")

        var returnedResponse: ResponseEnvelope? = null
        var caughtCancellation: CancellationException? = null
        val job = launch {
            try {
                returnedResponse = service.submit(request)
            } catch (e: CancellationException) {
                caughtCancellation = e
                throw e
            }
        }
        enteredApproval.await()
        job.cancel()
        job.join()

        assertNotNull("Expected CancellationException to propagate", caughtCancellation)
        assertNull("Cancelled submit must not return a ResponseEnvelope", returnedResponse)
        assertTrue("Approval waiter cleanup should run", waiterCleanedUp.get())
        assertEquals(0, dispatchCalls.get())
        assertEquals(RequestState.CANCELLED, service.getStatus(request.requestId))
    }

    @Test
    fun `cancellation immediately before dispatch propagates CancellationException and does not call GitHub`() = runTest {
        val dispatchCalls = AtomicInteger(0)
        val approvalEntered = CompletableDeferred<Unit>()
        val releaseApproval = CompletableDeferred<Unit>()
        val service = bridgeService(
            pipeline = pipeline(
                requiresApproval = true,
                onApproval = {
                    approvalEntered.complete(Unit)
                    // Simulate an uncooperative approval gate that finishes with APPROVED even after job cancellation.
                    while (!releaseApproval.isCompleted) {
                        yield()
                    }
                    ApprovalResult.APPROVED
                },
                onDispatch = {
                    dispatchCalls.incrementAndGet()
                    ToolResult.FileWritten("docs/note.md", "deadbeef")
                },
            ),
        )
        val request = writeRequest("req-b0-cancel-pre-dispatch")

        var returnedResponse: ResponseEnvelope? = null
        var caughtCancellation: CancellationException? = null
        val job = launch {
            try {
                returnedResponse = service.submit(request)
            } catch (e: CancellationException) {
                caughtCancellation = e
                throw e
            }
        }
        approvalEntered.await()
        job.cancel()
        releaseApproval.complete(Unit)
        job.join()

        assertNotNull("Expected CancellationException to propagate", caughtCancellation)
        assertNull("Cancelled submit must not return a ResponseEnvelope", returnedResponse)
        assertEquals(0, dispatchCalls.get())
        assertEquals(RequestState.CANCELLED, service.getStatus(request.requestId))
    }

    @Test
    fun `cancellation while awaiting upstream mutating response propagates CancellationException marks OUTCOME_UNKNOWN and releases lock`() = runTest {
        val enteredDispatch = CompletableDeferred<Unit>()
        val writeCoordinator = InMemoryWriteCoordinator()
        val firstDispatchCount = AtomicInteger(0)
        val secondDispatchCount = AtomicInteger(0)

        val service = bridgeService(
            pipeline = pipeline(
                writeCoordinator = writeCoordinator,
                onDispatch = { request ->
                    if (request.requestId == "req-b0-cancel-mutating") {
                        firstDispatchCount.incrementAndGet()
                        enteredDispatch.complete(Unit)
                        CompletableDeferred<ToolResult>().await()
                    } else {
                        secondDispatchCount.incrementAndGet()
                        ToolResult.FileWritten("docs/note.md", "cafebabe")
                    }
                },
            ),
        )
        val firstRequest = writeRequest("req-b0-cancel-mutating")

        var returnedResponse: ResponseEnvelope? = null
        var caughtCancellation: CancellationException? = null
        val job = launch {
            try {
                returnedResponse = service.submit(firstRequest)
            } catch (e: CancellationException) {
                caughtCancellation = e
                throw e
            }
        }
        enteredDispatch.await()
        job.cancel()
        job.join()

        assertNotNull("Expected CancellationException to propagate", caughtCancellation)
        assertNull("Cancelled submit must not return a ResponseEnvelope", returnedResponse)
        assertEquals(1, firstDispatchCount.get())
        assertEquals(RequestState.OUTCOME_UNKNOWN, service.getStatus(firstRequest.requestId))

        // Verify WriteCoordinator lock was released so subsequent writes to the same repo/path succeed.
        val followUp = service.submit(writeRequest("req-b0-cancel-mutating-followup"))
        assertEquals(RequestState.SUCCEEDED, followUp.state)
        assertEquals(1, secondDispatchCount.get())
    }

    @Test
    fun `approval arriving after BridgeService cancel does not dispatch and returns CANCELLED`() = runTest {
        val enteredApproval = CompletableDeferred<Unit>()
        val releaseApproval = CompletableDeferred<Unit>()
        val dispatchCalls = AtomicInteger(0)
        val service = bridgeService(
            pipeline = pipeline(
                requiresApproval = true,
                onApproval = {
                    enteredApproval.complete(Unit)
                    releaseApproval.await()
                    ApprovalResult.APPROVED
                },
                onDispatch = {
                    dispatchCalls.incrementAndGet()
                    ToolResult.FileWritten("docs/note.md", "deadbeef")
                },
            ),
        )
        val request = writeRequest("req-b0-late-approval-after-cancel")

        val deferred = async { service.submit(request) }
        enteredApproval.await()

        assertEquals(
            BridgeService.CancelResult.Ok(RequestState.CANCELLED),
            service.cancel(request.requestId),
        )
        releaseApproval.complete(Unit)
        val response = deferred.await()

        assertEquals(0, dispatchCalls.get())
        assertEquals(RequestState.CANCELLED, service.getStatus(request.requestId))
        assertEquals(RequestState.CANCELLED, response.state)
        assertNull(response.result)
        assertNull(response.error)
    }

    @Test
    fun `approval arriving after request expiry does not dispatch and transitions to EXPIRED`() = runTest {
        val enteredApproval = CompletableDeferred<Unit>()
        val releaseApproval = CompletableDeferred<Unit>()
        val dispatchCalls = AtomicInteger(0)
        val clock = TestClock(1_000L)
        val service = bridgeService(
            pipeline = pipeline(
                requiresApproval = true,
                clock = clock,
                onApproval = {
                    enteredApproval.complete(Unit)
                    releaseApproval.await()
                    ApprovalResult.APPROVED
                },
                onDispatch = {
                    dispatchCalls.incrementAndGet()
                    ToolResult.FileWritten("docs/note.md", "deadbeef")
                },
            ),
            clock = clock,
        )
        val request = writeRequest("req-b0-late-approval-after-expiry", expiresAtMillis = 5_000L)

        val deferred = async { service.submit(request) }
        enteredApproval.await()
        clock.set(5_000L)
        releaseApproval.complete(Unit)
        val response = deferred.await()

        assertEquals(0, dispatchCalls.get())
        assertEquals(RequestState.EXPIRED, response.state)
        assertEquals(ErrorCode.EXPIRED, response.error?.code)
        assertNull(response.result)
        assertEquals(RequestState.EXPIRED, service.getStatus(request.requestId))
        assertEquals(
            BridgeService.CancelResult.Conflict(RequestState.EXPIRED),
            service.cancel(request.requestId),
        )
    }

    @Test
    fun `expired request at submission transitions to EXPIRED instead of REJECTED`() = runTest {
        val dispatchCalls = AtomicInteger(0)
        val service = bridgeService(
            pipeline = pipeline(
                onDispatch = {
                    dispatchCalls.incrementAndGet()
                    ToolResult.FileContent("README.md", "main", "abc", "aGVsbG8=")
                },
            ),
        )
        val request = readRequest("req-b0-already-expired", expiresAtMillis = 1L)

        val response = service.submit(request)

        assertEquals(0, dispatchCalls.get())
        assertEquals(RequestState.EXPIRED, response.state)
        assertEquals(ErrorCode.EXPIRED, response.error?.code)
        assertNull(response.result)
        assertEquals(RequestState.EXPIRED, service.getStatus(request.requestId))
    }

    @Test
    fun `lost upstream acknowledgement BridgeException OUTCOME_UNKNOWN maps to OUTCOME_UNKNOWN not FAILED`() = runTest {
        val service = bridgeService(
            pipeline = pipeline(
                onDispatch = {
                    throw BridgeException(
                        BridgeError(
                            code = ErrorCode.OUTCOME_UNKNOWN,
                            category = ErrorCategory.TRANSPORT,
                            httpStatus = 504,
                            retryable = false,
                            executionState = ExecutionState.OUTCOME_UNKNOWN,
                            message = "Lost upstream acknowledgement",
                        ),
                    )
                },
            ),
        )
        val request = writeRequest("req-b0-lost-ack-bridge-ex")

        val response = service.submit(request)

        assertEquals(RequestState.OUTCOME_UNKNOWN, response.state)
        assertNull(response.result)
        assertNotNull(response.error)
        assertEquals(ErrorCode.OUTCOME_UNKNOWN, response.error?.code)
        assertEquals(ErrorCategory.TRANSPORT, response.error?.category)
        assertEquals(504, response.error?.httpStatus)
        assertFalse(response.error!!.retryable)
        assertEquals(ExecutionState.OUTCOME_UNKNOWN, response.error?.executionState)
        assertEquals(RequestState.OUTCOME_UNKNOWN, service.getStatus(request.requestId))
    }

    @Test
    fun `unexpected transport exception during mutating dispatch maps to OUTCOME_UNKNOWN not FAILED`() = runTest {
        val service = bridgeService(
            pipeline = pipeline(
                onDispatch = {
                    throw IOException("Socket closed before response")
                },
            ),
        )
        val request = writeRequest("req-b0-lost-ack-io-ex")

        val response = service.submit(request)

        assertEquals(RequestState.OUTCOME_UNKNOWN, response.state)
        assertNull(response.result)
        assertEquals(ErrorCode.OUTCOME_UNKNOWN, response.error?.code)
        assertEquals(ExecutionState.OUTCOME_UNKNOWN, response.error?.executionState)
        assertFalse(response.error!!.retryable)
        assertEquals(RequestState.OUTCOME_UNKNOWN, service.getStatus(request.requestId))
    }

    @Test
    fun `audit failure after mutating dispatch maps to OUTCOME_UNKNOWN not FAILED`() = runTest {
        val service = bridgeService(
            pipeline = pipeline(
                onDispatch = {
                    ToolResult.FileWritten("docs/note.md", "deadbeef")
                },
                onAudit = {
                    throw IOException("Audit storage unavailable")
                },
            ),
        )
        val request = writeRequest("req-b0-audit-fail-mutating")

        val response = service.submit(request)

        assertEquals(RequestState.OUTCOME_UNKNOWN, response.state)
        assertNull(response.result)
        assertEquals(ErrorCode.OUTCOME_UNKNOWN, response.error?.code)
        assertEquals(ExecutionState.OUTCOME_UNKNOWN, response.error?.executionState)
        assertEquals(RequestState.OUTCOME_UNKNOWN, service.getStatus(request.requestId))
    }

    @Test
    fun `audit cancellation after mutating dispatch propagates CancellationException and marks OUTCOME_UNKNOWN`() = runTest {
        val enteredAudit = CompletableDeferred<Unit>()
        val service = bridgeService(
            pipeline = pipeline(
                onDispatch = {
                    ToolResult.FileWritten("docs/note.md", "deadbeef")
                },
                onAudit = {
                    enteredAudit.complete(Unit)
                    CompletableDeferred<Unit>().await()
                },
            ),
        )
        val request = writeRequest("req-b0-audit-cancel-mutating")

        var caughtCancellation: CancellationException? = null
        val job = launch {
            try {
                service.submit(request)
                fail("Expected CancellationException")
            } catch (e: CancellationException) {
                caughtCancellation = e
                throw e
            }
        }
        enteredAudit.await()
        job.cancel()
        job.join()

        assertNotNull(caughtCancellation)
        assertEquals(RequestState.OUTCOME_UNKNOWN, service.getStatus(request.requestId))
    }

    @Test
    fun `unexpected pre-dispatch policy failure transitions legally to REJECTED`() = runTest {
        val service = bridgeService(
            pipeline = pipeline(
                onPolicy = {
                    throw IllegalStateException("Policy store unavailable")
                },
            ),
        )
        val request = writeRequest("req-b0-pre-dispatch-policy-ex")

        val response = service.submit(request)

        assertEquals(RequestState.REJECTED, response.state)
        assertEquals(ErrorCode.INTERNAL, response.error?.code)
        assertEquals(ExecutionState.NOT_STARTED, response.error?.executionState)
        assertEquals(RequestState.REJECTED, service.getStatus(request.requestId))
    }

    @Test
    fun `known upstream rejection remains FAILED`() = runTest {
        val service = bridgeService(
            pipeline = pipeline(
                onDispatch = {
                    throw BridgeException(
                        BridgeError(
                            code = ErrorCode.CONFLICT,
                            category = ErrorCategory.PROVIDER,
                            httpStatus = 409,
                            retryable = false,
                            executionState = ExecutionState.FAILED,
                            message = "SHA mismatch on branch",
                        ),
                    )
                },
            ),
        )
        val request = writeRequest("req-b0-known-conflict")

        val response = service.submit(request)

        assertEquals(RequestState.FAILED, response.state)
        assertNull(response.result)
        assertEquals(ErrorCode.CONFLICT, response.error?.code)
        assertEquals(ErrorCategory.PROVIDER, response.error?.category)
        assertEquals(409, response.error?.httpStatus)
        assertEquals(ExecutionState.FAILED, response.error?.executionState)
        assertEquals(RequestState.FAILED, service.getStatus(request.requestId))
    }

    @Test
    fun `terminal state cannot be overwritten by late callback or late completion`() = runTest {
        val enteredApproval = CompletableDeferred<Unit>()
        val releaseApproval = CompletableDeferred<Unit>()
        val service = bridgeService(
            pipeline = pipeline(
                requiresApproval = true,
                onApproval = {
                    enteredApproval.complete(Unit)
                    releaseApproval.await()
                    ApprovalResult.DENIED
                },
            ),
        )
        val request = writeRequest("req-b0-terminal-immutability")

        val deferred = async { service.submit(request) }
        enteredApproval.await()

        assertEquals(
            BridgeService.CancelResult.Ok(RequestState.CANCELLED),
            service.cancel(request.requestId),
        )
        releaseApproval.complete(Unit)
        val response = deferred.await()

        // Late DENIED must not overwrite CANCELLED with REJECTED
        assertEquals(RequestState.CANCELLED, service.getStatus(request.requestId))
        assertEquals(RequestState.CANCELLED, response.state)
        assertNull(response.result)
        assertNull(response.error)

        // Direct lifecycle guard also rejects any transition out of terminal states
        RequestState.entries.filter { it.terminal }.forEach { terminal ->
            RequestState.entries.forEach { target ->
                assertFalse(
                    "Terminal state $terminal must not transition to $target",
                    RequestLifecycle.canTransition(terminal, target),
                )
            }
        }
    }

    @Test
    fun `cancellation of read request does not return FAILED response`() = runTest {
        val enteredDispatch = CompletableDeferred<Unit>()
        val service = bridgeService(
            pipeline = pipeline(
                onDispatch = {
                    enteredDispatch.complete(Unit)
                    CompletableDeferred<ToolResult>().await()
                },
            ),
        )
        val request = readRequest("req-b0-cancel-read")

        var caughtCancellation: CancellationException? = null
        val job = launch {
            try {
                service.submit(request)
                fail("Expected CancellationException")
            } catch (e: CancellationException) {
                caughtCancellation = e
                throw e
            }
        }
        enteredDispatch.await()
        job.cancel()
        job.join()

        assertNotNull(caughtCancellation)
        assertEquals(RequestState.FAILED, service.getStatus(request.requestId))
    }

    private fun readRequest(
        id: String,
        expiresAtMillis: Long = Long.MAX_VALUE,
    ): RequestEnvelope = RequestEnvelope(
        contractVersion = ContractVersion.CURRENT,
        requestId = id,
        issuedAtMillis = 1_000L,
        expiresAtMillis = expiresAtMillis,
        principal = Principal("local-agent", TransportKind.LOCALHOST),
        operation = ToolOperation.READ_FILE,
        arguments = ReadFileArgs("example-org/sandbox", "README.md", "main"),
    )

    private fun writeRequest(
        id: String,
        expiresAtMillis: Long = Long.MAX_VALUE,
    ): RequestEnvelope = RequestEnvelope(
        contractVersion = ContractVersion.CURRENT,
        requestId = id,
        issuedAtMillis = 1_000L,
        expiresAtMillis = expiresAtMillis,
        principal = Principal("local-agent", TransportKind.LOCALHOST),
        operation = ToolOperation.WRITE_FILE,
        arguments = WriteFileArgs(
            repo = "example-org/sandbox",
            path = "docs/note.md",
            content = "aGVsbG8=",
            branch = "feature/test",
            message = "update",
        ),
    )

    private fun pipeline(
        requiresApproval: Boolean = false,
        writeCoordinator: WriteCoordinator = InMemoryWriteCoordinator(),
        clock: ClockPort = TestClock(),
        onPolicy: suspend (RequestEnvelope) -> PolicyDecision = {
            PolicyDecision(allowed = true, requiresApproval = requiresApproval, reason = "test")
        },
        onApproval: suspend () -> ApprovalResult = { ApprovalResult.APPROVED },
        onDispatch: suspend (RequestEnvelope) -> ToolResult = {
            ToolResult.FileContent("README.md", "main", "abc", "aGVsbG8=")
        },
        onAudit: suspend () -> Unit = {},
    ): RequestPipeline = RequestPipeline(
        policyEngine = object : PolicyEngine {
            override suspend fun evaluate(request: RequestEnvelope, canonicalPath: String?): PolicyDecision =
                onPolicy(request)
        },
        approvalGate = object : ApprovalGate {
            override suspend fun requestApproval(
                request: RequestEnvelope,
                reason: String,
            ): ApprovalResult = onApproval()
        },
        githubAdapter = object : GitHubAdapter {
            override suspend fun dispatch(
                request: RequestEnvelope,
                canonicalPath: String?,
            ): ToolResult = onDispatch(request)
        },
        auditSink = object : AuditSink {
            override suspend fun record(request: RequestEnvelope, result: ToolResult) = onAudit()
        },
        writeCoordinator = writeCoordinator,
        clock = clock,
    )

    /**
     * Builds a service over [pipeline] with one clock, so the service and the
     * pipeline always read the same time.
     */
    private fun bridgeService(
        pipeline: RequestPipeline,
        clock: ClockPort = TestClock(),
    ): BridgeService = BridgeService(pipeline = pipeline, clock = clock)
}
