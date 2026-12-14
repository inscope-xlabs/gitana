package com.inscopexlabs.gitana.bbranch.data.repository

import com.inscopexlabs.gitana.bbranch.data.database.BuildBranchDatabase
import com.inscopexlabs.gitana.bbranch.data.database.DeliveryRecordEntity
import com.inscopexlabs.gitana.bbranch.data.database.TaskBranchEntity
import com.inscopexlabs.gitana.bbranch.data.database.TaskEntity
import com.inscopexlabs.gitana.bbranch.data.database.TransferRecordEntity
import com.inscopexlabs.gitana.bbranch.data.repository.TrustedRecordProjectionHelpers.BRANCH_ROLE_DELIVERY
import com.inscopexlabs.gitana.bbranch.data.repository.TrustedRecordProjectionHelpers.BRANCH_ROLE_TASK
import com.inscopexlabs.gitana.bbranch.data.repository.TrustedRecordProjectionHelpers.MODE_PULL_REQUEST
import com.inscopexlabs.gitana.bbranch.data.repository.TrustedRecordProjectionHelpers.OWNERSHIP_OWNED
import com.inscopexlabs.gitana.bbranch.data.repository.TrustedRecordProjectionHelpers.parseIsoMillis
import com.inscopexlabs.gitana.bbranch.v31.delivery.DeliveryRecord
import com.inscopexlabs.gitana.bbranch.v31.delivery.StaleMainRecord
import com.inscopexlabs.gitana.bbranch.v31.transfer.TransferRecord

/**
 * Room-transaction applier for transfer, delivery, and attempt state updates (`PER-2`).
 */
