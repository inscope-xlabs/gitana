package com.inscopexlabs.gitana.bbranch.di

import com.inscopexlabs.gitana.bbranch.rorg.RepositoryAccessPort
import com.inscopexlabs.gitana.bbranch.rorg.NoOpRepositoryAccessPort
import com.inscopexlabs.gitana.bbranch.rorg.HandoffAccessProvider
import com.inscopexlabs.gitana.bbranch.rorg.FileAccessPreferenceStore
import android.content.Context
import android.util.Log
import androidx.lifecycle.SavedStateHandle
import com.inscopexlabs.gitana.bbranch.application.ProvisionedTaskRepository
import com.inscopexlabs.gitana.bbranch.application.RoomProvisionedTaskRepository
import com.inscopexlabs.gitana.bbranch.application.RoomTaskTransitionBoundary
import com.inscopexlabs.gitana.bbranch.application.TaskTransitionBoundary
import com.inscopexlabs.gitana.bbranch.data.database.BuildBranchDatabase
import com.inscopexlabs.gitana.bbranch.data.migration.LegacyStorageMigrator
import com.inscopexlabs.gitana.bbranch.storage.CutoverTaskRecordStore
import com.inscopexlabs.gitana.bbranch.ledger.AuditLedger
import com.inscopexlabs.gitana.bbranch.ledger.RoomAuditLedger
import com.inscopexlabs.gitana.bbranch.ui.ledger.LedgerViewModel
import com.inscopexlabs.gitana.bbranch.github.BBranchGitHubClient
import com.inscopexlabs.gitana.bbranch.github.BBranchGitHubPort
import com.inscopexlabs.gitana.bbranch.github.CredentialPersistence
import com.inscopexlabs.gitana.bbranch.github.FileSecureTokenStore
import com.inscopexlabs.gitana.bbranch.github.GitHubTokenSource
import com.inscopexlabs.gitana.bbranch.github.PersistentGitHubTokenSource
import com.inscopexlabs.gitana.bbranch.github.SecureTokenStore
import com.inscopexlabs.gitana.bbranch.delivery.EffectiveDiffChecker
import com.inscopexlabs.gitana.bbranch.delivery.GitDataCommitter
import com.inscopexlabs.gitana.bbranch.delivery.VerifiedArchive
import com.inscopexlabs.gitana.bbranch.delivery.patch.PatchAdmissionService
import com.inscopexlabs.gitana.bbranch.delivery.patch.PatchApplicationService
import com.inscopexlabs.gitana.bbranch.provision.ContractProvisioner
import com.inscopexlabs.gitana.bbranch.provision.FileOperationJournal
import com.inscopexlabs.gitana.bbranch.provision.OperationJournal
import com.inscopexlabs.gitana.bbranch.setup.FilePublishedContractStore
import com.inscopexlabs.gitana.bbranch.setup.FileRepositoryHistoryStore
import com.inscopexlabs.gitana.bbranch.setup.FileTaskInputStore
import com.inscopexlabs.gitana.bbranch.setup.FileTaskSetupDraftStore
import com.inscopexlabs.gitana.bbranch.setup.TaskInputStore
import com.inscopexlabs.gitana.bbranch.setup.FileTemplateStore
import com.inscopexlabs.gitana.bbranch.setup.PublishedContractStore
import com.inscopexlabs.gitana.bbranch.setup.RepositoryHistoryStore
import com.inscopexlabs.gitana.bbranch.setup.TaskPackageImportViewModel
import com.inscopexlabs.gitana.bbranch.setup.TaskSetupDraftStore
import com.inscopexlabs.gitana.bbranch.setup.TaskSetupViewModel
import com.inscopexlabs.gitana.bbranch.setup.TemplateStore
import com.inscopexlabs.gitana.bbranch.storage.ArtifactStore
import com.inscopexlabs.gitana.bbranch.storage.FileArtifactStore
import com.inscopexlabs.gitana.bbranch.storage.FileTaskRecordStore
import com.inscopexlabs.gitana.bbranch.storage.TaskRecordStore
import com.inscopexlabs.gitana.bbranch.task.AgentPromptBuilder
import com.inscopexlabs.gitana.bbranch.task.DefaultTaskIdentityGenerator
import com.inscopexlabs.gitana.bbranch.task.TaskIdentityGenerator
import com.inscopexlabs.gitana.bbranch.ui.AndroidBuildBranchClipboard
import com.inscopexlabs.gitana.bbranch.ui.AndroidBuildBranchClipboardReader
import com.inscopexlabs.gitana.bbranch.ui.AndroidBuildBranchShare
import com.inscopexlabs.gitana.bbranch.ui.BuildBranchClipboard
import com.inscopexlabs.gitana.bbranch.ui.BuildBranchClipboardReader
import com.inscopexlabs.gitana.bbranch.ui.BuildBranchShare
import com.inscopexlabs.gitana.bbranch.ui.BuildBranchViewModel
import com.inscopexlabs.gitana.bbranch.ui.task.TaskViewModel
import com.inscopexlabs.gitana.bbranch.v31.delivery.StructuralAcceptanceRunner
import com.inscopexlabs.gitana.bbranch.v31.github.GitHubDeliveryBranchCommitter
import com.inscopexlabs.gitana.bbranch.v31.github.GitHubOperatorIdentityVerifier
import com.inscopexlabs.gitana.bbranch.v31.github.GitHubPullRequestClient
import com.inscopexlabs.gitana.bbranch.v31.github.GitHubTargetBranchReader
import com.inscopexlabs.gitana.bbranch.v31.github.GitHubTaskHeadReader
import com.inscopexlabs.gitana.bbranch.v31.github.GitHubTransferCommitter
import com.inscopexlabs.gitana.bbranch.v31.transfer.FileOperatorDirectory
import com.inscopexlabs.gitana.bbranch.v31.workflow.PatternSecretScanner
import com.inscopexlabs.gitana.bbranch.workflow.BuildBranchCoordinator
import com.inscopexlabs.gitana.bbranch.workflow.BuildBranchRecovery
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.io.File

