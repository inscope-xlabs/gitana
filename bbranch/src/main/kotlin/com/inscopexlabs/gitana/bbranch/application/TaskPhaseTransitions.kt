package com.inscopexlabs.gitana.bbranch.application

import com.inscopexlabs.gitana.bbranch.contract.toJson
import com.inscopexlabs.gitana.bbranch.data.database.BuildBranchDatabase
import com.inscopexlabs.gitana.bbranch.data.database.TaskEntity
import com.inscopexlabs.gitana.bbranch.domain.OperationState
import com.inscopexlabs.gitana.bbranch.domain.PhaseTransitionContext
import com.inscopexlabs.gitana.bbranch.domain.TaskPhase
import com.inscopexlabs.gitana.bbranch.domain.TaskPhaseTransitions
import com.inscopexlabs.gitana.bbranch.domain.TransitionDimension
import com.inscopexlabs.gitana.bbranch.domain.TransitionError
import com.inscopexlabs.gitana.bbranch.domain.TransitionResult
import com.inscopexlabs.gitana.bbranch.ledger.LedgerCategory

/**
 * Handles task creation, phase transitions, archival, attention notices, and step events.
 */
internal class TaskPhaseTransitionHandler(
    private val database: BuildBranchDatabase,
    private val clock: () -> Long,
    private val support: TaskTransitionSupport,
) {
    suspend fun createTask(
        command: CreateTaskCommand,
    ): TransitionResult<TransitionOutcome<TaskPhaseSnapshot>> = support.runTransactional {
        if (command.taskId.isBlank()) support.reject(TransitionError.InvalidInput("Task id must not be blank."))
        if (command.title.isBlank()) support.reject(TransitionError.InvalidInput("Task title must not be blank."))
        if (command.repositorySlug.isBlank()) support.reject(TransitionError.InvalidInput("Repository slug must not be blank."))
        if (command.baseSha.isBlank()) support.reject(TransitionError.InvalidInput("Base SHA must not be blank."))
        if (command.creatorSubject.isBlank()) support.reject(TransitionError.InvalidInput("Creator subject must not be blank."))
        TaskPhaseTransitions.validateCreation(command.actor)?.let(support::reject)

        val existing = database.taskDao().getById(command.taskId)
        if (existing != null) {
            support.reject(TransitionError.VersionConflict(command.taskId, expectedVersion = 0L, actualVersion = existing.recordVersion))
        }

        val now = clock()
        database.taskDao().insert(
            TaskEntity(
                taskId = command.taskId,
                profile = command.profile.wireName,
                title = command.title,
                repositoryId = command.repositoryId,
                repositorySlug = command.repositorySlug,
                baseSha = command.baseSha,
                phase = TaskPhase.DRAFT.wireName,
                archived = false,
                createdAtMillis = now,
                updatedAtMillis = now,
                recordVersion = 1L,
            ),
        )

        val safeDetail = command.detail ?: "profile=${command.profile.wireName}; creator=${command.creatorSubject}"
        val (eventId, ledgerSeq) = support.appendEventAndLedger(
            taskId = command.taskId,
            recordedAtMillis = now,
            eventKind = "phase_created",
            category = LedgerCategory.LIFECYCLE,
            actor = command.actor,
            summary = "Task created in DRAFT",
            detail = safeDetail,
            extraPayload = mapOf(
                "record_version" to 1L.toJson(),
                "phase" to TaskPhase.DRAFT.wireName.toJson(),
                "profile" to command.profile.wireName.toJson(),
                "creator" to support.redact(command.creatorSubject).toJson(),
            ),
        )
        TransitionOutcome(
            value = TaskPhaseSnapshot(
                taskId = command.taskId,
                profile = command.profile,
                phase = TaskPhase.DRAFT,
                archived = false,
                recordVersion = 1L,
            ),
            recordVersion = 1L,
            eventId = eventId,
            ledgerSeq = ledgerSeq,
        )
    }

    suspend fun transitionPhase(
        command: TransitionPhaseCommand,
    ): TransitionResult<TransitionOutcome<TaskPhaseSnapshot>> = support.runTransactional {
        val task = support.requireTaskAtVersion(command.taskId, command.expectedRecordVersion)
        val currentPhase = TaskPhase.fromWire(task.phase)
        if (currentPhase != command.expectedPhase) {
            support.reject(
                TransitionError.PhaseMismatch(
                    taskId = command.taskId,
                    expectedPhase = command.expectedPhase,
                    actualPhase = currentPhase,
                    rawPhase = task.phase,
                ),
            )
        }
        val profile = support.requireProfile(task)
        val unresolvedOps = if (command.targetPhase == TaskPhase.ABORTED && currentPhase == TaskPhase.DELIVERING) {
            database.taskOperationDao().listByTask(command.taskId)
                .filter { op ->
                    op.state == OperationState.STARTED.wireName || op.state == OperationState.OUTCOME_UNKNOWN.wireName
                }
                .map { it.operationId }
        } else {
            emptyList()
        }

        val ctx = PhaseTransitionContext(
            profile = profile,
            contractValidated = command.context.contractValidated,
            contractRevision = command.context.contractRevision,
            contractDigest = command.context.contractDigest,
            dossierGateF1Passed = command.context.dossierGateF1Passed,
            operatorMatchesCreator = command.context.operatorMatchesCreator,
            operatorSubject = command.context.operatorSubject,
            workspaceVerified = command.context.workspaceVerified,
            provisioningOperationIds = command.context.provisioningOperationIds,
            branchHeadSha = command.context.branchHeadSha,
            submissionId = command.context.submissionId,
            acceptedWorkExists = command.context.acceptedWorkExists,
            dependenciesSatisfied = command.context.dependenciesSatisfied,
            deliveryAuthorizationId = command.context.deliveryAuthorizationId,
            deliveryConfirmed = command.context.deliveryConfirmed,
            deliveryRecordId = command.context.deliveryRecordId,
            hasUnresolvedDeliveryOperation = unresolvedOps.isNotEmpty(),
            unresolvedDeliveryOperationIds = unresolvedOps,
            reason = command.context.reason,
        )
        TaskPhaseTransitions.validate(
            from = currentPhase,
            to = command.targetPhase,
            actor = command.actor,
            context = ctx,
            taskId = command.taskId,
        )?.let(support::reject)

        val now = support.nextTimestamp(task.updatedAtMillis)
        val nextVersion = support.bumpTaskVersion(
            task = task,
            expectedVersion = command.expectedRecordVersion,
            phase = command.targetPhase.wireName,
            archived = task.archived,
            updatedAtMillis = now,
        )

        val (eventId, ledgerSeq) = support.appendEventAndLedger(
            taskId = command.taskId,
            recordedAtMillis = now,
            eventKind = "phase_transition",
            category = LedgerCategory.STATE_CHANGE,
            actor = command.actor,
            summary = "Phase ${currentPhase.wireName} -> ${command.targetPhase.wireName}",
            detail = command.detail ?: command.context.reason,
            extraPayload = mapOf(
                "record_version" to nextVersion.toJson(),
                "from" to currentPhase.wireName.toJson(),
                "to" to command.targetPhase.wireName.toJson(),
                "actor" to command.actor.wireName.toJson(),
            ),
        )
        TransitionOutcome(
            value = TaskPhaseSnapshot(
                taskId = task.taskId,
                profile = profile,
                phase = command.targetPhase,
                archived = task.archived,
                recordVersion = nextVersion,
            ),
            recordVersion = nextVersion,
            eventId = eventId,
            ledgerSeq = ledgerSeq,
        )
    }

    suspend fun setArchived(
        command: SetTaskArchivedCommand,
    ): TransitionResult<TransitionOutcome<TaskPhaseSnapshot>> = support.runTransactional {
        val task = support.requireTaskAtVersion(command.taskId, command.expectedRecordVersion)
        val phase = TaskPhase.fromWire(task.phase)
            ?: support.reject(TransitionError.PhaseMismatch(command.taskId, TaskPhase.COMPLETE, null, task.phase))
        if (command.archived && !phase.isTerminal) {
            support.reject(
                TransitionError.PreconditionFailed(
                    dimension = TransitionDimension.ARCHIVE,
                    code = "TASK_NOT_TERMINAL",
                    message = "Only terminal tasks (COMPLETE or ABORTED) may be archived (LIF-2); was ${phase.wireName}.",
                ),
            )
        }
        val profile = support.requireProfile(task)
        val now = support.nextTimestamp(task.updatedAtMillis)
        val nextVersion = support.bumpTaskVersion(task, command.expectedRecordVersion, task.phase, command.archived, now)

        val (eventId, ledgerSeq) = support.appendEventAndLedger(
            taskId = command.taskId,
            recordedAtMillis = now,
            eventKind = if (command.archived) "task_archived" else "task_unarchived",
            category = LedgerCategory.LIFECYCLE,
            actor = command.actor,
            summary = if (command.archived) "Task archived" else "Task unarchived",
            detail = command.reason,
            extraPayload = mapOf(
                "record_version" to nextVersion.toJson(),
                "phase" to phase.wireName.toJson(),
                "archived" to command.archived.toJson(),
            ),
        )
        TransitionOutcome(
            value = TaskPhaseSnapshot(task.taskId, profile, phase, command.archived, nextVersion),
            recordVersion = nextVersion,
            eventId = eventId,
            ledgerSeq = ledgerSeq,
        )
    }

    suspend fun recordAttention(
        command: RecordAttentionCommand,
    ): TransitionResult<TransitionOutcome<TaskPhaseSnapshot>> = support.runTransactional {
        if (command.code.isBlank()) support.reject(TransitionError.InvalidInput("Attention code must not be blank."))
        val task = support.requireTaskAtVersion(command.taskId, command.expectedRecordVersion)
        val phase = TaskPhase.fromWire(task.phase)
            ?: support.reject(TransitionError.PhaseMismatch(command.taskId, TaskPhase.ACTIVE, null, task.phase))
        val profile = support.requireProfile(task)
        val now = support.nextTimestamp(task.updatedAtMillis)
        // LIF-4 / STA-3: phase stays unchanged; record_version advances with the attention event.
        val nextVersion = support.bumpTaskVersion(task, command.expectedRecordVersion, task.phase, task.archived, now)

        val (eventId, ledgerSeq) = support.appendEventAndLedger(
            taskId = command.taskId,
            recordedAtMillis = now,
            eventKind = "task_attention",
            category = LedgerCategory.NOTIFICATION,
            actor = command.actor,
            summary = "Attention: ${command.code}",
            detail = command.message,
            extraPayload = mapOf(
                "record_version" to nextVersion.toJson(),
                "phase" to phase.wireName.toJson(),
                "code" to command.code.toJson(),
            ),
        )
        TransitionOutcome(
            value = TaskPhaseSnapshot(task.taskId, profile, phase, task.archived, nextVersion),
            recordVersion = nextVersion,
            eventId = eventId,
            ledgerSeq = ledgerSeq,
        )
    }

    suspend fun recordStep(
        command: RecordStepCommand,
    ): TransitionResult<TransitionOutcome<TaskPhaseSnapshot>> = support.runTransactional {
        if (command.eventKind.isBlank()) support.reject(TransitionError.InvalidInput("Step eventKind must not be blank."))
        val task = support.requireTaskAtVersion(command.taskId, command.expectedRecordVersion)
        val phase = TaskPhase.fromWire(task.phase)
            ?: support.reject(TransitionError.PhaseMismatch(command.taskId, TaskPhase.ACTIVE, null, task.phase))
        val profile = support.requireProfile(task)
        val now = support.nextTimestamp(task.updatedAtMillis)
        val nextVersion = support.bumpTaskVersion(task, command.expectedRecordVersion, task.phase, task.archived, now)

        val (eventId, ledgerSeq) = support.appendEventAndLedger(
            taskId = command.taskId,
            recordedAtMillis = now,
            eventKind = command.eventKind,
            category = LedgerCategory.STEP,
            actor = command.actor,
            summary = command.summary.ifBlank { command.eventKind },
            detail = command.detail,
            extraPayload = mapOf(
                "record_version" to nextVersion.toJson(),
                "phase" to phase.wireName.toJson(),
            ),
        )
        TransitionOutcome(
            value = TaskPhaseSnapshot(task.taskId, profile, phase, task.archived, nextVersion),
            recordVersion = nextVersion,
            eventId = eventId,
            ledgerSeq = ledgerSeq,
        )
    }
}
