package com.inscopexlabs.gitana.gitbridge.di

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.inscopexlabs.gitana.gitbridge.contracts.authz.Principal
import com.inscopexlabs.gitana.gitbridge.contracts.authz.TransportKind
import com.inscopexlabs.gitana.gitbridge.contracts.envelope.RequestEnvelope
import com.inscopexlabs.gitana.gitbridge.contracts.error.ErrorCode
import com.inscopexlabs.gitana.gitbridge.contracts.lifecycle.RequestState
import com.inscopexlabs.gitana.gitbridge.contracts.tool.ToolOperation
import com.inscopexlabs.gitana.gitbridge.contracts.tool.ToolResult
import com.inscopexlabs.gitana.gitbridge.contracts.tool.WriteFileArgs
import com.inscopexlabs.gitana.gitbridge.contracts.version.ContractVersion
import com.inscopexlabs.gitana.gitbridge.core.application.GuardDecision
import com.inscopexlabs.gitana.gitbridge.core.application.RequestGuard
import com.inscopexlabs.gitana.gitbridge.core.approval.ApprovalResult
import com.inscopexlabs.gitana.gitbridge.core.limits.DefaultResourceLimits
import com.inscopexlabs.gitana.gitbridge.core.policy.BranchProtectionLevel
import com.inscopexlabs.gitana.gitbridge.core.policy.BranchRule
import com.inscopexlabs.gitana.gitbridge.core.policy.BranchRules
import com.inscopexlabs.gitana.gitbridge.core.policy.PolicyConfigLoadResult
import com.inscopexlabs.gitana.gitbridge.core.policy.RepositoryAllowList
import com.inscopexlabs.gitana.gitbridge.core.policy.RepositoryAllowListEntry
import com.inscopexlabs.gitana.gitbridge.core.ports.ClockPort
import com.inscopexlabs.gitana.gitbridge.core.ports.RepositoryInfoPort
import com.inscopexlabs.gitana.gitbridge.local.LocalServer
import com.inscopexlabs.gitana.gitbridge.local.LocalServerState
import com.inscopexlabs.gitana.gitbridge.storage.BridgeDatabase
import com.inscopexlabs.gitana.gitbridge.storage.policy.AndroidPolicySnapshotStore
import com.inscopexlabs.gitana.gitbridge.vault.VaultKeyProvider
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.charset.StandardCharsets
import javax.crypto.SecretKey
import javax.crypto.spec.SecretKeySpec

