package com.inscopexlabs.gitana.gitbridge.di

import android.content.Context
import android.content.SharedPreferences
import com.inscopexlabs.gitana.gitbridge.approval.AndroidApprovalNotifier
import com.inscopexlabs.gitana.gitbridge.approval.ApprovalCoordinator
import com.inscopexlabs.gitana.gitbridge.approval.ApprovalNotificationReceiver
import com.inscopexlabs.gitana.gitbridge.approval.ApprovalNotifier
import com.inscopexlabs.gitana.gitbridge.approval.BranchFileBaseline
import com.inscopexlabs.gitana.gitbridge.approval.BranchFileBaselineReader
import com.inscopexlabs.gitana.gitbridge.contracts.authz.Principal
import com.inscopexlabs.gitana.gitbridge.contracts.authz.TransportKind
import com.inscopexlabs.gitana.gitbridge.contracts.credential.CredentialClass
import com.inscopexlabs.gitana.gitbridge.contracts.envelope.RequestEnvelope
import com.inscopexlabs.gitana.gitbridge.contracts.error.BridgeException
import com.inscopexlabs.gitana.gitbridge.contracts.error.ErrorCode
import com.inscopexlabs.gitana.gitbridge.contracts.tool.ReadFileArgs
import com.inscopexlabs.gitana.gitbridge.contracts.tool.ToolOperation
import com.inscopexlabs.gitana.gitbridge.contracts.tool.ToolResult
import com.inscopexlabs.gitana.gitbridge.contracts.version.ContractVersion
import com.inscopexlabs.gitana.gitbridge.core.application.AuditSink
import com.inscopexlabs.gitana.gitbridge.core.application.BridgeService
import com.inscopexlabs.gitana.gitbridge.core.application.DuplicateDetector
import com.inscopexlabs.gitana.gitbridge.core.application.GitHostDispatcher
import com.inscopexlabs.gitana.gitbridge.core.application.GitHubAdapter
import com.inscopexlabs.gitana.gitbridge.core.application.InMemoryDuplicateRecordStore
import com.inscopexlabs.gitana.gitbridge.core.application.InMemoryWriteCoordinator
import com.inscopexlabs.gitana.gitbridge.core.application.OutcomeReconciler
import com.inscopexlabs.gitana.gitbridge.core.application.RequestPipeline
import com.inscopexlabs.gitana.gitbridge.core.application.WriteCoordinator
import com.inscopexlabs.gitana.gitbridge.core.approval.ApprovalGate
import com.inscopexlabs.gitana.gitbridge.core.audit.AuditEmitter
import com.inscopexlabs.gitana.gitbridge.core.audit.PipelineAuditSink
import com.inscopexlabs.gitana.gitbridge.core.audit.ValidatingAuditSink
import com.inscopexlabs.gitana.gitbridge.core.limits.ResourceLimits
import com.inscopexlabs.gitana.gitbridge.core.policy.PolicyConfig
import com.inscopexlabs.gitana.gitbridge.core.policy.PolicyConfigLoadResult
import com.inscopexlabs.gitana.gitbridge.core.policy.PolicyEngine
import com.inscopexlabs.gitana.gitbridge.core.policy.PolicyEngineImpl
import com.inscopexlabs.gitana.gitbridge.core.ports.ClockPort
import com.inscopexlabs.gitana.gitbridge.core.ports.CredentialStorePort
import com.inscopexlabs.gitana.gitbridge.core.ports.GitHubReadBackPort
import com.inscopexlabs.gitana.gitbridge.core.ports.RepositoryInfoPort
import com.inscopexlabs.gitana.gitbridge.core.session.CapabilityRegistry
import com.inscopexlabs.gitana.gitbridge.core.session.CapabilityReuseAlert
import com.inscopexlabs.gitana.gitbridge.core.session.CapabilityRevokeListener
import com.inscopexlabs.gitana.gitbridge.core.session.CapabilityRoutePort
import com.inscopexlabs.gitana.gitbridge.core.session.ChannelQualificationService
import com.inscopexlabs.gitana.gitbridge.core.session.DraftCommandService
import com.inscopexlabs.gitana.gitbridge.core.session.DraftDropListener
import com.inscopexlabs.gitana.gitbridge.core.session.InMemorySessionPlanRepository
import com.inscopexlabs.gitana.gitbridge.core.session.InMemorySessionRepository
import com.inscopexlabs.gitana.gitbridge.core.session.InMemoryTaskRepository
import com.inscopexlabs.gitana.gitbridge.core.session.LocalBearerIssuer
import com.inscopexlabs.gitana.gitbridge.core.session.OperatorAlertPort
import com.inscopexlabs.gitana.gitbridge.core.session.PlanChannel
import com.inscopexlabs.gitana.gitbridge.core.session.RelayNavigationAdapter
import com.inscopexlabs.gitana.gitbridge.core.session.SessionAccessGate
import com.inscopexlabs.gitana.gitbridge.core.session.SessionBootstrapper
import com.inscopexlabs.gitana.gitbridge.core.session.SessionEndListener
import com.inscopexlabs.gitana.gitbridge.core.session.SessionPlanRepository
import com.inscopexlabs.gitana.gitbridge.core.session.SessionPlanService
import com.inscopexlabs.gitana.gitbridge.core.session.SessionRepository
import com.inscopexlabs.gitana.gitbridge.core.session.SessionService
import com.inscopexlabs.gitana.gitbridge.core.session.TaskIntake
import com.inscopexlabs.gitana.gitbridge.core.session.TaskRepository
import com.inscopexlabs.gitana.gitbridge.core.session.UndispatchedRequestCanceller
import com.inscopexlabs.gitana.gitbridge.github.GitHubBootstrapReader
import com.inscopexlabs.gitana.gitbridge.github.GitHubReadBackAdapter
import com.inscopexlabs.gitana.gitbridge.github.GitHubRepositoryInfoReader
import com.inscopexlabs.gitana.gitbridge.github.client.GitHubHttpClient
import com.inscopexlabs.gitana.gitbridge.local.KtorListenerFactory
import com.inscopexlabs.gitana.gitbridge.local.LocalDiagnostics
import com.inscopexlabs.gitana.gitbridge.local.LocalListenerFactory
import com.inscopexlabs.gitana.gitbridge.local.LocalServer
import com.inscopexlabs.gitana.gitbridge.local.limits.LocalLimits
import com.inscopexlabs.gitana.gitbridge.relay.RelayCapabilityResult
import com.inscopexlabs.gitana.gitbridge.relay.RelayClient
import com.inscopexlabs.gitana.gitbridge.relay.RelayConfig
import com.inscopexlabs.gitana.gitbridge.relay.RelayConfigValidation
import com.inscopexlabs.gitana.gitbridge.relay.RelayConnectionManager
import com.inscopexlabs.gitana.gitbridge.relay.RelayCredentialSource
import com.inscopexlabs.gitana.gitbridge.relay.RelayEnvelopeMapper
import com.inscopexlabs.gitana.gitbridge.relay.RelayNavigationLinks
import com.inscopexlabs.gitana.gitbridge.relay.RelayNavigationPump
import com.inscopexlabs.gitana.gitbridge.relay.RelaySessionCredentialIssuer
import com.inscopexlabs.gitana.gitbridge.relay.SecureRelayRandom
import com.inscopexlabs.gitana.gitbridge.selftest.SelfTestRunner
import com.inscopexlabs.gitana.gitbridge.service.BridgeServiceController
import com.inscopexlabs.gitana.gitbridge.service.NetworkMonitor
import com.inscopexlabs.gitana.gitbridge.storage.BridgeDatabase
import com.inscopexlabs.gitana.gitbridge.storage.audit.RoomAuditSink
import com.inscopexlabs.gitana.gitbridge.storage.policy.AndroidPolicySnapshotStore
import com.inscopexlabs.gitana.gitbridge.storage.policy.PolicyDataStore
import com.inscopexlabs.gitana.gitbridge.storage.request.RoomRequestStore
import com.inscopexlabs.gitana.gitbridge.vault.CipherBlobStore
import com.inscopexlabs.gitana.gitbridge.vault.KeystoreCredentialVault
import com.inscopexlabs.gitana.gitbridge.vault.KeystoreKeyProvider
import com.inscopexlabs.gitana.gitbridge.vault.LocalClientCredentialManager
import com.inscopexlabs.gitana.gitbridge.vault.RelayDeviceCredentialManager
import com.inscopexlabs.gitana.gitbridge.vault.VaultKeyProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import com.inscopexlabs.gitana.gitbridge.github.GitHubAdapter as GitHubRestAdapter

