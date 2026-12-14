package com.inscopexlabs.gitana.bbranch.data.repository

import com.inscopexlabs.gitana.bbranch.data.database.BuildBranchDatabase
import com.inscopexlabs.gitana.bbranch.data.database.DeliveryRecordEntity
import com.inscopexlabs.gitana.bbranch.data.database.ExecutionAttemptEntity
import com.inscopexlabs.gitana.bbranch.data.database.SignOffEntity
import com.inscopexlabs.gitana.bbranch.data.database.TaskBranchEntity
import com.inscopexlabs.gitana.bbranch.data.database.TaskEntity
import com.inscopexlabs.gitana.bbranch.data.database.TaskEventEntity
import com.inscopexlabs.gitana.bbranch.data.database.TransferRecordEntity
import com.inscopexlabs.gitana.bbranch.data.database.ValidationRecordEntity
import com.inscopexlabs.gitana.bbranch.v31.records.TrustedRecordStore

/**
 * Room-backed read projection of one dossier task combined with chain-health diagnostics
 * (`PER-1`, `PER-4`).
 *
 * UI and query consumers use this projection; workflow gates MUST read [TrustedRecordStore]
 * directly (`PER-3`).
 */
data class ProjectedTaskState(
    val task: TaskEntity,
    val attempts: List<ExecutionAttemptEntity>,
    val branches: List<TaskBranchEntity>,
    val validations: List<ValidationRecordEntity>,
    val signOffs: List<SignOffEntity>,
    val transfers: List<TransferRecordEntity>,
    val deliveries: List<DeliveryRecordEntity>,
    val events: List<TaskEventEntity>,
    val chainHealth: ChainHealthStatus,
    val blockedByChainDamage: Boolean,
    val operatorNotices: List<String>,
)

/**
 * Task-scoped query repository backed by [BuildBranchDatabase] and synchronized from the
 * [TrustedRecordStore] port via [TrustedRecordProjector] (`PER-1`, `PER-2`, `PER-6`).
 *
 * Classification: Standard 1, Stage 3 (Error and Edge-Case Handling).
 */
class TrustedRecordProjectionRepository(
    private val store: TrustedRecordStore,
    private val database: BuildBranchDatabase,
    private val projector: TrustedRecordProjector = TrustedRecordProjector(store, database),
) {

    /**
     * Re-runs idempotent projection from [store] into [database] (`PER-2`).
     */
    suspend fun sync(): TrustedRecordProjectionReport = projector.project()

    /**
     * Synchronizes and returns the projected Room view for [taskId], or null when absent,
     * surfaced alongside chain damage diagnostics (`PER-4`).
     */
    suspend fun loadTaskProjection(taskId: String): ProjectedTaskState? {
        val report = projector.project()
        val task = database.taskDao().getById(taskId) ?: return null
        val blocked = report.isTaskBlocked(taskId)
        return ProjectedTaskState(
            task = task,
            attempts = database.executionAttemptDao().listByTask(taskId),
            branches = database.taskBranchDao().listByTask(taskId),
            validations = database.validationRecordDao().listByTask(taskId),
            signOffs = database.signOffDao().listByTask(taskId),
            transfers = database.transferRecordDao().listByTask(taskId),
            deliveries = database.deliveryRecordDao().listByTask(taskId),
            events = database.taskEventDao().listByTask(taskId),
            chainHealth = report.status,
            blockedByChainDamage = blocked,
            operatorNotices = if (blocked) report.operatorNotices else emptyList(),
        )
    }

    /**
     * Lists projected dossier tasks from the Room task index.
     */
    suspend fun listProjectedDossierTasks(): List<TaskEntity> =
        database.taskDao().listByProfile("dossier")
}
