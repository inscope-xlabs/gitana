package com.inscopexlabs.gitana.bbranch.workflow

import com.inscopexlabs.gitana.bbranch.model.BuildBranchTask
import com.inscopexlabs.gitana.bbranch.model.DiscoveredOutput
import com.inscopexlabs.gitana.bbranch.model.StoredArtifact

/**
 * The application workflow of the Build Branch POC.
 *
 * The coordinator owns the sequence of the POC plan: provision the workspace, hand the task
 * to an agent, discover the output, collect and verify it, and finally delete the disposable
 * branch. It is the only place that decides whether a step succeeded.
 *
 * Every operation reports failure instead of throwing, so that the operator interface can
 * show the reason and offer a retry (coding standards, Standard 1, Stage 3).
 */
class BuildBranchCoordinator {

    /**
     * Provisions the task branch and writes the task files, then reads them back.
     *
     * @return the created task.
     */
    suspend fun createTask(
        repositoryOwner: String,
        repositoryName: String,
        title: String,
        objective: String,
        outputFileName: String,
    ): Result<BuildBranchTask> = TODO("Standard 1, Stage 1: provision the branch and the task files.")

    /** Returns the handoff prompt of [task]. */
    fun handoffPrompt(task: BuildBranchTask): String = TODO("Standard 1, Stage 1: return the agent prompt.")

    /**
     * Lists the files the agent left under the output directory of [task].
     */
    suspend fun discoverOutputs(task: BuildBranchTask): Result<List<DiscoveredOutput>> =
        TODO("Standard 1, Stage 1: list the output directory of the task branch.")

    /**
     * Downloads, verifies and archives [output] for [task].
     */
    suspend fun collectOutput(task: BuildBranchTask, output: DiscoveredOutput): Result<StoredArtifact> =
        TODO("Standard 1, Stage 1: download the output, verify it and archive it on the device.")

    /**
     * Deletes the task branch of [task] and verifies that it is gone.
     */
    suspend fun deleteTaskBranch(task: BuildBranchTask): Result<Boolean> =
        TODO("Standard 1, Stage 1: delete the recorded branch and verify that it is gone.")
}