/**
 * Plan task F1 & IR-013: saved [com.inscopexlabs.gitana.gitbridge.core.limits.ResourceLimits]
 * propagate dynamically through [BridgeGraph] into every transport, approval window,
 * request limit, and retry policy—both immediately after save and after restart.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], application = Application::class)
class BridgeGraphResourceLimitsF1Test {

    private class MutableClock(var millis: Long) : ClockPort {
        override fun nowMillis(): Long = millis
    }

    private class FakeVaultKeyProvider : VaultKeyProvider {
        private val secretKey: SecretKey = SecretKeySpec(ByteArray(32) { 7 }, "AES")
        override fun getOrCreateKey(): SecretKey = secretKey
    }

    private val permitGuard = object : RequestGuard {
        override val owner: String = "session-f1-limits"
        override fun check(request: RequestEnvelope, canonicalPath: String?): GuardDecision =
            GuardDecision.Permit()
        override fun admit(request: RequestEnvelope): GuardDecision = GuardDecision.Permit()
        override fun filter(result: ToolResult): ToolResult = result
    }

    private fun clearPersistedStorage(context: Context) {
        context.deleteDatabase(BridgeDatabase.DEFAULT_DB_NAME)
        AndroidPolicySnapshotStore.storageFile(context).delete()
    }

    private fun writeRequest(
        requestId: String,
        transport: TransportKind,
        contentSize: Int,
        nowMillis: Long,
        expiryOffsetMillis: Long = 900_000L,
    ): RequestEnvelope = RequestEnvelope(
        contractVersion = ContractVersion.CURRENT,
        requestId = requestId,
        issuedAtMillis = nowMillis,
        expiresAtMillis = nowMillis + expiryOffsetMillis,
        principal = Principal("agent-f1", transport),
        operation = ToolOperation.WRITE_FILE,
        arguments = WriteFileArgs(
            repo = "example-org/sandbox",
            path = "docs/out.txt",
            content = "x".repeat(contentSize),
            branch = "task/t1",
            message = "Update file",
        ),
    )

    private fun freeLoopbackPort(): Int =
        ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { it.localPort }

    private fun postLocalJson(port: Int, bearer: String, body: String): String {
        val bytes = body.toByteArray(StandardCharsets.UTF_8)
        Socket("127.0.0.1", port).use { socket ->
            val out = socket.getOutputStream()
            val req = buildString {
                append("POST /api/v1/tools/write_file HTTP/1.1\r\n")
                append("Host: 127.0.0.1:$port\r\n")
                append("Authorization: Bearer $bearer\r\n")
                append("Content-Type: application/json\r\n")
                append("Content-Length: ${bytes.size}\r\n")
                append("Connection: close\r\n\r\n")
            }
            out.write(req.toByteArray(StandardCharsets.ISO_8859_1))
            out.write(bytes)
            out.flush()
            val response = ByteArrayOutputStream()
            socket.getInputStream().copyTo(response)
            return response.toString(StandardCharsets.UTF_8.name())
        }
    }

    @Test
    fun `saved resource limits apply immediately across bridge, coordinator, local server, and relay manager`() =
        runBlocking<Unit> {
            val context = ApplicationProvider.getApplicationContext<Context>()
            clearPersistedStorage(context)
            val clock = MutableClock(1_700_000_000_000L)
            val keyProvider = FakeVaultKeyProvider()
            val graph = BridgeGraph(
                context = context,
                vaultKeyProvider = keyProvider,
                clock = clock,
            )
            try {
                val initial = (graph.loadPolicyConfig() as PolicyConfigLoadResult.Ok).config
                val customLimits = DefaultResourceLimits(
                    maxRequestBytes = 4_096L,
                    maxResponseBytes = 8_192L,
                    maxFrameBytes = 16_384,
                    maxInFlightOperations = 1,
                    maxLocalHttpConcurrency = 3,
                    localRateLimitPerMinute = 5,
                    connectTimeoutMillis = 3_000L,
                    githubRequestTimeoutMillis = 4_000L,
                    localRequestTimeoutMillis = 5_000L,
                    relayApprovalWindowMillis = 12_000L,
                    localApprovalWindowMillis = 18_000L,
                    executionTimeoutMillis = 9_000L,
                    relayEndToEndDeadlineMillis = 20_000L,
                    localEndToEndDeadlineMillis = 25_000L,
                    backoffInitialMillis = 250L,
                    backoffMaxMillis = 2_000L,
                    backoffMultiplier = 1.5,
                    backoffMaxAttempts = 2,
                )
                val updated = initial.withChanges(
                    repositoryAllowList = RepositoryAllowList(listOf(RepositoryAllowListEntry("example-org/sandbox"))),
                    branchRules = BranchRules(
                        rules = listOf(BranchRule("task/*", BranchProtectionLevel.REQUIRES_APPROVAL)),
                    ),
                    resourceLimits = customLimits,
                )
                assertTrue(graph.savePolicyConfig(updated) is PolicyConfigLoadResult.Ok)

                // 1. BridgeGraph exposes saved limits immediately.
                assertEquals(4_096L, graph.resourceLimits.maxRequestBytes)
                assertEquals(8_192L, graph.resourceLimits.maxResponseBytes)
                assertEquals(18_000L, graph.resourceLimits.localApprovalWindowMillis)
                assertEquals(12_000L, graph.resourceLimits.relayApprovalWindowMillis)

                // 2. Both transports enforce the saved maxRequestBytes (4096 B) immediately.
                val localTooLarge = graph.localBinding.bridge.submit(
                    writeRequest("req-local-cap", TransportKind.LOCALHOST, contentSize = 4_200, nowMillis = clock.millis),
                    permitGuard,
                )
                val relayTooLarge = graph.relayBinding.bridge.submit(
                    writeRequest("req-relay-cap", TransportKind.RELAY, contentSize = 4_200, nowMillis = clock.millis),
                    permitGuard,
                )
                assertEquals(RequestState.REJECTED, localTooLarge.state)
                assertEquals(RequestState.REJECTED, relayTooLarge.state)
                assertEquals(ErrorCode.PAYLOAD_TOO_LARGE, localTooLarge.error?.code)
                assertEquals(ErrorCode.PAYLOAD_TOO_LARGE, relayTooLarge.error?.code)

                // 3. ApprovalCoordinator uses the live saved approval window (18s local) via BridgeService.
                val localReq = writeRequest(
                    "req-local-window",
                    TransportKind.LOCALHOST,
                    contentSize = 64,
                    nowMillis = clock.millis,
                    expiryOffsetMillis = 600_000L,
                )
                val approvalJob = async {
                    graph.localBinding.bridge.submit(localReq, permitGuard)
                }
                val snapshot = withTimeout(2_000L) {
                    graph.approvalCoordinator.pendingApprovals.first { it.isNotEmpty() }.single()
                }
                assertEquals(clock.millis + 18_000L, snapshot.summary.deadlineMillis)
                assertTrue(graph.approvalCoordinator.deny("req-local-window"))
                assertEquals(RequestState.REJECTED, approvalJob.await().state)

                // 4. RelayConnectionManager uses the live saved retry attempt cap (2).
                assertFalse(graph.relayConnectionManager.canRetry(attempt = 2))
                assertTrue(graph.relayConnectionManager.backoffDelayMillis(attempt = 1) <= 250L)
            } finally {
                graph.close()
            }
        }

    @Test
    fun `saved resource limits persist across BridgeGraph restart and bind local HTTP limits`() =
        runBlocking<Unit> {
            val context = ApplicationProvider.getApplicationContext<Context>()
            clearPersistedStorage(context)
            val clock = MutableClock(1_700_000_000_000L)
            val keyProvider = FakeVaultKeyProvider()

            // First graph saves custom resource limits and shuts down.
            val graph1 = BridgeGraph(context = context, vaultKeyProvider = keyProvider, clock = clock)
            try {
                val initial = (graph1.loadPolicyConfig() as PolicyConfigLoadResult.Ok).config
                val updated = initial.withChanges(
                    repositoryAllowList = RepositoryAllowList(listOf(RepositoryAllowListEntry("example-org/sandbox"))),
                    branchRules = BranchRules(
                        rules = listOf(BranchRule("task/*", BranchProtectionLevel.REQUIRES_APPROVAL)),
                    ),
                    resourceLimits = DefaultResourceLimits(
                        maxRequestBytes = 2_048L,
                        maxResponseBytes = 4_096L,
                        relayApprovalWindowMillis = 15_000L,
                        localApprovalWindowMillis = 22_000L,
                        localRateLimitPerMinute = 2,
                        // Health uses an independent bucket (IR-002); set it so the
                        // health-probe assertion below still exercises the bound limit.
                        localRateLimitHealthPerMinute = 2,
                        backoffInitialMillis = 200L,
                        backoffMaxMillis = 1_000L,
                        backoffMaxAttempts = 2,
                    ),
                )
                assertTrue(graph1.savePolicyConfig(updated) is PolicyConfigLoadResult.Ok)
            } finally {
                graph1.close()
            }

            // Second graph starts fresh, loads policy from DataStore, and enforces saved limits
            // both directly and on its Ktor local HTTP listener.
            val graph2 = BridgeGraph(
                context = context,
                vaultKeyProvider = keyProvider,
                clock = clock,
            )
            var restartedLocalServer: LocalServer? = null
            try {
                assertTrue(graph2.loadPolicyConfig() is PolicyConfigLoadResult.Ok)
                assertEquals(2_048L, graph2.resourceLimits.maxRequestBytes)
                assertEquals(15_000L, graph2.resourceLimits.relayApprovalWindowMillis)
                assertFalse(graph2.relayConnectionManager.canRetry(attempt = 2))

                // BridgeService rejects > 2048 B without needing any explicit restart wiring.
                val rejected = graph2.localBinding.bridge.submit(
                    writeRequest("req-restart-cap", TransportKind.LOCALHOST, contentSize = 2_200, nowMillis = clock.millis),
                    permitGuard,
                )
                assertEquals(RequestState.REJECTED, rejected.state)
                assertEquals(ErrorCode.PAYLOAD_TOO_LARGE, rejected.error?.code)

                // ApprovalCoordinator enforces saved 15_000 ms relay window after restart.
                val relayReq = writeRequest(
                    "req-restart-relay-window",
                    TransportKind.RELAY,
                    contentSize = 64,
                    nowMillis = clock.millis,
                    expiryOffsetMillis = 120_000L,
                )
                val wait = async {
                    graph2.relayBinding.bridge.submit(relayReq, permitGuard)
                }
                val pending = withTimeout(2_000L) {
                    graph2.approvalCoordinator.pendingApprovals.first { it.isNotEmpty() }.single()
                }
                assertEquals(clock.millis + 15_000L, pending.summary.deadlineMillis)
                assertTrue(graph2.approvalCoordinator.deny("req-restart-relay-window"))
                assertEquals(RequestState.REJECTED, wait.await().state)

                // LocalServer wired from graph2.localListenerFactory obeys saved health rate limit = 2.
                val port = freeLoopbackPort()
                val server = LocalServer(
                    listenerFactory = graph2.localListenerFactory,
                    diagnostics = graph2.localDiagnostics,
                    port = port,
                )
                restartedLocalServer = server
                server.start()
                assertTrue(server.state.value is LocalServerState.Running)

                val h1 = getLocalHealth(port)
                val h2 = getLocalHealth(port)
                val h3 = getLocalHealth(port)
                assertTrue(h1.startsWith("HTTP/1.1 200"))
                assertTrue(h2.startsWith("HTTP/1.1 200"))
                assertTrue(
                    "Expected saved localRateLimitHealthPerMinute=2 to yield 429 on 3rd health request, got: $h3",
                    h3.startsWith("HTTP/1.1 429"),
                )
            } finally {
                restartedLocalServer?.stop()
                graph2.close()
            }
        }

    private fun getLocalHealth(port: Int): String {
        Socket("127.0.0.1", port).use { socket ->
            val out = socket.getOutputStream()
            val req = buildString {
                append("GET /api/v1/health HTTP/1.1\r\n")
                append("Host: 127.0.0.1:$port\r\n")
                append("Connection: close\r\n\r\n")
            }
            out.write(req.toByteArray(StandardCharsets.ISO_8859_1))
            out.flush()
            val response = ByteArrayOutputStream()
            socket.getInputStream().copyTo(response)
            return response.toString(StandardCharsets.UTF_8.name())
        }
    }
}
