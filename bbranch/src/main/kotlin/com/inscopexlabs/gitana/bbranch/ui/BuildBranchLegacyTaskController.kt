package com.inscopexlabs.gitana.bbranch.ui

import com.inscopexlabs.gitana.bbranch.github.CredentialPersistence
import com.inscopexlabs.gitana.bbranch.github.GitHubTokenSource
import com.inscopexlabs.gitana.bbranch.model.BuildBranchErrorCode
import com.inscopexlabs.gitana.bbranch.model.BuildBranchFailure
import com.inscopexlabs.gitana.bbranch.model.BuildBranchNotice
import com.inscopexlabs.gitana.bbranch.model.BuildBranchTask
import com.inscopexlabs.gitana.bbranch.model.BuildBranchTaskView
import com.inscopexlabs.gitana.bbranch.model.BuildBranchUiState
import com.inscopexlabs.gitana.bbranch.workflow.BuildBranchCoordinator
import com.inscopexlabs.gitana.bbranch.workflow.BuildBranchException

/**
 * Owns the single legacy task workflow (restore, create, refresh, collect, preview, delete)
 * for [BuildBranchViewModel].
 */
internal class BuildBranchLegacyTaskController(
    private val coordinator: BuildBranchCoordinator,
    private val tokenSource: GitHubTokenSource,
    private val credentialPersistence: CredentialPersistence,
    private val clipboard: BuildBranchClipboard,
    private val publishState: (BuildBranchUiState) -> Unit,
    private val onTaskUpdated: suspend () -> Unit,
) {
    var view: BuildBranchTaskView? = null
        private set
    var legacyTask: BuildBranchTask? = null
        private set

    fun clearErrorIfLoaded() {
        if (view != null) {
            view = view?.copy(busy = false, notice = null)
            publish()
        }
    }

    fun copyAgentInstructions() {
        val prompt = view?.prompt ?: return
        if (clipboard.copy(prompt)) {
            view = view?.copy(notice = BuildBranchNotice.COPIED)
            publish()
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

    suspend fun openCollectedOutput(fileName: String) {
        val task = view?.task ?: return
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
            view = (view ?: return).copy(
                preview = bytes.toString(Charsets.UTF_8),
                notice = BuildBranchNotice.OPENED,
            )
            publish()
        }
    }

    fun dismissPreview() {
        view = view?.copy(preview = null)
        publish()
    }

    suspend fun restoreTask() {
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
                    onTaskUpdated()
                }
            },
            onFailure = ::fail,
        )
    }

    suspend fun createTask(
        repository: String,
        title: String,
        objective: String,
        outputFileName: String,
    ) {
        publishState(BuildBranchUiState.Loading)
        coordinator.createTask(
            repositoryOwner = repository.substringBefore('/'),
            repositoryName = repository.substringAfter('/', ""),
            title = title,
            objective = objective,
            outputFileName = outputFileName,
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
                onTaskUpdated()
            },
            onFailure = ::fail,
        )
    }

    suspend fun refreshTask() {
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
                onTaskUpdated()
            },
            onFailure = { throwable ->
                setBusy(false)
                fail(throwable)
            },
        )
    }

    suspend fun collectOutput(fileName: String) {
        val task = view?.task ?: return
        val output = view?.outputs?.firstOrNull { it.path.endsWith("/$fileName") } ?: return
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
                onTaskUpdated()
            },
            onFailure = { throwable ->
                setBusy(false)
                fail(throwable)
            },
        )
    }

    suspend fun deleteTaskBranch() {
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
                onTaskUpdated()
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

    private fun publish() {
        val current = view
        publishState(if (current == null) BuildBranchUiState.Empty else BuildBranchUiState.Success(current))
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
        publishState(BuildBranchUiState.Error(failure))
    }
}
