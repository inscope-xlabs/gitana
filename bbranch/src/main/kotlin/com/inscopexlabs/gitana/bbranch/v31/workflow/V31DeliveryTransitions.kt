package com.inscopexlabs.gitana.bbranch.v31.workflow

import com.inscopexlabs.gitana.bbranch.application.CreateDeliveryCommand
import com.inscopexlabs.gitana.bbranch.application.PhaseTransitionEvidence
import com.inscopexlabs.gitana.bbranch.application.RecordOperationCommand
import com.inscopexlabs.gitana.bbranch.application.RecordStepCommand
import com.inscopexlabs.gitana.bbranch.application.TaskTransitionBoundary
import com.inscopexlabs.gitana.bbranch.application.TransitionDeliveryCommand
import com.inscopexlabs.gitana.bbranch.application.TransitionPhaseCommand
import com.inscopexlabs.gitana.bbranch.domain.DeliveryLifecycleState
import com.inscopexlabs.gitana.bbranch.domain.DeliveryTransitionContext
import com.inscopexlabs.gitana.bbranch.domain.OperationState
import com.inscopexlabs.gitana.bbranch.domain.TaskPhase
import com.inscopexlabs.gitana.bbranch.domain.TaskProfile
import com.inscopexlabs.gitana.bbranch.domain.TransitionActor
import com.inscopexlabs.gitana.bbranch.domain.TransitionResult
import com.inscopexlabs.gitana.bbranch.model.RepositoryRef
import com.inscopexlabs.gitana.bbranch.v31.delivery.DeliveryOutcome
import com.inscopexlabs.gitana.bbranch.v31.delivery.RebuildAuthorization

/**
 * Handles v3.1 delivery preparation, authorization, outcome delegation, and rebuild authorization.
 */
