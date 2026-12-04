/**
 * E3 — Local transport isolation at BridgeGraph level.
 *
 * Proves relay DNS, TLS, authentication, timeout, and protocol failures never
 * disable, mutate, or otherwise disturb local transport operations, capability
 * registry state, or local session state.
 */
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
import com.inscopexlabs.gitana.gitbridge.contracts.tool.ReadFileArgs
import com.inscopexlabs.gitana.gitbridge.contracts.tool.ToolOperation
import com.inscopexlabs.gitana.gitbridge.contracts.tool.ToolResult
import com.inscopexlabs.gitana.gitbridge.contracts.version.ContractVersion
import com.inscopexlabs.gitana.gitbridge.core.application.AuditSink
import com.inscopexlabs.gitana.gitbridge.core.application.GitHubAdapter
import com.inscopexlabs.gitana.gitbridge.core.application.GuardDecision
import com.inscopexlabs.gitana.gitbridge.core.application.RequestGuard
import com.inscopexlabs.gitana.gitbridge.core.application.RequestPipeline
import com.inscopexlabs.gitana.gitbridge.core.approval.ApprovalGate
import com.inscopexlabs.gitana.gitbridge.core.approval.ApprovalResult
import com.inscopexlabs.gitana.gitbridge.core.policy.PolicyConfigLoadResult
import com.inscopexlabs.gitana.gitbridge.core.policy.RepositoryAllowList
import com.inscopexlabs.gitana.gitbridge.core.policy.RepositoryAllowListEntry
import com.inscopexlabs.gitana.gitbridge.core.ports.BootstrapReadPort
import com.inscopexlabs.gitana.gitbridge.core.ports.BranchHeadRead
import com.inscopexlabs.gitana.gitbridge.core.ports.CommitChange
import com.inscopexlabs.gitana.gitbridge.core.ports.CommitRead
import com.inscopexlabs.gitana.gitbridge.core.ports.PathRead
import com.inscopexlabs.gitana.gitbridge.core.ports.RepositoryInfo
import com.inscopexlabs.gitana.gitbridge.core.ports.RepositoryInfoPort
import com.inscopexlabs.gitana.gitbridge.core.ports.RepositoryInfoResult
import com.inscopexlabs.gitana.gitbridge.core.session.BootstrapResult
import com.inscopexlabs.gitana.gitbridge.core.session.CapabilityDecision
import com.inscopexlabs.gitana.gitbridge.core.session.PlanChannel
import com.inscopexlabs.gitana.gitbridge.core.session.PlanOptions
import com.inscopexlabs.gitana.gitbridge.core.session.SessionAccess
import com.inscopexlabs.gitana.gitbridge.core.session.SessionBootstrapper
import com.inscopexlabs.gitana.gitbridge.core.session.SessionPlanResult
import com.inscopexlabs.gitana.gitbridge.core.session.SessionPlanService
import com.inscopexlabs.gitana.gitbridge.core.session.SessionResult
import com.inscopexlabs.gitana.gitbridge.core.session.TaskIntakeResult
import com.inscopexlabs.gitana.gitbridge.local.LocalDiagnostics
import com.inscopexlabs.gitana.gitbridge.local.LocalListener
import com.inscopexlabs.gitana.gitbridge.local.LocalListenerFactory
import com.inscopexlabs.gitana.gitbridge.local.LocalServer
import com.inscopexlabs.gitana.gitbridge.relay.FrameLimits
import com.inscopexlabs.gitana.gitbridge.relay.RelayClient
import com.inscopexlabs.gitana.gitbridge.relay.RelayConfig
import com.inscopexlabs.gitana.gitbridge.relay.RelayConfigValidation
import com.inscopexlabs.gitana.gitbridge.relay.RelayConnectionManager
import com.inscopexlabs.gitana.gitbridge.relay.RelayConnectionState
import com.inscopexlabs.gitana.gitbridge.relay.RelayCredentialSource
import com.inscopexlabs.gitana.gitbridge.relay.RelayRandom
import com.inscopexlabs.gitana.gitbridge.service.BridgeServiceController
import com.inscopexlabs.gitana.gitbridge.service.HealthState
import com.inscopexlabs.gitana.gitbridge.storage.BridgeDatabase
import com.inscopexlabs.gitana.gitbridge.storage.policy.AndroidPolicySnapshotStore
import com.inscopexlabs.gitana.gitbridge.vault.VaultKeyProvider
import com.inscopexlabs.gitana.task.contract.AcceptanceCriterion
import com.inscopexlabs.gitana.task.contract.GeneralTaskContract
import com.inscopexlabs.gitana.task.contract.TaskAuthority
import com.inscopexlabs.gitana.task.contract.TaskBoundary
import com.inscopexlabs.gitana.task.contract.TaskCore
import com.inscopexlabs.gitana.task.contract.TaskDeliverable
import com.inscopexlabs.gitana.task.contract.Verification
import java.io.Closeable
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.time.Instant
import java.util.Base64
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import javax.crypto.KeyGenerator
import javax.crypto.Mac
import javax.crypto.SecretKey
import javax.crypto.spec.SecretKeySpec
import kotlin.concurrent.thread
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
// Plain Application prevents duplicate DataStore singleton collision with BridgeApplication.
@Config(sdk = [34], application = Application::class)
class RelayLocalTransportIsolationTest {

