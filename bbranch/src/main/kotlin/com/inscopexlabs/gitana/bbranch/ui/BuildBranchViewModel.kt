package com.inscopexlabs.gitana.bbranch.ui

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.inscopexlabs.gitana.bbranch.application.ProvisionedTaskRepository
import com.inscopexlabs.gitana.bbranch.application.TaskTransitionBoundary
import com.inscopexlabs.gitana.bbranch.application.recovery.CredentialAwareRecoveryCoordinator
import com.inscopexlabs.gitana.bbranch.application.recovery.CredentialResumeReport
import com.inscopexlabs.gitana.bbranch.github.CredentialPersistence
import com.inscopexlabs.gitana.bbranch.github.CredentialStatus
import com.inscopexlabs.gitana.bbranch.github.GitHubTokenSource
import com.inscopexlabs.gitana.bbranch.github.NoOpCredentialPersistence
import com.inscopexlabs.gitana.bbranch.model.BuildBranchForm
import com.inscopexlabs.gitana.bbranch.model.BuildBranchUiState
import com.inscopexlabs.gitana.bbranch.setup.DraftSummary
import com.inscopexlabs.gitana.bbranch.setup.InMemoryTaskSetupDraftStore
import com.inscopexlabs.gitana.bbranch.setup.TaskPackageExportPreparation
import com.inscopexlabs.gitana.bbranch.setup.TaskSetupDraftStore
import com.inscopexlabs.gitana.bbranch.ui.dashboard.DashboardCounts
import com.inscopexlabs.gitana.bbranch.ui.dashboard.DashboardFilter
import com.inscopexlabs.gitana.bbranch.ui.dashboard.DashboardQueryState
import com.inscopexlabs.gitana.bbranch.ui.dashboard.DashboardSort
import com.inscopexlabs.gitana.bbranch.ui.dashboard.computeDashboardCounts
import com.inscopexlabs.gitana.bbranch.ui.dashboard.filterAndSortDashboardItems
import com.inscopexlabs.gitana.bbranch.workflow.BuildBranchCoordinator
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * The ViewModel of the Build Branch hub screen.
 *
 * Exposes dashboard query/count streams, credential state, and delegates home-item loading,
 * home actions, and legacy task lifecycle operations to cohesive internal collaborators.
 */
