package com.inscopexlabs.gitana.bbranch.v31.workflow

import com.inscopexlabs.gitana.bbranch.application.IssueAttemptCommand
import com.inscopexlabs.gitana.bbranch.application.PhaseTransitionEvidence
import com.inscopexlabs.gitana.bbranch.application.TaskTransitionBoundary
import com.inscopexlabs.gitana.bbranch.application.TransitionAttemptCommand
import com.inscopexlabs.gitana.bbranch.application.TransitionBranchCommand
import com.inscopexlabs.gitana.bbranch.application.TransitionPhaseCommand
import com.inscopexlabs.gitana.bbranch.domain.AttemptState
import com.inscopexlabs.gitana.bbranch.domain.AttemptTransitionContext
import com.inscopexlabs.gitana.bbranch.domain.BranchState
import com.inscopexlabs.gitana.bbranch.domain.BranchTransitionContext
import com.inscopexlabs.gitana.bbranch.domain.TaskPhase
import com.inscopexlabs.gitana.bbranch.domain.TaskProfile
import com.inscopexlabs.gitana.bbranch.domain.TransitionActor
import com.inscopexlabs.gitana.bbranch.domain.TransitionResult
import com.inscopexlabs.gitana.bbranch.model.RepositoryRef
import com.inscopexlabs.gitana.bbranch.v31.records.ValidationRecord
import com.inscopexlabs.gitana.bbranch.v31.response.ResponseIssuance
import com.inscopexlabs.gitana.bbranch.v31.response.ResponseSubmission
import com.inscopexlabs.gitana.bbranch.v31.transfer.SignOffDecision
import com.inscopexlabs.gitana.bbranch.v31.transfer.SignOffRecord

/**
 * Handles v3.1 response issuance, submission intake, validation gate, and sign-off transitions.
 */