    enum class FailureMode { DNS, TLS, AUTH, TIMEOUT, PROTOCOL }

    private class InMemoryVaultKeyProvider : VaultKeyProvider {
        private val secretKey: SecretKey by lazy {
            KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        }

        override fun getOrCreateKey(): SecretKey = secretKey
    }

    private val permitGuard = object : RequestGuard {
        override val owner: String = "local-session-owner"
        override fun check(request: RequestEnvelope, canonicalPath: String?): GuardDecision = GuardDecision.Permit()
        override fun admit(request: RequestEnvelope): GuardDecision = GuardDecision.Permit()
        override fun filter(result: ToolResult): ToolResult = result
    }

    private fun clearPersistedStorage(context: Context) {
        context.deleteDatabase(BridgeDatabase.DEFAULT_DB_NAME)
        AndroidPolicySnapshotStore.storageFile(context).delete()
    }

    private fun readRequest(requestId: String, repo: String = "example-org/sandbox"): RequestEnvelope {
        val now = System.currentTimeMillis()
        return RequestEnvelope(
            contractVersion = ContractVersion.CURRENT,
            requestId = requestId,
            issuedAtMillis = now,
            expiresAtMillis = now + 60_000L,
            principal = Principal("local-agent", TransportKind.LOCALHOST),
            operation = ToolOperation.READ_FILE,
            arguments = ReadFileArgs(repo, "README.md", "feature/iso"),
        )
    }

    private fun startStubTcpServer(behavior: (java.net.Socket) -> Unit): Pair<Int, Closeable> {
        val server = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
        val running = AtomicBoolean(true)
        val acceptThread = thread(isDaemon = true, name = "e3-stub-relay-server") {
            while (running.get()) {
                try {
                    val sock = server.accept()
                    thread(isDaemon = true) {
                        runCatching { behavior(sock) }
                        runCatching { sock.close() }
                    }
                } catch (_: IOException) {
                    break
                }
            }
        }
        val closeable = Closeable {
            running.set(false)
            runCatching { server.close() }
            runCatching { acceptThread.join(250L) }
        }
        return server.localPort to closeable
    }

