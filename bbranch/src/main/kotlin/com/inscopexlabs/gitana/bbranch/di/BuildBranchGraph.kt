package com.inscopexlabs.gitana.bbranch.di

import android.content.Context
import androidx.lifecycle.SavedStateHandle
import com.inscopexlabs.gitana.bbranch.github.BBranchGitHubClient
import com.inscopexlabs.gitana.bbranch.github.BBranchGitHubPort
import com.inscopexlabs.gitana.bbranch.github.GitHubTokenSource
import com.inscopexlabs.gitana.bbranch.github.InMemoryGitHubTokenSource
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
import com.inscopexlabs.gitana.bbranch.setup.FileTaskSetupDraftStore
import com.inscopexlabs.gitana.bbranch.setup.FileTemplateStore
import com.inscopexlabs.gitana.bbranch.setup.PublishedContractStore
import com.inscopexlabs.gitana.bbranch.setup.RepositoryHistoryStore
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
import com.inscopexlabs.gitana.bbranch.workflow.BuildBranchCoordinator
import com.inscopexlabs.gitana.bbranch.workflow.BuildBranchRecovery
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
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
 */
class BuildBranchGraph(
    context: Context,
    private val clipboard: BuildBranchClipboard = AndroidBuildBranchClipboard(context),
    private val share: BuildBranchShare = AndroidBuildBranchShare(context),
    private val clipboardReader: BuildBranchClipboardReader = AndroidBuildBranchClipboardReader(context),
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
    v31Adapters: V31Adapters = V31Adapters(),
) {

    private val appContext: Context = context.applicationContext

    /** The token holder that the provider adapter and the ViewModel share. */
    val tokenSource: GitHubTokenSource = InMemoryGitHubTokenSource()

    private val gitHub: BBranchGitHubPort = BBranchGitHubClient(
        tokenSource = tokenSource,
        dispatcher = dispatcher,
    )

    private val artifacts: ArtifactStore = FileArtifactStore(
        rootDirectory = File(appContext.filesDir, "bbranch"),
        dispatcher = dispatcher,
    )

    private val identity: TaskIdentityGenerator = DefaultTaskIdentityGenerator()

    private val records: TaskRecordStore = FileTaskRecordStore(
        rootDirectory = File(appContext.filesDir, "bbranch"),
        dispatcher = dispatcher,
    )

    private val recovery: BuildBranchRecovery = BuildBranchRecovery(
        gitHub = gitHub,
        dispatcher = dispatcher,
    )

    private val drafts: TaskSetupDraftStore = FileTaskSetupDraftStore(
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
        adapters = v31Adapters,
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
    )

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
        clipboard = clipboard,
        share = share,
        clipboardReader = clipboardReader,
        committer = committer,
        archive = archive,
        diffChecker = diffChecker,
        patchAdmission = patchAdmissionService,
        patchApplication = patchApplicationService,
    )
}
