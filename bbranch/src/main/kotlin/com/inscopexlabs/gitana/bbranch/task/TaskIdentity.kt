package com.inscopexlabs.gitana.bbranch.task

import java.security.SecureRandom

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

    /**
     * Checks that [fileName] can be used as the name of the expected output file.
     *
     * @return null when the name is permitted, otherwise the reason why it is not.
     */
    fun rejectionReasonForFileName(fileName: String): String?
}

/**
 * The default generator of task identities and paths.
 *
 * The path policy follows the requirements of the specification for canonical path handling
 * (spec v3, section 5.5): separator normalisation, absolute path rejection, parent traversal
 * rejection and a fail closed decision for anything that cannot be canonicalised.
 */
class DefaultTaskIdentityGenerator(
    private val random: SecureRandom = SecureRandom(),
) : TaskIdentityGenerator {

    override fun newTaskId(): String = "task-" + randomToken(10)

    override fun newExecutionId(taskId: String): String = "exec-" + randomToken(10)

    override fun branchName(taskId: String): String = "bbranch/" + taskId

    override fun taskDirectory(taskId: String): String = ".bbranch/tasks/" + taskId

    override fun outputDirectory(taskId: String): String = taskDirectory(taskId) + "/outputs"

    override fun outputPath(taskId: String, fileName: String): String =
        outputDirectory(taskId) + "/" + fileName

    override fun rejectionReason(taskId: String, path: String): String? {
        if (path.isBlank()) {
            return "The path is empty."
        }
        if (path.indexOf('\u0000') >= 0) {
            return "The path contains a null character."
        }
        if (path.startsWith("/")) {
            return "The path is absolute."
        }
        if (path.contains("\\")) {
            return "The path contains a backslash separator."
        }
        val segments = path.split("/")
        if (segments.any { it == ".." }) {
            return "The path traverses to a parent directory."
        }
        if (segments.any { it == "." || it.isBlank() }) {
            return "The path is not canonical."
        }
        val expectedPrefix = outputDirectory(taskId) + "/"
        if (!path.startsWith(expectedPrefix)) {
            return "The path is outside the task output directory."
        }
        val name = path.substring(expectedPrefix.length)
        if (name.isBlank() || name.contains("/")) {
            return "The path does not name a file directly inside the output directory."
        }
        if (name == "." || name == "..") {
            return "The path is not canonical."
        }
        return null
    }

    /**
     * Checks that [fileName] can be used as the name of the expected output file.
     *
     * @return null when the name is permitted, otherwise the reason why it is not.
     */
    override fun rejectionReasonForFileName(fileName: String): String? {
        if (fileName.isBlank()) {
            return "The file name is empty."
        }
        if (fileName.contains("/")) {
            return "The file name must not contain a path separator."
        }
        if (fileName.contains("\\")) {
            return "The file name must not contain a backslash."
        }
        if (fileName == "." || fileName == "..") {
            return "The file name is not canonical."
        }
        if (fileName.trim() != fileName) {
            return "The file name must not start or end with a space."
        }
        return null
    }

    private fun randomToken(length: Int): String {
        val alphabet = "0123456789abcdefghijklmnopqrstuvwxyz"
        val builder = StringBuilder(length)
        repeat(length) {
            builder.append(alphabet[random.nextInt(alphabet.length)])
        }
        return builder.toString()
    }
}
