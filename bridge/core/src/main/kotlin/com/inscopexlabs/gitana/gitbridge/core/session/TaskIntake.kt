// bridge/core/src/main/kotlin/com/inscopexlabs/gitana/gitbridge/core/session/TaskIntake.kt
package com.inscopexlabs.gitana.gitbridge.core.session

import com.inscopexlabs.gitana.task.contract.TaskContract
import com.inscopexlabs.gitana.task.contract.TaskIssue

/** Result of [TaskIntake.submit] and [TaskIntake.current]. Only [Accepted] can lead to a plan. */
sealed class TaskIntakeResult {

    data class Accepted(val task: ValidatedTask) : TaskIntakeResult()

    /** The contract failed validation. [issues] name fields and carry no task content. */
    data class Invalid(val issues: List<TaskIssue>) : TaskIntakeResult()

    /** A later revision of this task has already been accepted. */
    data class Stale(val taskId: String, val heldRevision: Int) : TaskIntakeResult()

    /** The content changed but the revision did not. Increase the revision and submit again. */
    data class RevisionConflict(val taskId: String, val heldRevision: Int) : TaskIntakeResult()

    /** No task is held under this ID, for example after a restart. */
    data class NotFound(val taskId: String) : TaskIntakeResult()

    /** The task store failed. Nothing was accepted; the call may be retried. */
    data class Unavailable(val reason: String) : TaskIntakeResult()
}

/**
 * The single entry point for tasks into the bridge (plan task S1).
 *
 * Standard 1 – Stage 1: a valid contract is accepted as a [ValidatedTask].
 * Standard 1 – Stage 2: accepted contracts are held by an injected [TaskRepository] and every
 *                       outcome is a sealed [TaskIntakeResult].
 * Standard 1 – Stage 3: invalid contracts, throwing subtypes, stale or reused revisions,
 *                       unknown IDs and store failures all fail closed with a typed result.
 */
class TaskIntake(private val repository: TaskRepository) {

    /**
     * Validates [contract] and, only if it passes, holds it as the current revision of its
     * task. A rejected submission leaves any earlier accepted revision in place. Submitting
     * the same contract again is accepted without change.
     */
    fun submit(contract: TaskContract): TaskIntakeResult {
        val task = when (val check = ValidatedTask.check(contract)) {
            is ValidatedTask.Check.Failed -> return TaskIntakeResult.Invalid(check.issues)
            is ValidatedTask.Check.Passed -> check.task
        }
        return guarded {
            when (val saved = repository.saveIfCurrent(contract)) {
                TaskSaveResult.Saved, TaskSaveResult.Unchanged -> TaskIntakeResult.Accepted(task)
                is TaskSaveResult.Stale -> TaskIntakeResult.Stale(task.taskId, saved.heldRevision)
                is TaskSaveResult.RevisionConflict ->
                    TaskIntakeResult.RevisionConflict(task.taskId, saved.heldRevision)
            }
        }
    }

    /**
     * Returns the current revision of [taskId], validated again at the time of the call.
     * Plan building starts here.
     */
    fun current(taskId: String): TaskIntakeResult = guarded {
        val held = repository.find(taskId)
        when {
            held == null -> TaskIntakeResult.NotFound(taskId)
            // A store that answers with another task's contract is not trusted.
            held.core.taskId != taskId -> TaskIntakeResult.Unavailable("The task store returned another task.")
            else -> when (val check = ValidatedTask.check(held)) {
                is ValidatedTask.Check.Passed -> TaskIntakeResult.Accepted(check.task)
                is ValidatedTask.Check.Failed -> TaskIntakeResult.Invalid(check.issues)
            }
        }
    }

    private inline fun guarded(block: () -> TaskIntakeResult): TaskIntakeResult =
        try {
            block()
        } catch (e: Exception) {
            // Only the exception type is reported: messages may carry task content.
            TaskIntakeResult.Unavailable("The task store failed: ${e.javaClass.simpleName}.")
        }
}