    private suspend fun withFailingRelayGraph(
        mode: FailureMode,
        block: suspend (graph: BridgeGraph, relaySecret: String) -> Unit,
    ) {
        val context = ApplicationProvider.getApplicationContext<Context>()
        clearPersistedStorage(context)
        val graph = BridgeGraph(context, vaultKeyProvider = InMemoryVaultKeyProvider())
        val rawCred = ByteArray(32) { (it + 7).toByte() }
        val relaySecret = Base64.getUrlEncoder().withoutPadding().encodeToString(rawCred)
        var serverResource: Closeable? = null

        try {
            val allowed = (graph.loadPolicyConfig() as PolicyConfigLoadResult.Ok).config.withChanges(
                repositoryAllowList = RepositoryAllowList(listOf(RepositoryAllowListEntry("example-org/sandbox"))),
            )
            assertTrue(graph.savePolicyConfig(allowed) is PolicyConfigLoadResult.Ok)

            val config = when (mode) {
                FailureMode.DNS -> RelayConfig(
                    enabled = true,
                    connectUrl = "wss://nonexistent-relay-e3.invalid/gitana/device/v1/connect",
                    deviceId = "dev_iso_dns",
                    pingIntervalSeconds = 1,
                    deadPeerTimeoutSeconds = 2,
                    connectTimeoutSeconds = 1,
                )
                FailureMode.TLS -> {
                    val (port, closeable) = startStubTcpServer { sock ->
                        sock.getOutputStream().write("HTTP/1.1 400 Bad Request\r\n\r\n".toByteArray())
                        sock.getOutputStream().flush()
                    }
                    serverResource = closeable
                    RelayConfig(
                        enabled = true,
                        connectUrl = "wss://127.0.0.1:$port/gitana/device/v1/connect",
                        deviceId = "dev_iso_tls",
                        pingIntervalSeconds = 1,
                        deadPeerTimeoutSeconds = 2,
                        connectTimeoutSeconds = 1,
                    )
                }
                FailureMode.AUTH -> RelayConfig(
                    enabled = true,
                    connectUrl = "wss://127.0.0.1:1/gitana/device/v1/connect",
                    deviceId = "dev_iso_auth",
                    pingIntervalSeconds = 1,
                    deadPeerTimeoutSeconds = 2,
                    connectTimeoutSeconds = 1,
                )
                FailureMode.TIMEOUT -> {
                    val (port, closeable) = startStubTcpServer { sock ->
                        runCatching { sock.getInputStream().read() }
                    }
                    serverResource = closeable
                    RelayConfig(
                        enabled = true,
                        connectUrl = "wss://127.0.0.1:$port/gitana/device/v1/connect",
                        deviceId = "dev_iso_timeout",
                        pingIntervalSeconds = 1,
                        deadPeerTimeoutSeconds = 2,
                        connectTimeoutSeconds = 1,
                    )
                }
                FailureMode.PROTOCOL -> {
                    val (port, closeable) = startStubTcpServer { sock ->
                        sock.getOutputStream().write(byteArrayOf(0x00, 0x01, 0x02, 0x03))
                        sock.getOutputStream().flush()
                    }
                    serverResource = closeable
                    RelayConfig(
                        enabled = true,
                        connectUrl = "wss://127.0.0.1:$port/gitana/device/v1/connect",
                        deviceId = "dev_iso_proto",
                        pingIntervalSeconds = 1,
                        deadPeerTimeoutSeconds = 2,
                        connectTimeoutSeconds = 1,
                    )
                }
            }

            if (mode != FailureMode.AUTH) {
                graph.relayDeviceCredentialManager.provision(relaySecret.toCharArray())
            }
            assertTrue(graph.saveRelayConfig(config) is RelayConfigValidation.Valid)
            graph.relayConnectionManager.start()

            block(graph, relaySecret)
        } finally {
            runCatching { graph.relayConnectionManager.stop() }
            runCatching { serverResource?.close() }
            graph.close()
        }
    }

    private suspend fun assertLocalPathRespondsCleanly(graph: BridgeGraph, requestId: String) {
        val response = withTimeout(5_000L) {
            graph.localBinding.bridge.submit(readRequest(requestId), permitGuard)
        }
        assertEquals(ErrorCode.AUTH_FAILED, response.error?.code)
        assertNotEquals(RequestState.SUCCEEDED, response.state)
    }