/**
 * The composition root of the Build Branch module.
 *
 * The graph builds the workflow, the provider adapter, the stores and the ViewModel, and it
 * does so with constructor injection only. Nothing in the module reaches for a global, so a
 * test can build the same objects with fakes (coding standards, Standard 2, Stage 5).
 *
 * The provider adapter is the real GitHub client, and the artifacts are written into the
 * private storage of the app, so that a collected file survives a restart of the app.
 *
 * The graph builds the adapters of the trusted paths of POC v3.1 as well, and they are the
 * real ones: the provider-backed readers and committers of the transfer and of the
 * delivery, and the verifier of the identity of an operator that asks the provider who a
 * credential speaks for. The operator directory is the persisted one of the private
 * storage of the app, and it is empty until an operator is configured, so the two
 * authorities that need a directory refuse every decision until then.
 *
 * @param v31Adapters the adapters of the trusted paths. When it is null, the graph builds
 *   the real, provider-backed adapters.
 */
class BuildBranchGraph(
    context: Context,
    private val clipboard: BuildBranchClipboard = AndroidBuildBranchClipboard(context),
    private val share: BuildBranchShare = AndroidBuildBranchShare(context),
    private val clipboardReader: BuildBranchClipboardReader = AndroidBuildBranchClipboardReader(context),
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
    v31Adapters: V31Adapters? = null,
    secureTokenStore: SecureTokenStore? = null,
    database: BuildBranchDatabase? = null,
    private val repositoryAccess: RepositoryAccessPort = NoOpRepositoryAccessPort,
) {

    private val appContext: Context = context.applicationContext
    private val graphScope = CoroutineScope(SupervisorJob() + dispatcher)

    /** Room database for Build Branch orchestration state (migrated explicitly, never destructive). */
    val database: BuildBranchDatabase = database ?: BuildBranchDatabase.build(appContext)

    private val tokenStore: SecureTokenStore = secureTokenStore ?: FileSecureTokenStore(
        rootDirectory = File(appContext.noBackupFilesDir, "bbranch"),
        dispatcher = dispatcher,
    )

    private val persistentTokenSource = PersistentGitHubTokenSource(store = tokenStore)

    /** The token holder that the provider adapter and the ViewModels share. */
    val tokenSource: GitHubTokenSource = persistentTokenSource

    /** Explicit lifecycle controller for the persisted GitHub credential. */
    val credentialPersistence: CredentialPersistence = persistentTokenSource

    /**
     * The durable audit ledger of every task (proof of concept). One instance serves the whole
     * application, because the ledger orders its appends with a lock that belongs to the instance.
     */
    val auditLedger: AuditLedger = RoomAuditLedger(
        ledger = this.database.auditLedgerDao(),
        events = this.database.taskEventDao(),
        database = this.database,
        extraSecretsProvider = { listOfNotNull(tokenSource.currentToken()) },
    )

    /**
     * Single authoritative transition boundary for Build Branch lifecycle state (P3.1/P3.2/P3.3).
     * Redacts active GitHub token values from events and ledger rows as defense in depth.
     */
    val transitionBoundary: TaskTransitionBoundary = RoomTaskTransitionBoundary(
        database = this.database,
        extraSecretsProvider = { listOfNotNull(tokenSource.currentToken()) },
    )

    /** Single persistence boundary for provisioned task progress (Stage 1 / PIR-003 / P3.3). */
    val provisionedTaskRepository: ProvisionedTaskRepository = RoomProvisionedTaskRepository(
        database = this.database,
        transitionBoundary = transitionBoundary,
    )

    init {
        graphScope.launch {
            credentialPersistence.load()
        }
    }

    private val gitHub: BBranchGitHubPort = BBranchGitHubClient(
        tokenSource = tokenSource,
        dispatcher = dispatcher,
    )

    /**
     * The directory of the operators that may sign off and that may resolve.
     *
     * The directory is persisted in the private storage of the app and it is empty until
     * an operator is configured. The authenticated user of the app is never added to it
     * automatically.
     *
     * The graph exposes it, so that the host can write a role into it with
     * [FileOperatorDirectory.grant] once it decides who may sign off. Nothing in the app
     * calls that method on its own.
     */
    val operatorDirectory: FileOperatorDirectory = FileOperatorDirectory(
        file = File(appContext.filesDir, "bbranch/v31/operators.json"),
        dispatcher = dispatcher,
    )

    private val artifacts: ArtifactStore = FileArtifactStore(
        rootDirectory = File(appContext.filesDir, "bbranch"),
        dispatcher = dispatcher,
    )

    private val identity: TaskIdentityGenerator = DefaultTaskIdentityGenerator()

    /** Imports the legacy stores into Room before the first use of a task record (P3.5). */
    private val legacyMigrator = LegacyStorageMigrator(
        rootDirectory = File(appContext.filesDir, "bbranch"),
        database = this.database,
    )

    /** Legacy task records are read and no longer written (P3.5, MIG-6). */
    private val records: TaskRecordStore = CutoverTaskRecordStore(
        legacy = FileTaskRecordStore(
            rootDirectory = File(appContext.filesDir, "bbranch"),
            dispatcher = dispatcher,
        ),
        database = this.database,
        boundary = transitionBoundary,
        migrate = { legacyMigrator.migrate() },
    )

    private val recovery: BuildBranchRecovery = BuildBranchRecovery(
        gitHub = gitHub,
        dispatcher = dispatcher,
    )

    /** Read-only per-operation reconciler against GitHub (P4.1, spec §8.3, DEL-2). */
    val operationReconciler: com.inscopexlabs.gitana.bbranch.application.recovery.OperationReconciler =
        com.inscopexlabs.gitana.bbranch.application.recovery.OperationReconciler(gitHub = gitHub)

    /** Coordinates startup/manual recovery and operator resolution via [transitionBoundary] (P4.1, RCV-3, RCV-5). */
    val recoveryCoordinator: com.inscopexlabs.gitana.bbranch.application.recovery.TaskRecoveryCoordinator =
        com.inscopexlabs.gitana.bbranch.application.recovery.TaskRecoveryCoordinator(
            boundary = transitionBoundary,
            reconciler = operationReconciler,
        )

    /** Gates recovery/resume on token availability and per-repository access checks (P4.2, CRD-1..3). */
    val credentialAwareRecoveryCoordinator: com.inscopexlabs.gitana.bbranch.application.recovery.CredentialAwareRecoveryCoordinator =
        com.inscopexlabs.gitana.bbranch.application.recovery.CredentialAwareRecoveryCoordinator(
            boundary = transitionBoundary,
            gitHub = gitHub,
            tokenSource = tokenSource,
            credentialPersistence = credentialPersistence,
            recoveryCoordinator = recoveryCoordinator,
        )

    private val drafts: TaskSetupDraftStore = FileTaskSetupDraftStore(
        rootDirectory = File(appContext.filesDir, "bbranch"),
        dispatcher = dispatcher,
    )

    private val taskInputs: TaskInputStore = FileTaskInputStore(
        rootDirectory = File(appContext.filesDir, "bbranch"),
        dispatcher = dispatcher,
    )

    private val publishedContracts: PublishedContractStore = FilePublishedContractStore(
        rootDirectory = File(appContext.filesDir, "bbranch"),
        dispatcher = dispatcher,
    )

    private val templates: TemplateStore = FileTemplateStore(
        rootDirectory = File(appContext.filesDir, "bbranch"),
        dispatcher = dispatcher,
    )

    private val repositoryHistory: RepositoryHistoryStore = FileRepositoryHistoryStore(
        rootDirectory = File(appContext.filesDir, "bbranch"),
        dispatcher = dispatcher,
    )

    private val journal: OperationJournal = FileOperationJournal(
        rootDirectory = File(appContext.filesDir, "bbranch"),
        dispatcher = dispatcher,
    )

    private val provisioner: ContractProvisioner = ContractProvisioner(
        gitHub = gitHub,
        journal = journal,
        identity = identity,
    )

    private val committer: GitDataCommitter = GitDataCommitter(
        gitHub = gitHub,
        journal = journal,
    )

    private val archive: VerifiedArchive = VerifiedArchive(
        rootDirectory = File(appContext.filesDir, "bbranch"),
        dispatcher = dispatcher,
    )

    private val diffChecker: EffectiveDiffChecker = EffectiveDiffChecker(gitHub = gitHub)

    private val patchAdmissionService: PatchAdmissionService = PatchAdmissionService(gitHub = gitHub)

    private val patchApplicationService: PatchApplicationService = PatchApplicationService(
        gitHub = gitHub,
        journal = journal,
    )

    /**
     * The POC v3.1 services: the trusted record store, the provisioners, the response
     * intake, and, once their adapters exist, the sign-off, transfer and delivery paths.
     */
    val v31: V31Graph = V31Graph(
        gitHub = gitHub,
        journal = journal,
        rootDirectory = File(appContext.filesDir, "bbranch/v31"),
        adapters = v31Adapters ?: V31Adapters(
            taskHeads = GitHubTaskHeadReader(gitHub = gitHub),
            transferCommitter = GitHubTransferCommitter(
                gitHub = gitHub,
                journal = journal,
            ),
            targetHeads = GitHubTargetBranchReader(gitHub = gitHub),
            deliveryCommitter = GitHubDeliveryBranchCommitter(
                gitHub = gitHub,
                journal = journal,
            ),
            pullRequests = GitHubPullRequestClient(gitHub = gitHub),
            operatorVerifier = GitHubOperatorIdentityVerifier(gitHub = gitHub),
            operatorDirectory = operatorDirectory,
            secretScan = PatternSecretScanner(),
            acceptanceRunner = StructuralAcceptanceRunner(),
        ),
        transitionBoundary = transitionBoundary,
    )

    /** The coordinator that owns the workflow of the POC. */
    val coordinator: BuildBranchCoordinator = BuildBranchCoordinator(
        gitHub = gitHub,
        artifacts = artifacts,
        identity = identity,
        promptBuilder = AgentPromptBuilder(),
        dispatcher = dispatcher,
        records = records,
        recovery = recovery,
        journal = journal,
        transitionBoundary = transitionBoundary,
    )

    /**
     * Recovery at app start (RCV-3): once the stored token has loaded, unfinished operations are
     * recovered, or parked as awaiting a credential. It is declared last, after everything it uses.
     */
    internal val startupRecovery: Job = graphScope.launch {
        try {
            // Reading the records runs the one-time legacy import before tasks are listed.
            records.loadTask()
            credentialAwareRecoveryCoordinator.resumePendingWork()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            // Only the type is logged: a message could carry repository or credential detail.
            Log.w("BuildBranch", "Start-up recovery failed: " + error.javaClass.simpleName)
        }
    }

    /** What an agent reading a task through RORG needs to know. */
    data class TaskAccessInfo(val repository: String, val branch: String, val readPaths: List<String>)

    suspend fun branchHead(repository: String, branch: String): String? = gitHub.readBranchHead(
        com.inscopexlabs.gitana.bbranch.model.RepositoryRef(
            repository.substringBefore('/'),
            repository.substringAfter('/'),
        ),
        branch,
    )

    suspend fun taskAccessInfo(taskId: String): TaskAccessInfo? {
        val task = provisionedTaskRepository.load(taskId)?.provisioned ?: return null
        val paths = task.writtenPaths.map { if ('/' in it) it.substringBeforeLast('/') else it }.distinct()
        return TaskAccessInfo(task.repository, task.branch, paths)
    }

    /** True once the task can no longer need repository access: finished, removed or branch deleted. */
    suspend fun isTaskEnded(taskId: String): Boolean {
        val snapshot = transitionBoundary.getSnapshot(taskId)
            ?: return provisionedTaskRepository.load(taskId) == null
        return snapshot.phase.isTerminal || snapshot.archived ||
            snapshot.branch?.state?.name?.contains("DELETED") == true
    }

    /**
     * Builds the ViewModel the screen uses.
     *
     * @param savedStateHandle the saved state of the screen, so that the operator input
     * survives the process death of the app.
     */
    fun buildViewModel(savedStateHandle: SavedStateHandle): BuildBranchViewModel = BuildBranchViewModel(
        savedStateHandle = savedStateHandle,
        coordinator = coordinator,
        tokenSource = tokenSource,
        clipboard = clipboard,
        draftStore = drafts,
        credentialPersistence = credentialPersistence,
        provisionedTaskRepository = provisionedTaskRepository,
        share = share,
        transitionBoundary = transitionBoundary,
        credentialRecovery = credentialAwareRecoveryCoordinator,
    )

    /**
     * Builds the ViewModel for importing a `bbranch-task-package` document as local drafts.
     *
     * Intentionally wired without GitHub, provisioner, or provisioned-task repository access.
     */
    fun buildTaskPackageImportViewModel(): TaskPackageImportViewModel = TaskPackageImportViewModel(
        draftStore = drafts,
        identity = identity,
        clipboard = clipboard,
        clipboardReader = clipboardReader,
    )

    /**
     * Builds the ViewModel of the guided setup.
     *
     * @param savedStateHandle the saved state of the screen, so that the step of the
     * wizard survives the process death of the app.
     */
    fun buildTaskSetupViewModel(savedStateHandle: SavedStateHandle): TaskSetupViewModel = TaskSetupViewModel(
        savedStateHandle = savedStateHandle,
        draftStore = drafts,
        publishedStore = publishedContracts,
        templateStore = templates,
        repositoryHistory = repositoryHistory,
        gitHub = gitHub,
        tokenSource = tokenSource,
        identity = identity,
        provisioner = provisioner,
        credentialPersistence = credentialPersistence,
        provisionedTaskRepository = provisionedTaskRepository,
        inputStore = taskInputs,
        operationJournal = journal,
        clipboard = clipboard,
        ledger = auditLedger,
        transitionBoundary = transitionBoundary,
        credentialRecovery = credentialAwareRecoveryCoordinator,
    )

    /**
     * Builds the ViewModel for a single provisioned task screen, keyed by [taskId].
     */
    fun buildTaskViewModel(
        taskId: String,
        savedStateHandle: SavedStateHandle,
    ): TaskViewModel = TaskViewModel(
        taskId = taskId,
        savedStateHandle = savedStateHandle,
        provisionedTaskRepository = provisionedTaskRepository,
        gitHub = gitHub,
        clipboard = clipboard,
        share = share,
        clipboardReader = clipboardReader,
        committer = committer,
        archive = archive,
        diffChecker = diffChecker,
        patchAdmission = patchAdmissionService,
        patchApplication = patchApplicationService,
        credentialPersistence = credentialPersistence,
        ledger = auditLedger,
        identity = identity,
        transitionBoundary = transitionBoundary,
        inputStore = taskInputs,
        handoffAccess = handoffAccess(),
        credentialRecovery = credentialAwareRecoveryCoordinator,
    )

    /** Automatic repository access, or null when the host has no gateway support. */
    private fun handoffAccess(): HandoffAccessProvider? {
        if (repositoryAccess === NoOpRepositoryAccessPort) return null
        return HandoffAccessProvider(
            port = repositoryAccess,
            preferences = FileAccessPreferenceStore(File(appContext.filesDir, "bbranch"), dispatcher),
            branchHead = ::branchHead,
            isPrivate = { repository ->
                gitHub.readRepository(
                    com.inscopexlabs.gitana.bbranch.model.RepositoryRef(
                        repository.substringBefore('/'),
                        repository.substringAfter('/'),
                    ),
                ).isPrivate
            },
        )
    }

    /** Builds the ViewModel of the audit ledger screen of [taskId]. */
    fun buildLedgerViewModel(taskId: String): LedgerViewModel = LedgerViewModel(
        taskId = taskId,
        ledger = auditLedger,
        clipboard = clipboard,
        share = share,
    )
}
