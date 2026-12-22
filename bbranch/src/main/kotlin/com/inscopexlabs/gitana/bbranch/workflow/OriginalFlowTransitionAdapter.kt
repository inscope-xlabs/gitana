package com.inscopexlabs.gitana.bbranch.workflow

import com.inscopexlabs.gitana.bbranch.application.CreateDeliveryCommand
import com.inscopexlabs.gitana.bbranch.application.CreateTaskCommand
import com.inscopexlabs.gitana.bbranch.application.PhaseTransitionEvidence
import com.inscopexlabs.gitana.bbranch.application.RecordAttentionCommand
import com.inscopexlabs.gitana.bbranch.application.RecordOperationCommand
import com.inscopexlabs.gitana.bbranch.application.TaskLifecycleReader
import com.inscopexlabs.gitana.bbranch.application.TaskTransitionBoundary
import com.inscopexlabs.gitana.bbranch.application.TransitionBranchCommand
import com.inscopexlabs.gitana.bbranch.application.TransitionDeliveryCommand
import com.inscopexlabs.gitana.bbranch.application.TransitionOperationCommand
import com.inscopexlabs.gitana.bbranch.application.TransitionOutcome
import com.inscopexlabs.gitana.bbranch.application.TransitionPhaseCommand
import com.inscopexlabs.gitana.bbranch.domain.BranchState
import com.inscopexlabs.gitana.bbranch.domain.BranchTransitionContext
import com.inscopexlabs.gitana.bbranch.domain.DeliveryLifecycleState
import com.inscopexlabs.gitana.bbranch.domain.DeliveryTransitionContext
import com.inscopexlabs.gitana.bbranch.domain.OperationState
import com.inscopexlabs.gitana.bbranch.domain.OperationTransitionContext
import com.inscopexlabs.gitana.bbranch.domain.TaskPhase
import com.inscopexlabs.gitana.bbranch.domain.TaskProfile
import com.inscopexlabs.gitana.bbranch.domain.TransitionActor
import com.inscopexlabs.gitana.bbranch.domain.TransitionResult
import com.inscopexlabs.gitana.bbranch.model.BuildBranchFailure
import com.inscopexlabs.gitana.bbranch.model.BuildBranchTask
import com.inscopexlabs.gitana.bbranch.model.DiscoveredOutput
import com.inscopexlabs.gitana.bbranch.model.RepositoryRef
import com.inscopexlabs.gitana.bbranch.model.StoredArtifact
import com.inscopexlabs.gitana.bbranch.provision.OperationDisposition
import com.inscopexlabs.gitana.bbranch.provision.OperationType

/**
 * Coordinates the original single-branch workflow's lifecycle writes through
 * [TaskTransitionBoundary] (P3.2, PR-3, PR-6..8, LIF-1..6, T-1..T-2).
 *
 * Keeps [BuildBranchCoordinator] focused on provider orchestration while guaranteeing that
 * every tracked task's phase, branch, delivery, and operation transitions validate against
 * the authoritative boundary and never bypass optimistic concurrency or secret redaction.
 */
