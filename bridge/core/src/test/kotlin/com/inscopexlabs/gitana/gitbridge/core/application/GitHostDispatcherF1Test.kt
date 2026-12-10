package com.inscopexlabs.gitana.gitbridge.core.application

import com.inscopexlabs.gitana.gitbridge.contracts.authz.Principal
import com.inscopexlabs.gitana.gitbridge.contracts.authz.TransportKind
import com.inscopexlabs.gitana.gitbridge.contracts.envelope.RequestEnvelope
import com.inscopexlabs.gitana.gitbridge.contracts.error.BridgeException
import com.inscopexlabs.gitana.gitbridge.contracts.error.ErrorCode
import com.inscopexlabs.gitana.gitbridge.contracts.error.ExecutionState
import com.inscopexlabs.gitana.gitbridge.contracts.tool.CreatePullRequestArgs
import com.inscopexlabs.gitana.gitbridge.contracts.tool.DeleteFileArgs
import com.inscopexlabs.gitana.gitbridge.contracts.tool.ReadFileArgs
import com.inscopexlabs.gitana.gitbridge.contracts.tool.ToolArguments
import com.inscopexlabs.gitana.gitbridge.contracts.tool.ToolOperation
import com.inscopexlabs.gitana.gitbridge.contracts.tool.ToolResult
import com.inscopexlabs.gitana.gitbridge.contracts.tool.WriteFileArgs
import com.inscopexlabs.gitana.gitbridge.contracts.version.ContractVersion
import com.inscopexlabs.gitana.gitbridge.core.ports.GitHostPort
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException

/** Plan task F1: the join between the pipeline's dispatch step and the GitHub adapter. */
class GitHostDispatcherF1Test {

    private class RecordingHost(
        private val result: ToolResult = ToolResult.FileWritten("docs/hello.md", "sha-1"),
        private val failure: Throwable? = null,
    ) : GitHostPort {
        var received: RequestEnvelope? = null
        var receivedDeadlineMillis: Long? = null
        var calls = 0

        override suspend fun execute(request: RequestEnvelope): ToolResult {
            calls++
            received = request
            receivedDeadlineMillis = null
            failure?.let { throw it }
            return result
        }

        override suspend fun execute(request: RequestEnvelope, deadlineMillis: Long): ToolResult {
            calls++
            received = request
            receivedDeadlineMillis = deadlineMillis
            failure?.let { throw it }
            return result
        }
    }

    private fun envelope(operation: ToolOperation, arguments: ToolArguments) = RequestEnvelope(
        contractVersion = ContractVersion.CURRENT,
        requestId = "req-f1",
        issuedAtMillis = 1_000L,
        expiresAtMillis = 61_000L,
        principal = Principal("local-agent", TransportKind.LOCALHOST),
        operation = operation,
        arguments = arguments,
    )

    @Test
    fun `write_file is sent to the host with the canonical path and not the raw one`() = runTest {
        val host = RecordingHost()
        val request = envelope(
            ToolOperation.WRITE_FILE,
            WriteFileArgs("example-org/sandbox", "docs/./sub/../hello.md", "body", "task/t1", "msg"),
        )

        val result = GitHostDispatcher(host).dispatch(request, "docs/hello.md")

        assertEquals(ToolResult.FileWritten("docs/hello.md", "sha-1"), result)
        val sent = host.received!!.arguments as WriteFileArgs
        assertEquals("docs/hello.md", sent.path)
        assertEquals("body", sent.content)
        assertEquals("task/t1", sent.branch)
        assertEquals(request.requestId, host.received!!.requestId)
    }

