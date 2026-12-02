package com.inscopexlabs.gitana.gitbridge.di

import android.content.Context
import com.inscopexlabs.gitana.gitbridge.approval.AndroidApprovalNotifier
import com.inscopexlabs.gitana.gitbridge.approval.ApprovalCoordinator
import com.inscopexlabs.gitana.gitbridge.approval.ApprovalNotifier
import com.inscopexlabs.gitana.gitbridge.approval.ApprovalNotificationReceiver
import com.inscopexlabs.gitana.gitbridge.contracts.credential.CredentialClass
import com.inscopexlabs.gitana.gitbridge.contracts.envelope.RequestEnvelope
import com.inscopexlabs.gitana.gitbridge.contracts.error.BridgeError
import com.inscopexlabs.gitana.gitbridge.contracts.error.BridgeException
import com.inscopexlabs.gitana.gitbridge.contracts.error.ErrorCategory
import com.inscopexlabs.gitana.gitbridge.contracts.error.ErrorCode
import com.inscopexlabs.gitana.gitbridge.contracts.error.ExecutionState
import com.inscopexlabs.gitana.gitbridge.contracts.tool.ToolResult
import com.inscopexlabs.gitana.gitbridge.core.application.AuditSink
import com.inscopexlabs.gitana.gitbridge.core.application.BridgeService
import com.inscopexlabs.gitana.gitbridge.core.application.DuplicateDetector
import com.inscopexlabs.gitana.gitbridge.core.application.GitHubAdapter
import com.inscopexlabs.gitana.gitbridge.core.application.InMemoryDuplicateRecordStore
import com.inscopexlabs.gitana.gitbridge.core.application.InMemoryWriteCoordinator
import com.inscopexlabs.gitana.gitbridge.core.application.RequestPipeline
import com.inscopexlabs.gitana.gitbridge.core.application.WriteCoordinator
import com.inscopexlabs.gitana.gitbridge.core.approval.ApprovalGate
import com.inscopexlabs.gitana.gitbridge.core.policy.PolicyConfig
import com.inscopexlabs.gitana.gitbridge.core.policy.PolicyConfigLoadResult
import com.inscopexlabs.gitana.gitbridge.core.policy.PolicyEngine
import com.inscopexlabs.gitana.gitbridge.core.policy.PolicyEngineImpl
import com.inscopexlabs.gitana.gitbridge.core.ports.ClockPort
import com.inscopexlabs.gitana.gitbridge.core.ports.CredentialStorePort
import com.inscopexlabs.gitana.gitbridge.core.session.InMemorySessionPlanRepository
import com.inscopexlabs.gitana.gitbridge.core.session.InMemorySessionRepository
import com.inscopexlabs.gitana.gitbridge.core.session.InMemoryTaskRepository
import com.inscopexlabs.gitana.gitbridge.core.session.LocalBearerIssuer
import com.inscopexlabs.gitana.gitbridge.core.session.PlanChannel
import com.inscopexlabs.gitana.gitbridge.core.session.SessionAccessGate
import com.inscopexlabs.gitana.gitbridge.core.session.SessionBootstrapper
import com.inscopexlabs.gitana.gitbridge.core.session.SessionPlanRepository
import com.inscopexlabs.gitana.gitbridge.core.session.SessionPlanService
import com.inscopexlabs.gitana.gitbridge.core.session.SessionRepository
import com.inscopexlabs.gitana.gitbridge.core.session.SessionService
import com.inscopexlabs.gitana.gitbridge.core.session.UndispatchedRequestCanceller
import com.inscopexlabs.gitana.gitbridge.core.session.TaskIntake
import com.inscopexlabs.gitana.gitbridge.core.session.TaskRepository
import com.inscopexlabs.gitana.gitbridge.github.GitHubBootstrapReader
import com.inscopexlabs.gitana.gitbridge.github.GitHubRepositoryInfoReader
import com.inscopexlabs.gitana.gitbridge.github.client.GitHubHttpClient
import com.inscopexlabs.gitana.gitbridge.local.KtorListenerFactory
import com.inscopexlabs.gitana.gitbridge.local.LocalDiagnostics
import com.inscopexlabs.gitana.gitbridge.local.LocalListenerFactory
import com.inscopexlabs.gitana.gitbridge.local.LocalServer
import com.inscopexlabs.gitana.gitbridge.storage.BridgeDatabase
import com.inscopexlabs.gitana.gitbridge.storage.audit.RoomAuditSink
import com.inscopexlabs.gitana.gitbridge.storage.policy.AndroidPolicySnapshotStore
import com.inscopexlabs.gitana.gitbridge.storage.policy.PolicyDataStore
import com.inscopexlabs.gitana.gitbridge.storage.request.RoomRequestStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import java.io.Closeable
import java.util.concurrent.atomic.AtomicReference