internal class V31ResponseTransitions(
    private val boundary: TaskTransitionBoundary,
) {
    suspend fun onResponseIssued(
        repository: RepositoryRef,
        issuance: ResponseIssuance,
    ): String? {
        val snapshot = boundary.getSnapshot(issuance.taskId) ?: return null
        if (snapshot.profile != TaskProfile.DOSSIER) {
            return "Task ${issuance.taskId} uses profile ${snapshot.profile.wireName}, not dossier."
        }
        if (snapshot.phase.isTerminal) {
            return "Task ${issuance.taskId} is terminal (${snapshot.phase.wireName}) and cannot issue responses."
        }
        var version = snapshot.recordVersion
        var phase = snapshot.phase

        if (phase == TaskPhase.COLLECTING) {
            val awaitingAction = snapshot.attempts.any { it.state in V31TransitionSupport.AWAITING_ACTION_ATTEMPT_STATES }
            if (awaitingAction) {
                return "A response attempt is still awaiting validation, sign-off, or transfer."
            }
            val returned = boundary.transitionPhase(
                TransitionPhaseCommand(
                    taskId = issuance.taskId,
                    expectedPhase = TaskPhase.COLLECTING,
                    expectedRecordVersion = version,
                    targetPhase = TaskPhase.ACTIVE,
                    actor = TransitionActor.OPERATOR,
                    context = PhaseTransitionEvidence(
                        reason = "Issuing follow-up response ${issuance.responseId}",
                    ),
                    detail = "Returning to ACTIVE to issue ${issuance.responseId}",
                ),
            )
            when (returned) {
                is TransitionResult.Applied -> {
                    version = returned.value.recordVersion
                    phase = returned.value.value.phase
                }
                is TransitionResult.Rejected -> return returned.error.message
            }
        }

        if (phase != TaskPhase.ACTIVE) {
            return "Responses can only be issued while task is ACTIVE (was ${phase.wireName})."
        }

        val issued = boundary.issueAttempt(
            IssueAttemptCommand(
                taskId = issuance.taskId,
                expectedRecordVersion = version,
                attemptId = issuance.responseId,
                contractRevision = 1,
                contractDigest = issuance.contractSha,
                issueBaseSha = issuance.issueBaseSha,
                assuranceLevel = "W3",
                handoffEvidenceId = issuance.credentialId,
                actor = TransitionActor.SYSTEM,
                detail = "Response ${issuance.responseId} issued to ${issuance.agentId}",
            ),
        )
        version = when (issued) {
            is TransitionResult.Applied -> issued.value.recordVersion
            is TransitionResult.Rejected -> return issued.error.message
        }

        val responseRole = V31TransitionAdapter.responseBranchRole(issuance.responseId)
        val branchSnapshot = boundary.getSnapshot(issuance.taskId, responseRole)
        if ((branchSnapshot?.branch?.state ?: BranchState.ABSENT) == BranchState.ABSENT) {
            val branched = boundary.transitionBranch(
                TransitionBranchCommand(
                    taskId = issuance.taskId,
                    expectedRecordVersion = version,
                    role = responseRole,
                    repositorySlug = repository.fullName,
                    fullName = issuance.permittedBranch,
                    baseSha = issuance.issueBaseSha,
                    expectedState = BranchState.ABSENT,
                    targetState = BranchState.PRESENT,
                    actor = TransitionActor.SYSTEM,
                    evidence = BranchTransitionContext(
                        readBackVerified = true,
                        adoptionVerifiedRcv2 = true,
                        observedHead = issuance.issueBaseSha,
                        reason = "Response branch created from ${issuance.issueBaseSha.take(12)}",
                    ),
                    detail = "Branch ${issuance.permittedBranch}",
                ),
            )
            if (branched is TransitionResult.Rejected) {
                return branched.error.message
            }
        }
        return null
    }

    suspend fun onSubmissionRecorded(submission: ResponseSubmission): String? {
        val snapshot = boundary.getSnapshot(submission.taskId) ?: return null
        if (snapshot.profile != TaskProfile.DOSSIER) {
            return "Task ${submission.taskId} uses profile ${snapshot.profile.wireName}, not dossier."
        }
        var version = snapshot.recordVersion
        var phase = snapshot.phase

        if (phase == TaskPhase.ACTIVE) {
            val collecting = boundary.transitionPhase(
                TransitionPhaseCommand(
                    taskId = submission.taskId,
                    expectedPhase = TaskPhase.ACTIVE,
                    expectedRecordVersion = version,
                    targetPhase = TaskPhase.COLLECTING,
                    actor = TransitionActor.SYSTEM,
                    context = PhaseTransitionEvidence(
                        submissionId = submission.commitSha,
                        reason = "Response ${submission.responseId} submitted",
                    ),
                    detail = "Submission commit=${submission.commitSha.take(12)}",
                ),
            )
            when (collecting) {
                is TransitionResult.Applied -> {
                    version = collecting.value.recordVersion
                    phase = collecting.value.value.phase
                }
                is TransitionResult.Rejected -> return collecting.error.message
            }
        }

        val attempt = snapshot.attempts.firstOrNull { it.attemptId == submission.responseId } ?: return null
        var attemptState = attempt.state
        if (attemptState == AttemptState.ISSUED) {
            val inProgress = boundary.transitionAttempt(
                TransitionAttemptCommand(
                    taskId = submission.taskId,
                    expectedRecordVersion = version,
                    attemptId = submission.responseId,
                    expectedState = AttemptState.ISSUED,
                    targetState = AttemptState.IN_PROGRESS,
                    actor = TransitionActor.SYSTEM,
                    evidence = AttemptTransitionContext(
                        profile = TaskProfile.DOSSIER,
                        taskPhase = phase,
                        progressReportId = "intake-${submission.commitSha.take(12)}",
                        reason = "Agent response intake recorded",
                    ),
                    detail = "Response intake started for ${submission.responseId}",
                ),
            )
            when (inProgress) {
                is TransitionResult.Applied -> {
                    version = inProgress.value.recordVersion
                    attemptState = inProgress.value.value.state
                }
                is TransitionResult.Rejected -> return inProgress.error.message
            }
        }

        if (attemptState == AttemptState.IN_PROGRESS) {
            val submitted = boundary.transitionAttempt(
                TransitionAttemptCommand(
                    taskId = submission.taskId,
                    expectedRecordVersion = version,
                    attemptId = submission.responseId,
                    expectedState = AttemptState.IN_PROGRESS,
                    targetState = AttemptState.SUBMITTED,
                    actor = TransitionActor.SYSTEM,
                    evidence = AttemptTransitionContext(
                        profile = TaskProfile.DOSSIER,
                        taskPhase = phase,
                        submissionId = submission.commitSha,
                        reason = "Response commit recorded on response branch",
                    ),
                    detail = "commit=${submission.commitSha.take(12)}",
                ),
            )
            if (submitted is TransitionResult.Rejected) {
                return submitted.error.message
            }
        }
        return null
    }

    suspend fun onValidationRecorded(
        validation: ValidationRecord,
        failureReason: String?,
    ): String? {
        val snapshot = boundary.getSnapshot(validation.taskId) ?: return null
        val attempt = snapshot.attempts.firstOrNull { it.attemptId == validation.responseId } ?: return null
        if (attempt.state != AttemptState.SUBMITTED) return null

        val target = if (validation.accepted) AttemptState.VALIDATED else AttemptState.REJECTED
        val res = boundary.transitionAttempt(
            TransitionAttemptCommand(
                taskId = validation.taskId,
                expectedRecordVersion = snapshot.recordVersion,
                attemptId = validation.responseId,
                expectedState = AttemptState.SUBMITTED,
                targetState = target,
                actor = TransitionActor.SYSTEM,
                evidence = AttemptTransitionContext(
                    profile = TaskProfile.DOSSIER,
                    taskPhase = snapshot.phase,
                    appValidationId = validation.recordId.takeIf { validation.accepted },
                    isAgentCompletionReportOnly = false,
                    reason = if (validation.accepted) {
                        "Response gate R1-R10 passed"
                    } else {
                        failureReason?.ifBlank { "Response gate refused submission" } ?: "Response gate refused submission"
                    },
                ),
                detail = if (validation.accepted) {
                    "validation=${validation.recordId}"
                } else {
                    "gates_failed=${validation.gatesFailed.joinToString(",")}"
                },
            ),
        )
        return (res as? TransitionResult.Rejected)?.error?.message
    }

    suspend fun onSignOffRecorded(
        taskId: String,
        responseId: String,
        decision: SignOffDecision,
        record: SignOffRecord,
        boundCommitSha: String,
        reason: String?,
    ): String? {
        val snapshot = boundary.getSnapshot(taskId) ?: return null
        val attempt = snapshot.attempts.firstOrNull { it.attemptId == responseId } ?: return null
        if (attempt.state != AttemptState.VALIDATED) {
            return "Attempt $responseId is ${attempt.state.wireName}; expected VALIDATED for sign-off."
        }
        val target = if (decision == SignOffDecision.ACCEPT) AttemptState.SIGNED_OFF else AttemptState.CANCELLED
        val effectiveReason = reason?.takeIf { it.isNotBlank() }
            ?: if (decision == SignOffDecision.ACCEPT) {
                "Operator accepted validated response"
            } else {
                "Operator rejected validated response"
            }
        val res = boundary.transitionAttempt(
            TransitionAttemptCommand(
                taskId = taskId,
                expectedRecordVersion = snapshot.recordVersion,
                attemptId = responseId,
                expectedState = AttemptState.VALIDATED,
                targetState = target,
                actor = TransitionActor.OPERATOR,
                evidence = AttemptTransitionContext(
                    profile = TaskProfile.DOSSIER,
                    taskPhase = snapshot.phase,
                    operatorSubject = record.operatorSubject,
                    boundCommitSha = boundCommitSha,
                    reason = effectiveReason,
                ),
                detail = if (decision == SignOffDecision.ACCEPT) {
                    "sign_off_accepted=${record.recordId}; operator=${record.operatorSubject}"
                } else {
                    "sign_off_rejected=${record.recordId}; operator=${record.operatorSubject}"
                },
            ),
        )
        return (res as? TransitionResult.Rejected)?.error?.message
    }
}
