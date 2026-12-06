package com.inscopexlabs.gitana.bbranch.task

/**
 * The identity of a Build Branch task and the repository paths it owns.
 *
 * The app generates the task id, the branch name and every path. The agent never chooses
 * them (POC plan, section 5), so this is the single place where those values are made.
 */
interface TaskIdentityGenerator {

    /** Returns a new collision resistant task id. */
    fun newTaskId(): String

    /** Returns a new execution id for one execution attempt of [taskId]. */
    fun newExecutionId(taskId: String): String

    /** Returns the disposable branch name of [taskId]. */
    fun branchName(taskId: String): String

    /** Returns the repository relative task directory of [taskId]. */
    fun taskDirectory(taskId: String): String

    /** Returns the repository relative output directory of [taskId]. */
    fun outputDirectory(taskId: String): String

    /** Returns the repository relative path of the expected output file. */
    fun outputPath(taskId: String, fileName: String): String

    /**
     * Checks that [path] is a regular file directly under the output directory of [taskId].
     *
     * @return null when the path is permitted, otherwise the reason why it is not.
     */
    fun rejectionReason(taskId: String, path: String): String?
}