internal class TrustedRecordDeliveryProjectionApplier(
    private val database: BuildBranchDatabase,
) {

    suspend fun projectTransfer(
        taskId: String,
        transfer: TransferRecord,
        recordedAtMillis: Long,
        alreadySeenEvent: Boolean,
    ) {
        val createdMillis = parseIsoMillis(transfer.transferredAt).takeIf { it > 0L } ?: recordedAtMillis
        val exists = database.transferRecordDao().listByTask(taskId).any { it.transferId == transfer.recordId }
        if (!exists) {
            database.transferRecordDao().insert(
                TransferRecordEntity(
                    taskId = taskId,
                    transferId = transfer.recordId,
                    attemptId = transfer.responseId.ifBlank { null },
                    state = "TRANSFERRED",
                    commitSha = transfer.resultingTaskHeadSha.ifBlank { null },
                    createdAtMillis = createdMillis,
                ),
            )
        }
        if (!alreadySeenEvent) {
            if (transfer.responseId.isNotBlank()) {
                val attempt = database.executionAttemptDao().get(taskId, transfer.responseId)
                if (attempt != null && attempt.state != "REVOKED") {
                    database.executionAttemptDao().update(
                        attempt.copy(
                            state = "TRANSFERRED",
                            updatedAtMillis = maxOf(attempt.updatedAtMillis, createdMillis),
                        ),
                    )
                }
            }
            val taskBranch = database.taskBranchDao().get(taskId, BRANCH_ROLE_TASK)
            if (taskBranch != null && transfer.resultingTaskHeadSha.isNotBlank()) {
                database.taskBranchDao().upsert(
                    taskBranch.copy(
                        observedHead = transfer.resultingTaskHeadSha,
                        observedAtMillis = createdMillis,
                    ),
                )
            }
        }
    }

    suspend fun projectTransferIssue(
        taskId: String,
        recordId: String,
        responseId: String,
        state: String,
        commitSha: String?,
        recordedAtMillis: Long,
        alreadySeenEvent: Boolean,
    ) {
        val exists = database.transferRecordDao().listByTask(taskId).any { it.transferId == recordId }
        if (!exists) {
            database.transferRecordDao().insert(
                TransferRecordEntity(
                    taskId = taskId,
                    transferId = recordId,
                    attemptId = responseId.ifBlank { null },
                    state = state,
                    commitSha = commitSha?.takeIf { it.isNotBlank() },
                    createdAtMillis = recordedAtMillis,
                ),
            )
        }
        if (!alreadySeenEvent && responseId.isNotBlank()) {
            val attempt = database.executionAttemptDao().get(taskId, responseId)
            if (attempt != null && attempt.state != "TRANSFERRED" && attempt.state != "REVOKED") {
                database.executionAttemptDao().update(
                    attempt.copy(
                        state = state,
                        updatedAtMillis = maxOf(attempt.updatedAtMillis, recordedAtMillis),
                    ),
                )
            }
        }
    }

    suspend fun projectStaleMain(
        taskId: String,
        stale: StaleMainRecord,
        recordedAtMillis: Long,
    ) {
        val detectedMillis = parseIsoMillis(stale.detectedAt).takeIf { it > 0L } ?: recordedAtMillis
        val exists = database.deliveryRecordDao().listByTask(taskId).any { it.deliveryId == stale.recordId }
        if (!exists) {
            database.deliveryRecordDao().insert(
                DeliveryRecordEntity(
                    taskId = taskId,
                    deliveryId = stale.recordId,
                    mode = MODE_PULL_REQUEST,
                    target = stale.targetBranch.ifBlank { null },
                    deliveryBaseSha = stale.observedTargetSha.ifBlank { null },
                    commitSha = null,
                    pullRequestNumber = null,
                    state = "PAUSED_STALE_BASE",
                    createdAtMillis = detectedMillis,
                    updatedAtMillis = detectedMillis,
                ),
            )
        }
    }

    suspend fun projectDelivery(
        task: TaskEntity,
        delivery: DeliveryRecord,
        recordedAtMillis: Long,
        alreadySeenEvent: Boolean,
        isTaskDamaged: Boolean,
    ) {
        val deliveredMillis = parseIsoMillis(delivery.deliveredAt).takeIf { it > 0L } ?: recordedAtMillis
        val exists = database.deliveryRecordDao().listByTask(task.taskId).any { it.deliveryId == delivery.recordId }
        if (!exists) {
            database.deliveryRecordDao().insert(
                DeliveryRecordEntity(
                    taskId = task.taskId,
                    deliveryId = delivery.recordId,
                    mode = MODE_PULL_REQUEST,
                    target = delivery.targetBranch.ifBlank { null },
                    deliveryBaseSha = delivery.deliveryBaseSha.ifBlank { null },
                    commitSha = delivery.deliveryCommitSha.ifBlank { null },
                    pullRequestNumber = delivery.prNumber,
                    state = "DELIVERED",
                    createdAtMillis = deliveredMillis,
                    updatedAtMillis = deliveredMillis,
                ),
            )
        }
        if (delivery.deliveryBranch.isNotBlank() && database.taskBranchDao().get(task.taskId, BRANCH_ROLE_DELIVERY) == null) {
            database.taskBranchDao().upsert(
                TaskBranchEntity(
                    taskId = task.taskId,
                    role = BRANCH_ROLE_DELIVERY,
                    repositoryId = task.repositoryId,
                    repositorySlug = task.repositorySlug,
                    fullName = delivery.deliveryBranch,
                    baseSha = delivery.deliveryBaseSha.ifBlank { task.baseSha },
                    observedHead = delivery.deliveryCommitSha.ifBlank { null },
                    observedAtMillis = deliveredMillis,
                    ownershipState = OWNERSHIP_OWNED,
                ),
            )
        }
        if (!alreadySeenEvent && !isTaskDamaged && task.phase != "ABORTED") {
            database.taskDao().update(
                task.copy(
                    phase = "COMPLETE",
                    updatedAtMillis = maxOf(task.updatedAtMillis, deliveredMillis),
                ),
            )
        }
    }

    suspend fun projectDeliveryConflict(
        taskId: String,
        recordId: String,
        deliveryBaseSha: String?,
        recordedAtMillis: Long,
    ) {
        val exists = database.deliveryRecordDao().listByTask(taskId).any { it.deliveryId == recordId }
        if (!exists) {
            database.deliveryRecordDao().insert(
                DeliveryRecordEntity(
                    taskId = taskId,
                    deliveryId = recordId,
                    mode = MODE_PULL_REQUEST,
                    target = null,
                    deliveryBaseSha = deliveryBaseSha?.takeIf { it.isNotBlank() },
                    commitSha = null,
                    pullRequestNumber = null,
                    state = "FAILED",
                    createdAtMillis = recordedAtMillis,
                    updatedAtMillis = recordedAtMillis,
                ),
            )
        }
    }

    suspend fun updateAttemptState(
        taskId: String,
        responseId: String,
        newState: String,
        recordedAtMillis: Long,
    ) {
        val attempt = database.executionAttemptDao().get(taskId, responseId) ?: return
        database.executionAttemptDao().update(
            attempt.copy(
                state = newState,
                updatedAtMillis = maxOf(attempt.updatedAtMillis, recordedAtMillis),
            ),
        )
    }
}
