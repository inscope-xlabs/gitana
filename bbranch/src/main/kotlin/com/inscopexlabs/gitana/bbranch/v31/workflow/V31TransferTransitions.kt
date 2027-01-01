package com.inscopexlabs.gitana.bbranch.v31.workflow

import com.inscopexlabs.gitana.bbranch.application.RecordAttentionCommand
import com.inscopexlabs.gitana.bbranch.application.RecordOperationCommand
import com.inscopexlabs.gitana.bbranch.application.RecordStepCommand
import com.inscopexlabs.gitana.bbranch.application.TaskTransitionBoundary
import com.inscopexlabs.gitana.bbranch.application.TransitionAttemptCommand
import com.inscopexlabs.gitana.bbranch.application.TransitionOperationCommand
import com.inscopexlabs.gitana.bbranch.domain.AttemptState
import com.inscopexlabs.gitana.bbranch.domain.AttemptTransitionContext
import com.inscopexlabs.gitana.bbranch.domain.OperationState
import com.inscopexlabs.gitana.bbranch.domain.OperationTransitionContext
import com.inscopexlabs.gitana.bbranch.domain.TaskProfile
import com.inscopexlabs.gitana.bbranch.domain.TransitionActor
import com.inscopexlabs.gitana.bbranch.domain.TransitionResult
import com.inscopexlabs.gitana.bbranch.provision.OperationDisposition
import com.inscopexlabs.gitana.bbranch.v31.transfer.TransferOutcome
import com.inscopexlabs.gitana.bbranch.v31.transfer.TransferStatus

/**
 * Handles v3.1 response transfer readiness, queueing, and outcome transitions.
 */