    @Test
    fun `local transport serves requests while relay DNS fails`() = runBlocking {
        withFailingRelayGraph(FailureMode.DNS) { graph, _ ->
            delay(150L)
            assertLocalPathRespondsCleanly(graph, "req-iso-dns")
        }
    }

    @Test
    fun `local transport serves requests while relay TLS fails`() = runBlocking {
        withFailingRelayGraph(FailureMode.TLS) { graph, _ ->
            delay(150L)
            assertLocalPathRespondsCleanly(graph, "req-iso-tls")
        }
    }

    @Test
    fun `local transport serves requests while relay auth fails`() = runBlocking {
        withFailingRelayGraph(FailureMode.AUTH) { graph, _ ->
            withTimeout(5_000L) {
                while (graph.relayConnectionManager.state.value is RelayConnectionState.Idle ||
                    graph.relayConnectionManager.state.value is RelayConnectionState.Connecting
                ) {
                    delay(20L)
                }
            }
            assertTrue(graph.relayConnectionManager.state.value is RelayConnectionState.Failed)
            assertLocalPathRespondsCleanly(graph, "req-iso-auth")
        }
    }

    @Test
    fun `local transport serves requests while relay times out`() = runBlocking {
        withFailingRelayGraph(FailureMode.TIMEOUT) { graph, _ ->
            delay(100L)
            assertLocalPathRespondsCleanly(graph, "req-iso-timeout")
        }
    }

    @Test
    fun `local transport serves requests while relay speaks malformed protocol`() = runBlocking {
        withFailingRelayGraph(FailureMode.PROTOCOL) { graph, _ ->
            delay(150L)
            assertLocalPathRespondsCleanly(graph, "req-iso-protocol")
        }
    }

    @Test
    fun `relay failure does not mutate shared capability registry state`() = runBlocking {
        withFailingRelayGraph(FailureMode.DNS) { graph, _ ->
            val cap = graph.capabilityRegistry.issue(
                sessionId = "ses_iso_cap",
                grantDigest = "digest_1",
                node = "root",
                expectedNextSeq = 1,
                permittedCommands = setOf("status"),
            )
            delay(200L)

            val decision = graph.capabilityRegistry.present(
                capabilityValue = cap,
                sessionId = "ses_iso_cap",
                command = null,
                seq = null,
                node = "root",
                requestFingerprint = "GET:/gitana/nav/v1/s?t=$cap",
            )
            assertTrue("Expected capability to remain usable after relay failure, got $decision", decision is CapabilityDecision.BareRead)
        }
    }

