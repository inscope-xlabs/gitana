// bridge/core/src/main/kotlin/com/inscopexlabs/gitana/gitbridge/core/session/TaskRepository.kt
package com.inscopexlabs.gitana.gitbridge.core.session

import com.inscopexlabs.gitana.task.contract.TaskContract
import java.util.concurrent.ConcurrentHashMap

/** Outcome of [TaskRepository.saveIfCurrent]. */
sealed class TaskSaveResult {
    /** The contract is now the latest one held for its task ID. */
    object Saved : TaskSaveResult()

    /** An equal contract is already held; nothing changed. */
    object Unchanged : TaskSaveResult()

    /** A later revision is already held. */
    data class Stale(val heldRevision: Int) : TaskSaveResult()

    /** Different content is already held under the same revision. */
    data class RevisionConflict(val heldRevision: Int) : TaskSaveResult()
}

/**
 * Standard 1 – Stage 2: the data source for task intake. It holds the latest accepted
 * contract for each task ID. It does not validate; callers go through [TaskIntake].
 * Implementations may throw if the underlying store fails.
 */
interface TaskRepository {

    /** Returns the latest contract held for [taskId], or null if there is none. */
    fun find(taskId: String): TaskContract?

    /**
     * Atomically saves [contract] unless a later revision, or different content under the
     * same revision, is already held.
     */
    fun saveIfCurrent(contract: TaskContract): TaskSaveResult
}

/**
 * Process-local [TaskRepository]. Task content is not persisted (RTB-07), so a restart
 * empties it and the operator enters the task again.
 */
class InMemoryTaskRepository : TaskRepository {

    private val tasks = ConcurrentHashMap<String, TaskContract>()

    override fun find(taskId: String): TaskContract? = tasks[taskId]

    override fun saveIfCurrent(contract: TaskContract): TaskSaveResult {
        var result: TaskSaveResult = TaskSaveResult.Saved
        tasks.compute(contract.core.taskId) { _, held ->
            when {
                held == null || contract.core.revision > held.core.revision -> contract
                contract.core.revision < held.core.revision -> {
                    result = TaskSaveResult.Stale(held.core.revision)
                    held
                }
                contract == held -> {
                    result = TaskSaveResult.Unchanged
                    held
                }
                else -> {
                    result = TaskSaveResult.RevisionConflict(held.core.revision)
                    held
                }
            }
        }
        return result
    }
}