internal class V31TransferTransitions(
    private val boundary: TaskTransitionBoundary,
) {
    suspend fun checkTransferReady(taskId: String, responseId: String): String? {
        val snapshot = boundary.getSnapshot(taskId) ?: return null
        if (snapshot.profile != TaskProfile.DOSSIER) {
            return "Task $taskId uses profile ${snapshot.profile.wireName}, not dossier (ATT-3)."
        }
        V31TransitionSupport.unfinishedExclusionReason(snapshot.operations)?.let { return it }
        val attempt = snapshot.attempts.firstOrNull { it.attemptId == responseId } ?: return null
        if (attempt.state != AttemptState.SIGNED_OFF && attempt.state != AttemptState.QUEUED) {
            return "Attempt $responseId is ${attempt.state.wireName}; only SIGNED_OFF attempts may be transferred."
        }
        return null
    }

    suspend fun beginTransfer(
        taskId: String,
        responseId: String,
        submissionCommitSha: String,
    ): V31TransitionAdapter.TransferPrep {
        val snapshot = boundary.getSnapshot(taskId) ?: return V31TransitionAdapter.TransferPrep.Untracked
        if (snapshot.profile != TaskProfile.DOSSIER) {
            return V31TransitionAdapter.TransferPrep.Refused(
                "Task $taskId uses profile ${snapshot.profile.wireName}, not dossier (ATT-3).",
            )
        }
        V31TransitionSupport.unfinishedExclusionReason(snapshot.operations)?.let {
            return V31TransitionAdapter.TransferPrep.Refused(it)
        }
        val attempt = snapshot.attempts.firstOrNull { it.attemptId == responseId }
            ?: return V31TransitionAdapter.TransferPrep.Untracked
        var version = snapshot.recordVersion

        if (attempt.state == AttemptState.SIGNED_OFF) {
            val queued = boundary.transitionAttempt(
                TransitionAttemptCommand(
                    taskId = taskId,
                    expectedRecordVersion = version,
                    attemptId = responseId,
                    expectedState = AttemptState.SIGNED_OFF,
                    targetState = AttemptState.QUEUED,
                    actor = TransitionActor.SYSTEM,
                    evidence = AttemptTransitionContext(
                        profile = TaskProfile.DOSSIER,
                        taskPhase = snapshot.phase,
                        reason = "Queued signed-off response for transfer",
                    ),
                    detail = "response=$responseId; commit=${submissionCommitSha.take(12)}",
                ),
            )
            version = when (queued) {
                is TransitionResult.Applied -> queued.value.recordVersion
                is TransitionResult.Rejected -> return V31TransitionAdapter.TransferPrep.Refused(queued.error.message)
            }
        } else if (attempt.state != AttemptState.QUEUED) {
            return V31TransitionAdapter.TransferPrep.Refused(
                "Attempt $responseId is ${attempt.state.wireName}; cannot queue for transfer.",
            )
        }

        val opId = "transfer-$taskId-$responseId-v$version"
        return when (
            val op = boundary.recordOperation(
                RecordOperationCommand(
                    taskId = taskId,
                    expectedRecordVersion = version,
                    operationId = opId,
                    operationType = V31TransitionSupport.OP_TRANSFER_RESPONSE,
                    initialState = OperationState.STARTED,
                    intentRecorded = true,
                    actor = TransitionActor.SYSTEM,
                    detail = "Transferring response $responseId into task branch",
                ),
            )
        ) {
            is TransitionResult.Applied -> V31TransitionAdapter.TransferPrep.Ready(opId)
            is TransitionResult.Rejected -> V31TransitionAdapter.TransferPrep.Refused(op.error.message)
        }
    }

    suspend fun onTransferOutcome(
        taskId: String,
        responseId: String,
        operationId: String?,
        outcome: TransferOutcome,
    ) {
        val snapshot = boundary.getSnapshot(taskId) ?: return
        var version = snapshot.recordVersion
        val attempt = snapshot.attempts.firstOrNull { it.attemptId == responseId }

        when (outcome.status) {
            TransferStatus.TRANSFERRED -> {
                val headSha = outcome.record?.resultingTaskHeadSha
                if (operationId != null) {
                    val res = boundary.transitionOperation(
                        TransitionOperationCommand(
                            taskId = taskId,
                            expectedRecordVersion = version,
                            operationId = operationId,
                            expectedState = OperationState.STARTED,
                            targetState = OperationState.SUCCEEDED,
                            actor = TransitionActor.SYSTEM,
                            evidence = OperationTransitionContext(
                                effectConfirmed = true,
                                reason = "Transfer committed and verified on task branch",
                            ),
                            disposition = OperationDisposition.OBSERVED,
                            detail = "head=${headSha.orEmpty().take(12)}",
                        ),
                    )
                    if (res is TransitionResult.Applied) version = res.value.recordVersion
                }
                if (attempt != null && attempt.state == AttemptState.QUEUED) {
                    val res = boundary.transitionAttempt(
                        TransitionAttemptCommand(
                            taskId = taskId,
                            expectedRecordVersion = version,
                            attemptId = responseId,
                            expectedState = AttemptState.QUEUED,
                            targetState = AttemptState.TRANSFERRED,
                            actor = TransitionActor.SYSTEM,
                            evidence = AttemptTransitionContext(
                                profile = TaskProfile.DOSSIER,
                                taskPhase = snapshot.phase,
                                gateTPassed = true,
                                reason = "Gate T passed and transfer verified",
                            ),
                            detail = "transfer=${outcome.record?.recordId.orEmpty()}",
                        ),
                    )
                    if (res is TransitionResult.Applied) version = res.value.recordVersion
                }
                if (!headSha.isNullOrBlank()) {
                    boundary.recordStep(
                        RecordStepCommand(
                            taskId = taskId,
                            expectedRecordVersion = version,
                            eventKind = "transfer_completed",
                            summary = "Transferred $responseId",
                            detail = "task_head_sha=${headSha.take(12)}",
                            actor = TransitionActor.SYSTEM,
                        ),
                    )
                }
            }

            TransferStatus.CONFLICT -> {
                val reason = outcome.conflicts.joinToString("; ") { "${it.path}: ${it.reason}" }
                    .ifBlank { "Transfer conflict" }
                version = failOperation(taskId, version, operationId, unknown = false, reason = reason)
                if (attempt != null && attempt.state == AttemptState.QUEUED) {
                    val res = boundary.transitionAttempt(
                        TransitionAttemptCommand(
                            taskId = taskId,
                            expectedRecordVersion = version,
                            attemptId = responseId,
                            expectedState = AttemptState.QUEUED,
                            targetState = AttemptState.CONFLICT,
                            actor = TransitionActor.SYSTEM,
                            evidence = AttemptTransitionContext(
                                profile = TaskProfile.DOSSIER,
                                taskPhase = snapshot.phase,
                                reason = reason,
                            ),
                            detail = reason,
                        ),
                    )
                    if (res is TransitionResult.Applied) version = res.value.recordVersion
                }
                recordAttention(taskId, version, "TRANSFER_CONFLICT", reason)
            }

            TransferStatus.FAILED -> {
                val reason = outcome.failures.joinToString("; ") { "${it.gate} ${it.code}: ${it.message}" }
                    .ifBlank { "Transfer failed before confirmation" }
                version = failOperation(taskId, version, operationId, unknown = true, reason = reason)
                recordAttention(taskId, version, "TRANSFER_FAILED", reason)
            }

            TransferStatus.REFUSED -> {
                val reason = outcome.failures.joinToString("; ") { "${it.gate} ${it.code}: ${it.message}" }
                    .ifBlank { "Transfer refused by Gate T" }
                version = failOperation(taskId, version, operationId, unknown = false, reason = reason)
                recordAttention(taskId, version, "TRANSFER_REFUSED", reason)
            }
        }
    }

    private suspend fun failOperation(
        taskId: String,
        version: Long,
        operationId: String?,
        unknown: Boolean,
        reason: String,
    ): Long {
        if (operationId == null) return version
        val res = boundary.transitionOperation(
            TransitionOperationCommand(
                taskId = taskId,
                expectedRecordVersion = version,
                operationId = operationId,
                expectedState = OperationState.STARTED,
                targetState = if (unknown) OperationState.OUTCOME_UNKNOWN else OperationState.FAILED,
                actor = TransitionActor.SYSTEM,
                evidence = if (unknown) {
                    OperationTransitionContext(restartOrUnconfirmable = true, reason = reason)
                } else {
                    OperationTransitionContext(confirmedFailure = true, reason = reason)
                },
                disposition = if (unknown) OperationDisposition.RESTART else null,
                detail = reason,
            ),
        )
        return if (res is TransitionResult.Applied) res.value.recordVersion else version
    }

    private suspend fun recordAttention(taskId: String, version: Long, code: String, reason: String) {
        boundary.recordAttention(
            RecordAttentionCommand(
                taskId = taskId,
                expectedRecordVersion = version,
                code = code,
                message = reason,
                actor = TransitionActor.SYSTEM,
            ),
        )
    }
}