    @Test
    fun `read_file and delete_file are sent with the canonical path`() = runTest {
        val readHost = RecordingHost(ToolResult.FileWritten("x", "y"))
        GitHostDispatcher(readHost).dispatch(
            envelope(ToolOperation.READ_FILE, ReadFileArgs("example-org/sandbox", "./TASK.md", "task/t1")),
            "TASK.md",
        )
        assertEquals("TASK.md", (readHost.received!!.arguments as ReadFileArgs).path)

        val deleteHost = RecordingHost(ToolResult.FileWritten("x", "y"))
        GitHostDispatcher(deleteHost).dispatch(
            envelope(ToolOperation.DELETE_FILE, DeleteFileArgs("example-org/sandbox", "a//b.md", "task/t1", "m")),
            "a/b.md",
        )
        assertEquals("a/b.md", (deleteHost.received!!.arguments as DeleteFileArgs).path)
    }

    @Test
    fun `a pathless operation is passed through unchanged`() = runTest {
        val host = RecordingHost()
        val request = envelope(
            ToolOperation.CREATE_PULL_REQUEST,
            CreatePullRequestArgs("example-org/sandbox", "task/t1", "main", "Title"),
        )

        GitHostDispatcher(host).dispatch(request, null)

        assertSame(request, host.received)
    }

    @Test
    fun `a path operation without a canonical path is refused before any GitHub call`() = runTest {
        val host = RecordingHost()
        val request = envelope(
            ToolOperation.WRITE_FILE,
            WriteFileArgs("example-org/sandbox", "docs/hello.md", "body", "task/t1", "msg"),
        )

        try {
            GitHostDispatcher(host).dispatch(request, null)
            fail("Expected the request to be refused")
        } catch (refused: BridgeException) {
            assertEquals(ErrorCode.VALIDATION_FAILED, refused.error.code)
            assertEquals(ExecutionState.NOT_STARTED, refused.error.executionState)
        }
        assertEquals(0, host.calls)
        assertNull(host.received)
    }

    @Test
    fun `a host failure propagates unchanged so the pipeline can map a lost acknowledgement`() = runTest {
        val lost = IOException("Lost ack across network")
        val host = RecordingHost(failure = lost)
        val request = envelope(
            ToolOperation.WRITE_FILE,
            WriteFileArgs("example-org/sandbox", "docs/hello.md", "body", "task/t1", "msg"),
        )

        try {
            GitHostDispatcher(host).dispatch(request, "docs/hello.md")
            fail("Expected the host failure")
        } catch (e: IOException) {
            assertSame(lost, e)
        }
        assertTrue(host.calls == 1)
    }

    @Test
    fun `dispatch with deadlineMillis forwards canonical path and execution deadline to host`() = runTest {
        val host = RecordingHost()
        val request = envelope(
            ToolOperation.WRITE_FILE,
            WriteFileArgs("example-org/sandbox", "docs/./sub/../hello.md", "body", "task/t1", "msg"),
        )

        val result = GitHostDispatcher(host).dispatch(request, "docs/hello.md", deadlineMillis = 42_000L)

        assertEquals(ToolResult.FileWritten("docs/hello.md", "sha-1"), result)
        assertEquals(42_000L, host.receivedDeadlineMillis)
        assertEquals("docs/hello.md", (host.received!!.arguments as WriteFileArgs).path)
    }

    @Test
    fun `dispatch with deadlineMillis refuses missing canonical path and propagates cancellation`() = runTest {
        val noPathHost = RecordingHost()
        val request = envelope(
            ToolOperation.READ_FILE,
            ReadFileArgs("example-org/sandbox", "docs/hello.md", "task/t1"),
        )
        try {
            GitHostDispatcher(noPathHost).dispatch(request, canonicalPath = null, deadlineMillis = 42_000L)
            fail("Expected validation failure")
        } catch (refused: BridgeException) {
            assertEquals(ErrorCode.VALIDATION_FAILED, refused.error.code)
        }
        assertEquals(0, noPathHost.calls)

        val cancelledHost = RecordingHost(failure = CancellationException("cancelled"))
        try {
            GitHostDispatcher(cancelledHost).dispatch(request, "docs/hello.md", deadlineMillis = 42_000L)
            fail("Expected CancellationException to propagate")
        } catch (_: CancellationException) {
            // Expected propagation per Standard 2 Stage 4.
        }
        assertEquals(1, cancelledHost.calls)
    }
}
