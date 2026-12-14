package com.inscopexlabs.gitana.bbranch.ui

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.inscopexlabs.gitana.bbranch.github.GitHubTokenSource
import com.inscopexlabs.gitana.bbranch.model.BuildBranchFailure
import com.inscopexlabs.gitana.bbranch.model.BuildBranchForm
import com.inscopexlabs.gitana.bbranch.model.BuildBranchNotice
import com.inscopexlabs.gitana.bbranch.model.BuildBranchTaskView
import com.inscopexlabs.gitana.bbranch.model.BuildBranchUiState
import com.inscopexlabs.gitana.bbranch.model.DiscoveredOutput
import com.inscopexlabs.gitana.bbranch.model.RejectedOutput
import com.inscopexlabs.gitana.bbranch.model.StoredArtifact
import com.inscopexlabs.gitana.bbranch.setup.DraftSummary
import com.inscopexlabs.gitana.bbranch.setup.InMemoryTaskSetupDraftStore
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
     * The GitHub token of the operator.
     *
     * The token is kept in this dedicated stream and in the token source of the provider
     * adapter. It is never persisted, never written into a task file or into the agent
     * prompt, and it is never part of [uiState] or [form].
     */
    private val _token = MutableStateFlow("")
    val token: StateFlow<String> = _token.asStateFlow()

    private val _drafts = MutableStateFlow<List<DraftSummary>>(emptyList())

    /**
     * The drafts of the guided setup, for the list on the screen.
     *
     * A draft is written by the setup wizard on every change, and it is listed here so
     * that the operator can go back into a task that was not finished (addendum, stage 2).
     */
    val drafts: StateFlow<List<DraftSummary>> = _drafts.asStateFlow()

    private var view: BuildBranchTaskView? = null
    private var lastAction: (suspend () -> Unit)? = null
    private var running = false

    init {
        // The screen opens with the stored task, reconciled with the provider.
        viewModelScope.launch { restoreTask() }
        viewModelScope.launch { refreshDrafts() }
    }

    /** Reads the drafts of the guided setup again, so that the list is up to date. */
    fun refreshDrafts() {
        viewModelScope.launch {
            _drafts.value = runCatching { draftStore.list() }.getOrDefault(emptyList())
        }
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
     * Records the GitHub token of the operator.
     *
     * The token is kept in memory only. It is never persisted, never written to a task file,
     * never part of the agent prompt and never logged.
     */
    fun onTokenChanged(value: String) {
        _token.value = value
        tokenSource.setToken(value)
        // A failure from before the token was entered must not keep the task off the screen.
        if (_uiState.value is BuildBranchUiState.Error && view != null) {
            view = view?.copy(busy = false, notice = null)
            publish()
        }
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
        coordinator.resumeTask().fold(
            onSuccess = { task ->
                if (task == null) {
                    publish()
                } else {
                    view = BuildBranchTaskView(
                        task = task,
                        prompt = coordinator.handoffPrompt(task),
                        artifacts = coordinator.collectedArtifacts(task.taskId),
                        notice = BuildBranchNotice.RESTORED.takeIf { tokenSource.currentToken() == null },
                    )
                    publish()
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
                view = BuildBranchTaskView(
                    task = task,
                    prompt = coordinator.handoffPrompt(task),
                    notice = BuildBranchNotice.CREATED,
                )
                publish()
            },
            onFailure = { throwable -> fail(throwable) },
        )
    }

    private suspend fun refreshTaskNow() {
        val task = view?.task ?: return
        setBusy(true)
        coordinator.discoverOutputs(task).fold(
            onSuccess = { discovery ->
                view = (view ?: return@fold).copy(
                    task = discovery.task,
                    outputs = discovery.accepted,
                    rejected = discovery.rejected,
                    busy = false,
                    notice = BuildBranchNotice.REFRESHED,
                )
                publish()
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
                val artifacts = view?.artifacts.orEmpty()
                    .filter { it.fileName != collected.artifact.fileName } + collected.artifact
                view = (view ?: return@fold).copy(
                    task = collected.task,
                    artifacts = artifacts,
                    busy = false,
                    notice = BuildBranchNotice.COLLECTED,
                )
                publish()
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
                view = (view ?: return@fold).copy(
                    task = updated,
                    busy = false,
                    notice = BuildBranchNotice.DELETED,
                )
                publish()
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
    }
}
