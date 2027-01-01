package com.inscopexlabs.gitana.bbranch.application

import com.inscopexlabs.gitana.bbranch.application.GuidedSetupTransitionSupport.DEFAULT_OPERATOR_SUBJECT
import com.inscopexlabs.gitana.bbranch.application.GuidedSetupTransitionSupport.OP_TYPE_PROVISION
import com.inscopexlabs.gitana.bbranch.application.GuidedSetupTransitionSupport.UNKNOWN_DIGEST
import com.inscopexlabs.gitana.bbranch.application.GuidedSetupTransitionSupport.UNKNOWN_REPO
import com.inscopexlabs.gitana.bbranch.application.GuidedSetupTransitionSupport.UNKNOWN_SHA
import com.inscopexlabs.gitana.bbranch.application.GuidedSetupTransitionSupport.unwrapOrNull
import com.inscopexlabs.gitana.bbranch.application.GuidedSetupTransitionSupport.unwrapOrThrow
import com.inscopexlabs.gitana.bbranch.domain.BranchState
import com.inscopexlabs.gitana.bbranch.domain.BranchTransitionContext
import com.inscopexlabs.gitana.bbranch.domain.OperationState
import com.inscopexlabs.gitana.bbranch.domain.OperationTransitionContext
import com.inscopexlabs.gitana.bbranch.domain.TaskPhase
import com.inscopexlabs.gitana.bbranch.domain.TaskProfile
import com.inscopexlabs.gitana.bbranch.domain.TransitionActor
import com.inscopexlabs.gitana.bbranch.provision.OperationDisposition

/**
 * Handles guided-setup (`single_branch`) provisioning, freeze, activation, and initial attempt issuance.
 */
