package com.inscopexlabs.gitana.gitbridge.local.limits

import com.inscopexlabs.gitana.gitbridge.contracts.envelope.RequestEnvelope
import com.inscopexlabs.gitana.gitbridge.contracts.tool.ToolResult
import com.inscopexlabs.gitana.gitbridge.core.application.AuditSink
import com.inscopexlabs.gitana.gitbridge.core.application.BridgeService
import com.inscopexlabs.gitana.gitbridge.core.application.GitHubAdapter
import com.inscopexlabs.gitana.gitbridge.core.application.InMemoryWriteCoordinator
import com.inscopexlabs.gitana.gitbridge.core.application.RequestPipeline
import com.inscopexlabs.gitana.gitbridge.core.approval.ApprovalGate
import com.inscopexlabs.gitana.gitbridge.core.approval.ApprovalResult
import com.inscopexlabs.gitana.gitbridge.core.limits.DefaultResourceLimits
import com.inscopexlabs.gitana.gitbridge.core.limits.ResourceLimits
import com.inscopexlabs.gitana.gitbridge.core.policy.PolicyDecision
import com.inscopexlabs.gitana.gitbridge.core.policy.PolicyEngine
import com.inscopexlabs.gitana.gitbridge.core.ports.ClockPort
import com.inscopexlabs.gitana.gitbridge.core.messaging.MessageService
import com.inscopexlabs.gitana.gitbridge.core.messaging.MessageNotifier
import com.inscopexlabs.gitana.gitbridge.core.messaging.AgentMessage
import com.inscopexlabs.gitana.gitbridge.core.messaging.NotificationPostOutcome
import com.inscopexlabs.gitana.gitbridge.local.FakeAgentAuthenticator
import com.inscopexlabs.gitana.gitbridge.local.KtorListenerFactory
import com.inscopexlabs.gitana.gitbridge.local.LocalServer
import com.inscopexlabs.gitana.gitbridge.local.LocalServerState
import com.inscopexlabs.gitana.gitbridge.local.LoopbackBinding
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalLimitsB10Test {
private fun testMessageService(clock: ClockPort = object : ClockPort { override fun nowMillis() = 0L }): MessageService =
    MessageService(
        clock = clock,
        notifier = object : MessageNotifier {
            override fun showMessageNotification(message: AgentMessage) =
                NotificationPostOutcome.Posted(1)
            override fun cancelMessageNotification(messageId: String) {}
        },
    )

    private val validToken = "B".repeat(43)

    @Test
    fun `LocalLimits from ResourceLimits matches Appendix D defaults and separates HTTP concurrency from maxInFlight`() {
        val limits = LocalLimits.from(ResourceLimits.DEFAULT)
        assertEquals(2_097_152L, limits.maxRequestBytes)
        assertEquals(4_194_304L, limits.maxResponseBytes)
        assertEquals(60, limits.requestTimeoutSeconds)
        assertEquals(30, limits.rateLimitPerMinute)
        assertEquals(8, limits.maxConcurrentRequests)
        assertEquals(ContentLengthCheck.ACCEPTED, limits.checkContentLength(listOf("2097152")))
        assertEquals(ContentLengthCheck.TOO_LARGE, limits.checkContentLength(listOf("2097153")))
    }

    @Test
    fun `HTTP request and response enforce exact payload boundary and chunked limit before reaching bridge`() = runBlocking {
        val maxReqBytes = 4_096L
        val maxRespBytes = 1_024L
        val dispatchCount = AtomicInteger(0)
        var nextFileContent = "ok"

        val clock = MutableClock(System.currentTimeMillis())
        val bridge = buildBridge(clock) {
            dispatchCount.incrementAndGet()
            ToolResult.FileContent("README.md", "main", "sha1", nextFileContent)
        }

        val limits = LocalLimits.from(
            DefaultResourceLimits(
                maxRequestBytes = maxReqBytes,
                maxResponseBytes = maxRespBytes,
            ),
        )
        val port = freePort()
        val server = LocalServer(
            listenerFactory = KtorListenerFactory(
                clock = clock,
                diagnostics = {},
                agents = FakeAgentAuthenticator(validToken),
                bridge = bridge,
                messageService = testMessageService(clock),
                limits = limits,
            ),
            diagnostics = {},
            port = port,
        )
        server.start()
        try {
            assertTrue(server.state.value is LocalServerState.Running)

            val exactBody = paddedReadRequest("req-local-exact", totalBytes = maxReqBytes.toInt())
            assertEquals(maxReqBytes.toInt(), exactBody.toByteArray(Charsets.UTF_8).size)
            val exactResp = post(port, "/api/v1/tools/read_file", exactBody)
            assertTrue(exactResp, exactResp.startsWith("HTTP/1.1 200"))
            assertEquals(1, dispatchCount.get())

            // One byte over with Content-Length: rejected with 413 without reaching BridgeService.
            val overBody = paddedReadRequest("req-local-over", totalBytes = maxReqBytes.toInt() + 1)
            assertEquals(maxReqBytes.toInt() + 1, overBody.toByteArray(Charsets.UTF_8).size)
            val overResp = post(port, "/api/v1/tools/read_file", overBody)
            assertTrue(overResp, overResp.startsWith("HTTP/1.1 413"))
            assertEquals(1, dispatchCount.get())

            // Oversized Transfer-Encoding: chunked request (no Content-Length) is rejected with 413 by RequestBodyLimit.
            val chunkedOverResp = postChunked(port, "/api/v1/tools/read_file", overBody)
            assertTrue(chunkedOverResp, chunkedOverResp.startsWith("HTTP/1.1 413"))
            assertEquals(1, dispatchCount.get())

            // Response exceeding maxResponseBytes is replaced with 413 PAYLOAD_TOO_LARGE at HTTP boundary.
            nextFileContent = "r".repeat(maxRespBytes.toInt() + 64)
            val respTooLarge = post(port, "/api/v1/tools/read_file", paddedReadRequest("req-resp-over", totalBytes = 512))
            assertTrue(respTooLarge, respTooLarge.startsWith("HTTP/1.1 413"))
        } finally {
            server.stop()
        }
    }

    @Test
    fun `HTTP listener enforces local rateLimitPerMinute with 429 and Retry-After and refills on clock advance`() = runBlocking {
        val clock = MutableClock(1_700_000_000_000L)
        val dispatchCount = AtomicInteger(0)
        val bridge = buildBridge(clock) {
            dispatchCount.incrementAndGet()
            ToolResult.FileContent("README.md", "main", "sha1", "ok")
        }
        val limits = LocalLimits.from(
            DefaultResourceLimits(localRateLimitPerMinute = 2),
        )
        val port = freePort()
        val server = LocalServer(
            listenerFactory = KtorListenerFactory(
                clock = clock,
                diagnostics = {},
                agents = FakeAgentAuthenticator(validToken),
                bridge = bridge,
                messageService = testMessageService(clock),
                limits = limits,
            ),
            diagnostics = {},
            port = port,
        )
        server.start()
        try {
            val r1 = post(port, "/api/v1/tools/read_file", paddedReadRequest("req-rate-1", totalBytes = 512))
            assertTrue(r1, r1.startsWith("HTTP/1.1 200"))

            val r2 = post(port, "/api/v1/tools/read_file", paddedReadRequest("req-rate-2", totalBytes = 512))
            assertTrue(r2, r2.startsWith("HTTP/1.1 200"))
            assertEquals(2, dispatchCount.get())

            // 3rd request in same millisecond hits local rate limit before reaching BridgeService.
            val r3 = post(port, "/api/v1/tools/read_file", paddedReadRequest("req-rate-3", totalBytes = 512))
            assertTrue(r3, r3.startsWith("HTTP/1.1 429"))
            assertTrue(r3, r3.contains("Retry-After:", ignoreCase = true))
            assertTrue(r3, "\"code\":\"RATE_LIMITED\"" in r3)
            assertEquals(2, dispatchCount.get())

            // Advance 30s -> refills 1 token (2 req/min * 0.5 min = 1.0 token).
            clock.advance(30_000L)
            val r4 = post(port, "/api/v1/tools/read_file", paddedReadRequest("req-rate-4", totalBytes = 512))
            assertTrue(r4, r4.startsWith("HTTP/1.1 200"))
            assertEquals(3, dispatchCount.get())
        } finally {
            server.stop()
        }
    }

    @Test
    fun `HTTP listener enforces maxConcurrentRequests with immediate 429 and releases slots cleanly`() = runBlocking {
        val clock = MutableClock(System.currentTimeMillis())
        val firstEntered = CompletableDeferred<Unit>()
        val secondEntered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val activeDispatches = AtomicInteger(0)

        val bridge = buildBridge(
            clock = clock,
            resourceLimits = DefaultResourceLimits(maxInFlightOperations = 8),
        ) {
            when (activeDispatches.incrementAndGet()) {
                1 -> firstEntered.complete(Unit)
                2 -> secondEntered.complete(Unit)
            }
            release.await()
            ToolResult.FileContent("README.md", "main", "sha1", "ok")
        }
        val limits = LocalLimits.from(
            DefaultResourceLimits(
                maxLocalHttpConcurrency = 2,
                localRateLimitPerMinute = 60,
            ),
        )
        val port = freePort()
        val server = LocalServer(
            listenerFactory = KtorListenerFactory(
                clock = clock,
                diagnostics = {},
                agents = FakeAgentAuthenticator(validToken),
                bridge = bridge,
                messageService = testMessageService(clock),
                limits = limits,
            ),
            diagnostics = {},
            port = port,
        )
        server.start()
        try {
            val call1 = async(Dispatchers.IO) {
                post(port, "/api/v1/tools/read_file", paddedReadRequest("req-conc-1", totalBytes = 512))
            }
            firstEntered.await()
            val call2 = async(Dispatchers.IO) {
                post(port, "/api/v1/tools/read_file", paddedReadRequest("req-conc-2", totalBytes = 512))
            }
            secondEntered.await()

            // 3rd simultaneous HTTP request is rejected immediately with 429 + Retry-After: 1.
            val busy = post(port, "/api/v1/tools/read_file", paddedReadRequest("req-conc-3", totalBytes = 512))
            assertTrue(busy, busy.startsWith("HTTP/1.1 429"))
            assertTrue(busy, busy.contains("Retry-After: 1", ignoreCase = true))
            assertTrue(busy, "\"code\":\"RATE_LIMITED\"" in busy)
            assertEquals(2, activeDispatches.get())

            release.complete(Unit)
            assertTrue(call1.await().startsWith("HTTP/1.1 200"))
            assertTrue(call2.await().startsWith("HTTP/1.1 200"))

            // Slots released cleanly after completion.
            val after = post(port, "/api/v1/tools/read_file", paddedReadRequest("req-conc-4", totalBytes = 512))
            assertTrue(after, after.startsWith("HTTP/1.1 200"))
        } finally {
            release.complete(Unit)
            server.stop()
        }
    }

    @Test
    fun `HTTP listener enforces requestTimeoutSeconds with 504 TIMEOUT and releases concurrency slot`() = runBlocking {
        val clock = MutableClock(System.currentTimeMillis())
        val shouldStall = AtomicInteger(1)
        val bridge = buildBridge(clock) {
            if (shouldStall.getAndSet(0) == 1) {
                delay(3_000L)
            }
            ToolResult.FileContent("README.md", "main", "sha1", "ok")
        }
        val limits = LocalLimits.from(
            DefaultResourceLimits(
                localRequestTimeoutMillis = 1_000L,
                maxLocalHttpConcurrency = 1,
                localRateLimitPerMinute = 60,
            ),
        )
        val port = freePort()
        val server = LocalServer(
            listenerFactory = KtorListenerFactory(
                clock = clock,
                diagnostics = {},
                agents = FakeAgentAuthenticator(validToken),
                bridge = bridge,
                messageService = testMessageService(clock),
                limits = limits,
            ),
            diagnostics = {},
            port = port,
        )
        server.start()
        try {
            val timedOut = post(port, "/api/v1/tools/read_file", paddedReadRequest("req-timeout-1", totalBytes = 512))
            assertTrue(timedOut, timedOut.startsWith("HTTP/1.1 504"))
            assertTrue(timedOut, "\"code\":\"TIMEOUT\"" in timedOut)

            // Concurrency slot of 1 was released in finally; next fast request succeeds.
            val recovered = post(port, "/api/v1/tools/read_file", paddedReadRequest("req-timeout-2", totalBytes = 512))
            assertTrue(recovered, recovered.startsWith("HTTP/1.1 200"))
        } finally {
            server.stop()
        }
    }

    private fun buildBridge(
        clock: ClockPort,
        resourceLimits: ResourceLimits = ResourceLimits.DEFAULT,
        onDispatch: suspend (RequestEnvelope) -> ToolResult,
    ): BridgeService = BridgeService(
        pipeline = RequestPipeline(
            policyEngine = object : PolicyEngine {
                override suspend fun evaluate(request: RequestEnvelope, canonicalPath: String?) =
                    PolicyDecision(allowed = true, requiresApproval = false, reason = "ok")
            },
            approvalGate = object : ApprovalGate {
                override suspend fun requestApproval(request: RequestEnvelope, reason: String) =
                    ApprovalResult.APPROVED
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
            resourceLimits = resourceLimits,
        ),
        clock = clock,
        resourceLimits = resourceLimits,
    )

    private class MutableClock(initialMillis: Long) : ClockPort {
        private val now = AtomicLong(initialMillis)
        override fun nowMillis(): Long = now.get()
        fun advance(deltaMillis: Long) {
            now.addAndGet(deltaMillis)
        }
    }

    private fun paddedReadRequest(id: String, totalBytes: Int): String {
        val base = """{"contract_version":"1.0","request_id":"$id","issued_at":"2026-11-28T00:00:00Z","expires_at":"2099-11-28T00:05:00Z","principal":{"id":"agent","transport":"localhost"},"operation":"read_file","arguments":{"repo":"example-org/sandbox","path":"README.md","ref":"main"}}"""
        val padLen = (totalBytes - base.length).coerceAtLeast(0)
        return " ".repeat(padLen) + base
    }

    private fun freePort(): Int =
        ServerSocket(0, 1, InetAddress.getByName(LoopbackBinding.IPV4)).use { it.localPort }

    private fun post(port: Int, path: String, body: String): String =
        Socket(LoopbackBinding.IPV4, port).use { socket ->
            socket.soTimeout = 5_000
            val bodyBytes = body.toByteArray(Charsets.UTF_8)
            val rawHeaders = buildString {
                append("POST $path HTTP/1.1\r\n")
                append("Host: 127.0.0.1:$port\r\n")
                append("Authorization: Bearer $validToken\r\n")
                append("Content-Type: application/json\r\n")
                append("Content-Length: ${bodyBytes.size}\r\n")
                append("Connection: close\r\n\r\n")
            }
            socket.getOutputStream().apply {
                write(rawHeaders.toByteArray())
                write(bodyBytes)
                flush()
            }
            val reader = socket.getInputStream().bufferedReader()
            val status = reader.readLine().orEmpty()
            if (" 413" in status) status else status + "\n" + reader.readText()
        }

    private fun postChunked(port: Int, path: String, body: String): String =
        Socket(LoopbackBinding.IPV4, port).use { socket ->
            socket.soTimeout = 5_000
            val bodyBytes = body.toByteArray(Charsets.UTF_8)
            val chunkSizeHex = Integer.toHexString(bodyBytes.size)
            val rawHeaders = buildString {
                append("POST $path HTTP/1.1\r\n")
                append("Host: 127.0.0.1:$port\r\n")
                append("Authorization: Bearer $validToken\r\n")
                append("Content-Type: application/json\r\n")
                append("Transfer-Encoding: chunked\r\n")
                append("Connection: close\r\n\r\n")
            }
            socket.getOutputStream().apply {
                write(rawHeaders.toByteArray())
                write("$chunkSizeHex\r\n".toByteArray())
                write(bodyBytes)
                write("\r\n0\r\n\r\n".toByteArray())
                flush()
            }
            val reader = socket.getInputStream().bufferedReader()
            val status = reader.readLine().orEmpty()
            if (" 413" in status) status else status + "\n" + reader.readText()
        }
}