    @Test
    fun `relay failure does not mutate local session state`() = runBlocking {
        withFailingRelayGraph(FailureMode.DNS) { graph, _ ->
            val now = graph.clock.nowMillis()
            val taskId = "task_iso_local"
            val contract = GeneralTaskContract(
                TaskCore(
                    taskId = taskId,
                    boundary = TaskBoundary.Repository("example-org/sandbox"),
                    createdBy = "operator",
                    createdAtMillis = now,
                    title = "Isolation check",
                    objective = "Verify local session unaffected by relay outage",
                    deliverables = listOf(
                        TaskDeliverable(id = "deliv-1", description = "Doc", artifactType = "markdown"),
                    ),
                    acceptance = listOf(
                        AcceptanceCriterion(id = "crit-1", description = "Pass", verification = Verification.Automated("unit")),
                    ),
                    authority = TaskAuthority(allowedOperations = setOf(ToolOperation.READ_FILE.wireName)),
                ),
            )
            assertTrue(graph.taskIntake.submit(contract) is TaskIntakeResult.Accepted)

            val repoInfoPort = object : RepositoryInfoPort {
                override suspend fun read(repository: String): RepositoryInfoResult =
                    RepositoryInfoResult.Found(
                        RepositoryInfo(
                            fullName = repository,
                            isPrivate = true,
                            defaultBranch = "main",
                        ),
                    )
            }
            val planService = SessionPlanService(
                intake = graph.taskIntake,
                plans = graph.sessionPlanRepository,
                repositories = repoInfoPort,
                policy = { graph.currentPolicyConfig() },
                clock = graph.clock,
            )
            val drafted = planService.draft(taskId, PlanOptions(channel = PlanChannel.LOCAL))
            assertTrue("Expected Drafted plan, got $drafted", drafted is SessionPlanResult.Drafted)
            val plan = (drafted as SessionPlanResult.Drafted).plan
            assertTrue(planService.approve(taskId, plan.digest) is SessionPlanResult.Approved)

            val branchHeadCreated = AtomicBoolean(false)
            val writtenTaskContent = AtomicReference<String?>(null)
            val bootstrapper = SessionBootstrapper(
                plans = planService,
                intake = graph.taskIntake,
                reads = object : BootstrapReadPort {
                    override suspend fun branchHead(repository: String, branch: String): BranchHeadRead = when {
                        branch == "main" -> BranchHeadRead.Found("base_sha_1")
                        writtenTaskContent.get() != null -> BranchHeadRead.Found("commit_sha_1")
                        branchHeadCreated.get() -> BranchHeadRead.Found("head_sha_1")
                        else -> BranchHeadRead.Missing
                    }

                    override suspend fun commit(repository: String, sha: String): CommitRead =
                        CommitRead.Found(
                            parents = listOf("head_sha_1"),
                            changes = listOf(CommitChange("${plan.taskDirectory}/TASK.md", "added")),
                        )

                    override suspend fun path(repository: String, path: String, sha: String): PathRead {
                        val content = writtenTaskContent.get()
                        return if (sha == "commit_sha_1" && path == "${plan.taskDirectory}/TASK.md" && content != null) {
                            PathRead.File(content)
                        } else {
                            PathRead.Missing
                        }
                    }
                },
                github = object : GitHubAdapter {
                    override suspend fun dispatch(request: RequestEnvelope, canonicalPath: String?): ToolResult =
                        when (request.operation) {
                            ToolOperation.CREATE_BRANCH -> {
                                branchHeadCreated.set(true)
                                ToolResult.BranchCreated(plan.taskBranch, "head_sha_1")
                            }
                            ToolOperation.WRITE_FILE -> {
                                val args = request.arguments as com.inscopexlabs.gitana.gitbridge.contracts.tool.WriteFileArgs
                                writtenTaskContent.set(args.content)
                                ToolResult.FileWritten("${plan.taskDirectory}/TASK.md", "commit_sha_1")
                            }
                            else -> error("Unexpected operation ${request.operation}")
                        }
                },
                audit = object : AuditSink {
                    override suspend fun record(request: RequestEnvelope, result: ToolResult) = Unit
                },
                writes = graph.writeCoordinator,
                policy = { graph.currentPolicyConfig() },
                clock = graph.clock,
            )

            // Replace graph's session plan service check indirectly or drive SessionService with graph's intake/sessions + approved plan.
            val localSessionService = com.inscopexlabs.gitana.gitbridge.core.session.SessionService(
                plans = planService,
                intake = graph.taskIntake,
                sessions = graph.sessionRepository,
                issuers = mapOf(PlanChannel.LOCAL to com.inscopexlabs.gitana.gitbridge.core.session.LocalBearerIssuer()),
                clock = graph.clock,
            )
            val boot = bootstrapper.bootstrap(taskId)
            assertTrue("Expected Completed bootstrap, got $boot", boot is BootstrapResult.Completed)
            val created = localSessionService.create((boot as BootstrapResult.Completed).receipt)
            assertTrue("Expected SessionResult.Created, got $created", created is SessionResult.Created)
            val session = (created as SessionResult.Created).session
            val credential = created.credential
            assertTrue(localSessionService.confirmPairing(session.id) is SessionResult.Updated)

            delay(200L)
            val resolved = graph.sessionService.resolve(credential.secret, PlanChannel.LOCAL)
            assertTrue("Expected local session Active despite relay failure, got $resolved", resolved is SessionAccess.Active)
        }
    }

