package com.inscopexlabs.gitana.bbranch.application

import com.inscopexlabs.gitana.bbranch.application.GuidedSetupTransitionSupport.SUBMISSION_EVENT_KINDS
import com.inscopexlabs.gitana.bbranch.domain.TaskProfile
import com.inscopexlabs.gitana.bbranch.domain.TransitionActor
import com.inscopexlabs.gitana.bbranch.state.DeliveryState
import com.inscopexlabs.gitana.bbranch.state.ExecutionState
import com.inscopexlabs.gitana.bbranch.state.PatchDeliveryStatus

/**
 * Orchestrates guided-setup (`single_branch`) lifecycle mutations strictly through
 * [TaskTransitionBoundary] (P3.3, PR-11, PIR-003).
 *
 * Holds zero direct DAO references so [TaskTransitionBoundary] remains the single
 * authority over `tasks.phase`, `tasks.record_version`, `task_branches.ownership_state`,
 * `execution_attempts.state`, `delivery_records.state`, `task_operations.state`,
 * `task_events`, and `audit_ledger`.
 */
class GuidedSetupTransitionAdapter(
    private val boundary: TaskTransitionBoundary,
) {
    private val provisioning = GuidedSetupProvisioningTransitions(boundary)
    private val attempts = GuidedSetupAttemptTransitions(boundary)
    private val deliveries = GuidedSetupDeliveryTransitions(boundary)

    /**
     * Records creation intent (if task is absent) and a `STARTED` provisioning operation
     * before the external branch provisioning side effect runs (PR-6).
     */
    suspend fun beginProvisioning(
        taskId: String,
        title: String,
        repositorySlug: String,
        baseSha: String,
        operationId: String,
        operatorSubject: String,
    ) = provisioning.beginProvisioning(taskId, title, repositorySlug, baseSha, operationId, operatorSubject)

    /**
     * Transitions a `DRAFT` task to `FROZEN` after BTC 1.3 contract freeze succeeds
     * with a verified operator identity.
     */
    suspend fun onContractFrozen(
        taskId: String,
        contractRevision: Int,
        contractDigest: String,
        operatorSubject: String,
    ) = provisioning.onContractFrozen(taskId, contractRevision, contractDigest, operatorSubject)

    /**
     * Marks an in-flight provisioning operation `OUTCOME_UNKNOWN` with `RESTART` disposition
     * and records a `PROVISION_FAILED` attention notice without advancing task phase (PR-7, LIF-4).
     */
    suspend fun onProvisionFailed(
        taskId: String,
        operationId: String,
        reason: String,
    ) = provisioning.onProvisionFailed(taskId, operationId, reason)

    /**
     * Ensures a newly persisted [ProvisionedTaskRecord] reaches its authoritative boundary state
     * (completing `DRAFT -> FROZEN -> ACTIVE`, `ABSENT -> PRESENT`, operation confirmation,
     * initial attempt issuance, and any downstream delivery/archive/deletion state present on [record]).
     */
    suspend fun ensureProvisionedInBoundary(
        record: ProvisionedTaskRecord,
        activeContractRevision: Int,
        eventKind: String,
        eventDetail: String,
    ): TaskPhaseSnapshot {
        val version = provisioning.ensureProvisionedSetup(record, activeContractRevision, eventDetail)
        return applyStateTransitions(
            previous = null,
            candidate = record,
            activeContractRevision = activeContractRevision,
            eventKind = eventKind,
            eventDetail = eventDetail,
            startingVersion = version,
            recordFallbackStep = false,
        )
    }

    /**
     * Validates `expectedRecordVersion` and applies all genuine lifecycle transitions implied by
     * transforming [previous] into [candidate]. Always bumps `tasks.record_version` and writes
     * redacted `task_events` + `audit_ledger` rows exclusively through [TaskTransitionBoundary].
     */
    suspend fun applyUpdateTransitions(
        previous: ProvisionedTaskRecord,
        candidate: ProvisionedTaskRecord,
        expectedRecordVersion: Long,
        activeContractRevision: Int,
        eventKind: String,
        eventDetail: String,
    ): TaskPhaseSnapshot {
        val current = boundary.getSnapshot(candidate.taskId)
            ?: throw StaleRecordVersionException(candidate.taskId, expectedRecordVersion, null)
        if (current.recordVersion != expectedRecordVersion) {
            throw StaleRecordVersionException(candidate.taskId, expectedRecordVersion, current.recordVersion)
        }
        return applyStateTransitions(
            previous = previous,
            candidate = candidate,
            activeContractRevision = activeContractRevision,
            eventKind = eventKind,
            eventDetail = eventDetail,
            startingVersion = current.recordVersion,
            recordFallbackStep = true,
        )
    }

    /** Records a failed branch deletion without changing task phase or branch state (LIF-4). */
    suspend fun onBranchDeleteFailed(taskId: String, reason: String) =
        recordAttention(taskId, "BRANCH_DELETE_FAILED", reason.ifBlank { "Task branch deletion failed." })

    /** Records a failed archive verification without changing task phase (LIF-4). */
    suspend fun onArchiveVerificationFailed(taskId: String, reason: String) =
        recordAttention(taskId, "ARCHIVE_NOT_VERIFIED", reason.ifBlank { "Collected archive could not be verified." })

    /** Records a failed delivery or patch commit without changing task phase (LIF-4). */
    suspend fun onDeliveryFailed(taskId: String, code: String, reason: String) =
        recordAttention(taskId, code.ifBlank { "DELIVERY_FAILED" }, reason.ifBlank { "Delivery operation failed." })

    private suspend fun recordAttention(taskId: String, code: String, message: String) {
        val snapshot = boundary.getSnapshot(taskId) ?: return
        boundary.recordAttention(
            RecordAttentionCommand(
                taskId = taskId,
                expectedRecordVersion = snapshot.recordVersion,
                code = code,
                message = message,
                actor = TransitionActor.SYSTEM,
            ),
        )
    }

    private suspend fun applyStateTransitions(
        previous: ProvisionedTaskRecord?,
        candidate: ProvisionedTaskRecord,
        activeContractRevision: Int,
        eventKind: String,
        eventDetail: String,
        startingVersion: Long,
        recordFallbackStep: Boolean,
    ): TaskPhaseSnapshot {
        val taskId = candidate.taskId
        val snapshot = boundary.getSnapshot(taskId)
            ?: throw StaleRecordVersionException(taskId, startingVersion, null)
        val cursor = GuidedSetupTransitionCursor(version = startingVersion, phase = snapshot.phase)

        val isContractUpdated = eventKind == "contract_updated" ||
            (previous != null && previous.provisioned.contractDigest != candidate.provisioned.contractDigest && candidate.commitSha.isBlank())
        if (isContractUpdated) {
            attempts.applyContractUpdate(candidate, activeContractRevision, eventDetail, cursor)
        }
        attempts.applyAbortIfRequested(candidate, eventDetail, cursor)

        val isArchiveVerified = candidate.taskState.execution == ExecutionState.COMPLETED ||
            candidate.taskState.patchStatus == PatchDeliveryStatus.ARTIFACTS_VERIFIED
        val isCommitted = candidate.commitSha.isNotBlank() ||
            candidate.taskState.delivery == DeliveryState.DELIVERED ||
            candidate.taskState.patchStatus == PatchDeliveryStatus.PATCH_COMMITTED ||
            isArchiveVerified
        val hasSubmissionActivity = isCommitted ||
            eventKind in SUBMISSION_EVENT_KINDS ||
            candidate.deliveryText.isNotBlank() ||
            candidate.patchText.isNotBlank() ||
            candidate.taskState.delivery in setOf(
                DeliveryState.PREPARING,
                DeliveryState.SUBMITTED,
                DeliveryState.CHECKS_PASSED,
                DeliveryState.CHECKS_FAILED,
                DeliveryState.REJECTED,
            ) ||
            candidate.taskState.patchStatus != PatchDeliveryStatus.NOT_RECEIVED ||
            candidate.taskState.execution in setOf(
                ExecutionState.COMPLETION_REPORTED,
                ExecutionState.VALIDATING,
            )

        attempts.enterCollectingIfNeeded(candidate, isContractUpdated, hasSubmissionActivity, eventDetail, cursor)
        attempts.advanceActiveAttempt(candidate, isContractUpdated, hasSubmissionActivity, isCommitted, isArchiveVerified, eventDetail, cursor)
        deliveries.applyDeliveryAndCompletion(candidate, isCommitted, isArchiveVerified, eventDetail, cursor)
        deliveries.applyBranchDeletionIfRequested(candidate, eventDetail, cursor)

        if (!cursor.mutated && recordFallbackStep) {
            return deliveries.recordFallbackStep(taskId, eventKind, eventDetail, cursor.version)
        }
        return TaskPhaseSnapshot(
            taskId = taskId,
            profile = TaskProfile.SINGLE_BRANCH,
            phase = cursor.phase,
            archived = snapshot.archived,
            recordVersion = cursor.version,
        )
    }
}
