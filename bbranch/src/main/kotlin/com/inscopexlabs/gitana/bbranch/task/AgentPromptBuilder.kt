package com.inscopexlabs.gitana.bbranch.task

import com.inscopexlabs.gitana.bbranch.model.BuildBranchTask

/**
 * Builds the handoff prompt that the operator copies and gives to an external agent.
 *
 * The prompt is an instruction, not an enforcement boundary. The prompt never contains the
 * GitHub token of the app, and the app independently validates the paths the agent used
 * (POC plan, section 3).
 */
class AgentPromptBuilder {

    /**
     * Returns the complete handoff prompt for [task].
     *
     * The prompt states the repository, the exact branch, the exact task file path, the
     * objective, the permitted output directory, the expected file name, the instruction to
     * commit and push, and the instruction not to merge, delete the branch, alter the base
     * branch or write outside the output directory.
     */
    fun build(task: BuildBranchTask): String =
        TODO("Standard 1, Stage 1: render the sanitized agent handoff prompt.")

    /**
     * Returns the machine readable task contract that is written to the task file.
     */
    fun buildTaskContract(task: BuildBranchTask): String =
        TODO("Standard 1, Stage 1: render the task.json content of the task.")

    /**
     * Returns the human readable instruction file that is written to the task branch.
     */
    fun buildTaskInstructions(task: BuildBranchTask): String =
        TODO("Standard 1, Stage 1: render the TASK.md content of the task.")
}
