package com.inscopexlabs.gitana.bbranch.ui

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.inscopexlabs.gitana.bbranch.application.ProvisionedTaskRepository
import com.inscopexlabs.gitana.bbranch.application.SetTaskArchivedCommand
import com.inscopexlabs.gitana.bbranch.application.TaskStatusLabel
import com.inscopexlabs.gitana.bbranch.application.TaskTransitionBoundary
import com.inscopexlabs.gitana.bbranch.application.recovery.CredentialAwareRecoveryCoordinator
import com.inscopexlabs.gitana.bbranch.application.recovery.CredentialResumeReport
import com.inscopexlabs.gitana.bbranch.domain.AttemptState
import com.inscopexlabs.gitana.bbranch.domain.TaskPhase
import com.inscopexlabs.gitana.bbranch.domain.TaskProfile
import com.inscopexlabs.gitana.bbranch.domain.TransitionActor
import com.inscopexlabs.gitana.bbranch.domain.TransitionResult
import com.inscopexlabs.gitana.bbranch.ui.dashboard.DashboardCounts
import com.inscopexlabs.gitana.bbranch.ui.dashboard.DashboardFilter
import com.inscopexlabs.gitana.bbranch.ui.dashboard.DashboardQueryState
import com.inscopexlabs.gitana.bbranch.ui.dashboard.DashboardSort
import com.inscopexlabs.gitana.bbranch.ui.dashboard.computeDashboardCounts
import com.inscopexlabs.gitana.bbranch.ui.dashboard.deriveAttentionReasons
import com.inscopexlabs.gitana.bbranch.ui.dashboard.filterAndSortDashboardItems
import com.inscopexlabs.gitana.bbranch.github.CredentialPersistence
import com.inscopexlabs.gitana.bbranch.github.CredentialStatus
import com.inscopexlabs.gitana.bbranch.github.GitHubTokenSource
import com.inscopexlabs.gitana.bbranch.github.NoOpCredentialPersistence
import com.inscopexlabs.gitana.bbranch.github.TokenDeleteResult
import com.inscopexlabs.gitana.bbranch.github.TokenWriteResult
import com.inscopexlabs.gitana.bbranch.model.BuildBranchErrorCode
import com.inscopexlabs.gitana.bbranch.model.BuildBranchFailure
import com.inscopexlabs.gitana.bbranch.model.BuildBranchForm
import com.inscopexlabs.gitana.bbranch.model.BuildBranchLifecycle
import com.inscopexlabs.gitana.bbranch.model.BuildBranchNotice
import com.inscopexlabs.gitana.bbranch.model.BuildBranchTask
import com.inscopexlabs.gitana.bbranch.model.BuildBranchTaskView
import com.inscopexlabs.gitana.bbranch.model.BuildBranchUiState
import com.inscopexlabs.gitana.bbranch.model.DeliveryState
import com.inscopexlabs.gitana.bbranch.model.DiscoveredOutput
import com.inscopexlabs.gitana.bbranch.model.RejectedOutput
import com.inscopexlabs.gitana.bbranch.model.StoredArtifact
import com.inscopexlabs.gitana.bbranch.setup.DraftSummary
import com.inscopexlabs.gitana.bbranch.setup.InMemoryTaskSetupDraftStore
import com.inscopexlabs.gitana.bbranch.setup.SetupStep
import com.inscopexlabs.gitana.bbranch.setup.TaskPackageExportPreparation
import com.inscopexlabs.gitana.bbranch.setup.TaskPackageExportPrepareResult
import com.inscopexlabs.gitana.bbranch.setup.TaskPackageExporter
import com.inscopexlabs.gitana.bbranch.setup.TaskSetupDraftStore
import com.inscopexlabs.gitana.bbranch.workflow.BuildBranchCoordinator
import com.inscopexlabs.gitana.bbranch.workflow.BuildBranchException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** Feedback notice for explicit credential persistence actions on the Build Branch screen. */
enum class BuildBranchCredentialNotice {
    /** The active GitHub token was encrypted and persisted on the device. */
    TOKEN_SAVED,

    /** The saved GitHub token and its Keystore key were deleted from the device. */
    TOKEN_REMOVED,
}

/** Whether a home screen entry opens the setup wizard, a provisioned task workspace, a dossier operator screen, or a legacy task. */
enum class HomeTaskKind {
    DRAFT,
    PROVISIONED,
    LEGACY,
    DOSSIER,
}

/**
 * Unified home screen item representing a local setup draft (including a published draft
 * that was never provisioned) or a durable task across both profiles.
 */
