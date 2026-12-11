package com.inscopexlabs.gitana.gitbridge.core.application

import com.inscopexlabs.gitana.gitbridge.contracts.audit.AuditEvent
import com.inscopexlabs.gitana.gitbridge.contracts.authz.Principal
import com.inscopexlabs.gitana.gitbridge.contracts.authz.TransportKind
import com.inscopexlabs.gitana.gitbridge.contracts.envelope.RequestEnvelope
import com.inscopexlabs.gitana.gitbridge.contracts.error.ErrorCode
import com.inscopexlabs.gitana.gitbridge.contracts.lifecycle.RequestState
import com.inscopexlabs.gitana.gitbridge.contracts.tool.ToolOperation
import com.inscopexlabs.gitana.gitbridge.contracts.tool.ToolResult
import com.inscopexlabs.gitana.gitbridge.contracts.tool.WriteFileArgs
import com.inscopexlabs.gitana.gitbridge.contracts.version.ContractVersion
import com.inscopexlabs.gitana.gitbridge.core.approval.ApprovalGate
import com.inscopexlabs.gitana.gitbridge.core.approval.ApprovalResult
import com.inscopexlabs.gitana.gitbridge.core.audit.AuditEmitter
import com.inscopexlabs.gitana.gitbridge.core.audit.PipelineAuditSink
import com.inscopexlabs.gitana.gitbridge.core.audit.ValidatingAuditSink
import com.inscopexlabs.gitana.gitbridge.core.policy.PolicyDecision
import com.inscopexlabs.gitana.gitbridge.core.policy.PolicyEngine
import com.inscopexlabs.gitana.gitbridge.core.ports.AuditSinkPort
import com.inscopexlabs.gitana.gitbridge.core.ports.TestClock
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

/** Plan task F2: [BridgeService] writes one audit event per request outcome, and only one. */
@OptIn(ExperimentalCoroutinesApi::class)
class BridgeServiceAuditF2Test {

    private val clock = TestClock()
    private val sha = "0123456789abcdef0123456789abcdef01234567"
    private val secret = "SECRET_FILE_CONTENT_F2"

    private class Collector : AuditSinkPort {
        val events = mutableListOf<AuditEvent>()
        override suspend fun record(event: AuditEvent) {
            events += event
        }
    }

    private fun request(id: String) = RequestEnvelope(
        contractVersion = ContractVersion.CURRENT,
        requestId = id,
        issuedAtMillis = clock.nowMillis(),
        expiresAtMillis = clock.nowMillis() + 600_000L,
        principal = Principal("local-agent", TransportKind.LOCALHOST),
        operation = ToolOperation.WRITE_FILE,
        arguments = WriteFileArgs("example-org/sandbox", "docs/hello.md", secret, "task/t1", "msg"),
    )

    private val guard = object : RequestGuard {
        override val owner: String = "owner-f2"
        override fun check(request: RequestEnvelope, canonicalPath: String?): GuardDecision = GuardDecision.Permit()
        override fun admit(request: RequestEnvelope): GuardDecision = GuardDecision.Permit()
        override fun filter(result: ToolResult): ToolResult = result
    }

    private fun service(
        sink: Collector,
        allowed: Boolean = true,
        approval: suspend () -> ApprovalResult = { ApprovalResult.APPROVED },
        requiresApproval: Boolean = false,
        scope: CoroutineScope? = null,
        onDispatch: suspend (RequestEnvelope) -> ToolResult = { ToolResult.FileWritten("docs/hello.md", sha) },
    ): BridgeService {
        val emitter = AuditEmitter(ValidatingAuditSink(sink), clock)
        return BridgeService(
        pipeline = RequestPipeline(
            policyEngine = object : PolicyEngine {
                override suspend fun evaluate(request: RequestEnvelope, canonicalPath: String?) =
                    if (allowed) {
                        PolicyDecision(allowed = true, requiresApproval = requiresApproval, reason = "test")
                    } else {
                        PolicyDecision(allowed = false, reason = "denied", errorCode = ErrorCode.POLICY_DENIED)
                    }
            },
            approvalGate = object : ApprovalGate {
                override suspend fun requestApproval(request: RequestEnvelope, reason: String) = approval()
            },
            githubAdapter = object : GitHubAdapter {
                override suspend fun dispatch(request: RequestEnvelope, canonicalPath: String?) = onDispatch(request)
            },
            auditSink = PipelineAuditSink(emitter),
            writeCoordinator = InMemoryWriteCoordinator(),
            clock = clock,
        ),
        clock = clock,
        scope = scope,
        audit = emitter,
        )
    }

    @Test
    fun `a successful request writes exactly one event, and a replay writes none`() = runTest(UnconfinedTestDispatcher()) {
        val sink = Collector()
        val service = service(sink)
        val original = request("req-f2-success-1")

        assertEquals(RequestState.SUCCEEDED, service.submit(original, guard).state)
        assertEquals(RequestState.SUCCEEDED, service.submit(original, guard).state)

        val event = sink.events.single()
        assertEquals("succeeded", event.outcome)
        assertEquals(sha, event.commitSha)
        assertEquals("docs/hello.md", event.path)
        assertFalse(event.toString().contains(secret))
    }

    @Test
    fun `a write to a credential-shaped path succeeds and is still recorded`() = runTest(UnconfinedTestDispatcher()) {
        val sink = Collector()
        val path = "docs/cap_" + "A1b2C3d4E5f6G7h8I9j0K1" + ".md"
        val original = request("req-f2-shape-1")
            .copy(arguments = WriteFileArgs("example-org/sandbox", path, secret, "task/t1", "msg"))

        val response = service(sink).submit(original, guard)

        assertEquals(RequestState.SUCCEEDED, response.state)
        val event = sink.events.single()
        assertEquals("succeeded", event.outcome)
        assertEquals(null, event.path)
    }

    @Test
    fun `a request refused by policy is recorded as denied`() = runTest(UnconfinedTestDispatcher()) {
        val sink = Collector()
        val response = service(sink, allowed = false).submit(request("req-f2-denied-1"), guard)

        assertEquals(RequestState.REJECTED, response.state)
        val event = sink.events.single()
        assertEquals("denied", event.decision)
        assertEquals("rejected", event.outcome)
    }

    @Test
    fun `a write whose acknowledgement is lost is recorded as outcome unknown`() = runTest(UnconfinedTestDispatcher()) {
        val sink = Collector()
        val response = service(sink, onDispatch = { throw IOException("lost acknowledgement") })
            .submit(request("req-f2-unknown-1"), guard)

        assertEquals(RequestState.OUTCOME_UNKNOWN, response.state)
        assertEquals("outcome_unknown", sink.events.single().outcome)
    }

    @Test
    fun `a request cancelled while awaiting approval is recorded once as cancelled`() = runTest(UnconfinedTestDispatcher()) {
        val sink = Collector()
        val gate = CompletableDeferred<ApprovalResult>()
        val scope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler))
        try {
            val service = service(sink, requiresApproval = true, approval = { gate.await() }, scope = scope)
            val accepted = service.accept(request("req-f2-cancel-1"), guard)
            assertTrue(accepted is BridgeService.Acceptance.Accepted)
            assertTrue(service.isAwaitingApproval("req-f2-cancel-1"))
            assertEquals(0, sink.events.size)

            service.cancel("req-f2-cancel-1")

            val event = sink.events.single()
            assertEquals("cancelled", event.decision)
            assertEquals("cancelled", event.outcome)
            assertEquals("local-agent", event.principalId)
        } finally {
            scope.cancel()
        }
    }
}