    @Test
    fun `relay failure does not block caller or local execution latency`() = runBlocking {
        withFailingRelayGraph(FailureMode.TIMEOUT) { graph, _ ->
            val startMillis = System.currentTimeMillis()
            assertLocalPathRespondsCleanly(graph, "req-iso-latency")
            val elapsedMillis = System.currentTimeMillis() - startMillis
            assertTrue("Local request took too long (${elapsedMillis}ms) during hanging relay", elapsedMillis < 2_000L)
        }
    }

    @Test
    fun `local transport stays healthy and relay recovers cleanly after outage ends`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        clearPersistedStorage(context)
        val graph = BridgeGraph(context, vaultKeyProvider = InMemoryVaultKeyProvider())
        val allowed = (graph.loadPolicyConfig() as PolicyConfigLoadResult.Ok).config.withChanges(
            repositoryAllowList = RepositoryAllowList(listOf(RepositoryAllowListEntry("example-org/sandbox"))),
        )
        assertTrue(graph.savePolicyConfig(allowed) is PolicyConfigLoadResult.Ok)
        val controllerScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

        val stubLocalServer = LocalServer(
            listenerFactory = LocalListenerFactory { _, _, _ ->
                object : LocalListener {
                    override suspend fun start() = Unit
                    override suspend fun stop() = Unit
                }
            },
            diagnostics = LocalDiagnostics {},
        )

        val rawCred = ByteArray(32) { (it + 3).toByte() }
        val credB64 = Base64.getUrlEncoder().withoutPadding().encodeToString(rawCred)
        val deviceId = "dev_iso_recover"
        val healthy = AtomicBoolean(false)

        val controllableClient = RelayClient(
            httpClient = OkHttpClient(),
            configProvider = {
                RelayConfig(
                    enabled = true,
                    connectUrl = "wss://relay.example.invalid/gitana/device/v1/connect",
                    deviceId = deviceId,
                    pingIntervalSeconds = 1,
                    deadPeerTimeoutSeconds = 5,
                    connectTimeoutSeconds = 1,
                )
            },
            credentialSource = object : RelayCredentialSource {
                override fun readDeviceCredential(): CharArray = credB64.toCharArray()
            },
            clock = graph.clock,
            random = object : RelayRandom {
                override fun nextBytes(size: Int): ByteArray = ByteArray(size) { 0x11 }
                override fun nextDouble(): Double = 0.25
            },
            webSocketOpener = { _: OkHttpClient, request: Request, listener: WebSocketListener ->
                val ws = object : WebSocket {
                    override fun request(): Request = request
                    override fun queueSize(): Long = 0L
                    override fun send(text: String): Boolean = true
                    override fun send(bytes: ByteString): Boolean = false
                    override fun close(code: Int, reason: String?): Boolean = true
                    override fun cancel() = Unit
                }
                if (!healthy.get()) {
                    listener.onFailure(ws, IOException("relay outage"), null)
                } else {
                    val response = Response.Builder()
                        .request(request)
                        .protocol(Protocol.HTTP_1_1)
                        .code(RelayClient.HTTP_SWITCHING_PROTOCOLS)
                        .message("Switching Protocols")
                        .build()
                    listener.onOpen(ws, response)
                    val deviceNonce = Base64.getUrlDecoder().decode(request.header(RelayClient.HEADER_DEVICE_NONCE)!!)
                    val relayNonce = ByteArray(32) { 0x22 }
                    val toPhone = deriveToPhoneKey(rawCred, deviceNonce, relayNonce, deviceId, "ses_healed")
                    val now = graph.clock.nowMillis()
                    val relayNonceB64 = Base64.getUrlEncoder().withoutPadding().encodeToString(relayNonce)
                    val hello = """{"relay_version":"1.0","type":"session_hello","device_id":"$deviceId","session_id":"ses_healed","seq":1,"issued_at":"${Instant.ofEpochMilli(now)}","expires_at":"${Instant.ofEpochMilli(now + 60_000L)}","payload":{"relay_nonce":"$relayNonceB64"}}"""
                    val mac = Mac.getInstance("HmacSHA256").apply {
                        init(SecretKeySpec(toPhone, "HmacSHA256"))
                    }.doFinal(hello.toByteArray(Charsets.UTF_8))
                    val tag = Base64.getUrlEncoder().withoutPadding().encodeToString(mac)
                    listener.onMessage(ws, "$tag${FrameLimits.MAC_SEPARATOR}$hello")
                }
                ws
            },
        )

