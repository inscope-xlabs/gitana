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
import com.inscopexlabs.gitana.gitbridge.local.FakeAgentAuthenticator
import com.inscopexlabs.gitana.gitbridge.local.KtorListenerFactory
import com.inscopexlabs.gitana.gitbridge.local.LocalServer
import com.inscopexlabs.gitana.gitbridge.local.LocalServerState
import com.inscopexlabs.gitana.gitbridge.local.LoopbackBinding
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalLimitsB10Test {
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
    fun `HTTP request and response enforce exact payload boundary before reaching bridge`() = runBlocking {
        val maxReqBytes = 4_096L
        val maxRespBytes = 1_024L
        val dispatchCount = AtomicInteger(0)
        var nextFileContent = "ok"

        val clock = object : ClockPort {
            override fun nowMillis(): Long = System.currentTimeMillis()
        }
        val bridge = BridgeService(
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
                    override suspend fun dispatch(request: RequestEnvelope, canonicalPath: String?): ToolResult {
                        dispatchCount.incrementAndGet()
                        return ToolResult.FileContent("README.md", "main", "sha1", nextFileContent)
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

            // One byte over: rejected with 413 without ever reaching BridgeService / GitHubAdapter.
            val overBody = paddedReadRequest("req-local-over", totalBytes = maxReqBytes.toInt() + 1)
            assertEquals(maxReqBytes.toInt() + 1, overBody.toByteArray(Charsets.UTF_8).size)
            val overResp = post(port, "/api/v1/tools/read_file", overBody)
            assertTrue(overResp, overResp.startsWith("HTTP/1.1 413"))
            assertEquals(1, dispatchCount.get())

            // Response exceeding maxResponseBytes is replaced with 413 PAYLOAD_TOO_LARGE at HTTP boundary.
            nextFileContent = "r".repeat(maxRespBytes.toInt() + 64)
            val respTooLarge = post(port, "/api/v1/tools/read_file", paddedReadRequest("req-resp-over", totalBytes = 512))
            assertTrue(respTooLarge, respTooLarge.startsWith("HTTP/1.1 413"))
        } finally {
            server.stop()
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
}
