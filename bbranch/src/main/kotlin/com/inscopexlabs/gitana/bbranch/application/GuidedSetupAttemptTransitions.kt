package com.inscopexlabs.gitana.bbranch.application

import com.inscopexlabs.gitana.bbranch.application.GuidedSetupTransitionSupport.DEFAULT_OPERATOR_SUBJECT
import com.inscopexlabs.gitana.bbranch.application.GuidedSetupTransitionSupport.UNKNOWN_DIGEST
import com.inscopexlabs.gitana.bbranch.application.GuidedSetupTransitionSupport.UNKNOWN_SHA
import com.inscopexlabs.gitana.bbranch.application.GuidedSetupTransitionSupport.unwrapOrThrow
import com.inscopexlabs.gitana.bbranch.domain.AttemptState
import com.inscopexlabs.gitana.bbranch.domain.AttemptTransitionContext
import com.inscopexlabs.gitana.bbranch.domain.TaskPhase
import com.inscopexlabs.gitana.bbranch.domain.TaskProfile
import com.inscopexlabs.gitana.bbranch.domain.TransitionActor
import com.inscopexlabs.gitana.bbranch.provision.ProvisioningState
import com.inscopexlabs.gitana.bbranch.state.DeliveryState
import com.inscopexlabs.gitana.bbranch.state.PatchDeliveryStatus

/**
 * Handles contract revision updates, abort transitions, collecting entry, and execution attempt advancement.
 */
