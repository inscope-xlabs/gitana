package com.inscopexlabs.gitana.bbranch.application

import com.inscopexlabs.gitana.bbranch.domain.AttemptState
import com.inscopexlabs.gitana.bbranch.domain.AttemptTransitionContext
import com.inscopexlabs.gitana.bbranch.domain.BranchState
import com.inscopexlabs.gitana.bbranch.domain.BranchTransitionContext
import com.inscopexlabs.gitana.bbranch.domain.DeliveryLifecycleState
import com.inscopexlabs.gitana.bbranch.domain.DeliveryTransitionContext
import com.inscopexlabs.gitana.bbranch.domain.OperationState
import com.inscopexlabs.gitana.bbranch.domain.OperationTransitionContext
import com.inscopexlabs.gitana.bbranch.domain.TaskPhase
import com.inscopexlabs.gitana.bbranch.domain.TaskProfile
import com.inscopexlabs.gitana.bbranch.domain.TransitionActor
import com.inscopexlabs.gitana.bbranch.domain.TransitionError
import com.inscopexlabs.gitana.bbranch.domain.TransitionResult
import com.inscopexlabs.gitana.bbranch.provision.OperationDisposition
import com.inscopexlabs.gitana.bbranch.provision.ProvisioningState
import com.inscopexlabs.gitana.bbranch.state.DeliveryState
import com.inscopexlabs.gitana.bbranch.state.ExecutionState
import com.inscopexlabs.gitana.bbranch.state.PatchDeliveryStatus
import com.inscopexlabs.gitana.bbranch.state.RepositoryState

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
    ) {
        val safeTitle = title.ifBlank { taskId }
        val safeRepo = repositorySlug.ifBlank { UNKNOWN_REPO }
        val safeBase = baseSha.ifBlank { UNKNOWN_SHA }
        val safeOperator = operatorSubject.ifBlank { DEFAULT_OPERATOR_SUBJECT }

        var snapshot = boundary.getSnapshot(taskId)
        var version: Long
        if (snapshot == null) {
            val created = boundary.createTask(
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
            ).unwrapOrThrow(taskId)
            version = created.recordVersion
        } else {
            version = snapshot.recordVersion
            if (snapshot.operations.any { it.operationId == operationId }) {
                return
            }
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

    /**
     * Transitions a `DRAFT` task to `FROZEN` after BTC 1.3 contract freeze succeeds
     * with a verified operator identity.
     */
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

    /**
     * Marks an in-flight provisioning operation `OUTCOME_UNKNOWN` with `RESTART` disposition
     * and records a `PROVISION_FAILED` attention notice without advancing task phase (PR-7, LIF-4).
     */
    suspend fun onProvisionFailed(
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
                        reason = reason.ifBlank { "Provisioning failed before confirmation" },
                    ),
                    disposition = OperationDisposition.RESTART,
                    detail = reason.ifBlank { "Provisioning outcome unknown" },
                ),
            ).unwrapOrNull()
            if (outcome != null) {
                version = outcome.recordVersion
            }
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
        val provisioned = record.provisioned
        val headSha = provisioned.branchHeadSha.ifBlank { provisioned.baseCommitSha }.ifBlank { UNKNOWN_SHA }
        val existing = boundary.getSnapshot(record.taskId)

        var version: Long
        var phase: TaskPhase
        var branchState: BranchState
        val provisionOpIds: MutableList<String> = mutableListOf()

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

        // Complete any open provisioning operation, or record + confirm one if none exists.
        val currentOps = boundary.getSnapshot(record.taskId)?.operations.orEmpty()
        val openProvisionOps = currentOps.filter {
            it.operationType == OP_TYPE_PROVISION &&
                (it.state == OperationState.STARTED || it.state == OperationState.OUTCOME_UNKNOWN)
        }
        val succeededProvisionOps = currentOps.filter {
            it.operationType == OP_TYPE_PROVISION && it.state == OperationState.SUCCEEDED
        }
        if (openProvisionOps.isNotEmpty()) {
            for (op in openProvisionOps) {
                val res = boundary.transitionOperation(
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
                        disposition = if (op.state == OperationState.OUTCOME_UNKNOWN) {
                            OperationDisposition.OBSERVED
                        } else {
                            null
                        },
                        detail = "Confirmed branch ${provisioned.branch} at ${headSha.take(12)}",
                    ),
                ).unwrapOrThrow(record.taskId)
                version = res.recordVersion
                provisionOpIds += op.operationId
            }
        } else if (succeededProvisionOps.isNotEmpty()) {
            provisionOpIds += succeededProvisionOps.map { it.operationId }
        } else {
            val opId = "provision-${record.taskId}-${provisioned.executionId}"
            val started = boundary.recordOperation(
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
            ).unwrapOrThrow(record.taskId)
            version = started.recordVersion

            val succeeded = boundary.transitionOperation(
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
            ).unwrapOrThrow(record.taskId)
            version = succeeded.recordVersion
            provisionOpIds += opId
        }

        if (branchState == BranchState.ABSENT) {
            val branchOutcome = boundary.transitionBranch(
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
            ).unwrapOrThrow(record.taskId)
            version = branchOutcome.recordVersion
            branchState = branchOutcome.value.state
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

        // Issue the initial attempt through the boundary while ACTIVE.
        val existingAttempt = boundary.getSnapshot(record.taskId)?.attempts
            ?.firstOrNull { it.attemptId == provisioned.executionId }
        if (existingAttempt == null && phase == TaskPhase.ACTIVE) {
            val issued = boundary.issueAttempt(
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
            ).unwrapOrThrow(record.taskId)
            version = issued.recordVersion
        }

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
    suspend fun onBranchDeleteFailed(taskId: String, reason: String) {
        val snapshot = boundary.getSnapshot(taskId) ?: return
        boundary.recordAttention(
            RecordAttentionCommand(
                taskId = taskId,
                expectedRecordVersion = snapshot.recordVersion,
                code = "BRANCH_DELETE_FAILED",
                message = reason.ifBlank { "Task branch deletion failed." },
                actor = TransitionActor.SYSTEM,
            ),
        )
    }

    /** Records a failed archive verification without changing task phase (LIF-4). */
    suspend fun onArchiveVerificationFailed(taskId: String, reason: String) {
        val snapshot = boundary.getSnapshot(taskId) ?: return
        boundary.recordAttention(
            RecordAttentionCommand(
                taskId = taskId,
                expectedRecordVersion = snapshot.recordVersion,
                code = "ARCHIVE_NOT_VERIFIED",
                message = reason.ifBlank { "Collected archive could not be verified." },
                actor = TransitionActor.SYSTEM,
            ),
        )
    }

    /** Records a failed delivery or patch commit without changing task phase (LIF-4). */
    suspend fun onDeliveryFailed(taskId: String, code: String, reason: String) {
        val snapshot = boundary.getSnapshot(taskId) ?: return
        boundary.recordAttention(
            RecordAttentionCommand(
                taskId = taskId,
                expectedRecordVersion = snapshot.recordVersion,
                code = code.ifBlank { "DELIVERY_FAILED" },
                message = reason.ifBlank { "Delivery operation failed." },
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
        val provisioned = candidate.provisioned
        var version = startingVersion
        var mutated = false

        var snapshot = boundary.getSnapshot(taskId)
            ?: throw StaleRecordVersionException(taskId, startingVersion, null)
        var phase = snapshot.phase

        // 1. Contract update (CON-7): supersede prior attempt if digest changed, return COLLECTING -> ACTIVE.
        val isContractUpdated = eventKind == "contract_updated" ||
            (previous != null && previous.provisioned.contractDigest != provisioned.contractDigest && candidate.commitSha.isBlank())
        if (isContractUpdated) {
            if (phase == TaskPhase.COLLECTING) {
                val res = boundary.transitionPhase(
                    TransitionPhaseCommand(
                        taskId = taskId,
                        expectedPhase = TaskPhase.COLLECTING,
                        expectedRecordVersion = version,
                        targetPhase = TaskPhase.ACTIVE,
                        actor = TransitionActor.OPERATOR,
                        context = PhaseTransitionEvidence(
                            reason = eventDetail.ifBlank { "Updated contract to revision $activeContractRevision" },
                        ),
                        detail = eventDetail,
                    ),
                ).unwrapOrThrow(taskId)
                version = res.recordVersion
                phase = res.value.phase
                mutated = true
            }
            val latestAttempt = boundary.getSnapshot(taskId)?.attempts?.maxByOrNull { it.attemptNumber }
            if (latestAttempt != null &&
                latestAttempt.state.isOpen &&
                latestAttempt.contractDigest != provisioned.contractDigest
            ) {
                val superseded = boundary.transitionAttempt(
                    TransitionAttemptCommand(
                        taskId = taskId,
                        expectedRecordVersion = version,
                        attemptId = latestAttempt.attemptId,
                        expectedState = latestAttempt.state,
                        targetState = AttemptState.SUPERSEDED,
                        actor = TransitionActor.SYSTEM,
                        evidence = AttemptTransitionContext(
                            profile = TaskProfile.SINGLE_BRANCH,
                            taskPhase = phase,
                            reason = eventDetail.ifBlank { "Superseded by contract revision $activeContractRevision" },
                        ),
                        detail = eventDetail,
                    ),
                ).unwrapOrThrow(taskId)
                version = superseded.recordVersion
                mutated = true
            }
            val needsNewAttempt = phase == TaskPhase.ACTIVE &&
                boundary.getSnapshot(taskId)?.attempts?.none {
                    it.state.isOpen && it.contractDigest == provisioned.contractDigest
                } == true
            if (needsNewAttempt) {
                val newAttemptId = "${provisioned.executionId}-r$activeContractRevision"
                val existingId = boundary.getSnapshot(taskId)?.attempts?.any { it.attemptId == newAttemptId } == true
                val finalAttemptId = if (existingId) {
                    "$newAttemptId-${version + 1}"
                } else {
                    newAttemptId
                }
                val issued = boundary.issueAttempt(
                    IssueAttemptCommand(
                        taskId = taskId,
                        expectedRecordVersion = version,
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
                version = issued.recordVersion
                mutated = true
            }
        }

        // 2. Abort transition (LIF-1).
        if (candidate.phase == PilotTaskPhase.ABORTED && !phase.isTerminal) {
            val aborted = boundary.transitionPhase(
                TransitionPhaseCommand(
                    taskId = taskId,
                    expectedPhase = phase,
                    expectedRecordVersion = version,
                    targetPhase = TaskPhase.ABORTED,
                    actor = TransitionActor.OPERATOR,
                    context = PhaseTransitionEvidence(
                        reason = eventDetail.ifBlank { "Task aborted by operator" },
                    ),
                    detail = eventDetail,
                ),
            ).unwrapOrThrow(taskId)
            version = aborted.recordVersion
            phase = aborted.value.phase
            mutated = true
        }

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

        // 3. Submission / intake enters COLLECTING.
        if (!isContractUpdated && hasSubmissionActivity && phase == TaskPhase.ACTIVE) {
            val submissionId = candidate.lastPatchMetadata?.patchSetId
                ?.takeIf { it.isNotBlank() }
                ?: candidate.commitSha.takeIf { it.isNotBlank() }?.let { "commit-${it.take(12)}" }
                ?: "sub-$taskId-$version"
            val collecting = boundary.transitionPhase(
                TransitionPhaseCommand(
                    taskId = taskId,
                    expectedPhase = TaskPhase.ACTIVE,
                    expectedRecordVersion = version,
                    targetPhase = TaskPhase.COLLECTING,
                    actor = TransitionActor.SYSTEM,
                    context = PhaseTransitionEvidence(
                        submissionId = submissionId,
                        reason = eventDetail,
                    ),
                    detail = eventDetail,
                ),
            ).unwrapOrThrow(taskId)
            version = collecting.recordVersion
            phase = collecting.value.phase
            mutated = true
        }

        // 4. Advance execution attempt to match guided setup progress (only valid P0.2 transitions).
        if (!isContractUpdated) {
            val activeAttempt = boundary.getSnapshot(taskId)?.attempts
                ?.filter { it.state.isOpen }
                ?.maxByOrNull { it.attemptNumber }
            if (activeAttempt != null) {
                var attemptState = activeAttempt.state
                if (attemptState == AttemptState.ISSUED &&
                    provisioned.state in setOf(ProvisioningState.ACCEPTED, ProvisioningState.RUNNING) &&
                    !hasSubmissionActivity
                ) {
                    val res = boundary.transitionAttempt(
                        TransitionAttemptCommand(
                            taskId = taskId,
                            expectedRecordVersion = version,
                            attemptId = activeAttempt.attemptId,
                            expectedState = AttemptState.ISSUED,
                            targetState = AttemptState.IN_PROGRESS,
                            actor = TransitionActor.SYSTEM,
                            evidence = AttemptTransitionContext(
                                profile = TaskProfile.SINGLE_BRANCH,
                                taskPhase = phase,
                                progressReportId = "agent-${activeAttempt.attemptId}",
                                reason = eventDetail,
                            ),
                            detail = eventDetail,
                        ),
                    ).unwrapOrThrow(taskId)
                    version = res.recordVersion
                    attemptState = res.value.state
                    mutated = true
                }
                if (attemptState in setOf(AttemptState.ISSUED, AttemptState.IN_PROGRESS) && hasSubmissionActivity) {
                    val subId = candidate.lastPatchMetadata?.patchSetId
                        ?.takeIf { it.isNotBlank() }
                        ?: candidate.commitSha.takeIf { it.isNotBlank() }?.let { "commit-${it.take(12)}" }
                        ?: "sub-$taskId-$version"
                    val res = boundary.transitionAttempt(
                        TransitionAttemptCommand(
                            taskId = taskId,
                            expectedRecordVersion = version,
                            attemptId = activeAttempt.attemptId,
                            expectedState = attemptState,
                            targetState = AttemptState.SUBMITTED,
                            actor = TransitionActor.SYSTEM,
                            evidence = AttemptTransitionContext(
                                profile = TaskProfile.SINGLE_BRANCH,
                                taskPhase = phase,
                                submissionId = subId,
                                reason = eventDetail,
                            ),
                            detail = eventDetail,
                        ),
                    ).unwrapOrThrow(taskId)
                    version = res.recordVersion
                    attemptState = res.value.state
                    mutated = true
                }
                val isValidated = isCommitted ||
                    candidate.taskState.delivery == DeliveryState.CHECKS_PASSED ||
                    candidate.taskState.patchStatus == PatchDeliveryStatus.PATCH_READY_FOR_REVIEW
                if (attemptState == AttemptState.SUBMITTED && isValidated) {
                    val res = boundary.transitionAttempt(
                        TransitionAttemptCommand(
                            taskId = taskId,
                            expectedRecordVersion = version,
                            attemptId = activeAttempt.attemptId,
                            expectedState = AttemptState.SUBMITTED,
                            targetState = AttemptState.VALIDATED,
                            actor = TransitionActor.SYSTEM,
                            evidence = AttemptTransitionContext(
                                profile = TaskProfile.SINGLE_BRANCH,
                                taskPhase = phase,
                                appValidationId = "val-$taskId-$version",
                                reason = eventDetail,
                            ),
                            detail = eventDetail,
                        ),
                    ).unwrapOrThrow(taskId)
                    version = res.recordVersion
                    attemptState = res.value.state
                    mutated = true
                }
                if (attemptState == AttemptState.VALIDATED && isArchiveVerified) {
                    val res = boundary.transitionAttempt(
                        TransitionAttemptCommand(
                            taskId = taskId,
                            expectedRecordVersion = version,
                            attemptId = activeAttempt.attemptId,
                            expectedState = AttemptState.VALIDATED,
                            targetState = AttemptState.SIGNED_OFF,
                            actor = TransitionActor.OPERATOR,
                            evidence = AttemptTransitionContext(
                                profile = TaskProfile.SINGLE_BRANCH,
                                taskPhase = phase,
                                operatorSubject = candidate.uploadedBy.ifBlank { DEFAULT_OPERATOR_SUBJECT },
                                boundCommitSha = candidate.commitSha.ifBlank { provisioned.branchHeadSha }.ifBlank { UNKNOWN_SHA },
                                reason = eventDetail,
                            ),
                            detail = eventDetail,
                        ),
                    ).unwrapOrThrow(taskId)
                    version = res.recordVersion
                    mutated = true
                }
            }
        }

        // 5. Commit / delivery enters DELIVERING and advances delivery record to DELIVERED.
        if (isCommitted && !phase.isTerminal) {
            val deliveryId = candidate.commitSha.takeIf { it.isNotBlank() }
                ?.let { "commit-${it.take(12)}" }
                ?: "delivery-$taskId"
            snapshot = boundary.getSnapshot(taskId)
                ?: throw StaleRecordVersionException(taskId, version, null)
            var deliveryState: DeliveryLifecycleState
            if (snapshot.latestDelivery?.deliveryId == deliveryId) {
                deliveryState = snapshot.latestDelivery.state
            } else {
                val createdDelivery = boundary.createDelivery(
                    CreateDeliveryCommand(
                        taskId = taskId,
                        expectedRecordVersion = version,
                        deliveryId = deliveryId,
                        mode = candidate.attestation?.transport ?: candidate.selectedTransport ?: "single_branch",
                        target = provisioned.branch,
                        deliveryBaseSha = provisioned.baseCommitSha,
                        actor = TransitionActor.SYSTEM,
                        detail = eventDetail,
                    ),
                ).unwrapOrThrow(taskId)
                version = createdDelivery.recordVersion
                deliveryState = createdDelivery.value.state
                mutated = true
            }

            if (deliveryState == DeliveryLifecycleState.NOT_STARTED) {
                val authorized = boundary.transitionDelivery(
                    TransitionDeliveryCommand(
                        taskId = taskId,
                        expectedRecordVersion = version,
                        deliveryId = deliveryId,
                        expectedState = DeliveryLifecycleState.NOT_STARTED,
                        targetState = DeliveryLifecycleState.AUTHORIZED,
                        actor = TransitionActor.OPERATOR,
                        evidence = DeliveryTransitionContext(
                            acceptedWorkExists = true,
                            dependenciesSatisfied = true,
                            reason = "Operator authorized delivery $deliveryId",
                        ),
                        detail = eventDetail,
                    ),
                ).unwrapOrThrow(taskId)
                version = authorized.recordVersion
                deliveryState = authorized.value.state
                mutated = true
            }

            if (phase == TaskPhase.COLLECTING) {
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
                            reason = eventDetail,
                        ),
                        detail = eventDetail,
                    ),
                ).unwrapOrThrow(taskId)
                version = delivering.recordVersion
                phase = delivering.value.phase
                mutated = true
            }

            if (deliveryState == DeliveryLifecycleState.AUTHORIZED) {
                val publishing = boundary.transitionDelivery(
                    TransitionDeliveryCommand(
                        taskId = taskId,
                        expectedRecordVersion = version,
                        deliveryId = deliveryId,
                        expectedState = DeliveryLifecycleState.AUTHORIZED,
                        targetState = DeliveryLifecycleState.PUBLISHING,
                        actor = TransitionActor.SYSTEM,
                        evidence = DeliveryTransitionContext(
                            intentJournalled = true,
                            reason = "Delivery commit intent journalled",
                        ),
                        detail = eventDetail,
                    ),
                ).unwrapOrThrow(taskId)
                version = publishing.recordVersion
                deliveryState = publishing.value.state
                mutated = true
            }

            if (deliveryState == DeliveryLifecycleState.PUBLISHING) {
                val published = boundary.transitionDelivery(
                    TransitionDeliveryCommand(
                        taskId = taskId,
                        expectedRecordVersion = version,
                        deliveryId = deliveryId,
                        expectedState = DeliveryLifecycleState.PUBLISHING,
                        targetState = DeliveryLifecycleState.PUBLISHED_UNVERIFIED,
                        actor = TransitionActor.SYSTEM,
                        evidence = DeliveryTransitionContext(
                            providerCallReturned = true,
                            reason = "Commit call returned",
                        ),
                        commitSha = candidate.commitSha.takeIf { it.isNotBlank() },
                        detail = eventDetail,
                    ),
                ).unwrapOrThrow(taskId)
                version = published.recordVersion
                deliveryState = published.value.state
                mutated = true
            }

            if (deliveryState == DeliveryLifecycleState.PUBLISHED_UNVERIFIED) {
                val delivered = boundary.transitionDelivery(
                    TransitionDeliveryCommand(
                        taskId = taskId,
                        expectedRecordVersion = version,
                        deliveryId = deliveryId,
                        expectedState = DeliveryLifecycleState.PUBLISHED_UNVERIFIED,
                        targetState = DeliveryLifecycleState.DELIVERED,
                        actor = TransitionActor.SYSTEM,
                        evidence = DeliveryTransitionContext(
                            authoritativelyConfirmed = true,
                            reason = "Delivery commit confirmed on provider branch",
                        ),
                        commitSha = candidate.commitSha.takeIf { it.isNotBlank() },
                        detail = eventDetail,
                    ),
                ).unwrapOrThrow(taskId)
                version = delivered.recordVersion
                mutated = true
            }

            // 6. Verified archive completes the task (DELIVERING -> COMPLETE).
            if (isArchiveVerified && phase == TaskPhase.DELIVERING) {
                val completed = boundary.transitionPhase(
                    TransitionPhaseCommand(
                        taskId = taskId,
                        expectedPhase = TaskPhase.DELIVERING,
                        expectedRecordVersion = version,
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
                version = completed.recordVersion
                phase = completed.value.phase
                mutated = true
            }
        }

        // 7. Branch deletion (LIF-3: valid even when task is COMPLETE).
        if (candidate.taskState.repository == RepositoryState.BRANCH_DELETED) {
            val branch = boundary.getSnapshot(taskId)?.branch
            if (branch != null && branch.state == BranchState.PRESENT) {
                val deleted = boundary.transitionBranch(
                    TransitionBranchCommand(
                        taskId = taskId,
                        expectedRecordVersion = version,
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
                version = deleted.recordVersion
                mutated = true
            }
        }

        // 8. If no lifecycle state changed, still advance record_version and append redacted step event.
        if (!mutated && recordFallbackStep) {
            val step = boundary.recordStep(
                RecordStepCommand(
                    taskId = taskId,
                    expectedRecordVersion = version,
                    eventKind = eventKind,
                    summary = eventDetail.ifBlank { eventKind },
                    detail = eventDetail,
                    actor = if (eventKind in OPERATOR_EVENT_KINDS) TransitionActor.OPERATOR else TransitionActor.SYSTEM,
                ),
            ).unwrapOrThrow(taskId)
            version = step.recordVersion
            return step.value
        }

        return TaskPhaseSnapshot(
            taskId = taskId,
            profile = TaskProfile.SINGLE_BRANCH,
            phase = phase,
            archived = snapshot.archived,
            recordVersion = version,
        )
    }

    private fun <T> TransitionResult<T>.unwrapOrThrow(taskId: String): T = when (this) {
        is TransitionResult.Applied -> value
        is TransitionResult.Rejected -> when (val err = error) {
            is TransitionError.VersionConflict ->
                throw StaleRecordVersionException(taskId, err.expectedVersion, err.actualVersion)
            else -> throw IllegalStateException("Transition rejected for task '$taskId': ${err.message}")
        }
    }

    private fun <T> TransitionResult<T>.unwrapOrNull(): T? = when (this) {
        is TransitionResult.Applied -> value
        is TransitionResult.Rejected -> null
    }

    private companion object {
        const val OP_TYPE_PROVISION = "provision_branch"
        const val UNKNOWN_REPO = "unknown/repo"
        const val UNKNOWN_SHA = "0000000000000000000000000000000000000000"
        const val UNKNOWN_DIGEST = "0000000000000000000000000000000000000000000000000000000000000000"
        const val DEFAULT_OPERATOR_SUBJECT = "operator"

        val SUBMISSION_EVENT_KINDS = setOf(
            "delivery_input_changed",
            "delivery_checked",
            "patch_validated",
            "patch_rejected",
            "patch_apply_failed",
            "tier_a_checked",
        )

        val OPERATOR_EVENT_KINDS = setOf(
            "instructions_copied",
            "instructions_shared",
            "agent_started",
            "transport_selected",
            "delivery_cleared",
            "patch_cleared",
            "contract_updated",
            "branch_deleted",
        )
    }
}