/**
 * Manual DI composition root. One coordinator and one BridgeService instance are
 * shared across transports; local transport does not depend on relay (RTB-29).
 *
 * Standard 2 – Stage 4: Every collaborator runs in the scope of its caller except
 *                       [serviceScope] (`RTB-D21`) and DataStore IO which are owned
 *                       and torn down cleanly by the suspending [close]. Holds only the
 *                       application context, never an Activity, so the graph can outlive
 *                       a screen. Request and policy storage run on [ioDispatcher].
 * Standard 2 – Stage 5: The graph binds the real vault, Room request/audit stores,
 *                       DataStore policy store, clock, notifier, policy engine,
 *                       foreground service controller, and transports. Session/task/plan
 *                       state stays strictly in memory (`Q10`).
 */
class BridgeGraph(
    context: Context,
    vaultKeyProvider: VaultKeyProvider = KeystoreKeyProvider(),
    ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    repositoryInfoPort: RepositoryInfoPort? = null,
    val clock: ClockPort = object : ClockPort {
        override fun nowMillis(): Long = System.currentTimeMillis()
    },
    private val relayHttpClient: OkHttpClient = OkHttpClient(),
) {
    private val appContext: Context = context.applicationContext
    private val previewCounter = AtomicLong(0L)

    /** Where accepted agent requests continue after their route has answered (`RTB-D21`). */
    val serviceScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** Metadata-only Room database for request lifecycle records and audit history (`RTB-07`). */
    val database: BridgeDatabase = BridgeDatabase.open(appContext)
    val requestStore: RoomRequestStore = RoomRequestStore(database, ioDispatcher)
    val roomAuditSink: RoomAuditSink = RoomAuditSink(database.auditDao(), clock, ioDispatcher = ioDispatcher)

    /**
     * Audit emission (F2). Every event passes [ValidatingAuditSink] before the Room sink stores it, so
     * content, a token or a body cannot be written (RTB-09, RTB-54). Retention is 30 days (plan P8,
     * RTB-56); expired events are removed asynchronously when the graph is built, and [clearAudit] removes all.
     */
    val auditEmitter: AuditEmitter = AuditEmitter(ValidatingAuditSink(roomAuditSink), clock)

    init {
        serviceScope.launch(ioDispatcher) {
            try {
                roomAuditSink.pruneExpired()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
            }
        }
    }

    /** The operator's "clear audit" action (RTB-56). Returns how many events were removed. */
    suspend fun clearAudit(): Int = roomAuditSink.clearAll()

    /** Durable DataStore-backed policy store (`RTB-07`, `Q30`); defaults fail-closed until loaded. */
    private val policySnapshotStore: AndroidPolicySnapshotStore = AndroidPolicySnapshotStore.create(appContext, ioDispatcher = ioDispatcher)
    val policyDataStore: PolicyDataStore = PolicyDataStore(policySnapshotStore)
    private val activePolicyConfig = AtomicReference(PolicyConfig.default())

    /** Keeps a load and a save from activating configurations out of order. */
    private val policyLock = Mutex()

    /** One policy source for request evaluation, session planning, and session access. */
    private val policyConfig: () -> PolicyConfig = { activePolicyConfig.get() }

    /**
     * Loads persisted policy configuration from DataStore. Fails closed to [PolicyConfig.default]
     * (empty repository allow-list) if the persisted DataStore payload is corrupt or unreadable.
     */
    suspend fun loadPolicyConfig(): PolicyConfigLoadResult = policyLock.withLock {
        val result = policyDataStore.load()
        when (result) {
            is PolicyConfigLoadResult.Ok -> activePolicyConfig.set(result.config)
            is PolicyConfigLoadResult.Failed -> activePolicyConfig.set(PolicyConfig.default())
        }
        result
    }

    /**
     * Persists and activates a validated, version-incremented [PolicyConfig] via DataStore CAS.
     * Once started, the write and the activation complete together, so a screen that closes
     * mid-save cannot leave the persisted and the active policy different.
     */
    suspend fun savePolicyConfig(config: PolicyConfig): PolicyConfigLoadResult = policyLock.withLock {
        withContext(NonCancellable) {
            val result = policyDataStore.save(config)
            if (result is PolicyConfigLoadResult.Ok) {
                activePolicyConfig.set(result.config)
            }
            result
        }
    }

    fun currentPolicyConfig(): PolicyConfig = activePolicyConfig.get()

    /**
     * Authoritative Appendix D limits bound dynamically to the active [PolicyConfig] (`IR-013`),
     * so startup [loadPolicyConfig] and runtime [savePolicyConfig] take effect immediately
     * across every transport, pipeline, and adapter boundary.
     */
    val resourceLimits: ResourceLimits = object : ResourceLimits {
        private fun current(): ResourceLimits = activePolicyConfig.get().resourceLimits

        override val maxRequestBytes: Long get() = current().maxRequestBytes
        override val maxResponseBytes: Long get() = current().maxResponseBytes
        override val maxFrameBytes: Int get() = current().maxFrameBytes
        override val maxInFlightOperations: Int get() = current().maxInFlightOperations
        override val maxLocalHttpConcurrency: Int get() = current().maxLocalHttpConcurrency
        override val localRateLimitPerMinute: Int get() = current().localRateLimitPerMinute
        override val localRateLimitGlobalPerMinute: Int get() = current().localRateLimitGlobalPerMinute
        override val localRateLimitHealthPerMinute: Int get() = current().localRateLimitHealthPerMinute
        override val localRateLimitFailedAuthPerMinute: Int get() = current().localRateLimitFailedAuthPerMinute
        override val localRateSessionBucketsMax: Int get() = current().localRateSessionBucketsMax
        override val localRateSessionIdleMillis: Long get() = current().localRateSessionIdleMillis
        override val connectTimeoutMillis: Long get() = current().connectTimeoutMillis
        override val githubRequestTimeoutMillis: Long get() = current().githubRequestTimeoutMillis
        override val localRequestTimeoutMillis: Long get() = current().localRequestTimeoutMillis
        override val relayApprovalWindowMillis: Long get() = current().relayApprovalWindowMillis
        override val localApprovalWindowMillis: Long get() = current().localApprovalWindowMillis
        override val executionTimeoutMillis: Long get() = current().executionTimeoutMillis
        override val relayEndToEndDeadlineMillis: Long get() = current().relayEndToEndDeadlineMillis
        override val localEndToEndDeadlineMillis: Long get() = current().localEndToEndDeadlineMillis
        override val backoffInitialMillis: Long get() = current().backoffInitialMillis
        override val backoffMaxMillis: Long get() = current().backoffMaxMillis
        override val backoffMultiplier: Double get() = current().backoffMultiplier
        override val backoffMaxAttempts: Int get() = current().backoffMaxAttempts
    }

    val policyEngine: PolicyEngine = PolicyEngineImpl(policyConfig)

    /**
     * Keystore-backed AES-256-GCM credential vault (`F3`, `P9`). Plaintext secrets exist
     * only transiently inside callback blocks; fails closed with `AUTH_FAILED` until provisioned.
     */
    val credentialVault: KeystoreCredentialVault = KeystoreCredentialVault(
        blobs = CipherBlobStore(
            keyProvider = vaultKeyProvider,
            directory = File(appContext.noBackupFilesDir, "vault"),
        ),
    )
    val relayDeviceCredentialManager: RelayDeviceCredentialManager = RelayDeviceCredentialManager(credentialVault)
    val localClientCredentialManager: LocalClientCredentialManager = LocalClientCredentialManager()
    val credentialStore: CredentialStorePort = credentialVault

    private val gitHubClient = GitHubHttpClient(credentialStore, resourceLimits)

    private val gitHubRestAdapter = GitHubRestAdapter(
        client = gitHubClient,
        clock = clock::nowMillis,
        resourceLimits = resourceLimits,
    )

    val approvalNotifier: ApprovalNotifier = AndroidApprovalNotifier(appContext, clock = clock)

    val approvalCoordinator: ApprovalCoordinator = ApprovalCoordinator(
        notifier = approvalNotifier,
        clock = clock,
        resourceLimits = resourceLimits,
        baselineReader = BranchFileBaselineReader { repo, path, branch ->
            val now = clock.nowMillis()
            val previewTimeoutMillis = minOf(5_000L, resourceLimits.githubRequestTimeoutMillis)
            val envelope = RequestEnvelope(
                contractVersion = ContractVersion.CURRENT,
                requestId = "preview_${now}_${previewCounter.incrementAndGet()}",
                issuedAtMillis = now,
                expiresAtMillis = now + previewTimeoutMillis,
                principal = Principal("operator:preview", TransportKind.LOCALHOST),
                operation = ToolOperation.READ_FILE,
                arguments = ReadFileArgs(repo = repo, path = path, ref = branch),
            )
            try {
                when (val result = gitHubRestAdapter.execute(envelope, deadlineMillis = now + previewTimeoutMillis)) {
                    is ToolResult.FileContent -> BranchFileBaseline.Found(result.content, result.sha)
                    else -> BranchFileBaseline.Unavailable("Unexpected preview read result.")
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: BridgeException) {
                when (e.error.code) {
                    ErrorCode.NOT_FOUND -> BranchFileBaseline.Missing
                    ErrorCode.PAYLOAD_TOO_LARGE, ErrorCode.UNSUPPORTED_CONTENT ->
                        BranchFileBaseline.TooLargeOrUnsupported(e.error.message)
                    else -> BranchFileBaseline.Unavailable(e.error.message)
                }
            } catch (e: Exception) {
                BranchFileBaseline.Unavailable(e.message ?: e::class.java.simpleName)
            }
        },
    )
    val approvalGate: ApprovalGate = approvalCoordinator
    val approvalNotificationReceiver: ApprovalNotificationReceiver =
        ApprovalNotificationReceiver(approvalCoordinator)

    /** Task intake (S1). Held strictly in memory (`Q10`), so a restart empties it. */
    val taskRepository: TaskRepository = InMemoryTaskRepository()
    val taskIntake: TaskIntake = TaskIntake(taskRepository)

    /** Shared process-wide serialization coordinator for this bridge graph. */
    val writeCoordinator: WriteCoordinator = InMemoryWriteCoordinator()

    /**
     * Session planning (S2). Held strictly in memory (`Q10`).
     */
    val sessionPlanRepository: SessionPlanRepository = InMemorySessionPlanRepository()
    val sessionPlanService: SessionPlanService = SessionPlanService(
        intake = taskIntake,
        plans = sessionPlanRepository,
        repositories = repositoryInfoPort ?: GitHubRepositoryInfoReader(gitHubClient),
        policy = policyConfig,
        clock = clock,
    )

    /**
     * The one dispatch step of the pipeline and of bootstrap (F1). It sends the canonical path to
     * the GitHub REST adapter.
     */
    private val gitHubDispatcher: GitHubAdapter = GitHostDispatcher(gitHubRestAdapter)

    /**
     * Outcome reconciliation (B9). A lost acknowledgement is resolved by a strictly read-only
     * read-back, never by replaying the mutation (`RTB-43`, `RTB-44`).
     */
    private val readBackPort: GitHubReadBackPort = GitHubReadBackAdapter(gitHubClient)

    val outcomeReconciler: OutcomeReconciler = OutcomeReconciler(
        requestStore = requestStore,
        readBackPort = readBackPort,
        clock = clock,
    )

    /**
     * The one audit path into the pipeline and the bootstrapper (F2).
     */
    private val pipelineAuditSink: AuditSink = PipelineAuditSink(auditEmitter)

    /**
     * Bootstrap (S3). Its writes use the same dispatch, audit and serialization as other
     * requests.
     */
    val sessionBootstrapper: SessionBootstrapper = SessionBootstrapper(
        plans = sessionPlanService,
        intake = taskIntake,
        reads = GitHubBootstrapReader(gitHubClient),
        github = gitHubDispatcher,
        audit = pipelineAuditSink,
        writes = writeCoordinator,
        policy = policyConfig,
        clock = clock,
        auditEvents = auditEmitter,
    )

    /**
     * Non-secret relay settings (`enabled`, `connectUrl`, `deviceId`). The relay device secret
     * is stored exclusively in [credentialVault] (`RTB-07`, `RTB-30`).
     */
    private val relayPrefs: SharedPreferences =
        appContext.getSharedPreferences(RELAY_PREFS_NAME, Context.MODE_PRIVATE)
    private val activeRelayConfig = AtomicReference(RelayConfig())

    val relayConfig: RelayConfig
        get() = activeRelayConfig.get()

    fun loadRelayConfig(): RelayConfig {
        val loaded = RelayConfig(
            enabled = relayPrefs.getBoolean(KEY_RELAY_ENABLED, false),
            connectUrl = relayPrefs.getString(KEY_RELAY_URL, "") ?: "",
            deviceId = relayPrefs.getString(KEY_RELAY_DEVICE_ID, "") ?: "",
        )
        // Fail closed back to disabled if persisted settings are invalid.
        val effective = if (loaded.validate() is RelayConfigValidation.Invalid) {
            RelayConfig()
        } else {
            loaded
        }
        activeRelayConfig.set(effective)
        return effective
    }

    fun saveRelayConfig(config: RelayConfig): RelayConfigValidation {
        val validation = config.validate()
        if (validation is RelayConfigValidation.Invalid) {
            return validation
        }
        relayPrefs.edit()
            .putBoolean(KEY_RELAY_ENABLED, config.enabled)
            .putString(KEY_RELAY_URL, config.connectUrl)
            .putString(KEY_RELAY_DEVICE_ID, config.deviceId)
            .apply()
        activeRelayConfig.set(config)
        bridgeServiceController.syncRelayState()
        return validation
    }

    /** Shared HTTP client used for relay self-test and WebSocket dialing. */

    private val relayCredentialSource: RelayCredentialSource = object : RelayCredentialSource {
        override fun readDeviceCredential(): CharArray? =
            credentialVault.readForTransport(CredentialClass.RELAY_DEVICE)
    }

    val relayClient: RelayClient = RelayClient(
        httpClient = relayHttpClient,
        configProvider = { activeRelayConfig.get() },
        credentialSource = relayCredentialSource,
        clock = clock,
        random = SecureRelayRandom(),
        resourceLimits = resourceLimits,
    )

    val relayConnectionManager: RelayConnectionManager = RelayConnectionManager(
        client = relayClient,
        scope = serviceScope,
        clock = clock,
        random = SecureRelayRandom(),
        resourceLimits = resourceLimits,
    )

    /**
     * Sessions (S4), held strictly in memory (`Q10`: process/service restart ends all sessions).
     * Both channels have an issuer. The relay issuer refuses while the relay is not configured.
     */
    val sessionRepository: SessionRepository = InMemorySessionRepository()
    val sessionService: SessionService = SessionService(
        plans = sessionPlanService,
        intake = taskIntake,
        sessions = sessionRepository,
        issuers = mapOf(
            PlanChannel.LOCAL to LocalBearerIssuer(),
            PlanChannel.RELAY to RelaySessionCredentialIssuer(
                configProvider = { activeRelayConfig.get() },
                clock = clock,
                register = { lifetimeMillis -> relayClient.registerCapability(lifetimeMillis) },
            ),
        ),
        clock = clock,
    )

    /** Channel qualification and E9 tier-C opt-in gate for agent-written content (E7, E9). */
    val channelQualificationService: ChannelQualificationService = ChannelQualificationService(
        clock = clock::nowMillis,
    )

    private val sessionChannelQualifications = ConcurrentHashMap<String, Triple<String, String, String>>()

    fun bindSessionChannel(
        sessionId: String,
        applicationId: String,
        plan: String = "",
        mode: String = "",
    ) {
        sessionChannelQualifications[sessionId] = Triple(applicationId, plan, mode)
    }

    fun recordChannelQualification(
        applicationId: String,
        plan: String,
        mode: String,
        observations: List<com.inscopexlabs.gitana.gitbridge.core.session.ProbeObservation>,
    ): com.inscopexlabs.gitana.gitbridge.core.session.ChannelQualificationRecord =
        channelQualificationService.record(
            applicationId = applicationId.trim(),
            plan = plan.trim(),
            mode = mode.trim(),
            observations = observations,
        )

    fun listChannelQualifications(): List<com.inscopexlabs.gitana.gitbridge.core.session.ChannelQualificationRecord> =
        channelQualificationService.listRecords()

    fun sessionChannelQualification(sessionId: String): Pair<String, Boolean>? {
        val bound = sessionChannelQualifications[sessionId] ?: return null
        val label = listOf(bound.first, bound.second, bound.third)
            .filter { it.isNotBlank() }
            .joinToString(" / ")
        return label to isAgentContentQualifiedForSession(sessionId)
    }

    fun isAgentContentQualifiedForSession(sessionId: String): Boolean {
        val bound = sessionChannelQualifications[sessionId] ?: return false
        return channelQualificationService.agentContentEnabled(
            applicationId = bound.first,
            plan = bound.second,
            mode = bound.third,
        )
    }

    /** Drafts and single-use links (E7, E8), held strictly in memory (`Q10`). */
    val draftCommandService: DraftCommandService = DraftCommandService(
        clock = clock,
        agentContentEnabled = { sessionId -> isAgentContentQualifiedForSession(sessionId) },
    )
    val capabilityRegistry: CapabilityRegistry = CapabilityRegistry(clock = clock)

    private val _linkReuseAlerts = MutableStateFlow<List<CapabilityReuseAlert>>(emptyList())
    val linkReuseAlerts: StateFlow<List<CapabilityReuseAlert>> = _linkReuseAlerts.asStateFlow()

    val operatorAlertPort: OperatorAlertPort = OperatorAlertPort { alert ->
        _linkReuseAlerts.update { it + alert }
        (approvalNotifier as? AndroidApprovalNotifier)?.showSecurityAlert(
            alertId = "reuse_${alert.sessionId}_${alert.atMillis}",
            title = "Session suspended",
            message = alert.message,
        )
    }

    init {
        // S6 & E8: ending a session or changing its grant drops drafts and revokes relay links immediately.
        sessionService.addEndListener(DraftDropListener(draftCommandService))
        sessionService.addEndListener(CapabilityRevokeListener(capabilityRegistry))
        sessionService.addEndListener(SessionEndListener { ended ->
            if (ended.state.terminal) {
                sessionChannelQualifications.remove(ended.id)
            }
        })
        sessionPlanService.addPlanChangeListener { _, invalidatedDigest ->
            if (invalidatedDigest != null) {
                capabilityRegistry.invalidateGrant(invalidatedDigest)
            }
        }
    }

    /** The access gate every agent transport uses (S5). */
    val sessionAccessGate: SessionAccessGate = SessionAccessGate(sessionService, policyConfig)

    val requestPipeline: RequestPipeline = RequestPipeline(
        policyEngine = policyEngine,
        approvalGate = approvalGate,
        githubAdapter = gitHubDispatcher,
        auditSink = pipelineAuditSink,
        writeCoordinator = writeCoordinator,
        clock = clock,
        resourceLimits = resourceLimits,
    )

    /** Process-memory duplicate replay cache (`Q33`: stored results never touch disk; `Q34`: 24h window). */
    val duplicateDetector: DuplicateDetector = DuplicateDetector(
        store = InMemoryDuplicateRecordStore(),
        retentionWindowMillis = DuplicateDetector.DEFAULT_RETENTION_WINDOW_MILLIS,
        clock = clock,
    )

    val bridgeService: BridgeService = BridgeService(
        pipeline = requestPipeline,
        clock = clock,
        scope = serviceScope,
        requestStore = requestStore,
        duplicateDetector = duplicateDetector,
        audit = auditEmitter,
        outcomeReconciler = outcomeReconciler,
        resourceLimits = resourceLimits,
    ).also { service ->
        approvalCoordinator.setEligibilityCheck(service::isAwaitingApproval)
        // S6: when a session ends or is paused, its undispatched requests are cancelled.
        sessionService.addEndListener(UndispatchedRequestCanceller(service, serviceScope))
    }

    /**
     * Serves navigation commands from the relay over the same sessions, drafts, gate and request
     * pipeline as every other path (plan Phase E; `docs/x31/relay-adapter-design.md`). The pump
     * is the one consumer of the relay's events.
     */
    val relayNavigationAdapter = RelayNavigationAdapter(
        sessions = sessionService,
        gate = sessionAccessGate,
        capabilities = capabilityRegistry,
        commands = draftCommandService,
        bridge = bridgeService,
        routes = CapabilityRoutePort { capability, expiresAtMillis ->
            relayClient.registerCapabilityValue(capability, expiresAtMillis) is RelayCapabilityResult.Registered
        },
        linkBase = { RelayNavigationLinks.base(activeRelayConfig.get()) },
        clock = clock,
        alerts = operatorAlertPort,
    )

    init {
        sessionService.addEndListener(relayNavigationAdapter)
        val pump = RelayNavigationPump(
            mapper = RelayEnvelopeMapper(clock = clock),
            nextOutboundSeq = relayClient::nextOutboundSeq,
            send = relayClient::send,
            handle = relayNavigationAdapter::handle,
        )
        serviceScope.launch { pump.run(relayConnectionManager.events()) }
    }

    /** Builds one transport's view of the shared graph (F1). Nothing here is created per transport. */
    private fun bind(kind: TransportKind): TransportBinding = TransportBinding(
        kind = kind,
        bridge = bridgeService,
        accessGate = sessionAccessGate,
        policyEngine = policyEngine,
        policyConfig = policyConfig,
    )

    val localBinding: TransportBinding = bind(TransportKind.LOCALHOST)
    val relayBinding: TransportBinding = bind(TransportKind.RELAY)

    val localDiagnostics: LocalDiagnostics = LocalDiagnostics { _ -> }

    val localListenerFactory: LocalListenerFactory = KtorListenerFactory(
        clock = clock,
        diagnostics = localDiagnostics,
        agents = localBinding.accessGate,
        bridge = localBinding.bridge,
        limitsProvider = {
            LocalLimits(
                maxRequestBytes = resourceLimits.maxRequestBytes.coerceIn(1024L, 4_194_304L),
                maxResponseBytes = resourceLimits.maxResponseBytes.coerceIn(1024L, 8_388_608L),
                requestTimeoutSeconds = (resourceLimits.localRequestTimeoutMillis / 1_000L)
                    .toInt().coerceIn(1, 120),
                rateLimitPerMinute = resourceLimits.localRateLimitPerMinute.coerceIn(1, 600),
                globalRateLimitPerMinute = resourceLimits.localRateLimitGlobalPerMinute.coerceIn(1, 1200),
                healthRateLimitPerMinute = resourceLimits.localRateLimitHealthPerMinute.coerceIn(1, 600),
                failedAuthRateLimitPerMinute = resourceLimits.localRateLimitFailedAuthPerMinute.coerceIn(1, 600),
                maxSessionRateBuckets = resourceLimits.localRateSessionBucketsMax.coerceIn(1, 10_000),
                sessionRateBucketIdleMillis = resourceLimits.localRateSessionIdleMillis.coerceIn(60_000L, 3_600_000L),
                maxConcurrentRequests = resourceLimits.maxLocalHttpConcurrency.coerceAtLeast(1),
            )
        },
    )

    val localServer: LocalServer = LocalServer(
        listenerFactory = localListenerFactory,
        diagnostics = localDiagnostics,
    )

    // IR-002 / P13: discard a session's local rate-limit bucket when the session ends (S6 path).
    init {
        // localListenerFactory is a KtorListenerFactory; expose its rate limiter for cleanup.
        val factory = localListenerFactory as? KtorListenerFactory
        if (factory != null) {
            sessionService.addEndListener(
                SessionEndListener { ended ->
                    factory.rateLimiter.discardSession(ended.id)
                },
            )
        }
    }

    val networkMonitor: NetworkMonitor = NetworkMonitor(appContext)

    val bridgeServiceController: BridgeServiceController = BridgeServiceController(
        localServer = localServer,
        relayConnectionManager = relayConnectionManager,
        relayConfigProvider = { activeRelayConfig.get() },
        isRelayCredentialProvisioned = { relayDeviceCredentialManager.isProvisioned() },
        networkMonitor = networkMonitor,
        expireSessionsDue = { sessionService.expireDue() },
        pruneExpiredAudit = {
            try {
                roomAuditSink.pruneExpired()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                0
            }
        },
    )

    val selfTestRunner: SelfTestRunner = SelfTestRunner(
        policyConfig = policyConfig,
        relayConfig = { activeRelayConfig.get() },
        isCredentialProvisioned = { cls -> credentialVault.isProvisioned(cls) },
        serviceHealth = { bridgeServiceController.health.value },
        networkStatus = { networkMonitor.status.value },
        httpClient = relayHttpClient,
        nowMillis = clock::nowMillis,
    )

    /**
     * Stops the graph. Waits for [serviceScope] to finish its cancellation cleanup before closing
     * the stores that cleanup writes to. Must not be called from within [serviceScope].
     */
    suspend fun close() {
        runCatching { networkMonitor.stop() }
        runCatching { relayConnectionManager.stop() }
        serviceScope.coroutineContext.job.cancelAndJoin()
        database.close()
        policySnapshotStore.close()
    }

    private companion object {
        const val RELAY_PREFS_NAME = "gitana_relay_config"
        const val KEY_RELAY_ENABLED = "enabled"
        const val KEY_RELAY_URL = "connect_url"
        const val KEY_RELAY_DEVICE_ID = "device_id"
    }
}