internal class GuidedSetupAttemptTransitions(
    private val boundary: TaskTransitionBoundary,
) {
    suspend fun applyContractUpdate(
        candidate: ProvisionedTaskRecord,
        activeContractRevision: Int,
        eventDetail: String,
        cursor: GuidedSetupTransitionCursor,
    ) {
        val taskId = candidate.taskId
        val provisioned = candidate.provisioned
        if (cursor.phase == TaskPhase.COLLECTING) {
            val res = boundary.transitionPhase(
                TransitionPhaseCommand(
                    taskId = taskId,
                    expectedPhase = TaskPhase.COLLECTING,
                    expectedRecordVersion = cursor.version,
                    targetPhase = TaskPhase.ACTIVE,
                    actor = TransitionActor.OPERATOR,
                    context = PhaseTransitionEvidence(
                        reason = eventDetail.ifBlank { "Updated contract to revision $activeContractRevision" },
                    ),
                    detail = eventDetail,
                ),
            ).unwrapOrThrow(taskId)
            cursor.version = res.recordVersion
            cursor.phase = res.value.phase
            cursor.mutated = true
        }
        val latestAttempt = boundary.getSnapshot(taskId)?.attempts?.maxByOrNull { it.attemptNumber }
        if (latestAttempt != null &&
            latestAttempt.state.isOpen &&
            latestAttempt.contractDigest != provisioned.contractDigest
        ) {
            val superseded = boundary.transitionAttempt(
                TransitionAttemptCommand(
                    taskId = taskId,
                    expectedRecordVersion = cursor.version,
                    attemptId = latestAttempt.attemptId,
                    expectedState = latestAttempt.state,
                    targetState = AttemptState.SUPERSEDED,
                    actor = TransitionActor.SYSTEM,
                    evidence = AttemptTransitionContext(
                        profile = TaskProfile.SINGLE_BRANCH,
                        taskPhase = cursor.phase,
                        reason = eventDetail.ifBlank { "Superseded by contract revision $activeContractRevision" },
                    ),
                    detail = eventDetail,
                ),
            ).unwrapOrThrow(taskId)
            cursor.version = superseded.recordVersion
            cursor.mutated = true
        }
        val needsNewAttempt = cursor.phase == TaskPhase.ACTIVE &&
            boundary.getSnapshot(taskId)?.attempts?.none {
                it.state.isOpen && it.contractDigest == provisioned.contractDigest
            } == true
        if (needsNewAttempt) {
            val newAttemptId = "${provisioned.executionId}-r$activeContractRevision"
            val existingId = boundary.getSnapshot(taskId)?.attempts?.any { it.attemptId == newAttemptId } == true
            val finalAttemptId = if (existingId) "$newAttemptId-${cursor.version + 1}" else newAttemptId
            val issued = boundary.issueAttempt(
                IssueAttemptCommand(
                    taskId = taskId,
                    expectedRecordVersion = cursor.version,
                    attemptId = finalAttemptId,
                    contractRevision = activeContractRevision.coerceAtLeast(1),
                    contractDigest = provisioned.contractDigest.ifBlank { UNKNOWN_DIGEST },
                    issueBaseSha = provisioned.baseCommitSha.ifBlank { UNKNOWN_SHA },
                    assuranceLevel = "W3",
                    handoffEvidenceId = "handoff-$taskId-r$activeContractRevision",
                    actor = TransitionActor.SYSTEM,
                    detail = eventDetail,
                ),
            ).unwrapOrThrow(taskId)
            cursor.version = issued.recordVersion
            cursor.mutated = true
        }
    }

    suspend fun applyAbortIfRequested(
        candidate: ProvisionedTaskRecord,
        eventDetail: String,
        cursor: GuidedSetupTransitionCursor,
    ) {
        if (candidate.phase == PilotTaskPhase.ABORTED && !cursor.phase.isTerminal) {
            val aborted = boundary.transitionPhase(
                TransitionPhaseCommand(
                    taskId = candidate.taskId,
                    expectedPhase = cursor.phase,
                    expectedRecordVersion = cursor.version,
                    targetPhase = TaskPhase.ABORTED,
                    actor = TransitionActor.OPERATOR,
                    context = PhaseTransitionEvidence(
                        reason = eventDetail.ifBlank { "Task aborted by operator" },
                    ),
                    detail = eventDetail,
                ),
            ).unwrapOrThrow(candidate.taskId)
            cursor.version = aborted.recordVersion
            cursor.phase = aborted.value.phase
            cursor.mutated = true
        }
    }

    suspend fun enterCollectingIfNeeded(
        candidate: ProvisionedTaskRecord,
        isContractUpdated: Boolean,
        hasSubmissionActivity: Boolean,
        eventDetail: String,
        cursor: GuidedSetupTransitionCursor,
    ) {
        if (isContractUpdated || !hasSubmissionActivity || cursor.phase != TaskPhase.ACTIVE) return
        val taskId = candidate.taskId
        val submissionId = candidate.lastPatchMetadata?.patchSetId
            ?.takeIf { it.isNotBlank() }
            ?: candidate.commitSha.takeIf { it.isNotBlank() }?.let { "commit-${it.take(12)}" }
            ?: "sub-$taskId-${cursor.version}"
        val collecting = boundary.transitionPhase(
            TransitionPhaseCommand(
                taskId = taskId,
                expectedPhase = TaskPhase.ACTIVE,
                expectedRecordVersion = cursor.version,
                targetPhase = TaskPhase.COLLECTING,
                actor = TransitionActor.SYSTEM,
                context = PhaseTransitionEvidence(
                    submissionId = submissionId,
                    reason = eventDetail,
                ),
                detail = eventDetail,
            ),
        ).unwrapOrThrow(taskId)
        cursor.version = collecting.recordVersion
        cursor.phase = collecting.value.phase
        cursor.mutated = true
    }

    suspend fun advanceActiveAttempt(
        candidate: ProvisionedTaskRecord,
        isContractUpdated: Boolean,
        hasSubmissionActivity: Boolean,
        isCommitted: Boolean,
        isArchiveVerified: Boolean,
        eventDetail: String,
        cursor: GuidedSetupTransitionCursor,
    ) {
        if (isContractUpdated) return
        val taskId = candidate.taskId
        val provisioned = candidate.provisioned
        val activeAttempt = boundary.getSnapshot(taskId)?.attempts
            ?.filter { it.state.isOpen }
            ?.maxByOrNull { it.attemptNumber } ?: return
        var attemptState = activeAttempt.state

        if (attemptState == AttemptState.ISSUED &&
            provisioned.state in setOf(ProvisioningState.ACCEPTED, ProvisioningState.RUNNING) &&
            !hasSubmissionActivity
        ) {
            attemptState = transitionAttempt(
                taskId, activeAttempt.attemptId, AttemptState.ISSUED, AttemptState.IN_PROGRESS,
                TransitionActor.SYSTEM,
                AttemptTransitionContext(
                    profile = TaskProfile.SINGLE_BRANCH, taskPhase = cursor.phase,
                    progressReportId = "agent-${activeAttempt.attemptId}", reason = eventDetail,
                ),
                eventDetail, cursor,
            )
        }
        if (attemptState in setOf(AttemptState.ISSUED, AttemptState.IN_PROGRESS) && hasSubmissionActivity) {
            val subId = candidate.lastPatchMetadata?.patchSetId
                ?.takeIf { it.isNotBlank() }
                ?: candidate.commitSha.takeIf { it.isNotBlank() }?.let { "commit-${it.take(12)}" }
                ?: "sub-$taskId-${cursor.version}"
            attemptState = transitionAttempt(
                taskId, activeAttempt.attemptId, attemptState, AttemptState.SUBMITTED,
                TransitionActor.SYSTEM,
                AttemptTransitionContext(
                    profile = TaskProfile.SINGLE_BRANCH, taskPhase = cursor.phase,
                    submissionId = subId, reason = eventDetail,
                ),
                eventDetail, cursor,
            )
        }
        val isValidated = isCommitted ||
            candidate.taskState.delivery == DeliveryState.CHECKS_PASSED ||
            candidate.taskState.patchStatus == PatchDeliveryStatus.PATCH_READY_FOR_REVIEW
        if (attemptState == AttemptState.SUBMITTED && isValidated) {
            attemptState = transitionAttempt(
                taskId, activeAttempt.attemptId, AttemptState.SUBMITTED, AttemptState.VALIDATED,
                TransitionActor.SYSTEM,
                AttemptTransitionContext(
                    profile = TaskProfile.SINGLE_BRANCH, taskPhase = cursor.phase,
                    appValidationId = "val-$taskId-${cursor.version}", reason = eventDetail,
                ),
                eventDetail, cursor,
            )
        }
        if (attemptState == AttemptState.VALIDATED && isArchiveVerified) {
            transitionAttempt(
                taskId, activeAttempt.attemptId, AttemptState.VALIDATED, AttemptState.SIGNED_OFF,
                TransitionActor.OPERATOR,
                AttemptTransitionContext(
                    profile = TaskProfile.SINGLE_BRANCH, taskPhase = cursor.phase,
                    operatorSubject = candidate.uploadedBy.ifBlank { DEFAULT_OPERATOR_SUBJECT },
                    boundCommitSha = candidate.commitSha.ifBlank { provisioned.branchHeadSha }.ifBlank { UNKNOWN_SHA },
                    reason = eventDetail,
                ),
                eventDetail, cursor,
            )
        }
    }

    private suspend fun transitionAttempt(
        taskId: String,
        attemptId: String,
        expectedState: AttemptState,
        targetState: AttemptState,
        actor: TransitionActor,
        evidence: AttemptTransitionContext,
        detail: String,
        cursor: GuidedSetupTransitionCursor,
    ): AttemptState {
        val res = boundary.transitionAttempt(
            TransitionAttemptCommand(
                taskId = taskId,
                expectedRecordVersion = cursor.version,
                attemptId = attemptId,
                expectedState = expectedState,
                targetState = targetState,
                actor = actor,
                evidence = evidence,
                detail = detail,
            ),
        ).unwrapOrThrow(taskId)
        cursor.version = res.recordVersion
        cursor.mutated = true
        return res.value.state
    }
}
