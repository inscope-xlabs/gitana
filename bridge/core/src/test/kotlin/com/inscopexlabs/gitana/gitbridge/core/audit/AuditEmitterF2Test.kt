package com.inscopexlabs.gitana.gitbridge.core.audit

import com.inscopexlabs.gitana.gitbridge.contracts.audit.AuditEvent
import com.inscopexlabs.gitana.gitbridge.contracts.authz.Principal
import com.inscopexlabs.gitana.gitbridge.contracts.authz.TransportKind
import com.inscopexlabs.gitana.gitbridge.contracts.envelope.RequestEnvelope
import com.inscopexlabs.gitana.gitbridge.contracts.error.BridgeError
import com.inscopexlabs.gitana.gitbridge.contracts.error.ErrorCategory
import com.inscopexlabs.gitana.gitbridge.contracts.error.ErrorCode
import com.inscopexlabs.gitana.gitbridge.contracts.error.ExecutionState
import com.inscopexlabs.gitana.gitbridge.contracts.lifecycle.RequestState
import com.inscopexlabs.gitana.gitbridge.contracts.tool.CreatePullRequestArgs
import com.inscopexlabs.gitana.gitbridge.contracts.tool.ToolOperation
import com.inscopexlabs.gitana.gitbridge.contracts.tool.ToolResult
import com.inscopexlabs.gitana.gitbridge.contracts.tool.WriteFileArgs
import com.inscopexlabs.gitana.gitbridge.contracts.version.ContractVersion
import com.inscopexlabs.gitana.gitbridge.core.application.RequestPipeline.PipelineResult
import com.inscopexlabs.gitana.gitbridge.core.ports.AuditSinkPort
import com.inscopexlabs.gitana.gitbridge.core.ports.TestClock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Plan task F2: one metadata-only event per accepted outcome, and a failed audit never changes the outcome. */
class AuditEmitterF2Test {

    private val sha = "0123456789abcdef0123456789abcdef01234567"
    private val secret = "SECRET_FILE_CONTENT_F2"
    private val clock = TestClock()

    private class Collector : AuditSinkPort {
        val events = mutableListOf<AuditEvent>()
        override suspend fun record(event: AuditEvent) {
            events += event
        }
    }

    private fun emitter(collector: Collector) = AuditEmitter(ValidatingAuditSink(collector), clock)

    private fun write(requestId: String = "req-f2-write-1") = RequestEnvelope(
        contractVersion = ContractVersion.CURRENT,
        requestId = requestId,
        issuedAtMillis = clock.nowMillis(),
        expiresAtMillis = clock.nowMillis() + 60_000L,
        principal = Principal("relay-agent:f2", TransportKind.RELAY),
        operation = ToolOperation.WRITE_FILE,
        arguments = WriteFileArgs("Example-Org/Sandbox", "docs/hello.md", secret, "task/t1", "commit message"),
    )

    @Test
    fun `a successful write is recorded with its commit, status category and transport`() = runTest {
        val sink = Collector()
        emitter(sink).record(write(), PipelineResult.Success(ToolResult.FileWritten("docs/hello.md", sha)), "docs/hello.md")

        val event = sink.events.single()
        assertEquals("req-f2-write-1", event.requestId)
        assertEquals("relay-agent:f2", event.principalId)
        assertEquals(TransportKind.RELAY, event.transport)
        assertEquals("example-org/sandbox", event.repo)
        assertEquals("write_file", event.operation)
        assertEquals("task/t1", event.branch)
        assertEquals("docs/hello.md", event.path)
        assertEquals("allowed", event.decision)
        assertEquals("succeeded", event.outcome)
        assertEquals("2xx", event.upstreamStatusCategory)
        assertEquals(sha, event.commitSha)
        assertEquals(clock.nowMillis(), event.timestampMillis)
    }

    @Test
    fun `file content and the commit message never appear in the event`() = runTest {
        val sink = Collector()
        emitter(sink).record(write(), PipelineResult.Success(ToolResult.FileWritten("docs/hello.md", sha)), "docs/hello.md")

        val text = sink.events.single().toString() + AuditEventWire.toMap(sink.events.single())
        assertFalse(text.contains(secret))
        assertFalse(text.contains("commit message"))
    }

