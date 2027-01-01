package com.inscopexlabs.gitana.bbranch.application

import androidx.room.withTransaction
import com.inscopexlabs.gitana.bbranch.data.database.BuildBranchDatabase
import com.inscopexlabs.gitana.bbranch.data.database.TaskEntity
import com.inscopexlabs.gitana.bbranch.domain.AttemptState
import com.inscopexlabs.gitana.bbranch.domain.DeliveryLifecycleState
import com.inscopexlabs.gitana.bbranch.domain.OperationState
import com.inscopexlabs.gitana.bbranch.domain.TaskPhase
import com.inscopexlabs.gitana.bbranch.domain.TaskProfile

/**
 * Read-side snapshot builder implementing [TaskLifecycleReader] over [BuildBranchDatabase].
 */
internal class TaskLifecycleSnapshotReader(
    private val database: BuildBranchDatabase,
    private val support: TaskTransitionSupport,
) : TaskLifecycleReader {

    override suspend fun getSnapshot(taskId: String, branchRole: String): TaskLifecycleSnapshot? =
        database.withTransaction {
            val task = database.taskDao().getById(taskId) ?: return@withTransaction null
            buildSnapshot(task, branchRole)
        }

    override suspend fun listActiveTasks(branchRole: String): List<TaskLifecycleSnapshot> =
        database.withTransaction {
            database.taskDao().listActive().mapNotNull { task -> buildSnapshot(task, branchRole) }
        }

    override suspend fun listAllTasks(branchRole: String): List<TaskLifecycleSnapshot> =
        database.withTransaction {
            database.taskDao().listAll().mapNotNull { task -> buildSnapshot(task, branchRole) }
        }

    override suspend fun listTasksForRecovery(branchRole: String): List<TaskLifecycleSnapshot> =
        database.withTransaction {
            database.taskDao().listForRecovery().mapNotNull { task -> buildSnapshot(task, branchRole) }
        }

    private suspend fun buildSnapshot(task: TaskEntity, branchRole: String): TaskLifecycleSnapshot? {
        val profile = TaskProfile.fromWire(task.profile) ?: return null
        val phase = TaskPhase.fromWire(task.phase) ?: return null
        val branch = database.taskBranchDao().get(task.taskId, branchRole)?.let { entity ->
            val state = support.storedBranchState(entity.ownershipState) ?: return@let null
            BranchSnapshot(
                taskId = entity.taskId,
                role = entity.role,
                repositorySlug = entity.repositorySlug,
                fullName = entity.fullName,
                baseSha = entity.baseSha,
                observedHead = entity.observedHead,
                state = state,
            )
        }
        val latestDelivery = database.deliveryRecordDao().listByTask(task.taskId)
            .maxByOrNull { it.updatedAtMillis }
            ?.let { entity ->
                val state = DeliveryLifecycleState.fromWire(entity.state) ?: return@let null
                with(support) { entity.toSnapshot(state) }
            }
        val operations = database.taskOperationDao().listByTask(task.taskId).mapNotNull { entity ->
            val state = OperationState.fromWire(entity.state) ?: return@mapNotNull null
            with(support) { entity.toSnapshot(state, support.parseDisposition(entity.detail)) }
        }
        val attempts = database.executionAttemptDao().listByTask(task.taskId).mapNotNull { entity ->
            val state = AttemptState.fromWire(entity.state) ?: return@mapNotNull null
            with(support) { entity.toSnapshot(state) }
        }
        return TaskLifecycleSnapshot(
            taskId = task.taskId,
            profile = profile,
            title = task.title,
            repositorySlug = task.repositorySlug,
            baseSha = task.baseSha,
            phase = phase,
            archived = task.archived,
            recordVersion = task.recordVersion,
            createdAtMillis = task.createdAtMillis,
            updatedAtMillis = task.updatedAtMillis,
            branch = branch,
            latestDelivery = latestDelivery,
            operations = operations,
            attempts = attempts,
        )
    }
}
