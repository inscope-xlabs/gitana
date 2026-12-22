package com.inscopexlabs.gitana.bbranch.domain

import com.inscopexlabs.gitana.bbranch.model.BuildBranchLifecycle
import com.inscopexlabs.gitana.bbranch.provision.OperationOutcomeState
import com.inscopexlabs.gitana.bbranch.state.DeliveryState
import com.inscopexlabs.gitana.bbranch.state.ExecutionState
import com.inscopexlabs.gitana.bbranch.state.PatchDeliveryStatus
import com.inscopexlabs.gitana.bbranch.state.RepositoryState
import com.inscopexlabs.gitana.bbranch.v31.response.ResponseState
import com.inscopexlabs.gitana.bbranch.model.DeliveryState as LegacyModelDeliveryState
import com.inscopexlabs.gitana.bbranch.model.RepositoryState as LegacyModelRepositoryState

/**
 * Pure mapping from the legacy/existing state vocabularies to the canonical P3.1 domain enums.
 * Mirrors `bbranch/docs/pilot/design/transition-tables.md` section 6 (STA-5, PIR-012).
 *
 * Used for migration and adapter bridges; never claims more than the recorded evidence proves.
 */
object LegacyStateMapping {

    data class MappedPhaseAndAttempt(
        val phase: TaskPhase,
        val attempt: AttemptState?,
        val attention: String? = null,
    )

    /** P0.2 §6.1: `BuildBranchLifecycle` (proof of concept, legacy input). */
    fun fromBuildBranchLifecycle(
        lifecycle: BuildBranchLifecycle,
        currentPhase: TaskPhase = TaskPhase.DRAFT,
    ): MappedPhaseAndAttempt = when (lifecycle) {
        BuildBranchLifecycle.DRAFT -> MappedPhaseAndAttempt(TaskPhase.DRAFT, null)
        BuildBranchLifecycle.CREATING -> MappedPhaseAndAttempt(TaskPhase.FROZEN, null)
        BuildBranchLifecycle.READY_FOR_AGENT -> MappedPhaseAndAttempt(TaskPhase.ACTIVE, null)
        BuildBranchLifecycle.WAITING_FOR_AGENT -> MappedPhaseAndAttempt(TaskPhase.ACTIVE, null)
        BuildBranchLifecycle.OUTPUT_AVAILABLE,
        BuildBranchLifecycle.COLLECTED,
        BuildBranchLifecycle.CLEANUP_PENDING,
        -> MappedPhaseAndAttempt(TaskPhase.COLLECTING, AttemptState.SUBMITTED)
        BuildBranchLifecycle.COMPLETE -> MappedPhaseAndAttempt(TaskPhase.COMPLETE, AttemptState.SUBMITTED)
        BuildBranchLifecycle.FAILED -> MappedPhaseAndAttempt(
            phase = currentPhase,
            attempt = AttemptState.FAILED,
            attention = "Legacy BuildBranchLifecycle.FAILED",
        )
    }