    @Test
    fun `a refusal, an expiry, a cancellation and an unknown outcome are each recorded`() = runTest {
        val sink = Collector()
        val audit = emitter(sink)
        audit.record(write("req-f2-denied-1"), PipelineResult.Reject("no", ErrorCode.POLICY_DENIED), null)
        audit.record(write("req-f2-expired-1"), PipelineResult.Expire(), null)
        audit.record(write("req-f2-cancelled-1"), PipelineResult.Cancelled(), null)
        audit.record(write("req-f2-unknown-1"), PipelineResult.OutcomeUnknown("lost ack"), null)

        assertEquals(
            listOf("denied" to "rejected", "expired" to "expired", "cancelled" to "cancelled", "allowed" to "outcome_unknown"),
            sink.events.map { it.decision to it.outcome },
        )
        assertNull(sink.events[0].upstreamStatusCategory)
        assertNull(sink.events[0].commitSha)
    }

    @Test
    fun `a provider failure records the status category and not the message`() = runTest {
        val sink = Collector()
        val error = BridgeError(
            code = ErrorCode.INTERNAL,
            category = ErrorCategory.PROVIDER,
            httpStatus = 422,
            retryable = false,
            executionState = ExecutionState.FAILED,
            message = "Validation failed: $secret",
        )
        emitter(sink).record(write(), PipelineResult.Fail("failed", ErrorCode.INTERNAL, error), null)

        val event = sink.events.single()
        assertEquals("failed", event.outcome)
        assertEquals("4xx", event.upstreamStatusCategory)
        assertFalse(event.toString().contains(secret))
    }

    @Test
    fun `a pull request number is recorded and not its title or body`() = runTest {
        val sink = Collector()
        val request = write("req-f2-pr-1").copy(
            operation = ToolOperation.CREATE_PULL_REQUEST,
            arguments = CreatePullRequestArgs("example-org/sandbox", "task/t1", "main", "Title $secret", "Body $secret"),
        )
        emitter(sink).record(request, PipelineResult.Success(ToolResult.PullRequestCreated(12, "https://example.test/pr/12")), null)

        val event = sink.events.single()
        assertEquals(12, event.pullRequestNumber)
        assertEquals("task/t1", event.branch)
        assertFalse(event.toString().contains(secret))
    }

    @Test
    fun `a repository or branch that breaks the schema is left out and the event is still written`() = runTest {
        val sink = Collector()
        val request = write("req-f2-badname-1").copy(
            arguments = WriteFileArgs("not a repo", "docs/hello.md", secret, "bad branch name", "m"),
        )
        emitter(sink).record(request, PipelineResult.Reject("no", ErrorCode.VALIDATION_FAILED), null)

        val event = sink.events.single()
        assertNull(event.repo)
        assertNull(event.branch)
        assertEquals("rejected", event.outcome)
    }

    private val capability = "cap_" + "A1b2C3d4E5f6G7h8I9j0K1"
    private val token = "ghp_" + "A1b2C3d4E5f6G7h8I9j0K1l2M3n4"

    private suspend fun record(request: RequestEnvelope, canonicalPath: String? = null): AuditEvent {
        val sink = Collector()
        val audit = emitter(sink)
        audit.recordOrThrow(request, RequestState.SUCCEEDED, ToolResult.FileWritten("x", sha), null, canonicalPath)
        assertEquals(0, audit.failureCount)
        return sink.events.single()
    }

    @Test
    fun `a word that merely contains cap_ is not a capability, so the path is kept`() = runTest {
        val path = "src/handicap_calculation_service_v2.kt"

        assertEquals(path, record(write(), path).path)
    }

    @Test
    fun `a credential-shaped path or branch is left out and the write is still recorded`() = runTest {
        val request = write().copy(
            arguments = WriteFileArgs("example-org/sandbox", "docs/$capability.md", secret, "task/$token", "m"),
        )

        val event = record(request, "docs/$capability.md")

        assertNull(event.path)
        assertNull(event.branch)
        assertEquals(sha, event.commitSha)
        assertEquals("succeeded", event.outcome)
        assertFalse(event.toString().contains(capability))
        assertFalse(event.toString().contains(token))
    }

    @Test
    fun `a credential-shaped or malformed request id is replaced by a stable digest`() = runTest {
        for (requestId in listOf(capability, token, "short")) {
            val first = record(write(requestId))
            val again = record(write(requestId))

            assertTrue(first.requestId.startsWith("redacted:"))
            assertEquals(first.requestId, again.requestId)
            assertFalse(first.requestId.contains(requestId))
        }
    }

