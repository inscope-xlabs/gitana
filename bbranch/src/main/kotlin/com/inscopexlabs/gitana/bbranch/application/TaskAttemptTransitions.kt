package com.inscopexlabs.gitana.bbranch.application

import com.inscopexlabs.gitana.bbranch.contract.toJson
import com.inscopexlabs.gitana.bbranch.data.database.BuildBranchDatabase
import com.inscopexlabs.gitana.bbranch.data.database.ExecutionAttemptEntity
import com.inscopexlabs.gitana.bbranch.domain.AttemptState
import com.inscopexlabs.gitana.bbranch.domain.AttemptStateTransitions
import com.inscopexlabs.gitana.bbranch.domain.TaskPhase
import com.inscopexlabs.gitana.bbranch.domain.TransitionDimension
import com.inscopexlabs.gitana.bbranch.domain.TransitionError
import com.inscopexlabs.gitana.bbranch.domain.TransitionResult
import com.inscopexlabs.gitana.bbranch.ledger.LedgerCategory

/**
 * Handles execution attempt issuance, state transitions, and resubmission recording.
 */
internal class TaskAttemptTransitionHandler(
    private val database: BuildBranchDatabase,
    private val support: TaskTransitionSupport,
) {
    suspend fun issueAttempt(
        command: IssueAttemptCommand,
    ): TransitionResult<TransitionOutcome<AttemptSnapshot>> = support.runTransactional {
        if (command.attemptId.isBlank()) support.reject(TransitionError.InvalidInput("Attempt id must not be blank."))
        if (command.contractRevision < 1) support.reject(TransitionError.InvalidInput("Contract revision must be >= 1."))
        if (command.contractDigest.isBlank()) support.reject(TransitionError.InvalidInput("Contract digest must not be blank."))

        val task = support.requireTaskAtVersion(command.taskId, command.expectedRecordVersion)
        val currentPhase = TaskPhase.fromWire(task.phase)
            ?: support.reject(TransitionError.PhaseMismatch(command.taskId, TaskPhase.ACTIVE, null, task.phase))
        AttemptStateTransitions.validateIssue(
            actor = command.actor,
            taskPhase = currentPhase,
            handoffEvidenceId = command.handoffEvidenceId,
        )?.let(support::reject)

        val existing = database.executionAttemptDao().get(command.taskId, command.attemptId)
        if (existing != null) {
            support.reject(
                TransitionError.InvalidInput(
                    "Attempt '${command.attemptId}' already exists for task '${command.taskId}'.",
                ),
            )
        }
        val nextNumber = (database.executionAttemptDao().listByTask(command.taskId).maxOfOrNull { it.attemptNumber } ?: 0) + 1
        val now = support.nextTimestamp(task.updatedAtMillis)
        val nextVersion = support.bumpTaskVersion(task, command.expectedRecordVersion, task.phase, task.archived, now)

        val entity = ExecutionAttemptEntity(
            taskId = command.taskId,
            attemptId = command.attemptId,
            attemptNumber = nextNumber,
            state = AttemptState.ISSUED.wireName,
            contractRevision = command.contractRevision,
            contractDigest = command.contractDigest,
            issueBaseSha = command.issueBaseSha,
            assuranceLevel = command.assuranceLevel,
            createdAtMillis = now,
            updatedAtMillis = now,
        )
        database.executionAttemptDao().insert(entity)

        val (eventId, ledgerSeq) = support.appendEventAndLedger(
            taskId = command.taskId,
            recordedAtMillis = now,
            eventKind = "attempt_issued",
            category = LedgerCategory.STATE_CHANGE,
            actor = command.actor,
            summary = "Attempt ${command.attemptId} issued",
            detail = command.detail ?: "handoff=${command.handoffEvidenceId}",
            extraPayload = mapOf(
                "record_version" to nextVersion.toJson(),
                "attempt_id" to command.attemptId.toJson(),
                "attempt_number" to nextNumber.toJson(),
                "to" to AttemptState.ISSUED.wireName.toJson(),
                "handoff_evidence_id" to command.handoffEvidenceId.orEmpty().toJson(),
            ),
        )
        TransitionOutcome(
            value = with(support) { entity.toSnapshot(AttemptState.ISSUED) },
            recordVersion = nextVersion,
            eventId = eventId,
            ledgerSeq = ledgerSeq,
        )
    }

    suspend fun transitionAttempt(
        command: TransitionAttemptCommand,
    ): TransitionResult<TransitionOutcome<AttemptSnapshot>> = support.runTransactional {
        val task = support.requireTaskAtVersion(command.taskId, command.expectedRecordVersion)
        val profile = support.requireProfile(task)
        val attempt = database.executionAttemptDao().get(command.taskId, command.attemptId)
            ?: support.reject(TransitionError.EntityNotFound(TransitionDimension.ATTEMPT, command.taskId, command.attemptId))

        val currentState = AttemptState.fromWire(attempt.state)
        if (currentState == null || currentState != command.expectedState) {
            support.reject(
                TransitionError.StateMismatch(
                    dimension = TransitionDimension.ATTEMPT,
                    taskId = command.taskId,
                    entityId = command.attemptId,
                    expectedState = command.expectedState.wireName,
                    actualState = attempt.state,
                ),
            )
        }
        val context = command.evidence.copy(
            profile = profile,
            taskPhase = TaskPhase.fromWire(task.phase),
        )
        AttemptStateTransitions.validate(
            from = currentState,
            to = command.targetState,
            actor = command.actor,
            context = context,
        )?.let(support::reject)

        val now = support.nextTimestamp(maxOf(task.updatedAtMillis, attempt.updatedAtMillis))
        val nextVersion = support.bumpTaskVersion(task, command.expectedRecordVersion, task.phase, task.archived, now)
        val updated = attempt.copy(state = command.targetState.wireName, updatedAtMillis = now)
        database.executionAttemptDao().update(updated)

        val (eventId, ledgerSeq) = support.appendEventAndLedger(
            taskId = command.taskId,
            recordedAtMillis = now,
            eventKind = "attempt_transition",
            category = LedgerCategory.STATE_CHANGE,
            actor = command.actor,
            summary = "Attempt ${command.attemptId} ${currentState.wireName} -> ${command.targetState.wireName}",
            detail = command.detail ?: context.reason,
            extraPayload = mapOf(
                "record_version" to nextVersion.toJson(),
                "attempt_id" to command.attemptId.toJson(),
                "from" to currentState.wireName.toJson(),
                "to" to command.targetState.wireName.toJson(),
                "actor" to command.actor.wireName.toJson(),
            ),
        )
        TransitionOutcome(
            value = with(support) { updated.toSnapshot(command.targetState) },
            recordVersion = nextVersion,
            eventId = eventId,
            ledgerSeq = ledgerSeq,
        )
    }

    suspend fun recordResubmission(
        command: RecordResubmissionCommand,
    ): TransitionResult<TransitionOutcome<AttemptSnapshot>> = support.runTransactional {
        if (command.submissionId.isBlank()) support.reject(TransitionError.InvalidInput("Submission id must not be blank."))
        val task = support.requireTaskAtVersion(command.taskId, command.expectedRecordVersion)
        val attempt = database.executionAttemptDao().get(command.taskId, command.attemptId)
            ?: support.reject(TransitionError.EntityNotFound(TransitionDimension.ATTEMPT, command.taskId, command.attemptId))
        val currentState = AttemptState.fromWire(attempt.state)
            ?: support.reject(
                TransitionError.StateMismatch(
                    TransitionDimension.ATTEMPT,
                    command.taskId,
                    command.attemptId,
                    "open",
                    attempt.state,
                ),
            )
        if (currentState.isTerminal) {
            support.reject(TransitionError.TerminalStateImmutable(TransitionDimension.ATTEMPT, currentState.wireName))
        }

        val now = support.nextTimestamp(maxOf(task.updatedAtMillis, attempt.updatedAtMillis))
        val nextVersion = support.bumpTaskVersion(task, command.expectedRecordVersion, task.phase, task.archived, now)

        val (eventId, ledgerSeq) = support.appendEventAndLedger(
            taskId = command.taskId,
            recordedAtMillis = now,
            eventKind = "attempt_resubmitted",
            category = LedgerCategory.STEP,
            actor = command.actor,
            summary = "Resubmission ${command.submissionId} recorded for attempt ${command.attemptId}",
            detail = command.detail,
            extraPayload = mapOf(
                "record_version" to nextVersion.toJson(),
                "attempt_id" to command.attemptId.toJson(),
                "submission_id" to command.submissionId.toJson(),
                "attempt_state" to currentState.wireName.toJson(),
            ),
        )
        TransitionOutcome(
            value = with(support) { attempt.toSnapshot(currentState) },
            recordVersion = nextVersion,
            eventId = eventId,
            ledgerSeq = ledgerSeq,
        )
    }
}