/**
 * Manual DI composition root. One coordinator and one BridgeService instance are
 * shared across transports; local transport does not depend on relay (RTB-29).
 *
 * Standard 2 – Stage 4: Every collaborator runs in the scope of its caller except
 *                       [serviceScope] (`RTB-D21`) and DataStore IO which are owned
 *                       and torn down cleanly by [close]. Holds only the application
 *                       context, never an Activity, so the graph can outlive a screen.
 * Standard 2 – Stage 5: The graph is the one place dependencies are bound: Room
 *                       request metadata store, DataStore policy store, clock,
 *                       notifier, policy engine, and transports. Session/task/plan
 *                       state stays strictly in memory (`Q10`).
 */
class BridgeGraph(context: Context) : Closeable {
    private val appContext: Context = context.applicationContext

    val clock: ClockPort = object : ClockPort {
        override fun nowMillis(): Long = System.currentTimeMillis()
    }

    /** Metadata-only Room database for request lifecycle records and audit history (`RTB-07`). */
    val database: BridgeDatabase = BridgeDatabase.open(appContext)
    val requestStore: RoomRequestStore = RoomRequestStore(database)
    val roomAuditSink: RoomAuditSink = RoomAuditSink(database.auditDao(), clock)

    /** Durable DataStore-backed policy store (`RTB-07`, `Q30`); defaults fail-closed until loaded. */
    private val policySnapshotStore: AndroidPolicySnapshotStore = AndroidPolicySnapshotStore.create(appContext)
    val policyDataStore: PolicyDataStore = PolicyDataStore(policySnapshotStore)
    private val activePolicyConfig = AtomicReference(PolicyConfig.default())

    /** One policy source for request evaluation, session planning, and session access. */
    private val policyConfig: () -> PolicyConfig = { activePolicyConfig.get() }

    /**
     * Loads persisted policy configuration from DataStore. Fails closed to [PolicyConfig.default]
     * (empty repository allow-list) if the persisted DataStore payload is corrupt or unreadable.
     */
    suspend fun loadPolicyConfig(): PolicyConfigLoadResult {
        val result = policyDataStore.load()
        when (result) {
            is PolicyConfigLoadResult.Ok -> activePolicyConfig.set(result.config)
            is PolicyConfigLoadResult.Failed -> activePolicyConfig.set(PolicyConfig.default())
        }
        return result
    }

    /**
     * Persists and activates a validated, version-incremented [PolicyConfig] via DataStore CAS.
     */
    suspend fun savePolicyConfig(config: PolicyConfig): PolicyConfigLoadResult {
        val result = policyDataStore.save(config)
        if (result is PolicyConfigLoadResult.Ok) {
            activePolicyConfig.set(result.config)
        }
        return result
    }

    fun currentPolicyConfig(): PolicyConfig = activePolicyConfig.get()

    val policyEngine: PolicyEngine = PolicyEngineImpl(policyConfig)

    val approvalNotifier: ApprovalNotifier = AndroidApprovalNotifier(appContext, clock = clock)

