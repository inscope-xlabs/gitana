package com.inscopexlabs.gitana.bbranch.application

import com.inscopexlabs.gitana.bbranch.contract.toJson
import com.inscopexlabs.gitana.bbranch.data.database.BuildBranchDatabase
import com.inscopexlabs.gitana.bbranch.data.database.DeliveryRecordEntity
import com.inscopexlabs.gitana.bbranch.data.database.TaskBranchEntity
import com.inscopexlabs.gitana.bbranch.data.database.TaskOperationEntity
import com.inscopexlabs.gitana.bbranch.domain.BranchState
import com.inscopexlabs.gitana.bbranch.domain.BranchStateTransitions
import com.inscopexlabs.gitana.bbranch.domain.DeliveryLifecycleState
import com.inscopexlabs.gitana.bbranch.domain.DeliveryStateTransitions
import com.inscopexlabs.gitana.bbranch.domain.OperationState
import com.inscopexlabs.gitana.bbranch.domain.OperationStateTransitions
import com.inscopexlabs.gitana.bbranch.domain.TransitionDimension
import com.inscopexlabs.gitana.bbranch.domain.TransitionError
import com.inscopexlabs.gitana.bbranch.domain.TransitionResult
import com.inscopexlabs.gitana.bbranch.ledger.LedgerCategory

/**
 * Handles branch, delivery record, and task operation state transitions.
 */