    /** P0.2 §6.2: `ExecutionState` (single-branch execution, legacy input). */
    fun fromExecutionState(
        state: ExecutionState,
        currentPhase: TaskPhase = TaskPhase.DRAFT,
        currentAttempt: AttemptState? = null,
        hasHandoffEvidence: Boolean = false,
        hasConfirmationEvidence: Boolean = false,
    ): MappedPhaseAndAttempt = when (state) {
        ExecutionState.PENDING -> MappedPhaseAndAttempt(TaskPhase.DRAFT, null)
        ExecutionState.PROVISIONING -> MappedPhaseAndAttempt(TaskPhase.FROZEN, null)
        ExecutionState.READY -> MappedPhaseAndAttempt(TaskPhase.ACTIVE, null)
        ExecutionState.SUBMITTED,
        ExecutionState.ACCEPTED,
        -> MappedPhaseAndAttempt(
            phase = TaskPhase.ACTIVE,
            attempt = if (hasHandoffEvidence) AttemptState.ISSUED else null,
        )
        ExecutionState.RUNNING -> MappedPhaseAndAttempt(TaskPhase.ACTIVE, AttemptState.IN_PROGRESS)
        ExecutionState.COMPLETION_REPORTED,
        ExecutionState.VALIDATING,
        -> MappedPhaseAndAttempt(TaskPhase.COLLECTING, AttemptState.SUBMITTED)
        ExecutionState.COMPLETED -> MappedPhaseAndAttempt(
            phase = TaskPhase.COMPLETE,
            attempt = if (hasConfirmationEvidence) AttemptState.SIGNED_OFF else AttemptState.SUBMITTED,
        )
        ExecutionState.FAILED,
        ExecutionState.TIMED_OUT,
        -> MappedPhaseAndAttempt(currentPhase, AttemptState.FAILED, attention = "Legacy ${state.name}")
        ExecutionState.CANCEL_REQUESTED ->
            MappedPhaseAndAttempt(currentPhase, currentAttempt, attention = "cancel_pending")
        ExecutionState.CANCELLED -> MappedPhaseAndAttempt(TaskPhase.ABORTED, AttemptState.CANCELLED)
        ExecutionState.RECOVERY_REQUIRED ->
            MappedPhaseAndAttempt(currentPhase, currentAttempt, attention = "outcome_unknown")
    }

    /** P0.2 §6.2: `state.DeliveryState` -> delivery state (or attempt fact when applicable). */
    data class MappedDelivery(
        val delivery: DeliveryLifecycleState? = null,
        val attempt: AttemptState? = null,
    )

    fun fromLegacyDeliveryState(state: DeliveryState): MappedDelivery = when (state) {
        DeliveryState.PENDING -> MappedDelivery(delivery = DeliveryLifecycleState.NOT_STARTED)
        DeliveryState.PREPARING -> MappedDelivery(delivery = DeliveryLifecycleState.PUBLISHING)
        DeliveryState.SUBMITTED -> MappedDelivery(attempt = AttemptState.SUBMITTED)
        DeliveryState.CHECKS_PASSED -> MappedDelivery(attempt = AttemptState.VALIDATED)
        DeliveryState.CHECKS_FAILED,
        DeliveryState.REJECTED,
        -> MappedDelivery(attempt = AttemptState.REJECTED)
        DeliveryState.DELIVERED -> MappedDelivery(delivery = DeliveryLifecycleState.DELIVERED)
    }

    fun fromModelDeliveryState(state: LegacyModelDeliveryState): DeliveryLifecycleState = when (state) {
        LegacyModelDeliveryState.NOT_REQUIRED,
        LegacyModelDeliveryState.PENDING,
        -> DeliveryLifecycleState.NOT_STARTED
        LegacyModelDeliveryState.PREPARING -> DeliveryLifecycleState.PUBLISHING
        LegacyModelDeliveryState.DELIVERED -> DeliveryLifecycleState.DELIVERED
        LegacyModelDeliveryState.FAILED -> DeliveryLifecycleState.FAILED
    }

    /** P0.2 §6.2: `state.RepositoryState` -> [BranchState] (MIG-2 cautious when unverified). */
    fun fromLegacyRepositoryState(
        state: RepositoryState,
        verified: Boolean,
    ): BranchState = when (state) {
        RepositoryState.ABSENT -> BranchState.ABSENT
        RepositoryState.BRANCH_CREATED,
        RepositoryState.BRANCH_UPDATED,
        -> if (verified) BranchState.PRESENT else BranchState.UNKNOWN
        RepositoryState.BRANCH_DELETED -> BranchState.DELETED
        RepositoryState.REPOSITORY_ERROR -> BranchState.UNKNOWN
    }