internal class OriginalFlowTransitionAdapter(
    private val boundary: TaskTransitionBoundary,
    private val operatorSubject: String = DEFAULT_OPERATOR_SUBJECT,
) {

    /**
     * Registers a new single-branch task in [TaskPhase.DRAFT] and records its provisioning
     * operation as [OperationState.STARTED] (with durable intent already recorded in the journal).
     */
    suspend fun beginCreateTask(
        taskId: String,
        repository: RepositoryRef,
        title: String,
        baseSha: String,
        operationId: String,
        correlationId: String,
    ) {
        val created = requireApplied(
            operation = "createTask",
            correlationId = correlationId,
            result = boundary.createTask(
                CreateTaskCommand(
                    taskId = taskId,
                    profile = TaskProfile.SINGLE_BRANCH,
                    title = title,
                    repositorySlug = repository.fullName,
                    baseSha = baseSha,
                    actor = TransitionActor.OPERATOR,
                    creatorSubject = operatorSubject,
                ),
            ),
        )
        requireApplied(
            operation = "createTask",
            correlationId = correlationId,
            result = boundary.recordOperation(
                RecordOperationCommand(
                    taskId = taskId,
                    expectedRecordVersion = created.recordVersion,
                    operationId = operationId,
                    operationType = OperationType.CREATE_BRANCH.name,
                    initialState = OperationState.STARTED,
                    intentRecorded = true,
                    actor = TransitionActor.SYSTEM,
                    detail = "Provisioning branch for ${repository.fullName}",
                ),
            ),
        )
    }

    /**
     * Completes task creation after the branch and required files have been read back:
     * operation `STARTED -> SUCCEEDED (observed)`, branch `ABSENT -> PRESENT`,
     * phase `DRAFT -> FROZEN -> ACTIVE`.
     */
    suspend fun completeCreateTask(
        taskId: String,
        repository: RepositoryRef,
        branch: String,
        baseSha: String,
        contractDigest: String,
        operationId: String,
        correlationId: String,
    ) {
        val snapshot = boundary.getSnapshot(taskId) ?: return
        var version = snapshot.recordVersion
        val op = snapshot.operations.firstOrNull { it.operationId == operationId }
        if (op != null && op.state == OperationState.STARTED) {
            version = requireApplied(
                operation = "createTask",
                correlationId = correlationId,
                result = boundary.transitionOperation(
                    TransitionOperationCommand(
                        taskId = taskId,
                        expectedRecordVersion = version,
                        operationId = operationId,
                        expectedState = OperationState.STARTED,
                        targetState = OperationState.SUCCEEDED,
                        actor = TransitionActor.SYSTEM,
                        evidence = OperationTransitionContext(effectConfirmed = true),
                        disposition = OperationDisposition.OBSERVED,
                        detail = "Branch $branch created and task files read back",
                    ),
                ),
            ).recordVersion
        }
        val branchState = snapshot.branch?.state ?: BranchState.ABSENT
        if (branchState == BranchState.ABSENT) {
            version = requireApplied(
                operation = "createTask",
                correlationId = correlationId,
                result = boundary.transitionBranch(
                    TransitionBranchCommand(
                        taskId = taskId,
                        expectedRecordVersion = version,
                        role = TaskLifecycleReader.DEFAULT_BRANCH_ROLE,
                        repositorySlug = repository.fullName,
                        fullName = branch,
                        baseSha = baseSha,
                        expectedState = BranchState.ABSENT,
                        targetState = BranchState.PRESENT,
                        actor = TransitionActor.SYSTEM,
                        evidence = BranchTransitionContext(
                            readBackVerified = true,
                            adoptionVerifiedRcv2 = true,
                            observedHead = baseSha,
                        ),
                    ),
                ),
            ).recordVersion
        }
        version = requireApplied(
            operation = "createTask",
            correlationId = correlationId,
            result = boundary.transitionPhase(
                TransitionPhaseCommand(
                    taskId = taskId,
                    expectedPhase = TaskPhase.DRAFT,
                    expectedRecordVersion = version,
                    targetPhase = TaskPhase.FROZEN,
                    actor = TransitionActor.OPERATOR,
                    context = PhaseTransitionEvidence(
                        contractValidated = true,
                        contractRevision = 1,
                        contractDigest = contractDigest,
                        operatorSubject = operatorSubject,
                    ),
                ),
            ),
        ).recordVersion
        requireApplied(
            operation = "createTask",
            correlationId = correlationId,
            result = boundary.transitionPhase(
                TransitionPhaseCommand(
                    taskId = taskId,
                    expectedPhase = TaskPhase.FROZEN,
                    expectedRecordVersion = version,
                    targetPhase = TaskPhase.ACTIVE,
                    actor = TransitionActor.SYSTEM,
                    context = PhaseTransitionEvidence(
                        workspaceVerified = true,
                        provisioningOperationIds = listOf(operationId),
                        branchHeadSha = baseSha,
                    ),
                ),
            ),
        )
    }

    /**
     * Records a provisioning failure without advancing the task phase (LIF-4, PR-7, STA-1).
     */
    suspend fun recordCreateTaskFailure(
        taskId: String,
        operationId: String,
        reason: String,
    ) {
        val snapshot = boundary.getSnapshot(taskId) ?: return
        var version = snapshot.recordVersion
        val op = snapshot.operations.firstOrNull { it.operationId == operationId }
        if (op != null && op.state == OperationState.STARTED) {
            val outcome = boundary.transitionOperation(
                TransitionOperationCommand(
                    taskId = taskId,
                    expectedRecordVersion = version,
                    operationId = operationId,
                    expectedState = OperationState.STARTED,
                    targetState = OperationState.OUTCOME_UNKNOWN,
                    actor = TransitionActor.SYSTEM,
                    evidence = OperationTransitionContext(
                        restartOrUnconfirmable = true,
                        reason = reason,
                    ),
                    disposition = OperationDisposition.RESTART,
                    detail = reason,
                ),
            )
            if (outcome is TransitionResult.Applied) {
                version = outcome.value.recordVersion
            }
        }
        boundary.recordAttention(
            RecordAttentionCommand(
                taskId = taskId,
                expectedRecordVersion = version,
                code = "CREATE_TASK_FAILED",
                message = reason,
                actor = TransitionActor.SYSTEM,
            ),
        )
    }

    /**
     * Advances a tracked task from [TaskPhase.ACTIVE] to [TaskPhase.COLLECTING] when outputs are
     * discovered. Empty discovery stays in [TaskPhase.ACTIVE] without creating an attempt (P0.2 §6.1).
     */
    suspend fun onOutputsDiscovered(
        task: BuildBranchTask,
        accepted: List<DiscoveredOutput>,
        correlationId: String,
    ) {
        if (accepted.isEmpty()) return
        val snapshot = boundary.getSnapshot(task.taskId) ?: return
        if (snapshot.phase != TaskPhase.ACTIVE) return
        val submissionId = "sub-" + accepted.joinToString("|") { it.sha.ifBlank { it.path } }.hashCode().toUInt().toString(16)
        requireApplied(
            operation = "discoverOutputs",
            correlationId = correlationId,
            result = boundary.transitionPhase(
                TransitionPhaseCommand(
                    taskId = task.taskId,
                    expectedPhase = TaskPhase.ACTIVE,
                    expectedRecordVersion = snapshot.recordVersion,
                    targetPhase = TaskPhase.COLLECTING,
                    actor = TransitionActor.SYSTEM,
                    context = PhaseTransitionEvidence(submissionId = submissionId),
                ),
            ),
        )
    }

    /**
     * Records verified local output archiving and delivery completion through the boundary:
     * ensures `COLLECTING`, drives the delivery record to `DELIVERED`, and advances
     * `COLLECTING -> DELIVERING -> COMPLETE` (T-1, LIF-3).
     */
    suspend fun onOutputCollected(
        task: BuildBranchTask,
        artifact: StoredArtifact,
        correlationId: String,
    ) {
        val snapshot = boundary.getSnapshot(task.taskId) ?: return
        if (snapshot.phase.isTerminal) return
        var version = snapshot.recordVersion
        var phase = snapshot.phase

        if (phase == TaskPhase.ACTIVE) {
            val submissionId = "sub-${artifact.sha256.take(12)}"
            val outcome = requireApplied(
                operation = "collectOutput",
                correlationId = correlationId,
                result = boundary.transitionPhase(
                    TransitionPhaseCommand(
                        taskId = task.taskId,
                        expectedPhase = TaskPhase.ACTIVE,
                        expectedRecordVersion = version,
                        targetPhase = TaskPhase.COLLECTING,
                        actor = TransitionActor.SYSTEM,
                        context = PhaseTransitionEvidence(submissionId = submissionId),
                    ),
                ),
            )
            version = outcome.recordVersion
            phase = outcome.value.phase
        }

        val deliveryId = snapshot.latestDelivery?.deliveryId ?: "del-${task.taskId}"
        var deliveryState = snapshot.latestDelivery?.state
        if (deliveryState == null) {
            val created = requireApplied(
                operation = "collectOutput",
                correlationId = correlationId,
                result = boundary.createDelivery(
                    CreateDeliveryCommand(
                        taskId = task.taskId,
                        expectedRecordVersion = version,
                        deliveryId = deliveryId,
                        mode = DELIVERY_MODE_OUTPUTS_ONLY,
                        target = artifact.fileName,
                        deliveryBaseSha = task.baseCommitSha,
                        actor = TransitionActor.SYSTEM,
                    ),
                ),
            )
            version = created.recordVersion
            deliveryState = created.value.state
        }

        if (deliveryState == DeliveryLifecycleState.NOT_STARTED) {
            val auth = requireApplied(
                operation = "collectOutput",
                correlationId = correlationId,
                result = boundary.transitionDelivery(
                    TransitionDeliveryCommand(
                        taskId = task.taskId,
                        expectedRecordVersion = version,
                        deliveryId = deliveryId,
                        expectedState = DeliveryLifecycleState.NOT_STARTED,
                        targetState = DeliveryLifecycleState.AUTHORIZED,
                        actor = TransitionActor.OPERATOR,
                        evidence = DeliveryTransitionContext(
                            acceptedWorkExists = true,
                            dependenciesSatisfied = true,
                        ),
                    ),
                ),
            )
            version = auth.recordVersion
            deliveryState = auth.value.state
        }

        if (phase == TaskPhase.COLLECTING) {
            val delivering = requireApplied(
                operation = "collectOutput",
                correlationId = correlationId,
                result = boundary.transitionPhase(
                    TransitionPhaseCommand(
                        taskId = task.taskId,
                        expectedPhase = TaskPhase.COLLECTING,
                        expectedRecordVersion = version,
                        targetPhase = TaskPhase.DELIVERING,
                        actor = TransitionActor.OPERATOR,
                        context = PhaseTransitionEvidence(
                            acceptedWorkExists = true,
                            dependenciesSatisfied = true,
                            deliveryAuthorizationId = "auth-local-${task.taskId}",
                        ),
                    ),
                ),
            )
            version = delivering.recordVersion
            phase = delivering.value.phase
        }

        if (deliveryState == DeliveryLifecycleState.AUTHORIZED) {
            val publishing = requireApplied(
                operation = "collectOutput",
                correlationId = correlationId,
                result = boundary.transitionDelivery(
                    TransitionDeliveryCommand(
                        taskId = task.taskId,
                        expectedRecordVersion = version,
                        deliveryId = deliveryId,
                        expectedState = DeliveryLifecycleState.AUTHORIZED,
                        targetState = DeliveryLifecycleState.PUBLISHING,
                        actor = TransitionActor.SYSTEM,
                        evidence = DeliveryTransitionContext(intentJournalled = true),
                    ),
                ),
            )
            version = publishing.recordVersion
            deliveryState = publishing.value.state
        }

        if (deliveryState == DeliveryLifecycleState.PUBLISHING) {
            val unverified = requireApplied(
                operation = "collectOutput",
                correlationId = correlationId,
                result = boundary.transitionDelivery(
                    TransitionDeliveryCommand(
                        taskId = task.taskId,
                        expectedRecordVersion = version,
                        deliveryId = deliveryId,
                        expectedState = DeliveryLifecycleState.PUBLISHING,
                        targetState = DeliveryLifecycleState.PUBLISHED_UNVERIFIED,
                        actor = TransitionActor.SYSTEM,
                        evidence = DeliveryTransitionContext(providerCallReturned = true),
                    ),
                ),
            )
            version = unverified.recordVersion
            deliveryState = unverified.value.state
        }

        if (deliveryState == DeliveryLifecycleState.PUBLISHED_UNVERIFIED) {
            val delivered = requireApplied(
                operation = "collectOutput",
                correlationId = correlationId,
                result = boundary.transitionDelivery(
                    TransitionDeliveryCommand(
                        taskId = task.taskId,
                        expectedRecordVersion = version,
                        deliveryId = deliveryId,
                        expectedState = DeliveryLifecycleState.PUBLISHED_UNVERIFIED,
                        targetState = DeliveryLifecycleState.DELIVERED,
                        actor = TransitionActor.SYSTEM,
                        evidence = DeliveryTransitionContext(authoritativelyConfirmed = true),
                        detail = "Archived ${artifact.fileName} (${artifact.sizeBytes} bytes, sha256=${artifact.sha256.take(12)})",
                    ),
                ),
            )
            version = delivered.recordVersion
            deliveryState = delivered.value.state
        }

        if (phase == TaskPhase.DELIVERING && deliveryState == DeliveryLifecycleState.DELIVERED) {
            requireApplied(
                operation = "collectOutput",
                correlationId = correlationId,
                result = boundary.transitionPhase(
                    TransitionPhaseCommand(
                        taskId = task.taskId,
                        expectedPhase = TaskPhase.DELIVERING,
                        expectedRecordVersion = version,
                        targetPhase = TaskPhase.COMPLETE,
                        actor = TransitionActor.SYSTEM,
                        context = PhaseTransitionEvidence(
                            deliveryConfirmed = true,
                            deliveryRecordId = deliveryId,
                        ),
                    ),
                ),
            )
        }
    }

    /**
     * Records verified branch deletion independently of `COMPLETE` (LIF-3).
     */
    suspend fun onBranchDeleted(task: BuildBranchTask, correlationId: String) {
        val snapshot = boundary.getSnapshot(task.taskId) ?: return
        val currentBranch = snapshot.branch ?: return
        if (currentBranch.state == BranchState.DELETED) return
        val (actor, evidence) = when (currentBranch.state) {
            BranchState.PRESENT -> TransitionActor.OPERATOR to BranchTransitionContext(
                cleanupAuthorized = true,
                absenceVerified = true,
            )
            BranchState.MISMATCH, BranchState.UNKNOWN -> TransitionActor.SYSTEM to BranchTransitionContext(
                reconciliationExplained = true,
                absenceVerified = true,
            )
            BranchState.ABSENT, BranchState.DELETED -> return
        }
        requireApplied(
            operation = "deleteTaskBranch",
            correlationId = correlationId,
            result = boundary.transitionBranch(
                TransitionBranchCommand(
                    taskId = task.taskId,
                    expectedRecordVersion = snapshot.recordVersion,
                    role = currentBranch.role,
                    repositorySlug = currentBranch.repositorySlug,
                    fullName = currentBranch.fullName,
                    baseSha = currentBranch.baseSha,
                    expectedState = currentBranch.state,
                    targetState = BranchState.DELETED,
                    actor = actor,
                    evidence = evidence,
                ),
            ),
        )
    }

    /**
     * Records a failed branch cleanup attempt without changing phase or branch state (LIF-4).
     */
    suspend fun onBranchDeleteFailed(task: BuildBranchTask, reason: String) {
        val snapshot = boundary.getSnapshot(task.taskId) ?: return
        boundary.recordAttention(
            RecordAttentionCommand(
                taskId = task.taskId,
                expectedRecordVersion = snapshot.recordVersion,
                code = "BRANCH_DELETE_FAILED",
                message = reason,
                actor = TransitionActor.SYSTEM,
            ),
        )
    }

    /**
     * Records a missing branch observed during restart reconciliation (P0.2 §3, LIF-4).
     */
    suspend fun onReconcileMissingBranch(task: BuildBranchTask, delivered: Boolean, correlationId: String) {
        if (delivered) {
            onBranchDeleted(task, correlationId)
            return
        }
        val snapshot = boundary.getSnapshot(task.taskId) ?: return
        var version = snapshot.recordVersion
        val branch = snapshot.branch
        if (branch != null && branch.state != BranchState.MISMATCH && branch.state != BranchState.UNKNOWN) {
            val moved = boundary.transitionBranch(
                TransitionBranchCommand(
                    taskId = task.taskId,
                    expectedRecordVersion = version,
                    role = branch.role,
                    repositorySlug = branch.repositorySlug,
                    fullName = branch.fullName,
                    baseSha = branch.baseSha,
                    expectedState = branch.state,
                    targetState = BranchState.MISMATCH,
                    actor = TransitionActor.SYSTEM,
                    evidence = BranchTransitionContext(reason = "Task branch disappeared before output was collected."),
                ),
            )
            if (moved is TransitionResult.Applied) {
                version = moved.value.recordVersion
            }
        }
        boundary.recordAttention(
            RecordAttentionCommand(
                taskId = task.taskId,
                expectedRecordVersion = version,
                code = "BRANCH_MISSING",
                message = "The task branch does not exist any more and the output was not collected.",
                actor = TransitionActor.SYSTEM,
            ),
        )
    }

    private fun <T> requireApplied(
        operation: String,
        correlationId: String,
        result: TransitionResult<TransitionOutcome<T>>,
    ): TransitionOutcome<T> = when (result) {
        is TransitionResult.Applied -> result.value
        is TransitionResult.Rejected -> throw BuildBranchException(
            BuildBranchFailure.invalidState(operation, result.error.message, correlationId),
        )
    }

    companion object {
        const val DEFAULT_OPERATOR_SUBJECT: String = "operator"
        private const val DELIVERY_MODE_OUTPUTS_ONLY: String = "outputs_only"
    }
}
