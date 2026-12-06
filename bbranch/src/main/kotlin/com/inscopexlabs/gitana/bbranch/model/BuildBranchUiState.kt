package com.inscopexlabs.gitana.bbranch.model

/**
 * The state the Build Branch screen renders.
 *
 * The four cases are the sealed UI state of the coding standards, Standard 1, Stage 2:
 * Loading, Success, Error and Empty.
 */
sealed interface BuildBranchUiState {

    /** The screen is reading the persisted task and cannot draw the task yet. */
    data object Loading : BuildBranchUiState

    /** There is no task. The operator can create one. */
    data object Empty : BuildBranchUiState

    /** A task exists and the screen draws it. */
    data class Success(val view: BuildBranchTaskView) : BuildBranchUiState

    /** The last operation failed. The failure carries the retry decision. */
    data class Error(val failure: BuildBranchFailure) : BuildBranchUiState
}

/**
 * Everything the screen draws for one task.
 *
 * @property task the task that the screen is about.
 * @property outputs the files that were found under the task output directory.
 * @property rejected the files that were found but must not be collected.
 * @property artifacts the files that were collected onto the device.
 * @property prompt the agent handoff prompt, ready to be copied.
 * @property busy true while an operation is running.
 * @property notice what the last successful operation did.
 * @property preview the content of a collected output, when the operator opened it.
 */
data class BuildBranchTaskView(
    val task: BuildBranchTask,
    val outputs: List<DiscoveredOutput> = emptyList(),
    val rejected: List<RejectedOutput> = emptyList(),
    val artifacts: List<StoredArtifact> = emptyList(),
    val prompt: String? = null,
    val busy: Boolean = false,
    val notice: BuildBranchNotice? = null,
    val preview: String? = null,
)

/**
 * The outcome of the last successful operation.
 *
 * The screen turns every value into a message of its own string resources, so that the
 * ViewModel stays free of Android types.
 */
enum class BuildBranchNotice {
    /** The stored task is shown before it could be checked against the provider. */
    RESTORED,

    /** The task branch and the task files were created. */
    CREATED,

    /** The agent instructions were copied to the clipboard. */
    COPIED,

    /** The task output directory was read again. */
    REFRESHED,

    /** An output file was collected and stored on the device. */
    COLLECTED,

    /** The task branch was deleted and the collected file stayed on the device. */
    DELETED,

    /** A collected file was opened for inspection. */
    OPENED,
}

/**
 * The operator input of the task form.
 *
 * The GitHub token is deliberately not part of this state. It is held by the ViewModel in a
 * dedicated stream, because a credential must not appear in the ordinary UI state
 * (spec v3, section 8.7).
 */
data class BuildBranchForm(
    val repository: String = "",
    val title: String = "",
    val objective: String = "",
    val outputFileName: String = "result.md",
)