    fun fromModelRepositoryState(
        state: LegacyModelRepositoryState,
        verified: Boolean,
    ): BranchState = when (state) {
        LegacyModelRepositoryState.ABSENT -> BranchState.ABSENT
        LegacyModelRepositoryState.BRANCH_CREATED,
        LegacyModelRepositoryState.BRANCH_UPDATED,
        -> if (verified) BranchState.PRESENT else BranchState.UNKNOWN
        LegacyModelRepositoryState.BRANCH_DELETED -> BranchState.DELETED
        LegacyModelRepositoryState.REPOSITORY_ERROR -> BranchState.UNKNOWN
    }

    /** P0.2 §6.2: `PatchDeliveryStatus` -> submission/attempt/delivery facts. */
    fun fromPatchDeliveryStatus(status: PatchDeliveryStatus): MappedDelivery = when (status) {
        PatchDeliveryStatus.NOT_RECEIVED -> MappedDelivery(delivery = DeliveryLifecycleState.NOT_STARTED)
        PatchDeliveryStatus.PATCH_RECEIVED,
        PatchDeliveryStatus.PATCH_ADMISSION,
        -> MappedDelivery(attempt = AttemptState.SUBMITTED)
        PatchDeliveryStatus.PATCH_REJECTED -> MappedDelivery(attempt = AttemptState.REJECTED)
        PatchDeliveryStatus.PATCH_READY_FOR_REVIEW -> MappedDelivery(attempt = AttemptState.VALIDATED)
        PatchDeliveryStatus.PATCH_AUTHORIZED -> MappedDelivery(delivery = DeliveryLifecycleState.AUTHORIZED)
        PatchDeliveryStatus.PATCH_APPLYING -> MappedDelivery(delivery = DeliveryLifecycleState.PUBLISHING)
        PatchDeliveryStatus.PATCH_COMMITTED -> MappedDelivery(delivery = DeliveryLifecycleState.PUBLISHED_UNVERIFIED)
        PatchDeliveryStatus.ARTIFACTS_VERIFIED -> MappedDelivery(delivery = DeliveryLifecycleState.DELIVERED)
    }

    /** P0.2 §6.3: v3.1 `ResponseState` -> [AttemptState]. `ARCHIVED` is a flag, not an attempt state. */
    fun fromResponseState(state: ResponseState): AttemptState? = when (state) {
        ResponseState.ISSUED -> AttemptState.ISSUED
        ResponseState.IN_PROGRESS -> AttemptState.IN_PROGRESS
        ResponseState.SUBMITTED -> AttemptState.SUBMITTED
        ResponseState.VALIDATED -> AttemptState.VALIDATED
        ResponseState.REJECTED -> AttemptState.REJECTED
        ResponseState.SIGNED_OFF -> AttemptState.SIGNED_OFF
        ResponseState.QUEUED -> AttemptState.QUEUED
        ResponseState.TRANSFERRED -> AttemptState.TRANSFERRED
        ResponseState.CONFLICT -> AttemptState.CONFLICT
        ResponseState.EXPIRED -> AttemptState.EXPIRED
        ResponseState.REVOKED -> AttemptState.REVOKED
        ResponseState.FAILED -> AttemptState.FAILED
        ResponseState.SUPERSEDED -> AttemptState.SUPERSEDED
        ResponseState.CANCELLED -> AttemptState.CANCELLED
        ResponseState.ARCHIVED -> null
    }

    /** Maps existing P2.4 [OperationOutcomeState] into canonical [OperationState]. */
    fun fromOperationOutcomeState(state: OperationOutcomeState): OperationState = when (state) {
        OperationOutcomeState.STARTED -> OperationState.STARTED
        OperationOutcomeState.SUCCEEDED -> OperationState.SUCCEEDED
        OperationOutcomeState.FAILED -> OperationState.FAILED
        OperationOutcomeState.OUTCOME_UNKNOWN -> OperationState.OUTCOME_UNKNOWN
    }
}
