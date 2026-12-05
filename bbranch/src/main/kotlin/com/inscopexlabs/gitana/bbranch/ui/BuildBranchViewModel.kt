package com.inscopexlabs.gitana.bbranch.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.inscopexlabs.gitana.bbranch.github.GitHubTokenSource
import com.inscopexlabs.gitana.bbranch.model.BuildBranchFailure
import com.inscopexlabs.gitana.bbranch.model.BuildBranchForm
import com.inscopexlabs.gitana.bbranch.model.BuildBranchNotice
import com.inscopexlabs.gitana.bbranch.model.BuildBranchTask
import com.inscopexlabs.gitana.bbranch.model.BuildBranchTaskView
import com.inscopexlabs.gitana.bbranch.model.BuildBranchUiState
import com.inscopexlabs.gitana.bbranch.model.DiscoveredOutput
import com.inscopexlabs.gitana.bbranch.model.RejectedOutput
import com.inscopexlabs.gitana.bbranch.model.StoredArtifact
import com.inscopexlabs.gitana.bbranch.workflow.BuildBranchCoordinator
import com.inscopexlabs.gitana.bbranch.workflow.BuildBranchException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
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
 */
class BuildBranchViewModel(
    private val coordinator: BuildBranchCoordinator,
    private val tokenSource: GitHubTokenSource,
    private val clipboard: BuildBranchClipboard,
) : ViewModel() {

    private val _uiState = MutableStateFlow<BuildBranchUiState>(BuildBranchUiState.Empty)
    val uiState: StateFlow<BuildBranchUiState> = _uiState.asStateFlow()

    private val _form = MutableStateFlow(BuildBranchForm())
    val form: StateFlow<BuildBranchForm> = _form.asStateFlow()

    /**
     * The GitHub token of the operator.
     *
     * The token is kept in this dedicated stream and in the token source of the provider
     * adapter. It is never persisted, never written into a task file or into the agent
     * prompt, and it is never part of [uiState] or [form].
     */
    private val _token = MutableStateFlow("")
    val token: StateFlow<String> = _token.asStateFlow()

    private var view: BuildBranchTaskView? = null
    private var lastAction: (suspend () -> Unit)? = null

    /** Records the repository the operator typed, in the owner/name form. */
    fun onRepositoryChanged(value: String) {
        _form.value = _form.value.copy(repository = value)
    }

    /** Records the task title the operator typed. */
    fun onTitleChanged(value: String) {
        _form.value = _form.value.copy(title = value)
    }

    /** Records the objective the operator typed. */
    fun onObjectiveChanged(value: String) {
        _form.value = _form.value.copy(objective = value)
    }

    /** Records the expected output file name the operator typed. */
    fun onOutputFileNameChanged(value: String) {
        _form.value = _form.value.copy(outputFileName = value)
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
    }

    /** Creates the task: provisions the branch and writes the task files. */
    fun createTask() {
        lastAction = ::createTaskNow
        viewModelScope.launch { createTaskNow() }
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
        lastAction = ::refreshTaskNow
        viewModelScope.launch { refreshTaskNow() }
    }

    /** Downloads and archives one discovered output on the device. */
    fun collectOutput(fileName: String) {
        lastAction = { collectOutputNow(fileName) }
        viewModelScope.launch { collectOutputNow(fileName) }
    }

    /** Opens a collected output so that the operator can inspect it. */
    fun openCollectedOutput(fileName: String) {
        val task = view?.task ?: return
        viewModelScope.launch {
            val bytes = coordinator.readCollected(task.taskId, fileName)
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
        lastAction = ::deleteTaskBranchNow
        viewModelScope.launch { deleteTaskBranchNow() }
    }

    /** Repeats the operation that failed, when repeating it is safe. */
    fun retry() {
        val action = lastAction ?: return
        lastAction = null
        viewModelScope.launch { action() }
    }

    private suspend fun createTaskNow() {
        val form = _form.value
        _uiState.value = BuildBranchUiState.Loading
        coordinator.createTask(
            repositoryOwner = form.repository.substringBefore('/'),
            repositoryName = form.repository.substringAfter('/', ""),
            title = form.title,
            objective = form.objective,
            outputFileName = form.outputFileName,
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
}