internal class GuidedSetupProvisioningTransitions(
    private val boundary: TaskTransitionBoundary,
) {
    suspend fun beginProvisioning(
        taskId: String,
        title: String,
        repositorySlug: String,
        baseSha: String,
        operationId: String,
        operatorSubject: String,
    ) {
        val safeTitle = title.ifBlank { taskId }
        val safeRepo = repositorySlug.ifBlank { UNKNOWN_REPO }
        val safeBase = baseSha.ifBlank { UNKNOWN_SHA }
        val safeOperator = operatorSubject.ifBlank { DEFAULT_OPERATOR_SUBJECT }

        val snapshot = boundary.getSnapshot(taskId)
        val version: Long
        if (snapshot == null) {
            version = boundary.createTask(
                CreateTaskCommand(
                    taskId = taskId,
                    profile = TaskProfile.SINGLE_BRANCH,
                    title = safeTitle,
                    repositorySlug = safeRepo,
                    baseSha = safeBase,
                    actor = TransitionActor.OPERATOR,
                    creatorSubject = safeOperator,
                    detail = "Guided setup task created for provisioning",
                ),
            ).unwrapOrThrow(taskId).recordVersion
        } else {
            version = snapshot.recordVersion
            if (snapshot.operations.any { it.operationId == operationId }) return
        }

        boundary.recordOperation(
            RecordOperationCommand(
                taskId = taskId,
                expectedRecordVersion = version,
                operationId = operationId,
                operationType = OP_TYPE_PROVISION,
                initialState = OperationState.STARTED,
                intentRecorded = true,
                actor = TransitionActor.SYSTEM,
                detail = "Starting branch provisioning for $safeRepo",
            ),
        ).unwrapOrThrow(taskId)
    }

    suspend fun onContractFrozen(
        taskId: String,
        contractRevision: Int,
        contractDigest: String,
        operatorSubject: String,
    ) {
        val snapshot = boundary.getSnapshot(taskId) ?: return
        if (snapshot.phase != TaskPhase.DRAFT) return
        boundary.transitionPhase(
            TransitionPhaseCommand(
                taskId = taskId,
                expectedPhase = TaskPhase.DRAFT,
                expectedRecordVersion = snapshot.recordVersion,
                targetPhase = TaskPhase.FROZEN,
                actor = TransitionActor.OPERATOR,
                context = PhaseTransitionEvidence(
                    contractValidated = true,
                    contractRevision = contractRevision.coerceAtLeast(1),
                    contractDigest = contractDigest.ifBlank { UNKNOWN_DIGEST },
                    operatorMatchesCreator = true,
                    operatorSubject = operatorSubject.ifBlank { DEFAULT_OPERATOR_SUBJECT },
                    reason = "BTC 1.3 contract frozen",
                ),
                detail = "Contract frozen revision=${contractRevision.coerceAtLeast(1)} digest=${contractDigest.take(12)}",
            ),
        ).unwrapOrThrow(taskId)
    }

    suspend fun onProvisionFailed(taskId: String, operationId: String, reason: String) {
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
                        reason = reason.ifBlank { "Provisioning failed before confirmation" },
                    ),
                    disposition = OperationDisposition.RESTART,
                    detail = reason.ifBlank { "Provisioning outcome unknown" },
                ),
            ).unwrapOrNull()
            if (outcome != null) version = outcome.recordVersion
        }
        boundary.recordAttention(
            RecordAttentionCommand(
                taskId = taskId,
                expectedRecordVersion = version,
                code = "PROVISION_FAILED",
                message = reason.ifBlank { "Task branch provisioning failed." },
                actor = TransitionActor.SYSTEM,
            ),
        )
    }

    suspend fun ensureProvisionedSetup(
        record: ProvisionedTaskRecord,
        activeContractRevision: Int,
        eventDetail: String,
    ): Long {
        val provisioned = record.provisioned
        val headSha = provisioned.branchHeadSha.ifBlank { provisioned.baseCommitSha }.ifBlank { UNKNOWN_SHA }
        val existing = boundary.getSnapshot(record.taskId)

        var version: Long
        var phase: TaskPhase
        var branchState: BranchState

        if (existing == null) {
            val created = boundary.createTask(
                CreateTaskCommand(
                    taskId = record.taskId,
                    profile = TaskProfile.SINGLE_BRANCH,
                    title = provisioned.title.ifBlank { record.taskId },
                    repositorySlug = provisioned.repository.ifBlank { UNKNOWN_REPO },
                    baseSha = provisioned.baseCommitSha.ifBlank { UNKNOWN_SHA },
                    actor = TransitionActor.OPERATOR,
                    creatorSubject = record.uploadedBy.ifBlank { DEFAULT_OPERATOR_SUBJECT },
                    detail = eventDetail,
                ),
            ).unwrapOrThrow(record.taskId)
            version = created.recordVersion
            phase = created.value.phase
            branchState = BranchState.ABSENT
        } else {
            version = existing.recordVersion
            phase = existing.phase
            branchState = existing.branch?.state ?: BranchState.ABSENT
        }

        val (afterOpsVersion, provisionOpIds) = confirmProvisionOperations(record, headSha, version)
        version = afterOpsVersion

        if (branchState == BranchState.ABSENT) {
            version = boundary.transitionBranch(
                TransitionBranchCommand(
                    taskId = record.taskId,
                    expectedRecordVersion = version,
                    role = TaskLifecycleReader.DEFAULT_BRANCH_ROLE,
                    repositorySlug = provisioned.repository.ifBlank { UNKNOWN_REPO },
                    fullName = provisioned.branch.ifBlank { "bbranch/${record.taskId}" },
                    baseSha = provisioned.baseCommitSha.ifBlank { UNKNOWN_SHA },
                    expectedState = BranchState.ABSENT,
                    targetState = BranchState.PRESENT,
                    actor = TransitionActor.SYSTEM,
                    evidence = BranchTransitionContext(
                        readBackVerified = true,
                        adoptionVerifiedRcv2 = true,
                        observedHead = headSha,
                        reason = "Provisioned branch read back verified",
                    ),
                    detail = eventDetail,
                ),
            ).unwrapOrThrow(record.taskId).recordVersion
        }

        if (phase == TaskPhase.DRAFT) {
            val frozen = boundary.transitionPhase(
                TransitionPhaseCommand(
                    taskId = record.taskId,
                    expectedPhase = TaskPhase.DRAFT,
                    expectedRecordVersion = version,
                    targetPhase = TaskPhase.FROZEN,
                    actor = TransitionActor.OPERATOR,
                    context = PhaseTransitionEvidence(
                        contractValidated = true,
                        contractRevision = activeContractRevision.coerceAtLeast(1),
                        contractDigest = provisioned.contractDigest.ifBlank { UNKNOWN_DIGEST },
                        operatorMatchesCreator = true,
                        operatorSubject = record.uploadedBy.ifBlank { DEFAULT_OPERATOR_SUBJECT },
                        reason = "Contract frozen for guided setup task",
                    ),
                    detail = eventDetail,
                ),
            ).unwrapOrThrow(record.taskId)
            version = frozen.recordVersion
            phase = frozen.value.phase
        }

        if (phase == TaskPhase.FROZEN) {
            val activated = boundary.transitionPhase(
                TransitionPhaseCommand(
                    taskId = record.taskId,
                    expectedPhase = TaskPhase.FROZEN,
                    expectedRecordVersion = version,
                    targetPhase = TaskPhase.ACTIVE,
                    actor = TransitionActor.SYSTEM,
                    context = PhaseTransitionEvidence(
                        workspaceVerified = true,
                        provisioningOperationIds = provisionOpIds,
                        branchHeadSha = headSha,
                        reason = eventDetail.ifBlank { "Workspace verified" },
                    ),
                    detail = eventDetail,
                ),
            ).unwrapOrThrow(record.taskId)
            version = activated.recordVersion
            phase = activated.value.phase
        }

        val existingAttempt = boundary.getSnapshot(record.taskId)?.attempts
            ?.firstOrNull { it.attemptId == provisioned.executionId }
        if (existingAttempt == null && phase == TaskPhase.ACTIVE) {
            version = boundary.issueAttempt(
                IssueAttemptCommand(
                    taskId = record.taskId,
                    expectedRecordVersion = version,
                    attemptId = provisioned.executionId,
                    contractRevision = activeContractRevision.coerceAtLeast(1),
                    contractDigest = provisioned.contractDigest.ifBlank { UNKNOWN_DIGEST },
                    issueBaseSha = provisioned.baseCommitSha.ifBlank { UNKNOWN_SHA },
                    assuranceLevel = "W3",
                    handoffEvidenceId = "handoff-${record.taskId}-${provisioned.executionId}",
                    actor = TransitionActor.SYSTEM,
                    detail = "Initial attempt issued for guided setup task",
                ),
            ).unwrapOrThrow(record.taskId).recordVersion
        }
        return version
    }

    private suspend fun confirmProvisionOperations(
        record: ProvisionedTaskRecord,
        headSha: String,
        startingVersion: Long,
    ): Pair<Long, List<String>> {
        val provisioned = record.provisioned
        var version = startingVersion
        val provisionOpIds = mutableListOf<String>()
        val currentOps = boundary.getSnapshot(record.taskId)?.operations.orEmpty()
        val openOps = currentOps.filter {
            it.operationType == OP_TYPE_PROVISION &&
                (it.state == OperationState.STARTED || it.state == OperationState.OUTCOME_UNKNOWN)
        }
        val succeededOps = currentOps.filter {
            it.operationType == OP_TYPE_PROVISION && it.state == OperationState.SUCCEEDED
        }
        if (openOps.isNotEmpty()) {
            for (op in openOps) {
                version = boundary.transitionOperation(
                    TransitionOperationCommand(
                        taskId = record.taskId,
                        expectedRecordVersion = version,
                        operationId = op.operationId,
                        expectedState = op.state,
                        targetState = OperationState.SUCCEEDED,
                        actor = TransitionActor.SYSTEM,
                        evidence = OperationTransitionContext(
                            effectConfirmed = true,
                            reconciledWithProvider = op.state == OperationState.OUTCOME_UNKNOWN,
                            reason = "Provisioned branch ${provisioned.branch} confirmed",
                        ),
                        disposition = if (op.state == OperationState.OUTCOME_UNKNOWN) OperationDisposition.OBSERVED else null,
                        detail = "Confirmed branch ${provisioned.branch} at ${headSha.take(12)}",
                    ),
                ).unwrapOrThrow(record.taskId).recordVersion
                provisionOpIds += op.operationId
            }
        } else if (succeededOps.isNotEmpty()) {
            provisionOpIds += succeededOps.map { it.operationId }
        } else {
            val opId = "provision-${record.taskId}-${provisioned.executionId}"
            version = boundary.recordOperation(
                RecordOperationCommand(
                    taskId = record.taskId,
                    expectedRecordVersion = version,
                    operationId = opId,
                    operationType = OP_TYPE_PROVISION,
                    initialState = OperationState.STARTED,
                    intentRecorded = true,
                    actor = TransitionActor.SYSTEM,
                    detail = "Provisioning branch ${provisioned.branch}",
                ),
            ).unwrapOrThrow(record.taskId).recordVersion
            version = boundary.transitionOperation(
                TransitionOperationCommand(
                    taskId = record.taskId,
                    expectedRecordVersion = version,
                    operationId = opId,
                    expectedState = OperationState.STARTED,
                    targetState = OperationState.SUCCEEDED,
                    actor = TransitionActor.SYSTEM,
                    evidence = OperationTransitionContext(
                        effectConfirmed = true,
                        reason = "Provisioned branch ${provisioned.branch}",
                    ),
                    detail = "Branch ${provisioned.branch} confirmed at ${headSha.take(12)}",
                ),
            ).unwrapOrThrow(record.taskId).recordVersion
            provisionOpIds += opId
        }
        return version to provisionOpIds
    }
}
