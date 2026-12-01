package com.inscopexlabs.gitana.gitbridge.core.approval

import com.inscopexlabs.gitana.gitbridge.contracts.authz.Principal
import com.inscopexlabs.gitana.gitbridge.contracts.authz.TransportKind
import com.inscopexlabs.gitana.gitbridge.contracts.envelope.RequestEnvelope
import com.inscopexlabs.gitana.gitbridge.contracts.error.ErrorCode
import com.inscopexlabs.gitana.gitbridge.contracts.lifecycle.RequestState
import com.inscopexlabs.gitana.gitbridge.contracts.tool.ToolOperation
import com.inscopexlabs.gitana.gitbridge.contracts.tool.ToolResult
import com.inscopexlabs.gitana.gitbridge.contracts.tool.WriteFileArgs
import com.inscopexlabs.gitana.gitbridge.contracts.version.ContractVersion
import com.inscopexlabs.gitana.gitbridge.core.application.AuditSink
import com.inscopexlabs.gitana.gitbridge.core.application.BridgeService
import com.inscopexlabs.gitana.gitbridge.core.application.GitHubAdapter
import com.inscopexlabs.gitana.gitbridge.core.application.InMemoryWriteCoordinator
import com.inscopexlabs.gitana.gitbridge.core.application.RequestPipeline
import com.inscopexlabs.gitana.gitbridge.core.application.submit
import com.inscopexlabs.gitana.gitbridge.core.policy.PolicyDecision
import com.inscopexlabs.gitana.gitbridge.core.policy.PolicyEngine
import com.inscopexlabs.gitana.gitbridge.core.ports.ClockPort
import com.inscopexlabs.gitana.gitbridge.core.ports.TestClock
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

@OptIn(ExperimentalCoroutinesApi::class)
class ApprovalGateTest {

    private fun writeRequest(
        id: String = "req-gate-1",
        transport: TransportKind = TransportKind.LOCALHOST,
        expiresAtMillis: Long = Long.MAX_VALUE,
    ) = RequestEnvelope(
        contractVersion = ContractVersion.CURRENT,
        requestId = id,
        issuedAtMillis = 1_000L,
        expiresAtMillis = expiresAtMillis,
        principal = Principal("client", transport),
        operation = ToolOperation.WRITE_FILE,
        arguments = WriteFileArgs(
            repo = "acme/widgets",
            path = "docs/hello.md",
            content = "aGVsbG8=",
            branch = "feature/test",
            message = "Update",
        ),
    )

    @Test
    fun `ApprovalDeadlines enforces 300s relay and 600s local windows bounded by request and session deadlines`() {
        assertEquals(300_000L, ApprovalDeadlines.maxWindowMillis(TransportKind.RELAY))
        assertEquals(600_000L, ApprovalDeadlines.maxWindowMillis(TransportKind.LOCALHOST))

        val acceptedAt = 10_000L
        val relayBounded = ApprovalDeadlines.effectiveDeadlineMillis(
            request = writeRequest(transport = TransportKind.RELAY, expiresAtMillis = 1_000_000L),
            acceptedAtMillis = acceptedAt,
        )
        assertEquals(310_000L, relayBounded)

        val localBounded = ApprovalDeadlines.effectiveDeadlineMillis(
            request = writeRequest(transport = TransportKind.LOCALHOST, expiresAtMillis = 1_000_000L),
            acceptedAtMillis = acceptedAt,
        )
        assertEquals(610_000L, localBounded)

        val requestExpiryBounded = ApprovalDeadlines.effectiveDeadlineMillis(
            request = writeRequest(transport = TransportKind.LOCALHOST, expiresAtMillis = 250_000L),
            acceptedAtMillis = acceptedAt,
        )
        assertEquals(250_000L, requestExpiryBounded)

        val sessionBounded = ApprovalDeadlines.effectiveDeadlineMillis(
            request = writeRequest(transport = TransportKind.LOCALHOST, expiresAtMillis = 1_000_000L),
            acceptedAtMillis = acceptedAt,
            sessionExpiresAtMillis = 120_000L,
        )
        assertEquals(120_000L, sessionBounded)
    }

    @Test
    fun `RequestPipeline maps EXPIRED and DUPLICATE_CONFLICT approval results without invoking GitHub`() =
        runTest(UnconfinedTestDispatcher()) {
        val githubCalls = AtomicInteger(0)
        var nextResult = ApprovalResult.EXPIRED
        val clock = TestClock(1_000L)

        val service = BridgeService(
            pipeline = RequestPipeline(
                policyEngine = object : PolicyEngine {
                    override suspend fun evaluate(request: RequestEnvelope, canonicalPath: String?): PolicyDecision =
                        PolicyDecision(allowed = true, requiresApproval = true, reason = "Confirm")
                },
                approvalGate = object : ApprovalGate {
                    override suspend fun requestApproval(request: RequestEnvelope, reason: String): ApprovalResult =
                        nextResult
                },
                githubAdapter = object : GitHubAdapter {
                    override suspend fun dispatch(request: RequestEnvelope, canonicalPath: String?): ToolResult {
                        githubCalls.incrementAndGet()
                        return ToolResult.FileWritten("docs/hello.md", "deadbeef")
                    }
                },
                auditSink = object : AuditSink {
                    override suspend fun record(request: RequestEnvelope, result: ToolResult) = Unit
                },
                writeCoordinator = InMemoryWriteCoordinator(),
                clock = clock,
            ),
            clock = clock,
        )

        nextResult = ApprovalResult.EXPIRED
        val expiredResp = service.submit(writeRequest("req-core-expired", expiresAtMillis = 500_000L))
        assertEquals(RequestState.EXPIRED, expiredResp.state)
        assertEquals(ErrorCode.EXPIRED, expiredResp.error?.code)

        nextResult = ApprovalResult.DUPLICATE_CONFLICT
        val conflictResp = service.submit(writeRequest("req-core-conflict", expiresAtMillis = 500_000L))
        assertEquals(RequestState.REJECTED, conflictResp.state)
        assertEquals(ErrorCode.CONFLICT, conflictResp.error?.code)

        nextResult = ApprovalResult.TIMED_OUT
        val timedOutResp = service.submit(writeRequest("req-core-timeout", expiresAtMillis = 500_000L))
        assertEquals(RequestState.REJECTED, timedOutResp.state)
        assertEquals(ErrorCode.TIMEOUT, timedOutResp.error?.code)

        assertEquals(0, githubCalls.get())
    }
}