data class HomeTaskItem(
    val id: String,
    val title: String,
    val repository: String,
    val statusLabel: TaskStatusLabel,
    val kind: HomeTaskKind,
    val updatedAtMillis: Long,
    val step: SetupStep? = null,
    val profile: TaskProfile = TaskProfile.SINGLE_BRANCH,
    val phase: TaskPhase = TaskPhase.DRAFT,
    val attemptStates: Set<AttemptState> = emptySet(),
    val attentionReasons: List<String> = emptyList(),
    val archived: Boolean = false,
    val canToggleArchive: Boolean = false,
)

/**
 * The ViewModel of the Build Branch screen.
 *
 * The ViewModel owns the operator input, the lifecycle of the task and the result of the
 * last operation. The screen observes one [StateFlow] and dispatches the operator actions
 * as calls on this class (coding standards, Standard 1, Stage 2).
 *
 * Standard 1, Stage 3: every operation reports its failure as a typed
 * [BuildBranchFailure], the screen shows it, and a retry is offered when repeating the
 * operation is safe.
 *
 * Standard 2, Stage 4: the operator input lives in the [SavedStateHandle], so it survives
 * the process death of the app; the state is a hot flow that is shared with
 * [SharingStarted.WhileSubscribed], so the screen stops observing it while it is not
 * visible; every coroutine runs in [viewModelScope] and is cancelled with the ViewModel.
 * Standard 2, Stage 5: every dependency is a constructor parameter, so the ViewModel can be
 * driven by fakes without Robolectric.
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

    /**
     * The state the screen renders.
     *
     * The state is shared with [SharingStarted.WhileSubscribed]: while no screen observes it,
     * the upstream is not collected. The state itself lives in the ViewModel store, so a
     * configuration change does not repeat any provider call.
     */
    val uiState: StateFlow<BuildBranchUiState> = _uiState.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = BuildBranchUiState.Empty,
    )

    private val repositoryField = savedStateHandle.getStateFlow(KEY_REPOSITORY, "")
    private val titleField = savedStateHandle.getStateFlow(KEY_TITLE, "")
    private val objectiveField = savedStateHandle.getStateFlow(KEY_OBJECTIVE, "")
    private val outputFileNameField = savedStateHandle.getStateFlow(KEY_OUTPUT_FILE_NAME, DEFAULT_OUTPUT_FILE_NAME)

    /**
     * The operator input of the task form.
     *
     * The form is read from the [SavedStateHandle], so the operator does not lose the typed
     * task when the process is killed. The GitHub token is deliberately not part of this
     * state: a credential must not be written into the saved state of the app
     * (spec v3, section 8.7).
     *
     * The form is shared with [SharingStarted.Eagerly], because the saved state always has
     * to carry the current input, also while no screen observes it.
     */
    val form: StateFlow<BuildBranchForm> = combine(
        repositoryField,
        titleField,
        objectiveField,
        outputFileNameField,
    ) { repository, title, objective, outputFileName ->
        BuildBranchForm(repository, title, objective, outputFileName)
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.Eagerly,
        initialValue = BuildBranchForm(),
    )

    /**
     * The GitHub token typed into the current session field.
     *
     * Held in this dedicated stream and in [tokenSource] (in memory only until the operator
     * explicitly chooses Save token). It is never written into a task file or agent prompt,
     * and never part of [uiState] or [form] (ADD-004).
     */
    private val _token = MutableStateFlow("")
    val token: StateFlow<String> = _token.asStateFlow()

    /** Lifecycle status of the Keystore-backed persisted GitHub credential. */
    val credentialStatus: StateFlow<CredentialStatus> = credentialPersistence.status

    /** Optional status message describing an unreadable or GitHub-rejected credential. */
    val credentialStatusMessage: StateFlow<String?> = credentialPersistence.statusMessage

    /** True when an encrypted GitHub credential is stored on this device. */
    val hasSavedToken: StateFlow<Boolean> = credentialPersistence.hasSavedToken

    /** Latest credential-aware recovery report showing tasks awaiting credential or resumed (CRD-2, PIR-010). */
    val credentialResumeReport: StateFlow<CredentialResumeReport?> =
        credentialRecovery?.resumeState ?: MutableStateFlow<CredentialResumeReport?>(null).asStateFlow()

    private val _hasUnsavedTokenInput = MutableStateFlow(false)

    /** True when the operator typed an unsaved replacement token into the input field. */
    val hasUnsavedTokenInput: StateFlow<Boolean> = _hasUnsavedTokenInput.asStateFlow()

    private val _credentialNotice = MutableStateFlow<BuildBranchCredentialNotice?>(null)
    val credentialNotice: StateFlow<BuildBranchCredentialNotice?> = _credentialNotice.asStateFlow()

    private val _credentialActionError = MutableStateFlow<String?>(null)
    val credentialActionError: StateFlow<String?> = _credentialActionError.asStateFlow()

    private val _drafts = MutableStateFlow<List<DraftSummary>>(emptyList())

    /**
     * The drafts of the guided setup, for the list on the screen.
     *
     * A draft is written by the setup wizard on every change, and it is listed here so
     * that the operator can go back into a task that was not finished (addendum, stage 2).
     */
    val drafts: StateFlow<List<DraftSummary>> = _drafts.asStateFlow()

    private val _homeTasks = MutableStateFlow<List<HomeTaskItem>>(emptyList())

    /**
     * Unified newest-first list of local setup drafts (including published unprovisioned drafts)
     * and durable tasks (including terminal, archived, and dossier tasks) for the dashboard.
     */
    val homeTasks: StateFlow<List<HomeTaskItem>> = _homeTasks.asStateFlow()

    private val dashboardFilterKey = savedStateHandle.getStateFlow(KEY_DASHBOARD_FILTER, DashboardFilter.ALL.wireName)
    private val dashboardSearchKey = savedStateHandle.getStateFlow(KEY_DASHBOARD_SEARCH, "")
    private val dashboardSortKey = savedStateHandle.getStateFlow(KEY_DASHBOARD_SORT, DashboardSort.LAST_ACTIVITY.wireName)

    /** Active dashboard filter, search query, and sort mode (spec v2 §10.2, Q15 A). */
    val dashboardQuery: StateFlow<DashboardQueryState> = combine(
        dashboardFilterKey,
        dashboardSearchKey,
        dashboardSortKey,
    ) { filterWire, search, sortWire ->
        DashboardQueryState(
            filter = DashboardFilter.entries.firstOrNull { it.wireName == filterWire } ?: DashboardFilter.ALL,
            searchQuery = search,
            sort = DashboardSort.entries.firstOrNull { it.wireName == sortWire } ?: DashboardSort.LAST_ACTIVITY,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.Eagerly,
        initialValue = DashboardQueryState(),
    )

    /** Live counts across all §10.2 dashboard filters derived from [homeTasks]. */
    val dashboardCounts: StateFlow<DashboardCounts> = combine(
        _homeTasks,
        credentialResumeReport,
    ) { items, _ ->
        computeDashboardCounts(items)
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.Eagerly,
        initialValue = computeDashboardCounts(emptyList()),
    )

    /** Dashboard tasks after applying the active filter, search query, and sort order. */
    val filteredHomeTasks: StateFlow<List<HomeTaskItem>> = combine(
        _homeTasks,
        dashboardQuery,
    ) { items, query ->
        filterAndSortDashboardItems(items, query)
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.Eagerly,
        initialValue = emptyList(),
    )

    private val _homeError = MutableStateFlow<String?>(null)
    val homeError: StateFlow<String?> = _homeError.asStateFlow()

    private val _homeNotice = MutableStateFlow<String?>(null)
    val homeNotice: StateFlow<String?> = _homeNotice.asStateFlow()

    private val _pendingDraftExport = MutableStateFlow<TaskPackageExportPreparation?>(null)
    val pendingDraftExport: StateFlow<TaskPackageExportPreparation?> = _pendingDraftExport.asStateFlow()

    private var view: BuildBranchTaskView? = null
    private var legacyTask: BuildBranchTask? = null
    private var lastAction: (suspend () -> Unit)? = null
    private var running = false

    init {
        viewModelScope.launch { credentialPersistence.load() }
        // The screen opens with the stored task, reconciled with the provider.
        viewModelScope.launch { restoreTask() }
        viewModelScope.launch { reloadHomeItems() }
    }

    /** Reads the drafts of the guided setup and provisioned tasks again, newest first. */
    fun refreshTasks() {
        viewModelScope.launch {
            reloadHomeItems()
        }
    }

    /** Reads the drafts of the guided setup again, so that the list is up to date. */
    fun refreshDrafts() {
        refreshTasks()
    }

    /**
     * Removes only the local setup draft identified by [draftId]. Never deletes provisioned tasks
     * or remote branches.
     */
    fun discardDraft(draftId: String) {
        viewModelScope.launch {
            runCatching { draftStore.delete(draftId) }
                .onSuccess { _homeError.value = null }
                .onFailure { failure ->
                    _homeError.value = failure.message ?: "The draft could not be discarded."
                }
            reloadHomeItems()
        }
    }

    fun dismissHomeError() {
        _homeError.value = null
    }

    fun dismissHomeNotice() {
        _homeNotice.value = null
    }

    /** Selects the active §10.2 dashboard filter. */
    fun onDashboardFilterSelected(filter: DashboardFilter) {
        savedStateHandle[KEY_DASHBOARD_FILTER] = filter.wireName
    }

    /** Updates the case-insensitive search query across title, repository, and task ID (Q15 A). */
    fun onDashboardSearchQueryChanged(query: String) {
        savedStateHandle[KEY_DASHBOARD_SEARCH] = query
    }

    /** Selects the dashboard sort mode (Q15 A). */
    fun onDashboardSortSelected(sort: DashboardSort) {
        savedStateHandle[KEY_DASHBOARD_SORT] = sort.wireName
    }

    /** Resets dashboard filter and search back to defaults. */
    fun clearDashboardFilters() {
        savedStateHandle[KEY_DASHBOARD_FILTER] = DashboardFilter.ALL.wireName
        savedStateHandle[KEY_DASHBOARD_SEARCH] = ""
    }

    /**
     * Archives a terminal task through [transitionBoundary] (LIF-2, Q16 A).
     * Hides the task from active views without deleting any local or remote data.
     */
    fun archiveTask(taskId: String) {
        setTaskArchived(taskId = taskId, archived = true)
    }

    /**
     * Restores an archived task through [transitionBoundary] (LIF-2, Q16 A).
     */
    fun unarchiveTask(taskId: String) {
        setTaskArchived(taskId = taskId, archived = false)
    }

    private fun setTaskArchived(taskId: String, archived: Boolean) {
        val boundary = transitionBoundary ?: run {
            _homeError.value = "Archive is unavailable without a task transition boundary."
            return
        }
        viewModelScope.launch {
            val snapshot = runCatching { boundary.getSnapshot(taskId) }.getOrNull()
            if (snapshot == null) {
                _homeNotice.value = null
                _homeError.value = "The task could not be found."
                reloadHomeItems()
                return@launch
            }
            when (
                val result = boundary.setArchived(
                    SetTaskArchivedCommand(
                        taskId = taskId,
                        expectedRecordVersion = snapshot.recordVersion,
                        archived = archived,
                        actor = TransitionActor.OPERATOR,
                        reason = if (archived) "Archived from operator dashboard" else "Restored from operator dashboard",
                    ),
                )
            ) {
                is TransitionResult.Applied -> {
                    _homeError.value = null
                    _homeNotice.value = if (archived) {
                        "Task archived. Nothing was deleted; view it under Archived."
                    } else {
                        "Task restored from Archived."
                    }
                }
                is TransitionResult.Rejected -> {
                    _homeNotice.value = null
                    _homeError.value = result.error.message
                }
            }
            reloadHomeItems()
        }
    }

    /** Prepares a package export for the local draft identified by [draftId] without mutating it. */
    fun requestDraftExport(draftId: String) {
        viewModelScope.launch {
            _homeNotice.value = null
            val draft = runCatching { draftStore.load(draftId) }.getOrNull()
            if (draft == null) {
                _pendingDraftExport.value = null
                _homeError.value = "The draft could not be loaded for export."
                return@launch
            }
            when (val prepared = TaskPackageExporter.fromDraft(draft)) {
                is TaskPackageExportPrepareResult.Refused -> {
                    _pendingDraftExport.value = null
                    _homeError.value = prepared.reason
                }
                is TaskPackageExportPrepareResult.Ready -> {
                    _homeError.value = null
                    _pendingDraftExport.value = prepared.preparation
                }
            }
        }
    }

    /** Copies the prepared draft package JSON to the clipboard. */
    fun copyPendingDraftExport() {
        val pending = _pendingDraftExport.value ?: return
        _pendingDraftExport.value = null
        if (clipboard.copy(pending.renderedJson)) {
            _homeError.value = null
            _homeNotice.value = "Task package copied to the clipboard."
        } else {
            _homeNotice.value = null
            _homeError.value = "The task package could not be copied to the clipboard."
        }
    }

    /** Shares the prepared draft package JSON via the Android share sheet. */
    fun sharePendingDraftExport() {
        val pending = _pendingDraftExport.value ?: return
        _pendingDraftExport.value = null
        val port = share
        if (port != null && port.share(pending.title, pending.renderedJson)) {
            _homeError.value = null
            _homeNotice.value = "Task package shared."
        } else {
            _homeNotice.value = null
            _homeError.value = "The task package could not be shared."
        }
    }

    fun dismissDraftExport() {
        _pendingDraftExport.value = null
    }

    private suspend fun reloadHomeItems() {
        val loadedDrafts = runCatching { draftStore.list() }.getOrDefault(emptyList())
        val loadedProvisioned = runCatching {
            provisionedTaskRepository?.listAll().orEmpty()
        }.getOrDefault(emptyList())
        val allSnapshots = runCatching {
            transitionBoundary?.listAllTasks().orEmpty()
        }.getOrDefault(emptyList())
        val snapshotById = allSnapshots.associateBy { it.taskId }
        val parkedByTaskId = credentialResumeReport.value?.parkedTasks?.associateBy { it.taskId }.orEmpty()
        val provisionedIds = loadedProvisioned.mapTo(mutableSetOf()) { it.taskId }

        // A draft whose id has not been provisioned stays a Draft (even if publishedDigest != null).
        val draftItems = loadedDrafts
            .filter { it.id !in provisionedIds }
            .map { summary ->
                val snapshot = snapshotById[summary.id]
                HomeTaskItem(
                    id = summary.id,
                    title = summary.title,
                    repository = summary.repository,
                    statusLabel = TaskStatusLabel.DRAFT,
                    kind = HomeTaskKind.DRAFT,
                    updatedAtMillis = summary.updatedAtMillis,
                    step = summary.step,
                    profile = snapshot?.profile ?: TaskProfile.SINGLE_BRANCH,
                    phase = TaskPhase.DRAFT,
                    attemptStates = snapshot?.attempts?.mapTo(mutableSetOf()) { it.state }.orEmpty(),
                    attentionReasons = deriveAttentionReasons(
                        snapshot = snapshot,
                        parked = parkedByTaskId[summary.id],
                    ),
                    archived = false,
                    canToggleArchive = false,
                )
            }

        val provisionedItems = loadedProvisioned.map { record ->
            val snapshot = snapshotById[record.taskId]
            val phase = snapshot?.phase ?: TaskPhase.fromWire(record.phase) ?: TaskPhase.ACTIVE
            HomeTaskItem(
                id = record.taskId,
                title = record.provisioned.title,
                repository = record.provisioned.repository,
                statusLabel = record.statusLabel(),
                kind = HomeTaskKind.PROVISIONED,
                updatedAtMillis = maxOf(
                    record.updatedAtMillis,
                    record.createdAtMillis,
                    snapshot?.updatedAtMillis ?: 0L,
                ),
                profile = snapshot?.profile ?: TaskProfile.SINGLE_BRANCH,
                phase = phase,
                attemptStates = snapshot?.attempts?.mapTo(mutableSetOf()) { it.state }.orEmpty(),
                attentionReasons = deriveAttentionReasons(
                    snapshot = snapshot,
                    provisioned = record,
                    parked = parkedByTaskId[record.taskId],
                ),
                archived = snapshot?.archived == true,
                canToggleArchive = snapshot != null && phase.isTerminal,
            )
        }

        val activeLegacyId = legacyTask?.taskId?.takeIf { it.isNotBlank() && it !in provisionedIds }
        val legacyItems = legacyTask
            ?.takeIf { it.taskId == activeLegacyId }
            ?.let { task ->
                val snapshot = snapshotById[task.taskId]
                val phase = snapshot?.phase ?: legacyPhase(task)
                listOf(
                    HomeTaskItem(
                        id = task.taskId,
                        title = task.title,
                        repository = task.repository.fullName,
                        statusLabel = legacyStatusLabel(task),
                        kind = HomeTaskKind.LEGACY,
                        updatedAtMillis = maxOf(task.createdAtMillis, snapshot?.updatedAtMillis ?: 0L),
                        profile = snapshot?.profile ?: TaskProfile.SINGLE_BRANCH,
                        phase = phase,
                        attemptStates = snapshot?.attempts?.mapTo(mutableSetOf()) { it.state }.orEmpty(),
                        attentionReasons = deriveAttentionReasons(
                            snapshot = snapshot,
                            legacyTask = task,
                            parked = parkedByTaskId[task.taskId],
                        ),
                        archived = snapshot?.archived == true,
                        canToggleArchive = snapshot != null && phase.isTerminal,
                    ),
                )
            }
            .orEmpty()

        // A draft is listed from the draft store, so its stored task is not listed a second time.
        val draftIds = loadedDrafts.mapTo(mutableSetOf()) { it.id }
        val boundaryItems = allSnapshots
            .filter { snapshot ->
                snapshot.taskId !in provisionedIds &&
                    snapshot.taskId !in draftIds &&
                    snapshot.taskId != activeLegacyId
            }
            .map { snapshot ->
                HomeTaskItem(
                    id = snapshot.taskId,
                    title = snapshot.title,
                    repository = snapshot.repositorySlug,
                    statusLabel = phaseStatusLabel(snapshot.phase),
                    kind = if (snapshot.profile == TaskProfile.DOSSIER) {
                        HomeTaskKind.DOSSIER
                    } else {
                        HomeTaskKind.LEGACY
                    },
                    updatedAtMillis = maxOf(snapshot.updatedAtMillis, snapshot.createdAtMillis),
                    profile = snapshot.profile,
                    phase = snapshot.phase,
                    attemptStates = snapshot.attempts.mapTo(mutableSetOf()) { it.state },
                    attentionReasons = deriveAttentionReasons(
                        snapshot = snapshot,
                        parked = parkedByTaskId[snapshot.taskId],
                    ),
                    archived = snapshot.archived,
                    canToggleArchive = snapshot.phase.isTerminal,
                )
            }

        _drafts.value = loadedDrafts
        _homeTasks.value = (draftItems + provisionedItems + legacyItems + boundaryItems)
            .sortedByDescending { it.updatedAtMillis }
    }

    private fun phaseStatusLabel(phase: TaskPhase): TaskStatusLabel = when (phase) {
        TaskPhase.DRAFT -> TaskStatusLabel.DRAFT
        TaskPhase.FROZEN, TaskPhase.ACTIVE -> TaskStatusLabel.PROVISIONED
        TaskPhase.COLLECTING, TaskPhase.DELIVERING -> TaskStatusLabel.SUBMITTED
        TaskPhase.COMPLETE -> TaskStatusLabel.COMMITTED
        TaskPhase.ABORTED -> TaskStatusLabel.ABORTED
    }

    private fun legacyPhase(task: BuildBranchTask): TaskPhase = when {
        task.lifecycle == BuildBranchLifecycle.COMPLETE ||
            task.lifecycle == BuildBranchLifecycle.COLLECTED ||
            task.lifecycle == BuildBranchLifecycle.CLEANUP_PENDING ||
            task.deliveryState == DeliveryState.DELIVERED -> TaskPhase.COMPLETE
        task.lifecycle == BuildBranchLifecycle.OUTPUT_AVAILABLE ||
            task.lifecycle == BuildBranchLifecycle.WAITING_FOR_AGENT -> TaskPhase.COLLECTING
        task.lifecycle == BuildBranchLifecycle.FAILED -> TaskPhase.ABORTED
        else -> TaskPhase.ACTIVE
    }

    private fun legacyStatusLabel(task: BuildBranchTask): TaskStatusLabel = when {
        task.lifecycle == BuildBranchLifecycle.COMPLETE ||
            task.lifecycle == BuildBranchLifecycle.COLLECTED ||
            task.lifecycle == BuildBranchLifecycle.CLEANUP_PENDING ||
            task.deliveryState == DeliveryState.DELIVERED -> TaskStatusLabel.COMMITTED
        task.lifecycle == BuildBranchLifecycle.OUTPUT_AVAILABLE ||
            task.lifecycle == BuildBranchLifecycle.WAITING_FOR_AGENT -> TaskStatusLabel.SUBMITTED
        task.lifecycle == BuildBranchLifecycle.FAILED -> TaskStatusLabel.ABORTED
        else -> TaskStatusLabel.PROVISIONED
    }

    /** Records the repository the operator typed, in the owner/name form. */
    fun onRepositoryChanged(value: String) {
        savedStateHandle[KEY_REPOSITORY] = value
    }

    /** Records the task title the operator typed. */
    fun onTitleChanged(value: String) {
        savedStateHandle[KEY_TITLE] = value
    }

    /** Records the objective the operator typed. */
    fun onObjectiveChanged(value: String) {
        savedStateHandle[KEY_OBJECTIVE] = value
    }

    /** Records the expected output file name the operator typed. */
    fun onOutputFileNameChanged(value: String) {
        savedStateHandle[KEY_OUTPUT_FILE_NAME] = value
    }

    /**
     * Records the GitHub token in memory for the current session without persisting to disk.
     *
     * Never written to a task file, agent prompt, or log.
     */
    fun onTokenChanged(value: String) {
        _token.value = value
        _hasUnsavedTokenInput.value = value.isNotBlank()
        _credentialActionError.value = null
        _credentialNotice.value = null
        tokenSource.setToken(value)
        // A failure from before the token was entered must not keep the task off the screen.
        if (_uiState.value is BuildBranchUiState.Error && view != null) {
            view = view?.copy(busy = false, notice = null)
            publish()
        }
    }

    /** Explicitly encrypts and persists the active token into Keystore-backed storage. */
    fun saveToken() {
        viewModelScope.launch {
            when (val result = credentialPersistence.saveCurrent()) {
                is TokenWriteResult.Saved -> {
                    _token.value = ""
                    _hasUnsavedTokenInput.value = false
                    _credentialActionError.value = null
                    _credentialNotice.value = BuildBranchCredentialNotice.TOKEN_SAVED
                    credentialRecovery?.resumePendingWork()
                }

                is TokenWriteResult.Failed -> {
                    _credentialNotice.value = null
                    _credentialActionError.value = result.message
                }
            }
        }
    }

    /** Deletes the local encrypted credential and Keystore key and clears memory. */
    fun forgetSavedToken() {
        viewModelScope.launch {
            when (val result = credentialPersistence.forget()) {
                is TokenDeleteResult.Deleted -> {
                    _token.value = ""
                    _hasUnsavedTokenInput.value = false
                    tokenSource.setToken("")
                    _credentialActionError.value = null
                    _credentialNotice.value = BuildBranchCredentialNotice.TOKEN_REMOVED
                }

                is TokenDeleteResult.Failed -> {
                    _credentialNotice.value = null
                    _credentialActionError.value = result.message
                }
            }
        }
    }

    /** Clears transient credential notice/error banners. */
    fun dismissCredentialFeedback() {
        _credentialNotice.value = null
        _credentialActionError.value = null
    }

    /** Creates the task: provisions the branch and writes the task files. */
    fun createTask() {
        start(::createTaskNow)
    }

    /** Copies the agent handoff prompt to the clipboard. */
    fun copyAgentInstructions() {
        val prompt = view?.prompt ?: return
        if (clipboard.copy(prompt)) {
            setNotice(BuildBranchNotice.COPIED)
        } else {
            reportFailure(
                BuildBranchFailure.providerError(
                    "copyAgentInstructions",
                    "The agent instructions could not be copied to the clipboard.",
                    "clipboard",
                ),
            )
        }
    }

    /** Refreshes the task: lists the files the agent left under the output directory. */
    fun refreshTask() {
        start(::refreshTaskNow)
    }

    /** Downloads and archives one discovered output on the device. */
    fun collectOutput(fileName: String) {
        start { collectOutputNow(fileName) }
    }

    /** Opens a collected output so that the operator can inspect it. */
    fun openCollectedOutput(fileName: String) {
        val task = view?.task ?: return
        viewModelScope.launch {
            val bytes = coordinator.readCollected(task.taskId, task.executionId, fileName)
            if (bytes == null) {
                reportFailure(
                    BuildBranchFailure.localStorageError(
                        "openCollectedOutput",
                        "The collected file is no longer on the device.",
                        "artifact",
                    ),
                )
            } else {
                setView(
                    (view ?: return@launch).copy(
                        preview = bytes.toString(Charsets.UTF_8),
                        notice = BuildBranchNotice.OPENED,
                    ),
                )
            }
        }
    }

    /** Closes the preview of a collected output. */
    fun dismissPreview() {
        view = view?.copy(preview = null)
        publish()
    }

    /** Deletes the disposable task branch. */
    fun deleteTaskBranch() {
        start(::deleteTaskBranchNow)
    }

    /** Repeats the operation that failed, when repeating it is safe. */
    fun retry() {
        val action = lastAction ?: return
        start(action)
    }

    /**
     * Runs [action] unless another operation is still running.
     *
     * The guard is what keeps a double tap on **Create task** from provisioning two branches
     * (POC plan, section 10: "Duplicate create action does not silently create multiple
     * branches").
     */
    private fun start(action: suspend () -> Unit) {
        if (running) {
            return
        }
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

    /**
     * Reads the stored task and shows it.
     *
     * The task survives the process death of the app, and the reconciliation makes sure that
     * the state that the screen shows is the state that the provider agrees with
     * (spec v3, section 12.3).
     */
    private suspend fun restoreTask() {
        credentialPersistence.awaitLoaded()
        coordinator.resumeTask().fold(
            onSuccess = { task ->
                if (task == null) {
                    publish()
                } else {
                    legacyTask = task
                    view = BuildBranchTaskView(
                        task = task,
                        prompt = coordinator.handoffPrompt(task),
                        artifacts = coordinator.collectedArtifacts(task.taskId),
                        notice = BuildBranchNotice.RESTORED.takeIf { tokenSource.currentToken() == null },
                    )
                    publish()
                    reloadHomeItems()
                }
            },
            onFailure = { throwable -> fail(throwable) },
        )
    }

    private suspend fun createTaskNow() {
        _uiState.value = BuildBranchUiState.Loading
        coordinator.createTask(
            repositoryOwner = savedStateHandle.get<String>(KEY_REPOSITORY).orEmpty().substringBefore('/'),
            repositoryName = savedStateHandle.get<String>(KEY_REPOSITORY).orEmpty().substringAfter('/', ""),
            title = savedStateHandle.get<String>(KEY_TITLE).orEmpty(),
            objective = savedStateHandle.get<String>(KEY_OBJECTIVE).orEmpty(),
            outputFileName = savedStateHandle.get<String>(KEY_OUTPUT_FILE_NAME).orEmpty()
                .ifBlank { DEFAULT_OUTPUT_FILE_NAME },
        ).fold(
            onSuccess = { task ->
                credentialPersistence.clearRejectedState()
                legacyTask = task
                view = BuildBranchTaskView(
                    task = task,
                    prompt = coordinator.handoffPrompt(task),
                    notice = BuildBranchNotice.CREATED,
                )
                publish()
                reloadHomeItems()
            },
            onFailure = { throwable -> fail(throwable) },
        )
    }

    private suspend fun refreshTaskNow() {
        val task = view?.task ?: return
        setBusy(true)
        coordinator.discoverOutputs(task).fold(
            onSuccess = { discovery ->
                credentialPersistence.clearRejectedState()
                legacyTask = discovery.task
                view = (view ?: return@fold).copy(
                    task = discovery.task,
                    outputs = discovery.accepted,
                    rejected = discovery.rejected,
                    busy = false,
                    notice = BuildBranchNotice.REFRESHED,
                )
                publish()
                reloadHomeItems()
            },
            onFailure = { throwable ->
                setBusy(false)
                fail(throwable)
            },
        )
    }

    private suspend fun collectOutputNow(fileName: String) {
        val task = view?.task ?: return
        val output = view?.outputs?.firstOrNull { it.path.endsWith("/" + fileName) } ?: return
        setBusy(true)
        coordinator.collectOutput(task, output).fold(
            onSuccess = { collected ->
                credentialPersistence.clearRejectedState()
                val artifacts = view?.artifacts.orEmpty()
                    .filter { it.fileName != collected.artifact.fileName } + collected.artifact
                legacyTask = collected.task
                view = (view ?: return@fold).copy(
                    task = collected.task,
                    artifacts = artifacts,
                    busy = false,
                    notice = BuildBranchNotice.COLLECTED,
                )
                publish()
                reloadHomeItems()
            },
            onFailure = { throwable ->
                setBusy(false)
                fail(throwable)
            },
        )
    }

    private suspend fun deleteTaskBranchNow() {
        val task = view?.task ?: return
        setBusy(true)
        coordinator.deleteTaskBranch(task).fold(
            onSuccess = { updated ->
                credentialPersistence.clearRejectedState()
                legacyTask = updated
                view = (view ?: return@fold).copy(
                    task = updated,
                    busy = false,
                    notice = BuildBranchNotice.DELETED,
                )
                publish()
                reloadHomeItems()
            },
            onFailure = { throwable ->
                setBusy(false)
                fail(throwable)
            },
        )
    }

    private fun setBusy(busy: Boolean) {
        view = view?.copy(busy = busy)
        publish()
    }

    private fun setNotice(notice: BuildBranchNotice) {
        view = view?.copy(notice = notice)
        publish()
    }

    private fun setView(next: BuildBranchTaskView) {
        view = next
        publish()
    }

    private fun publish() {
        val current = view
        _uiState.value = if (current == null) BuildBranchUiState.Empty else BuildBranchUiState.Success(current)
    }

    private fun fail(throwable: Throwable) {
        val failure = (throwable as? BuildBranchException)?.failure
            ?: BuildBranchFailure.unexpectedResponse(
                "unknown",
                "The operation did not complete.",
                "unknown",
            )
        if (failure.code == BuildBranchErrorCode.AUTHENTICATION_FAILED) {
            credentialPersistence.markRejectedByGitHub(failure.message)
        }
        reportFailure(failure)
    }

    private fun reportFailure(failure: BuildBranchFailure) {
        _uiState.value = BuildBranchUiState.Error(failure)
    }

    private companion object {

        /** The name of the default output file of a task. */
        const val DEFAULT_OUTPUT_FILE_NAME = "result.md"

        /** The key of the repository in the saved state. */
        const val KEY_REPOSITORY = "bbranch.repository"

        /** The key of the task title in the saved state. */
        const val KEY_TITLE = "bbranch.title"

        /** The key of the objective in the saved state. */
        const val KEY_OBJECTIVE = "bbranch.objective"

        /** The key of the expected output file name in the saved state. */
        const val KEY_OUTPUT_FILE_NAME = "bbranch.outputFileName"

        /** Saved dashboard filter key so active filters survive rotation and process death. */
        const val KEY_DASHBOARD_FILTER = "bbranch.dashboard.filter"

        /** Saved dashboard search query key. */
        const val KEY_DASHBOARD_SEARCH = "bbranch.dashboard.search"

        /** Saved dashboard sort mode key. */
        const val KEY_DASHBOARD_SORT = "bbranch.dashboard.sort"
    }
}
