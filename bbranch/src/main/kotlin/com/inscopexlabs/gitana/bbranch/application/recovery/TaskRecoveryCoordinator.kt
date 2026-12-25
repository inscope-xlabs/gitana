package com.inscopexlabs.gitana.bbranch.application.recovery

import com.inscopexlabs.gitana.bbranch.application.RecordAttentionCommand
import com.inscopexlabs.gitana.bbranch.application.TaskLifecycleReader
import com.inscopexlabs.gitana.bbranch.application.TaskLifecycleSnapshot
import com.inscopexlabs.gitana.bbranch.application.TaskTransitionBoundary
import com.inscopexlabs.gitana.bbranch.application.TransitionBranchCommand
import com.inscopexlabs.gitana.bbranch.application.TransitionDeliveryCommand
import com.inscopexlabs.gitana.bbranch.application.TransitionOperationCommand
import com.inscopexlabs.gitana.bbranch.domain.BranchState
import com.inscopexlabs.gitana.bbranch.domain.BranchTransitionContext
import com.inscopexlabs.gitana.bbranch.domain.DeliveryLifecycleState
import com.inscopexlabs.gitana.bbranch.domain.DeliveryTransitionContext
import com.inscopexlabs.gitana.bbranch.domain.OperationState
import com.inscopexlabs.gitana.bbranch.domain.OperationTransitionContext
import com.inscopexlabs.gitana.bbranch.domain.TransitionActor
import com.inscopexlabs.gitana.bbranch.domain.TransitionError
import com.inscopexlabs.gitana.bbranch.domain.TransitionResult
import com.inscopexlabs.gitana.bbranch.provision.OperationDisposition

/**
 * Coordinates startup/manual recovery and operator resolution across all eligible tasks,
 * routing every lifecycle mutation strictly through [TaskTransitionBoundary] (P4.1, PR-7,
 * STA-1, STA-2, RCV-1..5, DEL-2).
 *
 * Holds zero direct DAO references.
 */
