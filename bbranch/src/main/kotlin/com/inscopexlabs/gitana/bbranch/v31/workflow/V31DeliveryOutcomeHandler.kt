package com.inscopexlabs.gitana.bbranch.v31.workflow

import com.inscopexlabs.gitana.bbranch.application.PhaseTransitionEvidence
import com.inscopexlabs.gitana.bbranch.application.RecordAttentionCommand
import com.inscopexlabs.gitana.bbranch.application.TaskTransitionBoundary
import com.inscopexlabs.gitana.bbranch.application.TransitionBranchCommand
import com.inscopexlabs.gitana.bbranch.application.TransitionDeliveryCommand
import com.inscopexlabs.gitana.bbranch.application.TransitionOperationCommand
import com.inscopexlabs.gitana.bbranch.application.TransitionPhaseCommand
import com.inscopexlabs.gitana.bbranch.domain.BranchState
import com.inscopexlabs.gitana.bbranch.domain.BranchTransitionContext
import com.inscopexlabs.gitana.bbranch.domain.DeliveryLifecycleState
import com.inscopexlabs.gitana.bbranch.domain.DeliveryTransitionContext
import com.inscopexlabs.gitana.bbranch.domain.OperationState
import com.inscopexlabs.gitana.bbranch.domain.OperationTransitionContext
import com.inscopexlabs.gitana.bbranch.domain.TaskPhase
import com.inscopexlabs.gitana.bbranch.domain.TransitionActor
import com.inscopexlabs.gitana.bbranch.domain.TransitionResult
import com.inscopexlabs.gitana.bbranch.model.RepositoryRef
import com.inscopexlabs.gitana.bbranch.provision.OperationDisposition
import com.inscopexlabs.gitana.bbranch.v31.delivery.DeliveryOutcome
import com.inscopexlabs.gitana.bbranch.v31.delivery.DeliveryStatus

/**
 * Records final v3.1 delivery outcomes (delivered, stale-base pause, conflict/failure)
 * through [TaskTransitionBoundary].
 */