    val approvalCoordinator: ApprovalCoordinator = ApprovalCoordinator(
        notifier = approvalNotifier,
        clock = clock,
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
     * Fail-closed credential store until KeystoreCredentialVault (Phase F/vault) is implemented:
     * all verify checks return false and GitHub PAT access throws.
     */
    val credentialStore: CredentialStorePort = object : CredentialStorePort {
        override fun <T> withGitHubToken(block: (CharArray) -> T): T {
            throw BridgeException(
                BridgeError(
                    code = ErrorCode.NOT_IMPLEMENTED,
                    category = ErrorCategory.INTERNAL,
                    httpStatus = 501,
                    retryable = false,
                    executionState = ExecutionState.NOT_STARTED,
                    message = "Credential vault is not initialized.",
                ),
            )
        }

        override fun verify(credentialClass: CredentialClass, presented: CharArray): Boolean = false

        override fun revoke(credentialClass: CredentialClass) = Unit
    }

    /**
     * Session planning (S2). Held strictly in memory (`Q10`).
     */
    private val gitHubClient = GitHubHttpClient(credentialStore)

    val sessionPlanRepository: SessionPlanRepository = InMemorySessionPlanRepository()
    val sessionPlanService: SessionPlanService = SessionPlanService(
        intake = taskIntake,
        plans = sessionPlanRepository,
        repositories = GitHubRepositoryInfoReader(gitHubClient),
        policy = policyConfig,
        clock = clock,
    )

    private val unconfiguredGitHubAdapter: GitHubAdapter = object : GitHubAdapter {
        override suspend fun dispatch(request: RequestEnvelope, canonicalPath: String?): ToolResult {
            throw BridgeException(
                BridgeError(
                    code = ErrorCode.NOT_IMPLEMENTED,
                    category = ErrorCategory.INTERNAL,
                    httpStatus = 501,
                    retryable = false,
                    executionState = ExecutionState.NOT_STARTED,
                    message = "GitHub adapter is not wired in BridgeGraph.",
                ),
            )
        }
    }

    private val noopAuditSink: AuditSink = object : AuditSink {
        override suspend fun record(request: RequestEnvelope, result: ToolResult) = Unit
    }

    /**
     * Bootstrap (S3). Its writes use the same dispatch, audit and serialization as other
     * requests; the dispatch adapter is joined to GitHub in F1.
     */
    val sessionBootstrapper: SessionBootstrapper = SessionBootstrapper(
        plans = sessionPlanService,
        intake = taskIntake,
        reads = GitHubBootstrapReader(gitHubClient),
        github = unconfiguredGitHubAdapter,
        audit = noopAuditSink,
        writes = writeCoordinator,
        policy = policyConfig,
        clock = clock,
    )

    /**
     * Sessions (S4), held strictly in memory (`Q10`: process/service restart ends all sessions).
     * The relay issuer is added when the relay client is composed (F1).
     */
    val sessionRepository: SessionRepository = InMemorySessionRepository()
    val sessionService: SessionService = SessionService(
        plans = sessionPlanService,
        intake = taskIntake,
        sessions = sessionRepository,
        issuers = mapOf(PlanChannel.LOCAL to LocalBearerIssuer()),
        clock = clock,
    )

    /** The access gate every agent transport uses (S5). */
    val sessionAccessGate: SessionAccessGate = SessionAccessGate(sessionService, policyConfig)

    val requestPipeline: RequestPipeline = RequestPipeline(
        policyEngine = policyEngine,
        approvalGate = approvalGate,
        githubAdapter = unconfiguredGitHubAdapter,
        auditSink = noopAuditSink,
        writeCoordinator = writeCoordinator,
        clock = clock,
    )

    /** Where accepted agent requests continue after their route has answered (`RTB-D21`). */
    val serviceScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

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
    ).also { service ->
        approvalCoordinator.setEligibilityCheck(service::isAwaitingApproval)
        // S6: when a session ends or is paused, its undispatched requests are cancelled. Drafts and
        // relay links get their listeners when DraftCommandService and CapabilityRegistry are
        // composed (E-phase wiring, F1).
        sessionService.addEndListener(UndispatchedRequestCanceller(service, serviceScope))
    }

    val localDiagnostics: LocalDiagnostics = LocalDiagnostics { _ -> }

    val localListenerFactory: LocalListenerFactory = KtorListenerFactory(
        clock = clock,
        diagnostics = localDiagnostics,
        agents = sessionAccessGate,
        bridge = bridgeService,
    )

    val localServer: LocalServer = LocalServer(
        listenerFactory = localListenerFactory,
        diagnostics = localDiagnostics,
    )

    override fun close() {
        serviceScope.cancel()
        database.close()
        policySnapshotStore.close()
    }

    // TODO: vault, GitHubAdapter wiring (F1), RelayClient.
}
