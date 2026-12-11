package com.inscopexlabs.gitana.gitbridge.core.application

import com.inscopexlabs.gitana.gitbridge.contracts.audit.AuditEvent
import com.inscopexlabs.gitana.gitbridge.contracts.authz.Principal
import com.inscopexlabs.gitana.gitbridge.contracts.authz.TransportKind
import com.inscopexlabs.gitana.gitbridge.contracts.envelope.RequestEnvelope
import com.inscopexlabs.gitana.gitbridge.contracts.error.ErrorCode
import com.inscopexlabs.gitana.gitbridge.contracts.error.ExecutionState
import com.inscopexlabs.gitana.gitbridge.contracts.tool.ToolOperation
import com.inscopexlabs.gitana.gitbridge.contracts.tool.ToolResult
import com.inscopexlabs.gitana.gitbridge.contracts.tool.WriteFileArgs
import com.inscopexlabs.gitana.gitbridge.contracts.version.ContractVersion
import com.inscopexlabs.gitana.gitbridge.core.application.RequestPipeline.PipelineResult
import com.inscopexlabs.gitana.gitbridge.core.approval.ApprovalGate
import com.inscopexlabs.gitana.gitbridge.core.approval.ApprovalResult
import com.inscopexlabs.gitana.gitbridge.core.audit.AuditEmitter
import com.inscopexlabs.gitana.gitbridge.core.audit.PipelineAuditSink
import com.inscopexlabs.gitana.gitbridge.core.audit.ValidatingAuditSink
import com.inscopexlabs.gitana.gitbridge.core.policy.PolicyDecision
import com.inscopexlabs.gitana.gitbridge.core.policy.PolicyEngine
import com.inscopexlabs.gitana.gitbridge.core.ports.AuditSinkPort
import com.inscopexlabs.gitana.gitbridge.core.ports.TestClock
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Plan task F2: the pipeline's own audit semantics. A failed audit write after a mutating dispatch
 * is an unknown outcome and is never replayed. A mutating request is refused before dispatch when
 * audit storage is known to be unavailable.
 */
class RequestPipelineAuditF2Test {

    private val clock = TestClock()
    private val sha = "0123456789abcdef0123456789abcdef01234567"

    private class Sink(var writeFails: Boolean = false, var probeFails: Boolean = false) : AuditSinkPort {
        val events = mutableListOf<AuditEvent>()
        override suspend fun record(event: AuditEvent) {
            if (writeFails) throw IllegalStateException("disk full")
            events += event
        }
        override suspend fun probe() {
            if (probeFails) throw IllegalStateException("closed")
        }
    }

    private fun request(operation: ToolOperation = ToolOperation.WRITE_FILE) = RequestEnvelope(
        contractVersion = ContractVersion.CURRENT,
        requestId = "req-f2-pipeline-1",
        issuedAtMillis = clock.nowMillis(),
        expiresAtMillis = clock.nowMillis() + 600_000L,
        principal = Principal("local-agent", TransportKind.LOCALHOST),
        operation = operation,
        arguments = WriteFileArgs("example-org/sandbox", "docs/hello.md", "body", "task/t1", "msg"),
    )

    private class Dispatches {
        var count = 0
    }

    private fun pipeline(sink: Sink, dispatches: Dispatches) = RequestPipeline(
        policyEngine = object : PolicyEngine {
            override suspend fun evaluate(request: RequestEnvelope, canonicalPath: String?) =
                PolicyDecision(allowed = true, requiresApproval = false, reason = "test")
        },
        approvalGate = object : ApprovalGate {
            override suspend fun requestApproval(request: RequestEnvelope, reason: String) = ApprovalResult.APPROVED
        },
        githubAdapter = object : GitHubAdapter {
            override suspend fun dispatch(request: RequestEnvelope, canonicalPath: String?): ToolResult {
                dispatches.count++
                return ToolResult.FileWritten("docs/hello.md", sha)
            }
        },
        auditSink = PipelineAuditSink(AuditEmitter(ValidatingAuditSink(sink), clock)),
        writeCoordinator = InMemoryWriteCoordinator(),
        clock = clock,
    )

    @Test
    fun `a successful dispatch writes its event through the real sink with the canonical path`() = runTest {
        val sink = Sink()
        val dispatches = Dispatches()

        val outcome = pipeline(sink, dispatches).execute(request())

        assertTrue(outcome is PipelineResult.Success)
        assertEquals(1, dispatches.count)
        val event = sink.events.single()
        assertEquals("succeeded", event.outcome)
        assertEquals("docs/hello.md", event.path)
        assertEquals("local-agent", event.principalId)
    }

    @Test
    fun `a failed audit write after a mutating dispatch is an unknown outcome and the change is not replayed`() = runTest {
        val sink = Sink(writeFails = true)
        val dispatches = Dispatches()

        val outcome = pipeline(sink, dispatches).execute(request())

        assertTrue(outcome is PipelineResult.OutcomeUnknown)
        assertEquals(1, dispatches.count)
    }

    @Test
    fun `a mutating request is refused before dispatch while audit storage is unavailable`() = runTest {
        val sink = Sink(probeFails = true)
        val dispatches = Dispatches()

        val outcome = pipeline(sink, dispatches).execute(request())

        assertTrue(outcome is PipelineResult.Fail)
        val fail = outcome as PipelineResult.Fail
        assertEquals(ErrorCode.INTERNAL, fail.errorCode)
        assertEquals(ExecutionState.NOT_STARTED, fail.error?.executionState)
        assertEquals(0, dispatches.count)
        assertTrue(sink.events.isEmpty())
    }
}