        val manager = RelayConnectionManager(
            client = controllableClient,
            scope = controllerScope,
            clock = graph.clock,
            random = object : RelayRandom {
                override fun nextBytes(size: Int): ByteArray = ByteArray(size) { 1 }
                override fun nextDouble(): Double = 0.5
            },
            maxAttempts = 100,
            initialBackoffMillis = 200L,
            backoffMultiplier = 1.0,
            maxBackoffMillis = 200L,
        )

        val controller = BridgeServiceController(
            localServer = stubLocalServer,
            relayConnectionManager = manager,
            relayConfigProvider = {
                RelayConfig(
                    enabled = true,
                    connectUrl = "wss://relay.example.invalid/gitana/device/v1/connect",
                    deviceId = deviceId,
                )
            },
            isRelayCredentialProvisioned = { true },
            networkMonitor = null,
            expireSessionsDue = { 0 },
        )

        try {
            controller.start(controllerScope)
            withTimeout(5_000L) {
                while (controller.health.value.localHttp != HealthState.HEALTHY) {
                    delay(10L)
                }
            }
            assertEquals(HealthState.HEALTHY, controller.health.value.localHttp)
            assertLocalPathRespondsCleanly(graph, "req-iso-outage")

            healthy.set(true)
            withTimeout(5_000L) {
                while (controller.health.value.relay != HealthState.HEALTHY) {
                    delay(10L)
                }
            }
            assertEquals(HealthState.HEALTHY, controller.health.value.localHttp)
            assertLocalPathRespondsCleanly(graph, "req-iso-recovered")
        } finally {
            controller.stop()
            graph.close()
        }
    }

    @Test
    fun `privacy - graph status and relay failures contain no relay credential`() = runBlocking {
        withFailingRelayGraph(FailureMode.DNS) { graph, relaySecret ->
            delay(200L)
            val health = graph.bridgeServiceController.health.value
            val state = graph.relayConnectionManager.state.value
            val combined = "${health.relayDetail}|${health.lastError}|$state"
            assertFalse("Relay credential leaked into graph health/state: $combined", combined.contains(relaySecret))
        }
    }

    private fun deriveToPhoneKey(
        credential: ByteArray,
        deviceNonce: ByteArray,
        relayNonce: ByteArray,
        deviceId: String,
        sessionId: String,
    ): ByteArray {
        val salt = deviceNonce + relayNonce
        val info = "gitana-relay-mac/v1".toByteArray(Charsets.UTF_8) +
            byteArrayOf(0) +
            deviceId.toByteArray(Charsets.UTF_8) +
            byteArrayOf(0) +
            sessionId.toByteArray(Charsets.UTF_8)
        val extract = Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(salt, "HmacSHA256")) }
        val prk = extract.doFinal(credential)
        val out = ByteArray(64)
        var prev = ByteArray(0)
        var offset = 0
        var counter = 1
        while (offset < 64) {
            val mac = Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(prk, "HmacSHA256")) }
            mac.update(prev)
            mac.update(info)
            mac.update(counter.toByte())
            prev = mac.doFinal()
            val copy = minOf(prev.size, 64 - offset)
            System.arraycopy(prev, 0, out, offset, copy)
            offset += copy
            counter++
        }
        return out.copyOfRange(32, 64)
    }
}