internal class V31DeliveryTransitions(
    private val boundary: TaskTransitionBoundary,
) {
    private val outcomes = V31DeliveryOutcomeHandler(boundary)

    suspend fun beginDelivery(
        taskId: String,
        targetBranch: String,
        baseSha: String,
        rebuildAuthorized: Boolean,
    ): V31TransitionAdapter.DeliveryPrep {
        val snapshot = boundary.getSnapshot(taskId) ?: return V31TransitionAdapter.DeliveryPrep.Untracked
        if (snapshot.profile != TaskProfile.DOSSIER) {
            return V31TransitionAdapter.DeliveryPrep.Refused(
                "Task $taskId uses profile ${snapshot.profile.wireName}, not dossier.",
            )
        }
        if (snapshot.phase.isTerminal) {
            return V31TransitionAdapter.DeliveryPrep.Refused(
                "Task $taskId is already terminal (${snapshot.phase.wireName}).",
            )
        }
        if (snapshot.phase != TaskPhase.COLLECTING && snapshot.phase != TaskPhase.DELIVERING) {
            return V31TransitionAdapter.DeliveryPrep.Refused(
                "Task $taskId cannot deliver from phase ${snapshot.phase.wireName}.",
            )
        }
        V31TransitionSupport.unfinishedExclusionReason(snapshot.operations)?.let {
            return V31TransitionAdapter.DeliveryPrep.Refused(it)
        }

        val deliveryId = V31TransitionAdapter.deliveryIdFor(taskId, targetBranch)
        var version = snapshot.recordVersion
        val phase = snapshot.phase
        var deliveryState = snapshot.latestDelivery?.takeIf { it.deliveryId == deliveryId }?.state

        if (deliveryState == null) {
            val created = boundary.createDelivery(
                CreateDeliveryCommand(
                    taskId = taskId,
                    expectedRecordVersion = version,
                    deliveryId = deliveryId,
                    mode = V31TransitionSupport.DELIVERY_MODE_PULL_REQUEST,
                    target = targetBranch,
                    deliveryBaseSha = baseSha,
                    actor = TransitionActor.SYSTEM,
                    detail = "Delivery record initialized for $targetBranch",
                ),
            )
            when (created) {
                is TransitionResult.Applied -> {
                    version = created.value.recordVersion
                    deliveryState = created.value.value.state
                }
                is TransitionResult.Rejected -> return V31TransitionAdapter.DeliveryPrep.Refused(created.error.message)
            }
        }

        if (deliveryState == DeliveryLifecycleState.PAUSED_STALE_BASE) {
            if (!rebuildAuthorized) {
                return V31TransitionAdapter.DeliveryPrep.Ready(deliveryId)
            }
            val reauth = authorizeDelivery(
                taskId, version, deliveryId, DeliveryLifecycleState.PAUSED_STALE_BASE,
                DeliveryTransitionContext(
                    rebuildAuthorized = true,
                    reason = "Operator authorized rebuild after stale base",
                ),
            )
            when (reauth) {
                is TransitionResult.Applied -> {
                    version = reauth.value.recordVersion
                    deliveryState = reauth.value.value.state
                }
                is TransitionResult.Rejected -> return V31TransitionAdapter.DeliveryPrep.Refused(reauth.error.message)
            }
        }

        if (deliveryState == DeliveryLifecycleState.NOT_STARTED || deliveryState == DeliveryLifecycleState.FAILED) {
            val auth = authorizeDelivery(
                taskId, version, deliveryId, deliveryState,
                DeliveryTransitionContext(
                    acceptedWorkExists = true,
                    dependenciesSatisfied = true,
                    reason = "Operator initiated delivery to $targetBranch",
                ),
            )
            when (auth) {
                is TransitionResult.Applied -> {
                    version = auth.value.recordVersion
                    deliveryState = auth.value.value.state
                }
                is TransitionResult.Rejected -> return V31TransitionAdapter.DeliveryPrep.Refused(auth.error.message)
            }
        }

        if (phase == TaskPhase.COLLECTING && deliveryState == DeliveryLifecycleState.AUTHORIZED) {
            val delivering = boundary.transitionPhase(
                TransitionPhaseCommand(
                    taskId = taskId,
                    expectedPhase = TaskPhase.COLLECTING,
                    expectedRecordVersion = version,
                    targetPhase = TaskPhase.DELIVERING,
                    actor = TransitionActor.OPERATOR,
                    context = PhaseTransitionEvidence(
                        acceptedWorkExists = true,
                        dependenciesSatisfied = true,
                        deliveryAuthorizationId = deliveryId,
                        reason = "Delivery authorized for $targetBranch",
                    ),
                ),
            )
            when (delivering) {
                is TransitionResult.Applied -> version = delivering.value.recordVersion
                is TransitionResult.Rejected -> return V31TransitionAdapter.DeliveryPrep.Refused(delivering.error.message)
            }
        }

        val opId = "deliver-$taskId-v$version"
        return when (
            val op = boundary.recordOperation(
                RecordOperationCommand(
                    taskId = taskId,
                    expectedRecordVersion = version,
                    operationId = opId,
                    operationType = V31TransitionSupport.OP_DELIVER,
                    initialState = OperationState.STARTED,
                    intentRecorded = true,
                    actor = TransitionActor.SYSTEM,
                    detail = "Delivering $taskId to $targetBranch",
                ),
            )
        ) {
            is TransitionResult.Applied -> V31TransitionAdapter.DeliveryPrep.Ready(deliveryId, opId)
            is TransitionResult.Rejected -> V31TransitionAdapter.DeliveryPrep.Refused(op.error.message)
        }
    }

    suspend fun onDeliveryOutcome(
        repository: RepositoryRef,
        taskId: String,
        deliveryId: String?,
        targetBranch: String,
        outcome: DeliveryOutcome,
        operationId: String? = null,
    ) = outcomes.onDeliveryOutcome(repository, taskId, deliveryId, targetBranch, outcome, operationId)

    suspend fun onRebuildAuthorized(
        taskId: String,
        newBaseSha: String,
        record: RebuildAuthorization,
    ) {
        val snapshot = boundary.getSnapshot(taskId) ?: return
        val pausedDelivery = snapshot.latestDelivery?.takeIf { it.state == DeliveryLifecycleState.PAUSED_STALE_BASE }
        if (pausedDelivery != null) {
            boundary.transitionDelivery(
                TransitionDeliveryCommand(
                    taskId = taskId,
                    expectedRecordVersion = snapshot.recordVersion,
                    deliveryId = pausedDelivery.deliveryId,
                    expectedState = DeliveryLifecycleState.PAUSED_STALE_BASE,
                    targetState = DeliveryLifecycleState.AUTHORIZED,
                    actor = TransitionActor.OPERATOR,
                    evidence = DeliveryTransitionContext(
                        rebuildAuthorized = true,
                        reason = "Rebuild on ${newBaseSha.take(12)} authorized by ${record.operatorSubject}",
                    ),
                    detail = "auth_id=${record.recordId}; new_base_sha=${newBaseSha.take(12)}",
                ),
            )
        } else {
            boundary.recordStep(
                RecordStepCommand(
                    taskId = taskId,
                    expectedRecordVersion = snapshot.recordVersion,
                    eventKind = "rebuild_authorized",
                    summary = "Rebuild authorized on ${newBaseSha.take(12)}",
                    detail = "auth_id=${record.recordId}; operator=${record.operatorSubject}",
                    actor = TransitionActor.OPERATOR,
                ),
            )
        }
    }

    private suspend fun authorizeDelivery(
        taskId: String,
        version: Long,
        deliveryId: String,
        expectedState: DeliveryLifecycleState,
        evidence: DeliveryTransitionContext,
    ) = boundary.transitionDelivery(
        TransitionDeliveryCommand(
            taskId = taskId, expectedRecordVersion = version, deliveryId = deliveryId,
            expectedState = expectedState, targetState = DeliveryLifecycleState.AUTHORIZED,
            actor = TransitionActor.OPERATOR, evidence = evidence,
        ),
    )
}