class BuildBranchViewModel(
    private val savedStateHandle: SavedStateHandle,
    private val coordinator: BuildBranchCoordinator,
    private val tokenSource: GitHubTokenSource,
    private val clipboard: BuildBranchClipboard,
    private val draftStore: TaskSetupDraftStore = InMemoryTaskSetupDraftStore(),
    private val credentialPersistence: CredentialPersistence = NoOpCredentialPersistence(),
    private val provisionedTaskRepository: ProvisionedTaskRepository? = null,
    private val share: BuildBranchShare? = null,
    private val transitionBoundary: TaskTransitionBoundary? = null,
    private val credentialRecovery: CredentialAwareRecoveryCoordinator? = null,
) : ViewModel() {

    private val _uiState = MutableStateFlow<BuildBranchUiState>(BuildBranchUiState.Loading)
    val uiState: StateFlow<BuildBranchUiState> = _uiState.stateIn(
        viewModelScope, SharingStarted.WhileSubscribed(5_000), BuildBranchUiState.Empty,
    )

    private val homeLoader = BuildBranchHomeItemsLoader(draftStore, provisionedTaskRepository, transitionBoundary)
    private val homeActions = BuildBranchHomeActions(
        draftStore, credentialPersistence, tokenSource, transitionBoundary,
        credentialRecovery, clipboard, share,
    )
    private val legacy = BuildBranchLegacyTaskController(
        coordinator = coordinator,
        tokenSource = tokenSource,
        credentialPersistence = credentialPersistence,
        clipboard = clipboard,
        publishState = { _uiState.value = it },
        onTaskUpdated = { reloadHomeItems() },
    )

    val form: StateFlow<BuildBranchForm> = combine(
        savedStateHandle.getStateFlow(KEY_REPOSITORY, ""),
        savedStateHandle.getStateFlow(KEY_TITLE, ""),
        savedStateHandle.getStateFlow(KEY_OBJECTIVE, ""),
        savedStateHandle.getStateFlow(KEY_OUTPUT_FILE_NAME, DEFAULT_OUTPUT_FILE_NAME),
    ) { repository, title, objective, outputFileName ->
        BuildBranchForm(repository, title, objective, outputFileName)
    }.stateIn(viewModelScope, SharingStarted.Eagerly, BuildBranchForm())

    private val _token = MutableStateFlow("")
    val token: StateFlow<String> = _token.asStateFlow()
    val credentialStatus: StateFlow<CredentialStatus> = credentialPersistence.status
    val credentialStatusMessage: StateFlow<String?> = credentialPersistence.statusMessage
    val hasSavedToken: StateFlow<Boolean> = credentialPersistence.hasSavedToken
    val credentialResumeReport: StateFlow<CredentialResumeReport?> =
        credentialRecovery?.resumeState ?: MutableStateFlow<CredentialResumeReport?>(null).asStateFlow()

    private val _hasUnsavedTokenInput = MutableStateFlow(false)
    val hasUnsavedTokenInput: StateFlow<Boolean> = _hasUnsavedTokenInput.asStateFlow()
    private val _credentialNotice = MutableStateFlow<BuildBranchCredentialNotice?>(null)
    val credentialNotice: StateFlow<BuildBranchCredentialNotice?> = _credentialNotice.asStateFlow()
    private val _credentialActionError = MutableStateFlow<String?>(null)
    val credentialActionError: StateFlow<String?> = _credentialActionError.asStateFlow()

    private val _drafts = MutableStateFlow<List<DraftSummary>>(emptyList())
    val drafts: StateFlow<List<DraftSummary>> = _drafts.asStateFlow()
    private val _homeTasks = MutableStateFlow<List<HomeTaskItem>>(emptyList())
    val homeTasks: StateFlow<List<HomeTaskItem>> = _homeTasks.asStateFlow()

    val dashboardQuery: StateFlow<DashboardQueryState> = combine(
        savedStateHandle.getStateFlow(KEY_DASHBOARD_FILTER, DashboardFilter.ALL.wireName),
        savedStateHandle.getStateFlow(KEY_DASHBOARD_SEARCH, ""),
        savedStateHandle.getStateFlow(KEY_DASHBOARD_SORT, DashboardSort.LAST_ACTIVITY.wireName),
    ) { filterWire, search, sortWire ->
        DashboardQueryState(
            filter = DashboardFilter.entries.firstOrNull { it.wireName == filterWire } ?: DashboardFilter.ALL,
            searchQuery = search,
            sort = DashboardSort.entries.firstOrNull { it.wireName == sortWire } ?: DashboardSort.LAST_ACTIVITY,
        )
    }.stateIn(viewModelScope, SharingStarted.Eagerly, DashboardQueryState())

    val dashboardCounts: StateFlow<DashboardCounts> = combine(_homeTasks, credentialResumeReport) { items, _ ->
        computeDashboardCounts(items)
    }.stateIn(viewModelScope, SharingStarted.Eagerly, computeDashboardCounts(emptyList()))

    val filteredHomeTasks: StateFlow<List<HomeTaskItem>> = combine(_homeTasks, dashboardQuery) { items, query ->
        filterAndSortDashboardItems(items, query)
    }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    private val _homeError = MutableStateFlow<String?>(null)
    val homeError: StateFlow<String?> = _homeError.asStateFlow()
    private val _homeNotice = MutableStateFlow<String?>(null)
    val homeNotice: StateFlow<String?> = _homeNotice.asStateFlow()
    private val _pendingDraftExport = MutableStateFlow<TaskPackageExportPreparation?>(null)
    val pendingDraftExport: StateFlow<TaskPackageExportPreparation?> = _pendingDraftExport.asStateFlow()

    private var lastAction: (suspend () -> Unit)? = null
    private var running = false

    init {
        viewModelScope.launch { credentialPersistence.load() }
        viewModelScope.launch { legacy.restoreTask() }
        viewModelScope.launch { reloadHomeItems() }
    }

    fun refreshTasks() { viewModelScope.launch { reloadHomeItems() } }
    fun refreshDrafts() = refreshTasks()
    fun dismissHomeError() { _homeError.value = null }
    fun dismissHomeNotice() { _homeNotice.value = null }
    fun dismissDraftExport() { _pendingDraftExport.value = null }
    fun dismissCredentialFeedback() { _credentialNotice.value = null; _credentialActionError.value = null }

    fun discardDraft(draftId: String) {
        viewModelScope.launch {
            _homeError.value = homeActions.discardDraft(draftId)
            reloadHomeItems()
        }
    }

    fun onDashboardFilterSelected(filter: DashboardFilter) { savedStateHandle[KEY_DASHBOARD_FILTER] = filter.wireName }
    fun onDashboardSearchQueryChanged(query: String) { savedStateHandle[KEY_DASHBOARD_SEARCH] = query }
    fun onDashboardSortSelected(sort: DashboardSort) { savedStateHandle[KEY_DASHBOARD_SORT] = sort.wireName }
    fun clearDashboardFilters() {
        savedStateHandle[KEY_DASHBOARD_FILTER] = DashboardFilter.ALL.wireName
        savedStateHandle[KEY_DASHBOARD_SEARCH] = ""
    }

    fun archiveTask(taskId: String) = setTaskArchived(taskId, true)
    fun unarchiveTask(taskId: String) = setTaskArchived(taskId, false)

    private fun setTaskArchived(taskId: String, archived: Boolean) {
        viewModelScope.launch {
            applyHomeOutcome(homeActions.setTaskArchived(taskId, archived), updateExport = false)
            reloadHomeItems()
        }
    }

    fun requestDraftExport(draftId: String) {
        viewModelScope.launch {
            _homeNotice.value = null
            applyHomeOutcome(homeActions.prepareDraftExport(draftId), updateExport = true)
        }
    }

    fun copyPendingDraftExport() {
        val pending = _pendingDraftExport.value ?: return
        _pendingDraftExport.value = null
        applyHomeOutcome(homeActions.copyDraftExport(pending), updateExport = false)
    }

    fun sharePendingDraftExport() {
        val pending = _pendingDraftExport.value ?: return
        _pendingDraftExport.value = null
        applyHomeOutcome(homeActions.shareDraftExport(pending), updateExport = false)
    }

    fun onRepositoryChanged(value: String) { savedStateHandle[KEY_REPOSITORY] = value }
    fun onTitleChanged(value: String) { savedStateHandle[KEY_TITLE] = value }
    fun onObjectiveChanged(value: String) { savedStateHandle[KEY_OBJECTIVE] = value }
    fun onOutputFileNameChanged(value: String) { savedStateHandle[KEY_OUTPUT_FILE_NAME] = value }

    fun onTokenChanged(value: String) {
        _token.value = value
        _hasUnsavedTokenInput.value = value.isNotBlank()
        _credentialActionError.value = null
        _credentialNotice.value = null
        tokenSource.setToken(value)
        if (_uiState.value is BuildBranchUiState.Error) legacy.clearErrorIfLoaded()
    }

    fun saveToken() { viewModelScope.launch { applyCredentialOutcome(homeActions.saveToken()) } }
    fun forgetSavedToken() { viewModelScope.launch { applyCredentialOutcome(homeActions.forgetSavedToken()) } }

    fun createTask() = start {
        legacy.createTask(
            repository = savedStateHandle.get<String>(KEY_REPOSITORY).orEmpty(),
            title = savedStateHandle.get<String>(KEY_TITLE).orEmpty(),
            objective = savedStateHandle.get<String>(KEY_OBJECTIVE).orEmpty(),
            outputFileName = savedStateHandle.get<String>(KEY_OUTPUT_FILE_NAME).orEmpty().ifBlank { DEFAULT_OUTPUT_FILE_NAME },
        )
    }
    fun copyAgentInstructions() = legacy.copyAgentInstructions()
    fun refreshTask() = start { legacy.refreshTask() }
    fun collectOutput(fileName: String) = start { legacy.collectOutput(fileName) }
    fun openCollectedOutput(fileName: String) { viewModelScope.launch { legacy.openCollectedOutput(fileName) } }
    fun dismissPreview() = legacy.dismissPreview()
    fun deleteTaskBranch() = start { legacy.deleteTaskBranch() }
    fun retry() { lastAction?.let(::start) }

    private fun start(action: suspend () -> Unit) {
        if (running) return
        running = true
        lastAction = action
        viewModelScope.launch {
            try {
                credentialPersistence.awaitLoaded()
                action()
            } finally {
                running = false
            }
        }
    }

    private suspend fun reloadHomeItems() {
        val loaded = homeLoader.load(
            legacyTask = legacy.legacyTask,
            parkedTasks = credentialResumeReport.value?.parkedTasks.orEmpty(),
        )
        _drafts.value = loaded.drafts
        _homeTasks.value = loaded.homeTasks
    }

    private fun applyCredentialOutcome(outcome: CredentialActionOutcome) {
        if (outcome.clearToken) {
            _token.value = ""
            _hasUnsavedTokenInput.value = false
        }
        _credentialNotice.value = outcome.notice
        _credentialActionError.value = outcome.error
    }

    private fun applyHomeOutcome(outcome: HomeFeedbackOutcome, updateExport: Boolean) {
        _homeNotice.value = outcome.notice
        _homeError.value = outcome.error
        if (updateExport) _pendingDraftExport.value = outcome.pendingExport
    }

    private companion object {
        const val DEFAULT_OUTPUT_FILE_NAME = "result.md"
        const val KEY_REPOSITORY = "bbranch.repository"
        const val KEY_TITLE = "bbranch.title"
        const val KEY_OBJECTIVE = "bbranch.objective"
        const val KEY_OUTPUT_FILE_NAME = "bbranch.outputFileName"
        const val KEY_DASHBOARD_FILTER = "bbranch.dashboard.filter"
        const val KEY_DASHBOARD_SEARCH = "bbranch.dashboard.search"
        const val KEY_DASHBOARD_SORT = "bbranch.dashboard.sort"
    }
}
