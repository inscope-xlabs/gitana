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
 * @property artifacts the files that were collected onto the device.
 * @property prompt the agent handoff prompt, ready to be copied.
 * @property busy true while an operation is running.
 * @property notice a short message about the last operation.
 */
data class BuildBranchTaskView(
    val task: BuildBranchTask,
    val outputs: List<DiscoveredOutput> = emptyList(),
    val artifacts: List<StoredArtifact> = emptyList(),
    val prompt: String? = null,
    val busy: Boolean = false,
    val notice: String? = null,
)