internal class TaskBranchDeliveryOperationHandler(
    private val database: BuildBranchDatabase,
    private val support: TaskTransitionSupport,
) {
    suspend fun transitionBranch(
        command: TransitionBranchCommand,
    ): TransitionResult<TransitionOutcome<BranchSnapshot>> = support.runTransactional {
        if (command.role.isBlank()) support.reject(TransitionError.InvalidInput("Branch role must not be blank."))
        if (command.fullName.isBlank()) support.reject(TransitionError.InvalidInput("Branch name must not be blank."))
        val task = support.requireTaskAtVersion(command.taskId, command.expectedRecordVersion)
        val existing = database.taskBranchDao().get(command.taskId, command.role)
        val actualState = existing?.let { support.storedBranchState(it.ownershipState) } ?: BranchState.ABSENT
        if (actualState != command.expectedState) {
            support.reject(
                TransitionError.StateMismatch(
                    TransitionDimension.BRANCH, command.taskId, command.role,
                    command.expectedState.wireName, existing?.ownershipState ?: BranchState.ABSENT.wireName,
                ),
            )
        }
        BranchStateTransitions.validate(actualState, command.targetState, command.actor, command.evidence)
            ?.let(support::reject)

        val now = support.nextTimestamp(task.updatedAtMillis)
        val nextVersion = support.bumpTaskVersion(task, command.expectedRecordVersion, task.phase, task.archived, now)
        val entity = TaskBranchEntity(
            taskId = command.taskId, role = command.role,
            repositoryId = command.repositoryId ?: existing?.repositoryId,
            repositorySlug = command.repositorySlug, fullName = command.fullName,
            baseSha = command.baseSha, observedHead = command.evidence.observedHead ?: existing?.observedHead,
            observedAtMillis = now, ownershipState = command.targetState.wireName,
        )
        database.taskBranchDao().upsert(entity)

        val (eventId, ledgerSeq) = support.appendEventAndLedger(
            taskId = command.taskId, recordedAtMillis = now, eventKind = "branch_transition",
            category = LedgerCategory.STATE_CHANGE, actor = command.actor,
            summary = "Branch ${command.role} ${actualState.wireName} -> ${command.targetState.wireName}",
            detail = command.detail ?: command.evidence.reason,
            extraPayload = mapOf(
                "record_version" to nextVersion.toJson(), "role" to command.role.toJson(),
                "full_name" to command.fullName.toJson(), "from" to actualState.wireName.toJson(),
                "to" to command.targetState.wireName.toJson(),
            ),
        )
        TransitionOutcome(
            value = BranchSnapshot(
                entity.taskId, entity.role, entity.repositorySlug, entity.fullName,
                entity.baseSha, entity.observedHead, command.targetState,
            ),
            recordVersion = nextVersion, eventId = eventId, ledgerSeq = ledgerSeq,
        )
    }

    suspend fun createDelivery(
        command: CreateDeliveryCommand,
    ): TransitionResult<TransitionOutcome<DeliverySnapshot>> = support.runTransactional {
        if (command.deliveryId.isBlank()) support.reject(TransitionError.InvalidInput("Delivery id must not be blank."))
        val task = support.requireTaskAtVersion(command.taskId, command.expectedRecordVersion)
        val existing = database.deliveryRecordDao().listByTask(command.taskId)
            .firstOrNull { it.deliveryId == command.deliveryId }
        if (existing != null) {
            support.reject(
                TransitionError.InvalidInput(
                    "Delivery '${command.deliveryId}' already exists for task '${command.taskId}'.",
                ),
            )
        }
        val now = support.nextTimestamp(task.updatedAtMillis)
        val nextVersion = support.bumpTaskVersion(task, command.expectedRecordVersion, task.phase, task.archived, now)
        val entity = DeliveryRecordEntity(
            taskId = command.taskId, deliveryId = command.deliveryId, mode = command.mode,
            target = command.target, deliveryBaseSha = command.deliveryBaseSha, commitSha = null,
            pullRequestNumber = null, state = DeliveryLifecycleState.NOT_STARTED.wireName,
            createdAtMillis = now, updatedAtMillis = now,
        )
        database.deliveryRecordDao().insert(entity)

        val (eventId, ledgerSeq) = support.appendEventAndLedger(
            taskId = command.taskId, recordedAtMillis = now, eventKind = "delivery_created",
            category = LedgerCategory.PROCESS, actor = command.actor,
            summary = "Delivery ${command.deliveryId} created in NOT_STARTED", detail = command.detail,
            extraPayload = mapOf(
                "record_version" to nextVersion.toJson(), "delivery_id" to command.deliveryId.toJson(),
                "mode" to command.mode.toJson(), "to" to DeliveryLifecycleState.NOT_STARTED.wireName.toJson(),
            ),
        )
        TransitionOutcome(
            value = with(support) { entity.toSnapshot(DeliveryLifecycleState.NOT_STARTED) },
            recordVersion = nextVersion, eventId = eventId, ledgerSeq = ledgerSeq,
        )
    }

    suspend fun transitionDelivery(
        command: TransitionDeliveryCommand,
    ): TransitionResult<TransitionOutcome<DeliverySnapshot>> = support.runTransactional {
        val task = support.requireTaskAtVersion(command.taskId, command.expectedRecordVersion)
        val delivery = database.deliveryRecordDao().listByTask(command.taskId)
            .firstOrNull { it.deliveryId == command.deliveryId }
            ?: support.reject(TransitionError.EntityNotFound(TransitionDimension.DELIVERY, command.taskId, command.deliveryId))
        val actualState = DeliveryLifecycleState.fromWire(delivery.state)
        if (actualState == null || actualState != command.expectedState) {
            support.reject(
                TransitionError.StateMismatch(
                    TransitionDimension.DELIVERY, command.taskId, command.deliveryId,
                    command.expectedState.wireName, delivery.state,
                ),
            )
        }
        DeliveryStateTransitions.validate(actualState, command.targetState, command.actor, command.evidence)
            ?.let(support::reject)

        val now = support.nextTimestamp(maxOf(task.updatedAtMillis, delivery.updatedAtMillis))
        val nextVersion = support.bumpTaskVersion(task, command.expectedRecordVersion, task.phase, task.archived, now)
        val updated = delivery.copy(
            state = command.targetState.wireName,
            commitSha = command.commitSha ?: delivery.commitSha,
            pullRequestNumber = command.pullRequestNumber ?: delivery.pullRequestNumber,
            updatedAtMillis = now,
        )
        database.deliveryRecordDao().update(updated)

        val (eventId, ledgerSeq) = support.appendEventAndLedger(
            taskId = command.taskId, recordedAtMillis = now, eventKind = "delivery_transition",
            category = LedgerCategory.STATE_CHANGE, actor = command.actor,
            summary = "Delivery ${command.deliveryId} ${actualState.wireName} -> ${command.targetState.wireName}",
            detail = command.detail ?: command.evidence.reason,
            extraPayload = mapOf(
                "record_version" to nextVersion.toJson(), "delivery_id" to command.deliveryId.toJson(),
                "from" to actualState.wireName.toJson(), "to" to command.targetState.wireName.toJson(),
            ),
        )
        TransitionOutcome(
            value = with(support) { updated.toSnapshot(command.targetState) },
            recordVersion = nextVersion, eventId = eventId, ledgerSeq = ledgerSeq,
        )
    }

    suspend fun recordOperation(
        command: RecordOperationCommand,
    ): TransitionResult<TransitionOutcome<OperationSnapshot>> = support.runTransactional {
        if (command.operationId.isBlank()) support.reject(TransitionError.InvalidInput("Operation id must not be blank."))
        if (command.operationType.isBlank()) support.reject(TransitionError.InvalidInput("Operation type must not be blank."))
        val task = support.requireTaskAtVersion(command.taskId, command.expectedRecordVersion)
        OperationStateTransitions.validateInitial(command.initialState, command.actor, command.intentRecorded)
            ?.let(support::reject)

        val existing = database.taskOperationDao().getByOperationId(command.operationId)
        if (existing != null) {
            support.reject(TransitionError.InvalidInput("Operation '${command.operationId}' already exists."))
        }
        val now = support.nextTimestamp(task.updatedAtMillis)
        val nextVersion = support.bumpTaskVersion(task, command.expectedRecordVersion, task.phase, task.archived, now)
        val safeDetail = support.redactOrNull(command.detail)
        val entity = TaskOperationEntity(
            taskId = command.taskId, operationId = command.operationId,
            operationType = command.operationType, state = command.initialState.wireName,
            intentAtMillis = if (command.intentRecorded || command.initialState == OperationState.STARTED) now else null,
            outcomeAtMillis = null, detail = safeDetail,
        )
        database.taskOperationDao().insert(entity)

        val (eventId, ledgerSeq) = support.appendEventAndLedger(
            taskId = command.taskId, recordedAtMillis = now,
            eventKind = "operation_${command.initialState.wireName.lowercase()}",
            category = LedgerCategory.PROCESS, actor = command.actor,
            summary = "Operation ${command.operationId} recorded as ${command.initialState.wireName}",
            detail = safeDetail,
            extraPayload = mapOf(
                "record_version" to nextVersion.toJson(), "operation_id" to command.operationId.toJson(),
                "operation_type" to command.operationType.toJson(), "to" to command.initialState.wireName.toJson(),
            ),
        )
        TransitionOutcome(
            value = with(support) { entity.toSnapshot(command.initialState, null) },
            recordVersion = nextVersion, eventId = eventId, ledgerSeq = ledgerSeq,
        )
    }

    suspend fun transitionOperation(
        command: TransitionOperationCommand,
    ): TransitionResult<TransitionOutcome<OperationSnapshot>> = support.runTransactional {
        val task = support.requireTaskAtVersion(command.taskId, command.expectedRecordVersion)
        val op = database.taskOperationDao().getByOperationId(command.operationId)
            ?: support.reject(TransitionError.EntityNotFound(TransitionDimension.OPERATION, command.taskId, command.operationId))
        if (op.taskId != command.taskId) {
            support.reject(TransitionError.EntityNotFound(TransitionDimension.OPERATION, command.taskId, command.operationId))
        }
        val actualState = OperationState.fromWire(op.state)
        if (actualState == null || actualState != command.expectedState) {
            support.reject(
                TransitionError.StateMismatch(
                    TransitionDimension.OPERATION, command.taskId, command.operationId,
                    command.expectedState.wireName, op.state,
                ),
            )
        }
        OperationStateTransitions.validate(actualState, command.targetState, command.actor, command.evidence)
            ?.let(support::reject)

        val now = support.nextTimestamp(task.updatedAtMillis)
        val nextVersion = support.bumpTaskVersion(task, command.expectedRecordVersion, task.phase, task.archived, now)
        val persistedDetail = support.buildOperationDetail(
            support.redactOrNull(command.detail ?: command.evidence.reason),
            command.disposition,
        )
        val updated = op.copy(
            state = command.targetState.wireName,
            intentAtMillis = if (command.targetState == OperationState.STARTED) op.intentAtMillis ?: now else op.intentAtMillis,
            outcomeAtMillis = if (command.targetState != OperationState.PLANNED && command.targetState != OperationState.STARTED) now else op.outcomeAtMillis,
            detail = persistedDetail,
        )
        database.taskOperationDao().update(updated)

        val (eventId, ledgerSeq) = support.appendEventAndLedger(
            taskId = command.taskId, recordedAtMillis = now, eventKind = "operation_transition",
            category = LedgerCategory.PROCESS, actor = command.actor,
            summary = "Operation ${command.operationId} ${actualState.wireName} -> ${command.targetState.wireName}",
            detail = persistedDetail,
            extraPayload = buildMap {
                put("record_version", nextVersion.toJson())
                put("operation_id", command.operationId.toJson())
                put("from", actualState.wireName.toJson())
                put("to", command.targetState.wireName.toJson())
                command.disposition?.let { put("disposition", it.wireName.toJson()) }
            },
        )
        TransitionOutcome(
            value = with(support) { updated.toSnapshot(command.targetState, command.disposition) },
            recordVersion = nextVersion, eventId = eventId, ledgerSeq = ledgerSeq,
        )
    }
}