internal class V31DeliveryOutcomeHandler(
    private val boundary: TaskTransitionBoundary,
) {
    suspend fun onDeliveryOutcome(
        repository: RepositoryRef,
        taskId: String,
        deliveryId: String?,
        targetBranch: String,
        outcome: DeliveryOutcome,
        operationId: String? = null,
    ) {
        if (deliveryId == null) return
        val snapshot = boundary.getSnapshot(taskId) ?: return
        val delivery = snapshot.latestDelivery?.takeIf { it.deliveryId == deliveryId } ?: return

        when (outcome.status) {
            DeliveryStatus.DELIVERED -> recordDelivered(
                repository, taskId, deliveryId, outcome, operationId,
                snapshot.recordVersion, snapshot.phase, delivery.state,
            )
            DeliveryStatus.PAUSED_STALE_MAIN -> recordStalePause(
                taskId, deliveryId, targetBranch, outcome, operationId,
                snapshot.recordVersion, snapshot.phase, delivery.state,
            )
            DeliveryStatus.CONFLICT, DeliveryStatus.REFUSED, DeliveryStatus.FAILED -> recordDeliveryFailure(
                taskId, outcome, operationId, snapshot.recordVersion, snapshot.phase,
            )
        }
    }

    private suspend fun recordDelivered(
        repository: RepositoryRef,
        taskId: String,
        deliveryId: String,
        outcome: DeliveryOutcome,
        operationId: String?,
        startingVersion: Long,
        phase: TaskPhase,
        startingState: DeliveryLifecycleState,
    ) {
        var version = startingVersion
        var deliveryState = startingState
        val commitSha = outcome.record?.deliveryCommitSha
        val prNumber = outcome.pullRequest?.number
        if (operationId != null) {
            val res = boundary.transitionOperation(
                TransitionOperationCommand(
                    taskId = taskId,
                    expectedRecordVersion = version,
                    operationId = operationId,
                    expectedState = OperationState.STARTED,
                    targetState = OperationState.SUCCEEDED,
                    actor = TransitionActor.SYSTEM,
                    evidence = OperationTransitionContext(effectConfirmed = true, reason = "Delivery confirmed via pull request"),
                    disposition = OperationDisposition.OBSERVED,
                    detail = prNumber?.let { "pr=#$it" } ?: "delivered",
                ),
            )
            if (res is TransitionResult.Applied) version = res.value.recordVersion
        }
        val steps = listOf(
            Triple(DeliveryLifecycleState.AUTHORIZED, DeliveryLifecycleState.PUBLISHING, DeliveryTransitionContext(intentJournalled = true, reason = "Delivery commit intent journalled")),
            Triple(DeliveryLifecycleState.PUBLISHING, DeliveryLifecycleState.PUBLISHED_UNVERIFIED, DeliveryTransitionContext(providerCallReturned = true, reason = "Delivery branch commit and PR call returned")),
            Triple(DeliveryLifecycleState.PUBLISHED_UNVERIFIED, DeliveryLifecycleState.DELIVERED, DeliveryTransitionContext(authoritativelyConfirmed = true, reason = "Delivery verified by Gate P1-P8 and pull request opened")),
        )
        for ((from, to, evidence) in steps) {
            if (deliveryState == from) {
                val res = boundary.transitionDelivery(
                    TransitionDeliveryCommand(
                        taskId = taskId, expectedRecordVersion = version, deliveryId = deliveryId,
                        expectedState = from, targetState = to, actor = TransitionActor.SYSTEM, evidence = evidence,
                        commitSha = if (from == DeliveryLifecycleState.AUTHORIZED) null else commitSha,
                        pullRequestNumber = if (from == DeliveryLifecycleState.AUTHORIZED) null else prNumber,
                    ),
                )
                if (res is TransitionResult.Applied) {
                    version = res.value.recordVersion
                    deliveryState = res.value.value.state
                }
            }
        }
        val deliveryBranchSnapshot = boundary.getSnapshot(taskId, V31TransitionAdapter.DELIVERY_BRANCH_ROLE)
        if ((deliveryBranchSnapshot?.branch?.state ?: BranchState.ABSENT) == BranchState.ABSENT && !commitSha.isNullOrBlank()) {
            val res = boundary.transitionBranch(
                TransitionBranchCommand(
                    taskId = taskId, expectedRecordVersion = version, role = V31TransitionAdapter.DELIVERY_BRANCH_ROLE,
                    repositorySlug = repository.fullName, fullName = outcome.record.deliveryBranch,
                    baseSha = outcome.record.deliveryBaseSha, expectedState = BranchState.ABSENT,
                    targetState = BranchState.PRESENT, actor = TransitionActor.SYSTEM,
                    evidence = BranchTransitionContext(readBackVerified = true, adoptionVerifiedRcv2 = true, observedHead = commitSha, reason = "Delivery branch verified"),
                ),
            )
            if (res is TransitionResult.Applied) version = res.value.recordVersion
        }
        if (phase == TaskPhase.DELIVERING && deliveryState == DeliveryLifecycleState.DELIVERED) {
            boundary.transitionPhase(
                TransitionPhaseCommand(
                    taskId = taskId, expectedPhase = TaskPhase.DELIVERING, expectedRecordVersion = version,
                    targetPhase = TaskPhase.COMPLETE, actor = TransitionActor.SYSTEM,
                    context = PhaseTransitionEvidence(deliveryConfirmed = true, deliveryRecordId = outcome.record?.recordId ?: deliveryId, reason = "Delivery confirmed via pull request"),
                    detail = prNumber?.let { "pr=#$it" },
                ),
            )
        }
    }

    private suspend fun recordStalePause(
        taskId: String,
        deliveryId: String,
        targetBranch: String,
        outcome: DeliveryOutcome,
        operationId: String?,
        startingVersion: Long,
        phase: TaskPhase,
        deliveryState: DeliveryLifecycleState,
    ) {
        var version = startingVersion
        val observedTarget = outcome.staleMainRecord?.observedTargetSha ?: "unknown"
        val reason = "Target branch $targetBranch moved to $observedTarget; delivery paused pending rebuild authorization (STA-4)."
        version = failDeliveryOp(taskId, version, operationId, unknown = false, reason = reason)
        if (deliveryState == DeliveryLifecycleState.AUTHORIZED || deliveryState == DeliveryLifecycleState.PUBLISHING) {
            val paused = boundary.transitionDelivery(
                TransitionDeliveryCommand(
                    taskId = taskId, expectedRecordVersion = version, deliveryId = deliveryId,
                    expectedState = deliveryState, targetState = DeliveryLifecycleState.PAUSED_STALE_BASE,
                    actor = TransitionActor.SYSTEM,
                    evidence = DeliveryTransitionContext(targetBranchMoved = true, reason = reason),
                ),
            )
            if (paused is TransitionResult.Applied) version = paused.value.recordVersion
        }
        version = returnToCollecting(taskId, version, phase, reason)
        boundary.recordAttention(RecordAttentionCommand(taskId, version, "STALE_MAIN_PAUSED", reason, TransitionActor.SYSTEM))
    }

    private suspend fun recordDeliveryFailure(
        taskId: String,
        outcome: DeliveryOutcome,
        operationId: String?,
        startingVersion: Long,
        phase: TaskPhase,
    ) {
        var version = startingVersion
        val reason = when (outcome.status) {
            DeliveryStatus.CONFLICT -> outcome.conflicts.joinToString("; ") { "Conflict on $it" }.ifBlank { "Delivery met a conflict" }
            else -> outcome.failures.joinToString("; ") { "${it.gate} ${it.code}: ${it.message}" }.ifBlank { "Delivery ended as ${outcome.status}" }
        }
        version = failDeliveryOp(taskId, version, operationId, unknown = outcome.status == DeliveryStatus.FAILED, reason = reason)
        version = returnToCollecting(taskId, version, phase, reason)
        boundary.recordAttention(RecordAttentionCommand(taskId, version, "DELIVERY_${outcome.status.name}", reason, TransitionActor.SYSTEM))
    }

    private suspend fun failDeliveryOp(taskId: String, version: Long, operationId: String?, unknown: Boolean, reason: String): Long {
        if (operationId == null) return version
        val res = boundary.transitionOperation(
            TransitionOperationCommand(
                taskId = taskId, expectedRecordVersion = version, operationId = operationId,
                expectedState = OperationState.STARTED,
                targetState = if (unknown) OperationState.OUTCOME_UNKNOWN else OperationState.FAILED,
                actor = TransitionActor.SYSTEM,
                evidence = if (unknown) OperationTransitionContext(restartOrUnconfirmable = true, reason = reason)
                else OperationTransitionContext(confirmedFailure = true, reason = reason),
                disposition = if (unknown) OperationDisposition.RESTART else null,
                detail = reason,
            ),
        )
        return if (res is TransitionResult.Applied) res.value.recordVersion else version
    }

    private suspend fun returnToCollecting(taskId: String, version: Long, phase: TaskPhase, reason: String): Long {
        if (phase != TaskPhase.DELIVERING) return version
        val back = boundary.transitionPhase(
            TransitionPhaseCommand(
                taskId = taskId, expectedPhase = TaskPhase.DELIVERING, expectedRecordVersion = version,
                targetPhase = TaskPhase.COLLECTING, actor = TransitionActor.SYSTEM,
                context = PhaseTransitionEvidence(reason = reason),
            ),
        )
        return if (back is TransitionResult.Applied) back.value.recordVersion else version
    }
}