class TaskRecoveryCoordinator(
    private val boundary: TaskTransitionBoundary,
    private val reconciler: OperationReconciler,
) {

    /**
     * Runs recovery across all non-terminal tasks and all terminal tasks that still have
     * unfinished (`STARTED` or `OUTCOME_UNKNOWN`) operations (RCV-3).
     *
     * 1. Converts every `STARTED` operation to `OUTCOME_UNKNOWN` with disposition `RESTART`
     *    (`PLANNED` operations are untouched per spec §8.2 — they were never sent).
     * 2. Reconciles every `OUTCOME_UNKNOWN` operation for which [targetResolver] provides a
     *    [ReconciliationTarget] using [reconciler], applying the observation strictly through
     *    [boundary].
     */
    suspend fun reconcileOnStart(
        targetResolver: suspend (TaskLifecycleSnapshot, String) -> ReconciliationTarget?,
        branchRole: String = TaskLifecycleReader.DEFAULT_BRANCH_ROLE,
        taskIdFilter: Set<String>? = null,
    ): RecoveryRunReport {
        val eligible = boundary.listTasksForRecovery(branchRole).let { tasks ->
            if (taskIdFilter == null) tasks else tasks.filter { it.taskId in taskIdFilter }
        }
        var totalStartedToUnknown = 0
        val reports = mutableListOf<TaskRecoveryReport>()

        for (initialSnapshot in eligible) {
            var snapshot = initialSnapshot
            val transitionedFromStarted = mutableListOf<String>()
            val observations = mutableListOf<ReconciliationObservation>()
            val attentionCodes = mutableListOf<String>()

            // Step 1: Restart protocol (PR-7, spec §8.2) — STARTED -> OUTCOME_UNKNOWN.
            // PLANNED operations were never transmitted and remain PLANNED.
            val startedOps = snapshot.operations.filter { it.state == OperationState.STARTED }
            for (op in startedOps) {
                val res = boundary.transitionOperation(
                    TransitionOperationCommand(
                        taskId = snapshot.taskId,
                        expectedRecordVersion = snapshot.recordVersion,
                        operationId = op.operationId,
                        expectedState = OperationState.STARTED,
                        targetState = OperationState.OUTCOME_UNKNOWN,
                        actor = TransitionActor.SYSTEM,
                        evidence = OperationTransitionContext(
                            restartOrUnconfirmable = true,
                            reason = "Process restarted while operation was STARTED (PR-7)",
                        ),
                        disposition = OperationDisposition.RESTART,
                        detail = "Restarted before terminal outcome recorded",
                    ),
                )
                if (res is TransitionResult.Applied) {
                    transitionedFromStarted += op.operationId
                    totalStartedToUnknown++
                    snapshot = boundary.getSnapshot(snapshot.taskId, branchRole) ?: break
                }
            }

            // Step 2: Reconcile each OUTCOME_UNKNOWN operation against the provider (STA-2, RCV-1..4).
            val unknownOps = snapshot.operations.filter { it.state == OperationState.OUTCOME_UNKNOWN }
            for (op in unknownOps) {
                val target = targetResolver(snapshot, op.operationId) ?: continue
                val obs = reconciler.reconcile(target)
                observations += obs
                applyObservation(snapshot, target, obs, attentionCodes)
                snapshot = boundary.getSnapshot(snapshot.taskId, branchRole) ?: break
            }

            reports += TaskRecoveryReport(
                taskId = initialSnapshot.taskId,
                phase = snapshot.phase,
                transitionedFromStarted = transitionedFromStarted,
                observations = observations,
                attentionCodes = attentionCodes,
            )
        }

        return RecoveryRunReport(
            startedToUnknownCount = totalStartedToUnknown,
            taskReports = reports,
        )
    }

    /**
     * Records an explicit operator resolution for an `OUTCOME_UNKNOWN` operation, capturing
     * operator identity, reason, and observed basis (RCV-5).
     */
    suspend fun resolveByOperator(
        request: OperatorResolutionRequest,
    ): TransitionResult<TaskLifecycleSnapshot> {
        if (request.operatorSubject.isBlank()) {
            return TransitionResult.Rejected(TransitionError.InvalidInput("Operator identity is required (RCV-5)."))
        }
        if (request.reason.isBlank()) {
            return TransitionResult.Rejected(TransitionError.InvalidInput("Resolution reason is required (RCV-5)."))
        }
        if (request.observationBasis.isBlank()) {
            return TransitionResult.Rejected(TransitionError.InvalidInput("Observation basis is required (RCV-5)."))
        }
        val branchRole = request.branchRole ?: TaskLifecycleReader.DEFAULT_BRANCH_ROLE
        val current = boundary.getSnapshot(request.taskId, branchRole)
            ?: return TransitionResult.Rejected(TransitionError.TaskNotFound(request.taskId))
        val targetOp = current.operations.firstOrNull { it.operationId == request.operationId }
            ?: return TransitionResult.Rejected(
                TransitionError.InvalidInput("Operation ${request.operationId} not found on task ${request.taskId}."),
            )

        val targetState = when (request.decision) {
            OperatorResolutionDecision.MARK_SUCCEEDED -> OperationState.SUCCEEDED
            OperatorResolutionDecision.MARK_FAILED -> OperationState.FAILED
            OperatorResolutionDecision.ABANDON -> OperationState.ABANDONED
        }
        val auditDetail = "operator=${request.operatorSubject}; reason=${request.reason}; basis=${request.observationBasis}"

        val opRes = boundary.transitionOperation(
            TransitionOperationCommand(
                taskId = request.taskId,
                expectedRecordVersion = request.expectedRecordVersion,
                operationId = request.operationId,
                expectedState = targetOp.state,
                targetState = targetState,
                actor = TransitionActor.OPERATOR,
                evidence = OperationTransitionContext(
                    operatorResolved = true,
                    reason = request.reason,
                ),
                disposition = OperationDisposition.OPERATOR_RESOLVED,
                detail = auditDetail,
            ),
        )
        var version = when (opRes) {
            is TransitionResult.Applied -> opRes.value.recordVersion
            is TransitionResult.Rejected -> return opRes
        }

        val desiredBranchState = request.targetBranchState
        val branch = current.branch
        if (desiredBranchState != null && branch != null && branch.state != desiredBranchState) {
            val branchRes = boundary.transitionBranch(
                TransitionBranchCommand(
                    taskId = request.taskId,
                    expectedRecordVersion = version,
                    role = branchRole,
                    repositorySlug = branch.repositorySlug,
                    fullName = branch.fullName,
                    baseSha = branch.baseSha,
                    expectedState = branch.state,
                    targetState = desiredBranchState,
                    actor = TransitionActor.OPERATOR,
                    evidence = BranchTransitionContext(
                        readBackVerified = desiredBranchState == BranchState.PRESENT,
                        adoptionVerifiedRcv2 = desiredBranchState == BranchState.PRESENT,
                        cleanupAuthorized = desiredBranchState == BranchState.DELETED,
                        absenceVerified = desiredBranchState == BranchState.DELETED,
                        reconciliationExplained = true,
                        operatorResolved = true,
                        reason = auditDetail,
                    ),
                    detail = auditDetail,
                ),
            )
            if (branchRes is TransitionResult.Applied) {
                version = branchRes.value.recordVersion
            }
        }

        val updated = boundary.getSnapshot(request.taskId, branchRole)
            ?: return TransitionResult.Rejected(TransitionError.TaskNotFound(request.taskId))
        return TransitionResult.Applied(updated)
    }

    private suspend fun applyObservation(
        initialSnapshot: TaskLifecycleSnapshot,
        target: ReconciliationTarget,
        obs: ReconciliationObservation,
        attentionCodes: MutableList<String>,
    ) {
        var version = initialSnapshot.recordVersion
        val branchRole = target.branchRole ?: TaskLifecycleReader.DEFAULT_BRANCH_ROLE
        val branchSnap = boundary.getSnapshot(initialSnapshot.taskId, branchRole)?.branch

        when (obs.status) {
            ReconciliationStatus.ADOPTED -> {
                val opRes = boundary.transitionOperation(
                    TransitionOperationCommand(
                        taskId = initialSnapshot.taskId,
                        expectedRecordVersion = version,
                        operationId = obs.operationId,
                        expectedState = OperationState.OUTCOME_UNKNOWN,
                        targetState = OperationState.SUCCEEDED,
                        actor = TransitionActor.SYSTEM,
                        evidence = OperationTransitionContext(
                            reconciledWithProvider = true,
                            effectConfirmed = true,
                            reason = obs.summary,
                        ),
                        disposition = OperationDisposition.ADOPTED,
                        detail = obs.detail,
                    ),
                )
                if (opRes is TransitionResult.Applied) {
                    version = opRes.value.recordVersion
                }

                // Update branch state where safe and verified.
                if (target is ReconciliationTarget.CreateBranch) {
                    val fromState = branchSnap?.state ?: BranchState.ABSENT
                    if (fromState == BranchState.ABSENT || fromState == BranchState.UNKNOWN || fromState == BranchState.MISMATCH) {
                        val bRes = boundary.transitionBranch(
                            TransitionBranchCommand(
                                taskId = initialSnapshot.taskId,
                                expectedRecordVersion = version,
                                role = branchRole,
                                repositorySlug = target.repository.fullName,
                                fullName = target.branch,
                                baseSha = target.baseSha,
                                expectedState = fromState,
                                targetState = BranchState.PRESENT,
                                actor = TransitionActor.SYSTEM,
                                evidence = BranchTransitionContext(
                                    readBackVerified = true,
                                    adoptionVerifiedRcv2 = true,
                                    reconciliationExplained = true,
                                    observedHead = obs.observedHeadSha,
                                    reason = obs.summary,
                                ),
                                detail = obs.detail,
                            ),
                        )
                        if (bRes is TransitionResult.Applied) version = bRes.value.recordVersion
                    }
                } else if (target is ReconciliationTarget.DeleteBranch && branchSnap != null) {
                    val fromState = branchSnap.state
                    if (fromState == BranchState.UNKNOWN || fromState == BranchState.MISMATCH) {
                        val bRes = boundary.transitionBranch(
                            TransitionBranchCommand(
                                taskId = initialSnapshot.taskId,
                                expectedRecordVersion = version,
                                role = branchRole,
                                repositorySlug = target.repository.fullName,
                                fullName = target.branch,
                                baseSha = branchSnap.baseSha,
                                expectedState = fromState,
                                targetState = BranchState.DELETED,
                                actor = TransitionActor.SYSTEM,
                                evidence = BranchTransitionContext(
                                    cleanupAuthorized = true,
                                    absenceVerified = true,
                                    reconciliationExplained = true,
                                    reason = obs.summary,
                                ),
                                detail = obs.detail,
                            ),
                        )
                        if (bRes is TransitionResult.Applied) version = bRes.value.recordVersion
                    }
                } else if (target is ReconciliationTarget.OpenPullRequest) {
                    val delivery = initialSnapshot.latestDelivery?.takeIf { it.deliveryId == target.deliveryId }
                    if (delivery != null && delivery.state == DeliveryLifecycleState.PUBLISHED_UNVERIFIED) {
                        boundary.transitionDelivery(
                            TransitionDeliveryCommand(
                                taskId = initialSnapshot.taskId,
                                expectedRecordVersion = version,
                                deliveryId = target.deliveryId,
                                expectedState = DeliveryLifecycleState.PUBLISHED_UNVERIFIED,
                                targetState = DeliveryLifecycleState.DELIVERED,
                                actor = TransitionActor.SYSTEM,
                                evidence = DeliveryTransitionContext(
                                    authoritativelyConfirmed = true,
                                    reason = obs.summary,
                                ),
                                commitSha = obs.observedHeadSha ?: delivery.commitSha,
                                pullRequestNumber = obs.observedPrNumber ?: delivery.pullRequestNumber,
                                detail = obs.detail,
                            ),
                        )
                    }
                }
            }

            ReconciliationStatus.CONFIRMED_ABSENT, ReconciliationStatus.CONFIRMED_FAILED -> {
                val opRes = boundary.transitionOperation(
                    TransitionOperationCommand(
                        taskId = initialSnapshot.taskId,
                        expectedRecordVersion = version,
                        operationId = obs.operationId,
                        expectedState = OperationState.OUTCOME_UNKNOWN,
                        targetState = OperationState.FAILED,
                        actor = TransitionActor.SYSTEM,
                        evidence = OperationTransitionContext(
                            reconciledWithProvider = true,
                            confirmedFailure = true,
                            reason = obs.summary,
                        ),
                        disposition = OperationDisposition.OBSERVED,
                        detail = "${obs.detail} [next=${obs.nextStep.name}]",
                    ),
                )
                if (opRes is TransitionResult.Applied) {
                    version = opRes.value.recordVersion
                }
                if (target is ReconciliationTarget.OpenPullRequest) {
                    val delivery = initialSnapshot.latestDelivery?.takeIf { it.deliveryId == target.deliveryId }
                    if (delivery != null &&
                        (delivery.state == DeliveryLifecycleState.PUBLISHED_UNVERIFIED || delivery.state == DeliveryLifecycleState.PUBLISHING)
                    ) {
                        boundary.transitionDelivery(
                            TransitionDeliveryCommand(
                                taskId = initialSnapshot.taskId,
                                expectedRecordVersion = version,
                                deliveryId = target.deliveryId,
                                expectedState = delivery.state,
                                targetState = DeliveryLifecycleState.FAILED,
                                actor = TransitionActor.SYSTEM,
                                evidence = DeliveryTransitionContext(reason = obs.summary),
                                detail = obs.detail,
                            ),
                        )
                    }
                }
            }

            ReconciliationStatus.MISMATCH -> {
                if (branchSnap != null && branchSnap.state != BranchState.MISMATCH) {
                    val bRes = boundary.transitionBranch(
                        TransitionBranchCommand(
                            taskId = initialSnapshot.taskId,
                            expectedRecordVersion = version,
                            role = branchRole,
                            repositorySlug = target.repository.fullName,
                            fullName = branchSnap.fullName,
                            baseSha = branchSnap.baseSha,
                            expectedState = branchSnap.state,
                            targetState = BranchState.MISMATCH,
                            actor = TransitionActor.SYSTEM,
                            evidence = BranchTransitionContext(
                                observedHead = obs.observedHeadSha,
                                reason = obs.summary,
                            ),
                            detail = obs.detail,
                        ),
                    )
                    if (bRes is TransitionResult.Applied) version = bRes.value.recordVersion
                }
                attentionCodes += ATTENTION_MISMATCH
                boundary.recordAttention(
                    RecordAttentionCommand(
                        taskId = initialSnapshot.taskId,
                        expectedRecordVersion = version,
                        code = ATTENTION_MISMATCH,
                        message = "${obs.summary}: ${obs.detail} [next=${obs.nextStep.name}]",
                        actor = TransitionActor.SYSTEM,
                    ),
                )
            }

            ReconciliationStatus.LOST_WORK -> {
                if (branchSnap != null && branchSnap.state != BranchState.UNKNOWN && branchSnap.state != BranchState.MISMATCH) {
                    val bRes = boundary.transitionBranch(
                        TransitionBranchCommand(
                            taskId = initialSnapshot.taskId,
                            expectedRecordVersion = version,
                            role = branchRole,
                            repositorySlug = target.repository.fullName,
                            fullName = branchSnap.fullName,
                            baseSha = branchSnap.baseSha,
                            expectedState = branchSnap.state,
                            targetState = BranchState.UNKNOWN,
                            actor = TransitionActor.SYSTEM,
                            evidence = BranchTransitionContext(reason = obs.summary),
                            detail = obs.detail,
                        ),
                    )
                    if (bRes is TransitionResult.Applied) version = bRes.value.recordVersion
                }
                attentionCodes += ATTENTION_LOST_WORK
                boundary.recordAttention(
                    RecordAttentionCommand(
                        taskId = initialSnapshot.taskId,
                        expectedRecordVersion = version,
                        code = ATTENTION_LOST_WORK,
                        message = "${obs.summary}: ${obs.detail} [next=${obs.nextStep.name}]",
                        actor = TransitionActor.SYSTEM,
                    ),
                )
            }

            ReconciliationStatus.CANNOT_DETERMINE -> {
                attentionCodes += ATTENTION_UNRESOLVED
                boundary.recordAttention(
                    RecordAttentionCommand(
                        taskId = initialSnapshot.taskId,
                        expectedRecordVersion = version,
                        code = ATTENTION_UNRESOLVED,
                        message = "${obs.summary}: ${obs.detail} [next=${obs.nextStep.name}]",
                        actor = TransitionActor.SYSTEM,
                    ),
                )
            }
        }
    }

    companion object {
        const val ATTENTION_MISMATCH: String = "RECONCILIATION_MISMATCH"
        const val ATTENTION_LOST_WORK: String = "BRANCH_LOST_UNCOLLECTED_WORK"
        const val ATTENTION_UNRESOLVED: String = "RECONCILIATION_UNRESOLVED"
    }
}
