package com.inscopexlabs.gitana.bbranch.application

import com.inscopexlabs.gitana.bbranch.application.GuidedSetupTransitionSupport.OPERATOR_EVENT_KINDS
import com.inscopexlabs.gitana.bbranch.application.GuidedSetupTransitionSupport.unwrapOrThrow
import com.inscopexlabs.gitana.bbranch.domain.BranchState
import com.inscopexlabs.gitana.bbranch.domain.BranchTransitionContext
import com.inscopexlabs.gitana.bbranch.domain.DeliveryLifecycleState
import com.inscopexlabs.gitana.bbranch.domain.DeliveryTransitionContext
import com.inscopexlabs.gitana.bbranch.domain.TaskPhase
import com.inscopexlabs.gitana.bbranch.domain.TransitionActor
import com.inscopexlabs.gitana.bbranch.state.RepositoryState

/**
 * Handles guided-setup delivery progression, task completion, branch deletion, and fallback step logging.
 */
internal class GuidedSetupDeliveryTransitions(
    private val boundary: TaskTransitionBoundary,
) {
    suspend fun applyDeliveryAndCompletion(
        candidate: ProvisionedTaskRecord,
        isCommitted: Boolean,
        isArchiveVerified: Boolean,
        eventDetail: String,
        cursor: GuidedSetupTransitionCursor,
    ) {
        if (!isCommitted || cursor.phase.isTerminal) return
        val taskId = candidate.taskId
        val provisioned = candidate.provisioned
        val deliveryId = candidate.commitSha.takeIf { it.isNotBlank() }
            ?.let { "commit-${it.take(12)}" }
            ?: "delivery-$taskId"
        val snapshot = boundary.getSnapshot(taskId)
            ?: throw StaleRecordVersionException(taskId, cursor.version, null)

        var deliveryState: DeliveryLifecycleState
        if (snapshot.latestDelivery?.deliveryId == deliveryId) {
            deliveryState = snapshot.latestDelivery.state
        } else {
            val created = boundary.createDelivery(
                CreateDeliveryCommand(
                    taskId = taskId,
                    expectedRecordVersion = cursor.version,
                    deliveryId = deliveryId,
                    mode = candidate.attestation?.transport ?: candidate.selectedTransport ?: "single_branch",
                    target = provisioned.branch,
                    deliveryBaseSha = provisioned.baseCommitSha,
                    actor = TransitionActor.SYSTEM,
                    detail = eventDetail,
                ),
            ).unwrapOrThrow(taskId)
            cursor.version = created.recordVersion
            deliveryState = created.value.state
            cursor.mutated = true
        }

        if (deliveryState == DeliveryLifecycleState.NOT_STARTED) {
            deliveryState = transitionDelivery(
                taskId, deliveryId, DeliveryLifecycleState.NOT_STARTED, DeliveryLifecycleState.AUTHORIZED,
                TransitionActor.OPERATOR,
                DeliveryTransitionContext(
                    acceptedWorkExists = true,
                    dependenciesSatisfied = true,
                    reason = "Operator authorized delivery $deliveryId",
                ),
                null, eventDetail, cursor,
            )
        }

        if (cursor.phase == TaskPhase.COLLECTING) {
            val delivering = boundary.transitionPhase(
                TransitionPhaseCommand(
                    taskId = taskId,
                    expectedPhase = TaskPhase.COLLECTING,
                    expectedRecordVersion = cursor.version,
                    targetPhase = TaskPhase.DELIVERING,
                    actor = TransitionActor.OPERATOR,
                    context = PhaseTransitionEvidence(
                        acceptedWorkExists = true,
                        dependenciesSatisfied = true,
                        deliveryAuthorizationId = deliveryId,
                        reason = eventDetail,
                    ),
                    detail = eventDetail,
                ),
            ).unwrapOrThrow(taskId)
            cursor.version = delivering.recordVersion
            cursor.phase = delivering.value.phase
            cursor.mutated = true
        }

        val commitSha = candidate.commitSha.takeIf { it.isNotBlank() }
        if (deliveryState == DeliveryLifecycleState.AUTHORIZED) {
            deliveryState = transitionDelivery(
                taskId, deliveryId, DeliveryLifecycleState.AUTHORIZED, DeliveryLifecycleState.PUBLISHING,
                TransitionActor.SYSTEM,
                DeliveryTransitionContext(intentJournalled = true, reason = "Delivery commit intent journalled"),
                null, eventDetail, cursor,
            )
        }
        if (deliveryState == DeliveryLifecycleState.PUBLISHING) {
            deliveryState = transitionDelivery(
                taskId, deliveryId, DeliveryLifecycleState.PUBLISHING, DeliveryLifecycleState.PUBLISHED_UNVERIFIED,
                TransitionActor.SYSTEM,
                DeliveryTransitionContext(providerCallReturned = true, reason = "Commit call returned"),
                commitSha, eventDetail, cursor,
            )
        }
        if (deliveryState == DeliveryLifecycleState.PUBLISHED_UNVERIFIED) {
            transitionDelivery(
                taskId, deliveryId, DeliveryLifecycleState.PUBLISHED_UNVERIFIED, DeliveryLifecycleState.DELIVERED,
                TransitionActor.SYSTEM,
                DeliveryTransitionContext(
                    authoritativelyConfirmed = true,
                    reason = "Delivery commit confirmed on provider branch",
                ),
                commitSha, eventDetail, cursor,
            )
        }

        if (isArchiveVerified && cursor.phase == TaskPhase.DELIVERING) {
            val completed = boundary.transitionPhase(
                TransitionPhaseCommand(
                    taskId = taskId,
                    expectedPhase = TaskPhase.DELIVERING,
                    expectedRecordVersion = cursor.version,
                    targetPhase = TaskPhase.COMPLETE,
                    actor = TransitionActor.SYSTEM,
                    context = PhaseTransitionEvidence(
                        deliveryConfirmed = true,
                        deliveryRecordId = deliveryId,
                        reason = eventDetail.ifBlank { "Archive verified" },
                    ),
                    detail = eventDetail,
                ),
            ).unwrapOrThrow(taskId)
            cursor.version = completed.recordVersion
            cursor.phase = completed.value.phase
            cursor.mutated = true
        }
    }

    suspend fun applyBranchDeletionIfRequested(
        candidate: ProvisionedTaskRecord,
        eventDetail: String,
        cursor: GuidedSetupTransitionCursor,
    ) {
        if (candidate.taskState.repository != RepositoryState.BRANCH_DELETED) return
        val taskId = candidate.taskId
        val branch = boundary.getSnapshot(taskId)?.branch ?: return
        if (branch.state != BranchState.PRESENT) return
        val deleted = boundary.transitionBranch(
            TransitionBranchCommand(
                taskId = taskId,
                expectedRecordVersion = cursor.version,
                role = TaskLifecycleReader.DEFAULT_BRANCH_ROLE,
                repositorySlug = branch.repositorySlug,
                fullName = branch.fullName,
                baseSha = branch.baseSha,
                expectedState = BranchState.PRESENT,
                targetState = BranchState.DELETED,
                actor = TransitionActor.OPERATOR,
                evidence = BranchTransitionContext(
                    cleanupAuthorized = true,
                    absenceVerified = true,
                    reason = eventDetail.ifBlank { "Operator deleted verified task branch" },
                ),
                detail = eventDetail,
            ),
        ).unwrapOrThrow(taskId)
        cursor.version = deleted.recordVersion
        cursor.mutated = true
    }

    suspend fun recordFallbackStep(
        taskId: String,
        eventKind: String,
        eventDetail: String,
        version: Long,
    ): TaskPhaseSnapshot = boundary.recordStep(
        RecordStepCommand(
            taskId = taskId,
            expectedRecordVersion = version,
            eventKind = eventKind,
            summary = eventDetail.ifBlank { eventKind },
            detail = eventDetail,
            actor = if (eventKind in OPERATOR_EVENT_KINDS) TransitionActor.OPERATOR else TransitionActor.SYSTEM,
        ),
    ).unwrapOrThrow(taskId).value

    private suspend fun transitionDelivery(
        taskId: String,
        deliveryId: String,
        expectedState: DeliveryLifecycleState,
        targetState: DeliveryLifecycleState,
        actor: TransitionActor,
        evidence: DeliveryTransitionContext,
        commitSha: String?,
        detail: String,
        cursor: GuidedSetupTransitionCursor,
    ): DeliveryLifecycleState {
        val res = boundary.transitionDelivery(
            TransitionDeliveryCommand(
                taskId = taskId,
                expectedRecordVersion = cursor.version,
                deliveryId = deliveryId,
                expectedState = expectedState,
                targetState = targetState,
                actor = actor,
                evidence = evidence,
                commitSha = commitSha,
                detail = detail,
            ),
        ).unwrapOrThrow(taskId)
        cursor.version = res.recordVersion
        cursor.mutated = true
        return res.value.state
    }
}