    @Test
    fun `an unusable commit id from the provider is left out and the event is still written`() = runTest {
        val sink = Collector()
        emitter(sink).record(write(), PipelineResult.Success(ToolResult.FileWritten("docs/hello.md", "abc")), null)

        assertNull(sink.events.single().commitSha)
    }

    @Test
    fun `an event the sink cannot store is counted and never thrown`() = runTest {
        val failing = object : AuditSinkPort {
            override suspend fun record(event: AuditEvent) = throw IllegalStateException("disk full")
        }
        val audit = AuditEmitter(ValidatingAuditSink(failing), clock)

        audit.record(write(), RequestState.SUCCEEDED, ToolResult.FileWritten("docs/hello.md", sha), null, "docs/hello.md")
        audit.noteFailure()

        assertEquals(2, audit.failureCount)
    }

    @Test
    fun `a refusal made before dispatch carries no upstream status category`() = runTest {
        val sink = Collector()
        val error = BridgeError(
            code = ErrorCode.VALIDATION_FAILED,
            category = ErrorCategory.VALIDATION,
            httpStatus = 400,
            retryable = false,
            executionState = ExecutionState.NOT_STARTED,
            message = "refused",
        )
        emitter(sink).record(write(), PipelineResult.Fail("refused", ErrorCode.VALIDATION_FAILED, error), null)

        assertNull(sink.events.single().upstreamStatusCategory)
    }

    @Test
    fun `a declined approval and a timed out approval are told apart from a policy denial`() = runTest {
        val sink = Collector()
        val audit = emitter(sink)
        audit.record(write("req-f2-declined"), PipelineResult.Reject("no", ErrorCode.APPROVAL_DECLINED), null)
        audit.record(write("req-f2-timeout"), PipelineResult.Reject("late", ErrorCode.TIMEOUT), null)
        audit.record(write("req-f2-policy"), PipelineResult.Reject("no", ErrorCode.POLICY_DENIED), null)

        assertEquals(listOf("declined", "timed_out", "denied"), sink.events.map { it.decision })
    }

    @Test
    fun `recordOrThrow lets a storage failure reach the caller and counts it`() = runTest {
        val failing = object : AuditSinkPort {
            override suspend fun record(event: AuditEvent) = throw IllegalStateException("disk full")
        }
        val audit = AuditEmitter(ValidatingAuditSink(failing), clock)

        try {
            audit.recordOrThrow(write(), RequestState.SUCCEEDED, ToolResult.FileWritten("docs/hello.md", sha), null, "docs/hello.md")
            org.junit.Assert.fail("Expected the storage failure")
        } catch (expected: IllegalStateException) {
            assertEquals("disk full", expected.message)
        }
        assertEquals(1, audit.failureCount)
    }

    @Test
    fun `probe reports an unavailable sink and counts it`() = runTest {
        val failing = object : AuditSinkPort {
            override suspend fun record(event: AuditEvent) = Unit
            override suspend fun probe() = throw IllegalStateException("closed")
        }
        val audit = AuditEmitter(ValidatingAuditSink(failing), clock)

        try {
            audit.probe()
            org.junit.Assert.fail("Expected the probe to fail")
        } catch (expected: IllegalStateException) {
            assertEquals(1, audit.failureCount)
        }
    }

    @Test
    fun `coroutine cancellation propagates from record, recordOrThrow, and probe without counting as a storage failure`() = runTest {
        val cancelling = object : AuditSinkPort {
            override suspend fun record(event: AuditEvent): Unit = throw CancellationException("cancelled write")
            override suspend fun probe(): Unit = throw CancellationException("cancelled probe")
        }
        val audit = AuditEmitter(ValidatingAuditSink(cancelling), clock)

        try {
            audit.record(write(), RequestState.SUCCEEDED, ToolResult.FileWritten("docs/hello.md", sha), null, "docs/hello.md")
            org.junit.Assert.fail("Expected CancellationException to propagate")
        } catch (_: CancellationException) {
        }
        try {
            audit.recordOrThrow(write(), RequestState.SUCCEEDED, ToolResult.FileWritten("docs/hello.md", sha), null, "docs/hello.md")
            org.junit.Assert.fail("Expected CancellationException to propagate")
        } catch (_: CancellationException) {
        }
        try {
            audit.probe()
            org.junit.Assert.fail("Expected CancellationException to propagate")
        } catch (_: CancellationException) {
        }
        assertEquals(0, audit.failureCount)
    }
}
