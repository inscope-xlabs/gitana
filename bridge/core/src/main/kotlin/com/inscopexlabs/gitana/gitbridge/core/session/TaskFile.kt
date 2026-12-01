// bridge/core/src/main/kotlin/com/inscopexlabs/gitana/gitbridge/core/session/TaskFile.kt
package com.inscopexlabs.gitana.gitbridge.core.session

/**
 * Standard 1 – Stage 1: renders `TASK.md` from the task ID, revision, title and objective,
 *                       and nothing else (v2 §8.5, `RTB-D19`).
 * Standard 1 – Stage 2: a pure function of the task, so a repeated run renders the same bytes
 *                       and an existing file can be compared exactly.
 * Standard 1 – Stage 3: returns null for text that looks like it holds a credential or that
 *                       has no faithful UTF-8 form.
 *
 * The credential check recognizes known token shapes only. It is a safeguard, not a guarantee.
 */
internal object TaskFile {

    const val NAME = "TASK.md"

    private val CREDENTIAL = Regex(
        "gh[pousr]_[A-Za-z0-9]{20,}|github_pat_[A-Za-z0-9_]{20,}|" +
            "cap_[A-Za-z0-9_-]{22}|-----BEGIN [A-Z ]*PRIVATE KEY-----",
    )

    fun render(task: ValidatedTask): String? {
        val core = task.contract.core
        val title = core.title.lines().joinToString(" ") { it.trim() }.trim()
        val objective = core.objective.replace("\r\n", "\n").replace('\r', '\n').trim()
        val content = buildString {
            append("# Task\n\n")
            append("- Task ID: ").append(task.taskId).append('\n')
            append("- Revision: ").append(task.revision).append('\n')
            append("\n## Title\n\n").append(title).append('\n')
            append("\n## Objective\n\n").append(objective).append('\n')
        }
        val safe = !CREDENTIAL.containsMatchIn(content) && Charsets.UTF_8.newEncoder().canEncode(content)
        return content.takeIf { safe }
    }
}
