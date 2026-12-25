package com.inscopexlabs.gitana.bbranch.v31.workflow

import com.inscopexlabs.gitana.bbranch.application.CreateDeliveryCommand
import com.inscopexlabs.gitana.bbranch.application.CreateTaskCommand
import com.inscopexlabs.gitana.bbranch.application.IssueAttemptCommand
import com.inscopexlabs.gitana.bbranch.application.PhaseTransitionEvidence
import com.inscopexlabs.gitana.bbranch.application.RecordAttentionCommand
import com.inscopexlabs.gitana.bbranch.application.RecordOperationCommand
import com.inscopexlabs.gitana.bbranch.application.RecordStepCommand
import com.inscopexlabs.gitana.bbranch.application.TaskLifecycleReader
import com.inscopexlabs.gitana.bbranch.application.TaskTransitionBoundary
import com.inscopexlabs.gitana.bbranch.application.TransitionAttemptCommand
import com.inscopexlabs.gitana.bbranch.application.TransitionBranchCommand
import com.inscopexlabs.gitana.bbranch.application.TransitionDeliveryCommand
import com.inscopexlabs.gitana.bbranch.application.TransitionOperationCommand
import com.inscopexlabs.gitana.bbranch.application.TransitionPhaseCommand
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
import com.inscopexlabs.gitana.bbranch.domain.TransitionResult
import com.inscopexlabs.gitana.bbranch.model.RepositoryRef
import com.inscopexlabs.gitana.bbranch.provision.OperationDisposition
import com.inscopexlabs.gitana.bbranch.v31.V31
import com.inscopexlabs.gitana.bbranch.v31.delivery.DeliveryOutcome
import com.inscopexlabs.gitana.bbranch.v31.delivery.DeliveryStatus
import com.inscopexlabs.gitana.bbranch.v31.delivery.RebuildAuthorization
import com.inscopexlabs.gitana.bbranch.v31.records.TaskBaselineRecord
import com.inscopexlabs.gitana.bbranch.v31.records.ValidationRecord
import com.inscopexlabs.gitana.bbranch.v31.response.ResponseIssuance
import com.inscopexlabs.gitana.bbranch.v31.response.ResponseSubmission
import com.inscopexlabs.gitana.bbranch.v31.transfer.SignOffDecision
import com.inscopexlabs.gitana.bbranch.v31.transfer.SignOffRecord
import com.inscopexlabs.gitana.bbranch.v31.transfer.TransferOutcome
import com.inscopexlabs.gitana.bbranch.v31.transfer.TransferStatus

/**
 * Routes the v3.1 (`dossier`) workflow's lifecycle state changes through
 * [TaskTransitionBoundary] (P3.4, DEL-1, STA-4, ATT-3, LIF-1..6).
 *
 * Holds zero direct DAO references so [TaskTransitionBoundary] remains the sole authority
 * over `tasks.phase`, `tasks.record_version`, `task_branches.ownership_state`,
 * `execution_attempts.state`, `delivery_records.state`, `task_operations.state`,
 * `task_events`, and `audit_ledger`.
 */
internal class V31TransitionAdapter(
    private val boundary: TaskTransitionBoundary,
) {

    /**
     * Checks that a task registered in the boundary belongs to [TaskProfile.DOSSIER].
     * Returns a refusal message on profile mismatch, or `null` when allowed.
     */
    suspend fun checkDossierProfile(taskId: String): String? {
        val snapshot = boundary.getSnapshot(taskId) ?: return null
        return if (snapshot.profile != TaskProfile.DOSSIER) {
            "Task $taskId uses profile ${snapshot.profile.wireName}, not dossier."
        } else {
            null
        }
    }

    /**
     * Records dossier creation (`DRAFT`), Gate F1 freeze (`DRAFT -> FROZEN`), and a `STARTED`
     * provisioning operation before external branch writes begin (PR-6).
     *
     * Returns a [FreezePrep] describing the started operation (or `alreadyActive = true` for
     * an idempotent re-freeze), or a refusal message if the boundary rejects the transition.
     */
    suspend fun beginFreeze(
        repository: RepositoryRef,
        taskId: String,
        title: String,
        baseSha: String,
        contractDigest: String,
        operatorSubject: String,
    ): FreezePrep {
        val existing = boundary.getSnapshot(taskId)
        var version: Long
        if (existing == null) {
            val created = when (
                val res = boundary.createTask(
                    CreateTaskCommand(
                        taskId = taskId,
                        profile = TaskProfile.DOSSIER,
                        title = title.ifBlank { taskId },
                        repositorySlug = repository.fullName,
                        baseSha = baseSha,
                        actor = TransitionActor.OPERATOR,
                        creatorSubject = operatorSubject,
                        detail = "Dossier task created for freeze",
                    ),
                )
            ) {
                is TransitionResult.Applied -> res.value
                is TransitionResult.Rejected -> return FreezePrep.Refused(res.error.message)
            }
            version = created.recordVersion
            val frozen = when (
                val res = boundary.transitionPhase(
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
                            dossierGateF1Passed = true,
                            operatorMatchesCreator = true,
                            operatorSubject = operatorSubject,
                            reason = "Dossier Gate F1 passed and creator verified",
                        ),
                        detail = "Dossier frozen digest=${contractDigest.take(12)}",
                    ),
                )
            ) {
                is TransitionResult.Applied -> res.value
                is TransitionResult.Rejected -> return FreezePrep.Refused(res.error.message)
            }
            version = frozen.recordVersion
        } else {
            if (existing.profile != TaskProfile.DOSSIER) {
                return FreezePrep.Refused("Task $taskId uses profile ${existing.profile.wireName}, not dossier.")
            }
            if (existing.phase == TaskPhase.ACTIVE || existing.phase == TaskPhase.COLLECTING || existing.phase == TaskPhase.DELIVERING) {
                return FreezePrep.AlreadyActive
            }
            if (existing.phase.isTerminal) {
                return FreezePrep.Refused("Task $taskId is terminal (${existing.phase.wireName}) and cannot be frozen.")
            }
            version = existing.recordVersion
            if (existing.phase == TaskPhase.DRAFT) {
                val frozen = when (
                    val res = boundary.transitionPhase(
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
                                dossierGateF1Passed = true,
                                operatorMatchesCreator = true,
                                operatorSubject = operatorSubject,
                                reason = "Dossier Gate F1 passed and creator verified",
                            ),
                            detail = "Dossier frozen digest=${contractDigest.take(12)}",
                        ),
                    )
                ) {
                    is TransitionResult.Applied -> res.value
                    is TransitionResult.Rejected -> return FreezePrep.Refused(res.error.message)
                }
                version = frozen.recordVersion
            }
        }

        val opId = "provision-dossier-$taskId-v$version"
        return when (
            val op = boundary.recordOperation(
                RecordOperationCommand(
                    taskId = taskId,
                    expectedRecordVersion = version,
                    operationId = opId,
                    operationType = OP_PROVISION_DOSSIER,
                    initialState = OperationState.STARTED,
                    intentRecorded = true,
                    actor = TransitionActor.SYSTEM,
                    detail = "Provisioning dossier branch for ${repository.fullName}",
                ),
            )
        ) {
            is TransitionResult.Applied -> FreezePrep.Ready(opId)
            is TransitionResult.Rejected -> FreezePrep.Refused(op.error.message)
        }
    }

    /**
     * Marks a failed dossier provisioning attempt as `OUTCOME_UNKNOWN` with `RESTART`
     * disposition and appends a `DOSSIER_PROVISION_FAILED` attention notice (PR-7, LIF-4).
     */
    suspend fun onFreezeFailed(taskId: String, operationId: String, reason: String) {
        val snapshot = boundary.getSnapshot(taskId) ?: return
        var version = snapshot.recordVersion
        val op = snapshot.operations.firstOrNull { it.operationId == operationId }
        if (op != null && op.state == OperationState.STARTED) {
            val res = boundary.transitionOperation(
                TransitionOperationCommand(
                    taskId = taskId,
                    expectedRecordVersion = version,
                    operationId = operationId,
                    expectedState = OperationState.STARTED,
                    targetState = OperationState.OUTCOME_UNKNOWN,
                    actor = TransitionActor.SYSTEM,
                    evidence = OperationTransitionContext(
                        restartOrUnconfirmable = true,
                        reason = reason.ifBlank { "Dossier provisioning failed before confirmation" },
                    ),
                    disposition = OperationDisposition.RESTART,
                    detail = reason.ifBlank { "Dossier provisioning outcome unknown" },
                ),
            )
            if (res is TransitionResult.Applied) {
                version = res.value.recordVersion
            }
        }
        boundary.recordAttention(
            RecordAttentionCommand(
                taskId = taskId,
                expectedRecordVersion = version,
                code = "DOSSIER_PROVISION_FAILED",
                message = reason.ifBlank { "Dossier provisioning failed." },
                actor = TransitionActor.SYSTEM,
            ),
        )
    }

    /**
     * Confirms provisioning (`STARTED -> SUCCEEDED`), registers the task branch (`ABSENT -> PRESENT`),
     * and activates the task (`FROZEN -> ACTIVE`).
     */
    suspend fun completeFreeze(
        repository: RepositoryRef,
        baseline: TaskBaselineRecord,
        operationId: String,
        headSha: String,
    ) {
        val snapshot = boundary.getSnapshot(baseline.taskId) ?: return
        var version = snapshot.recordVersion
        var phase = snapshot.phase

        val op = snapshot.operations.firstOrNull { it.operationId == operationId }
        if (op != null && (op.state == OperationState.STARTED || op.state == OperationState.OUTCOME_UNKNOWN)) {
            val res = boundary.transitionOperation(
                TransitionOperationCommand(
                    taskId = baseline.taskId,
                    expectedRecordVersion = version,
                    operationId = operationId,
                    expectedState = op.state,
                    targetState = OperationState.SUCCEEDED,
                    actor = TransitionActor.SYSTEM,
                    evidence = OperationTransitionContext(
                        effectConfirmed = true,
                        reconciledWithProvider = op.state == OperationState.OUTCOME_UNKNOWN,
                        reason = "Dossier written and confirmed on ${baseline.taskBranch}",
                    ),
                    disposition = OperationDisposition.OBSERVED,
                    detail = "Branch ${baseline.taskBranch} head=${headSha.take(12)}",
                ),
            )
            if (res is TransitionResult.Applied) {
                version = res.value.recordVersion
            }
        }

        val branchState = snapshot.branch?.state ?: BranchState.ABSENT
        if (branchState == BranchState.ABSENT) {
            version = requireApplied(
                boundary.transitionBranch(
                    TransitionBranchCommand(
                        taskId = baseline.taskId,
                        expectedRecordVersion = version,
                        role = TaskLifecycleReader.DEFAULT_BRANCH_ROLE,
                        repositorySlug = repository.fullName,
                        fullName = baseline.taskBranch,
                        baseSha = baseline.baseSha,
                        expectedState = BranchState.ABSENT,
                        targetState = BranchState.PRESENT,
                        actor = TransitionActor.SYSTEM,
                        evidence = BranchTransitionContext(
                            readBackVerified = true,
                            adoptionVerifiedRcv2 = true,
                            observedHead = headSha,
                            reason = "Dossier branch read back verified",
                        ),
                        detail = "Task branch ${baseline.taskBranch} at ${headSha.take(12)}",
                    ),
                ),
            )
        }

        if (phase == TaskPhase.FROZEN) {
            requireApplied(
                boundary.transitionPhase(
                    TransitionPhaseCommand(
                        taskId = baseline.taskId,
                        expectedPhase = TaskPhase.FROZEN,
                        expectedRecordVersion = version,
                        targetPhase = TaskPhase.ACTIVE,
                        actor = TransitionActor.SYSTEM,
                        context = PhaseTransitionEvidence(
                            workspaceVerified = true,
                            provisioningOperationIds = listOf(operationId),
                            branchHeadSha = headSha,
                            reason = "Dossier workspace verified",
                        ),
                        detail = "Task activated at ${headSha.take(12)}",
                    ),
                ),
            )
        }
    }

    /**
     * Records issuance of a response branch and its [AttemptState.ISSUED] attempt.
     *
     * When issuing a follow-up response after earlier attempts finished (none awaiting
     * submission/validation/sign-off/transfer), returns `COLLECTING -> ACTIVE` per P0.2 §1.
     */
    suspend fun onResponseIssued(
        repository: RepositoryRef,
        issuance: ResponseIssuance,
    ): String? {
        val snapshot = boundary.getSnapshot(issuance.taskId) ?: return null
        if (snapshot.profile != TaskProfile.DOSSIER) {
            return "Task ${issuance.taskId} uses profile ${snapshot.profile.wireName}, not dossier."
        }
        if (snapshot.phase.isTerminal) {
            return "Task ${issuance.taskId} is terminal (${snapshot.phase.wireName}) and cannot issue responses."
        }
        var version = snapshot.recordVersion
        var phase = snapshot.phase

        if (phase == TaskPhase.COLLECTING) {
            val awaitingAction = snapshot.attempts.any { it.state in AWAITING_ACTION_ATTEMPT_STATES }
            if (awaitingAction) {
                return "A response attempt is still awaiting validation, sign-off, or transfer."
            }
            val returned = boundary.transitionPhase(
                TransitionPhaseCommand(
                    taskId = issuance.taskId,
                    expectedPhase = TaskPhase.COLLECTING,
                    expectedRecordVersion = version,
                    targetPhase = TaskPhase.ACTIVE,
                    actor = TransitionActor.OPERATOR,
                    context = PhaseTransitionEvidence(
                        reason = "Issuing follow-up response ${issuance.responseId}",
                    ),
                    detail = "Returning to ACTIVE to issue ${issuance.responseId}",
                ),
            )
            when (returned) {
                is TransitionResult.Applied -> {
                    version = returned.value.recordVersion
                    phase = returned.value.value.phase
                }
                is TransitionResult.Rejected -> return returned.error.message
            }
        }

        if (phase != TaskPhase.ACTIVE) {
            return "Responses can only be issued while task is ACTIVE (was ${phase.wireName})."
        }

        val issued = boundary.issueAttempt(
            IssueAttemptCommand(
                taskId = issuance.taskId,
                expectedRecordVersion = version,
                attemptId = issuance.responseId,
                contractRevision = 1,
                contractDigest = issuance.contractSha,
                issueBaseSha = issuance.issueBaseSha,
                assuranceLevel = "W3",
                handoffEvidenceId = issuance.credentialId,
                actor = TransitionActor.SYSTEM,
                detail = "Response ${issuance.responseId} issued to ${issuance.agentId}",
            ),
        )
        version = when (issued) {
            is TransitionResult.Applied -> issued.value.recordVersion
            is TransitionResult.Rejected -> return issued.error.message
        }

        val responseRole = responseBranchRole(issuance.responseId)
        val branchSnapshot = boundary.getSnapshot(issuance.taskId, responseRole)
        if ((branchSnapshot?.branch?.state ?: BranchState.ABSENT) == BranchState.ABSENT) {
            val branched = boundary.transitionBranch(
                TransitionBranchCommand(
                    taskId = issuance.taskId,
                    expectedRecordVersion = version,
                    role = responseRole,
                    repositorySlug = repository.fullName,
                    fullName = issuance.permittedBranch,
                    baseSha = issuance.issueBaseSha,
                    expectedState = BranchState.ABSENT,
                    targetState = BranchState.PRESENT,
                    actor = TransitionActor.SYSTEM,
                    evidence = BranchTransitionContext(
                        readBackVerified = true,
                        adoptionVerifiedRcv2 = true,
                        observedHead = issuance.issueBaseSha,
                        reason = "Response branch created from ${issuance.issueBaseSha.take(12)}",
                    ),
                    detail = "Branch ${issuance.permittedBranch}",
                ),
            )
            if (branched is TransitionResult.Rejected) {
                return branched.error.message
            }
        }
        return null
    }

    /**
     * Transitions `ACTIVE -> COLLECTING` (if still `ACTIVE`) and advances the response attempt
     * `ISSUED -> IN_PROGRESS -> SUBMITTED`.
     */
    suspend fun onSubmissionRecorded(submission: ResponseSubmission): String? {
        val snapshot = boundary.getSnapshot(submission.taskId) ?: return null
        if (snapshot.profile != TaskProfile.DOSSIER) {
            return "Task ${submission.taskId} uses profile ${snapshot.profile.wireName}, not dossier."
        }
        var version = snapshot.recordVersion
        var phase = snapshot.phase

        if (phase == TaskPhase.ACTIVE) {
            val collecting = boundary.transitionPhase(
                TransitionPhaseCommand(
                    taskId = submission.taskId,
                    expectedPhase = TaskPhase.ACTIVE,
                    expectedRecordVersion = version,
                    targetPhase = TaskPhase.COLLECTING,
                    actor = TransitionActor.SYSTEM,
                    context = PhaseTransitionEvidence(
                        submissionId = submission.commitSha,
                        reason = "Response ${submission.responseId} submitted",
                    ),
                    detail = "Submission commit=${submission.commitSha.take(12)}",
                ),
            )
            when (collecting) {
                is TransitionResult.Applied -> {
                    version = collecting.value.recordVersion
                    phase = collecting.value.value.phase
                }
                is TransitionResult.Rejected -> return collecting.error.message
            }
        }

        val attempt = snapshot.attempts.firstOrNull { it.attemptId == submission.responseId } ?: return null
        var attemptState = attempt.state
        if (attemptState == AttemptState.ISSUED) {
            val inProgress = boundary.transitionAttempt(
                TransitionAttemptCommand(
                    taskId = submission.taskId,
                    expectedRecordVersion = version,
                    attemptId = submission.responseId,
                    expectedState = AttemptState.ISSUED,
                    targetState = AttemptState.IN_PROGRESS,
                    actor = TransitionActor.SYSTEM,
                    evidence = AttemptTransitionContext(
                        profile = TaskProfile.DOSSIER,
                        taskPhase = phase,
                        progressReportId = "intake-${submission.commitSha.take(12)}",
                        reason = "Agent response intake recorded",
                    ),
                    detail = "Response intake started for ${submission.responseId}",
                ),
            )
            when (inProgress) {
                is TransitionResult.Applied -> {
                    version = inProgress.value.recordVersion
                    attemptState = inProgress.value.value.state
                }
                is TransitionResult.Rejected -> return inProgress.error.message
            }
        }

        if (attemptState == AttemptState.IN_PROGRESS) {
            val submitted = boundary.transitionAttempt(
                TransitionAttemptCommand(
                    taskId = submission.taskId,
                    expectedRecordVersion = version,
                    attemptId = submission.responseId,
                    expectedState = AttemptState.IN_PROGRESS,
                    targetState = AttemptState.SUBMITTED,
                    actor = TransitionActor.SYSTEM,
                    evidence = AttemptTransitionContext(
                        profile = TaskProfile.DOSSIER,
                        taskPhase = phase,
                        submissionId = submission.commitSha,
                        reason = "Response commit recorded on response branch",
                    ),
                    detail = "commit=${submission.commitSha.take(12)}",
                ),
            )
            if (submitted is TransitionResult.Rejected) {
                return submitted.error.message
            }
        }
        return null
    }

    /**
     * Records the Response Gate verdict: `SUBMITTED -> VALIDATED` (accepted) or
     * `SUBMITTED -> REJECTED` (refused).
     */
    suspend fun onValidationRecorded(
        validation: ValidationRecord,
        failureReason: String?,
    ): String? {
        val snapshot = boundary.getSnapshot(validation.taskId) ?: return null
        val attempt = snapshot.attempts.firstOrNull { it.attemptId == validation.responseId } ?: return null
        if (attempt.state != AttemptState.SUBMITTED) return null

        val target = if (validation.accepted) AttemptState.VALIDATED else AttemptState.REJECTED
        val res = boundary.transitionAttempt(
            TransitionAttemptCommand(
                taskId = validation.taskId,
                expectedRecordVersion = snapshot.recordVersion,
                attemptId = validation.responseId,
                expectedState = AttemptState.SUBMITTED,
                targetState = target,
                actor = TransitionActor.SYSTEM,
                evidence = AttemptTransitionContext(
                    profile = TaskProfile.DOSSIER,
                    taskPhase = snapshot.phase,
                    appValidationId = validation.recordId.takeIf { validation.accepted },
                    isAgentCompletionReportOnly = false,
                    reason = if (validation.accepted) {
                        "Response gate R1-R10 passed"
                    } else {
                        failureReason?.ifBlank { "Response gate refused submission" } ?: "Response gate refused submission"
                    },
                ),
                detail = if (validation.accepted) {
                    "validation=${validation.recordId}"
                } else {
                    "gates_failed=${validation.gatesFailed.joinToString(",")}"
                },
            ),
        )
        return (res as? TransitionResult.Rejected)?.error?.message
    }

    /**
     * Records an authenticated operator's sign-off decision on a `VALIDATED` attempt.
     *
     * Note: P0.2 §2 lists `VALIDATED -> SIGNED_OFF` for acceptance and `any open -> CANCELLED`
     * for operator termination of an open attempt (while `SUBMITTED -> REJECTED` covers gate
     * rejection). Mapping operator refusal after `VALIDATED` to [AttemptState.CANCELLED] keeps
     * the attempt permanently immutable (ATT-2) while honoring the approved transition table.
     */
    suspend fun onSignOffRecorded(
        taskId: String,
        responseId: String,
        decision: SignOffDecision,
        record: SignOffRecord,
        boundCommitSha: String,
        reason: String?,
    ): String? {
        val snapshot = boundary.getSnapshot(taskId) ?: return null
        val attempt = snapshot.attempts.firstOrNull { it.attemptId == responseId } ?: return null
        if (attempt.state != AttemptState.VALIDATED) {
            return "Attempt $responseId is ${attempt.state.wireName}; expected VALIDATED for sign-off."
        }
        val target = if (decision == SignOffDecision.ACCEPT) AttemptState.SIGNED_OFF else AttemptState.CANCELLED
        val effectiveReason = reason?.takeIf { it.isNotBlank() }
            ?: if (decision == SignOffDecision.ACCEPT) {
                "Operator accepted validated response"
            } else {
                "Operator rejected validated response"
            }
        val res = boundary.transitionAttempt(
            TransitionAttemptCommand(
                taskId = taskId,
                expectedRecordVersion = snapshot.recordVersion,
                attemptId = responseId,
                expectedState = AttemptState.VALIDATED,
                targetState = target,
                actor = TransitionActor.OPERATOR,
                evidence = AttemptTransitionContext(
                    profile = TaskProfile.DOSSIER,
                    taskPhase = snapshot.phase,
                    operatorSubject = record.operatorSubject,
                    boundCommitSha = boundCommitSha,
                    reason = effectiveReason,
                ),
                detail = if (decision == SignOffDecision.ACCEPT) {
                    "sign_off_accepted=${record.recordId}; operator=${record.operatorSubject}"
                } else {
                    "sign_off_rejected=${record.recordId}; operator=${record.operatorSubject}"
                },
            ),
        )
        return (res as? TransitionResult.Rejected)?.error?.message
    }

    /**
     * Verifies that the boundary allows transferring [responseId] (dossier profile and
     * attempt in `SIGNED_OFF` or already `QUEUED` from a prior refused transfer attempt).
     */
    suspend fun checkTransferReady(taskId: String, responseId: String): String? {
        val snapshot = boundary.getSnapshot(taskId) ?: return null
        if (snapshot.profile != TaskProfile.DOSSIER) {
            return "Task $taskId uses profile ${snapshot.profile.wireName}, not dossier (ATT-3)."
        }
        unfinishedExclusionReason(snapshot.operations)?.let { return it }
        val attempt = snapshot.attempts.firstOrNull { it.attemptId == responseId } ?: return null
        if (attempt.state != AttemptState.SIGNED_OFF && attempt.state != AttemptState.QUEUED) {
            return "Attempt $responseId is ${attempt.state.wireName}; only SIGNED_OFF attempts may be transferred."
        }
        return null
    }

    /**
     * Transitions the attempt `SIGNED_OFF -> QUEUED` (enforcing dossier profile per ATT-3) and
     * records a `STARTED` transfer operation before committing onto the task branch.
     */
    suspend fun beginTransfer(
        taskId: String,
        responseId: String,
        submissionCommitSha: String,
    ): TransferPrep {
        val snapshot = boundary.getSnapshot(taskId) ?: return TransferPrep.Untracked
        if (snapshot.profile != TaskProfile.DOSSIER) {
            return TransferPrep.Refused("Task $taskId uses profile ${snapshot.profile.wireName}, not dossier (ATT-3).")
        }
        unfinishedExclusionReason(snapshot.operations)?.let { return TransferPrep.Refused(it) }
        val attempt = snapshot.attempts.firstOrNull { it.attemptId == responseId } ?: return TransferPrep.Untracked
        var version = snapshot.recordVersion

        if (attempt.state == AttemptState.SIGNED_OFF) {
            val queued = boundary.transitionAttempt(
                TransitionAttemptCommand(
                    taskId = taskId,
                    expectedRecordVersion = version,
                    attemptId = responseId,
                    expectedState = AttemptState.SIGNED_OFF,
                    targetState = AttemptState.QUEUED,
                    actor = TransitionActor.SYSTEM,
                    evidence = AttemptTransitionContext(
                        profile = TaskProfile.DOSSIER,
                        taskPhase = snapshot.phase,
                        reason = "Queued signed-off response for transfer",
                    ),
                    detail = "response=$responseId; commit=${submissionCommitSha.take(12)}",
                ),
            )
            version = when (queued) {
                is TransitionResult.Applied -> queued.value.recordVersion
                is TransitionResult.Rejected -> return TransferPrep.Refused(queued.error.message)
            }
        } else if (attempt.state != AttemptState.QUEUED) {
            return TransferPrep.Refused("Attempt $responseId is ${attempt.state.wireName}; cannot queue for transfer.")
        }

        val opId = "transfer-$taskId-$responseId-v$version"
        return when (
            val op = boundary.recordOperation(
                RecordOperationCommand(
                    taskId = taskId,
                    expectedRecordVersion = version,
                    operationId = opId,
                    operationType = OP_TRANSFER_RESPONSE,
                    initialState = OperationState.STARTED,
                    intentRecorded = true,
                    actor = TransitionActor.SYSTEM,
                    detail = "Transferring response $responseId into task branch",
                ),
            )
        ) {
            is TransitionResult.Applied -> TransferPrep.Ready(opId)
            is TransitionResult.Rejected -> TransferPrep.Refused(op.error.message)
        }
    }

    /**
     * Records the transfer outcome in `TaskTransitionBoundary` (operation + attempt + attention).
     */
    suspend fun onTransferOutcome(
        taskId: String,
        responseId: String,
        operationId: String?,
        outcome: TransferOutcome,
    ) {
        val snapshot = boundary.getSnapshot(taskId) ?: return
        var version = snapshot.recordVersion
        val attempt = snapshot.attempts.firstOrNull { it.attemptId == responseId }

        when (outcome.status) {
            TransferStatus.TRANSFERRED -> {
                val headSha = outcome.record?.resultingTaskHeadSha
                if (operationId != null) {
                    val res = boundary.transitionOperation(
                        TransitionOperationCommand(
                            taskId = taskId,
                            expectedRecordVersion = version,
                            operationId = operationId,
                            expectedState = OperationState.STARTED,
                            targetState = OperationState.SUCCEEDED,
                            actor = TransitionActor.SYSTEM,
                            evidence = OperationTransitionContext(
                                effectConfirmed = true,
                                reason = "Transfer committed and verified on task branch",
                            ),
                            disposition = OperationDisposition.OBSERVED,
                            detail = "head=${headSha.orEmpty().take(12)}",
                        ),
                    )
                    if (res is TransitionResult.Applied) version = res.value.recordVersion
                }
                if (attempt != null && attempt.state == AttemptState.QUEUED) {
                    val res = boundary.transitionAttempt(
                        TransitionAttemptCommand(
                            taskId = taskId,
                            expectedRecordVersion = version,
                            attemptId = responseId,
                            expectedState = AttemptState.QUEUED,
                            targetState = AttemptState.TRANSFERRED,
                            actor = TransitionActor.SYSTEM,
                            evidence = AttemptTransitionContext(
                                profile = TaskProfile.DOSSIER,
                                taskPhase = snapshot.phase,
                                gateTPassed = true,
                                reason = "Gate T passed and transfer verified",
                            ),
                            detail = "transfer=${outcome.record?.recordId.orEmpty()}",
                        ),
                    )
                    if (res is TransitionResult.Applied) version = res.value.recordVersion
                }
                if (!headSha.isNullOrBlank()) {
                    boundary.recordStep(
                        RecordStepCommand(
                            taskId = taskId,
                            expectedRecordVersion = version,
                            eventKind = "transfer_completed",
                            summary = "Transferred $responseId",
                            detail = "task_head_sha=${headSha.take(12)}",
                            actor = TransitionActor.SYSTEM,
                        ),
                    )
                }
            }

            TransferStatus.CONFLICT -> {
                val reason = outcome.conflicts.joinToString("; ") { "${it.path}: ${it.reason}" }
                    .ifBlank { "Transfer conflict" }
                if (operationId != null) {
                    val res = boundary.transitionOperation(
                        TransitionOperationCommand(
                            taskId = taskId,
                            expectedRecordVersion = version,
                            operationId = operationId,
                            expectedState = OperationState.STARTED,
                            targetState = OperationState.FAILED,
                            actor = TransitionActor.SYSTEM,
                            evidence = OperationTransitionContext(confirmedFailure = true, reason = reason),
                            detail = reason,
                        ),
                    )
                    if (res is TransitionResult.Applied) version = res.value.recordVersion
                }
                if (attempt != null && attempt.state == AttemptState.QUEUED) {
                    val res = boundary.transitionAttempt(
                        TransitionAttemptCommand(
                            taskId = taskId,
                            expectedRecordVersion = version,
                            attemptId = responseId,
                            expectedState = AttemptState.QUEUED,
                            targetState = AttemptState.CONFLICT,
                            actor = TransitionActor.SYSTEM,
                            evidence = AttemptTransitionContext(
                                profile = TaskProfile.DOSSIER,
                                taskPhase = snapshot.phase,
                                reason = reason,
                            ),
                            detail = reason,
                        ),
                    )
                    if (res is TransitionResult.Applied) version = res.value.recordVersion
                }
                boundary.recordAttention(
                    RecordAttentionCommand(
                        taskId = taskId,
                        expectedRecordVersion = version,
                        code = "TRANSFER_CONFLICT",
                        message = reason,
                        actor = TransitionActor.SYSTEM,
                    ),
                )
            }

            TransferStatus.FAILED -> {
                val reason = outcome.failures.joinToString("; ") { "${it.gate} ${it.code}: ${it.message}" }
                    .ifBlank { "Transfer failed before confirmation" }
                if (operationId != null) {
                    val res = boundary.transitionOperation(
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
                    if (res is TransitionResult.Applied) version = res.value.recordVersion
                }
                boundary.recordAttention(
                    RecordAttentionCommand(
                        taskId = taskId,
                        expectedRecordVersion = version,
                        code = "TRANSFER_FAILED",
                        message = reason,
                        actor = TransitionActor.SYSTEM,
                    ),
                )
            }

            TransferStatus.REFUSED -> {
                val reason = outcome.failures.joinToString("; ") { "${it.gate} ${it.code}: ${it.message}" }
                    .ifBlank { "Transfer refused by Gate T" }
                if (operationId != null) {
                    val res = boundary.transitionOperation(
                        TransitionOperationCommand(
                            taskId = taskId,
                            expectedRecordVersion = version,
                            operationId = operationId,
                            expectedState = OperationState.STARTED,
                            targetState = OperationState.FAILED,
                            actor = TransitionActor.SYSTEM,
                            evidence = OperationTransitionContext(confirmedFailure = true, reason = reason),
                            detail = reason,
                        ),
                    )
                    if (res is TransitionResult.Applied) version = res.value.recordVersion
                }
                boundary.recordAttention(
                    RecordAttentionCommand(
                        taskId = taskId,
                        expectedRecordVersion = version,
                        code = "TRANSFER_REFUSED",
                        message = reason,
                        actor = TransitionActor.SYSTEM,
                    ),
                )
            }
        }
    }

    /**
     * Checks profile and phase gates before delivery materialization, ensures the delivery
     * record exists, authorizes it (unless still `PAUSED_STALE_BASE` without rebuild
     * authorization), and transitions `COLLECTING -> DELIVERING` (DEL-1, STA-4).
     */
    suspend fun beginDelivery(
        taskId: String,
        targetBranch: String,
        baseSha: String,
        rebuildAuthorized: Boolean,
    ): DeliveryPrep {
        val snapshot = boundary.getSnapshot(taskId) ?: return DeliveryPrep.Untracked
        if (snapshot.profile != TaskProfile.DOSSIER) {
            return DeliveryPrep.Refused("Task $taskId uses profile ${snapshot.profile.wireName}, not dossier.")
        }
        if (snapshot.phase.isTerminal) {
            return DeliveryPrep.Refused("Task $taskId is already terminal (${snapshot.phase.wireName}).")
        }
        if (snapshot.phase != TaskPhase.COLLECTING && snapshot.phase != TaskPhase.DELIVERING) {
            return DeliveryPrep.Refused("Task $taskId cannot deliver from phase ${snapshot.phase.wireName}.")
        }
        unfinishedExclusionReason(snapshot.operations)?.let { return DeliveryPrep.Refused(it) }

        val deliveryId = deliveryIdFor(taskId, targetBranch)
        var version = snapshot.recordVersion
        var phase = snapshot.phase
        var deliveryState = snapshot.latestDelivery?.takeIf { it.deliveryId == deliveryId }?.state

        if (deliveryState == null) {
            val created = boundary.createDelivery(
                CreateDeliveryCommand(
                    taskId = taskId,
                    expectedRecordVersion = version,
                    deliveryId = deliveryId,
                    mode = DELIVERY_MODE_PULL_REQUEST,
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
                is TransitionResult.Rejected -> return DeliveryPrep.Refused(created.error.message)
            }
        }

        if (deliveryState == DeliveryLifecycleState.PAUSED_STALE_BASE) {
            if (!rebuildAuthorized) {
                // Keep delivery PAUSED_STALE_BASE (STA-4); DeliveryManager will also refuse/pause.
                return DeliveryPrep.Ready(deliveryId)
            }
            val reauth = boundary.transitionDelivery(
                TransitionDeliveryCommand(
                    taskId = taskId,
                    expectedRecordVersion = version,
                    deliveryId = deliveryId,
                    expectedState = DeliveryLifecycleState.PAUSED_STALE_BASE,
                    targetState = DeliveryLifecycleState.AUTHORIZED,
                    actor = TransitionActor.OPERATOR,
                    evidence = DeliveryTransitionContext(
                        rebuildAuthorized = true,
                        reason = "Operator authorized rebuild after stale base",
                    ),
                ),
            )
            when (reauth) {
                is TransitionResult.Applied -> {
                    version = reauth.value.recordVersion
                    deliveryState = reauth.value.value.state
                }
                is TransitionResult.Rejected -> return DeliveryPrep.Refused(reauth.error.message)
            }
        }

        if (deliveryState == DeliveryLifecycleState.NOT_STARTED || deliveryState == DeliveryLifecycleState.FAILED) {
            val auth = boundary.transitionDelivery(
                TransitionDeliveryCommand(
                    taskId = taskId,
                    expectedRecordVersion = version,
                    deliveryId = deliveryId,
                    expectedState = deliveryState,
                    targetState = DeliveryLifecycleState.AUTHORIZED,
                    actor = TransitionActor.OPERATOR,
                    evidence = DeliveryTransitionContext(
                        acceptedWorkExists = true,
                        dependenciesSatisfied = true,
                        reason = "Operator initiated delivery to $targetBranch",
                    ),
                ),
            )
            when (auth) {
                is TransitionResult.Applied -> {
                    version = auth.value.recordVersion
                    deliveryState = auth.value.value.state
                }
                is TransitionResult.Rejected -> return DeliveryPrep.Refused(auth.error.message)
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
                is TransitionResult.Rejected -> return DeliveryPrep.Refused(delivering.error.message)
            }
        }
        val opId = "deliver-$taskId-v$version"
        return when (
            val op = boundary.recordOperation(
                RecordOperationCommand(
                    taskId = taskId,
                    expectedRecordVersion = version,
                    operationId = opId,
                    operationType = OP_DELIVER,
                    initialState = OperationState.STARTED,
                    intentRecorded = true,
                    actor = TransitionActor.SYSTEM,
                    detail = "Delivering $taskId to $targetBranch",
                ),
            )
        ) {
            is TransitionResult.Applied -> DeliveryPrep.Ready(deliveryId, opId)
            is TransitionResult.Rejected -> DeliveryPrep.Refused(op.error.message)
        }
    }

    /**
     * Persists the final outcome of [DeliveryManager.deliver] through [TaskTransitionBoundary].
     */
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
        var version = snapshot.recordVersion
        var phase = snapshot.phase
        val delivery = snapshot.latestDelivery?.takeIf { it.deliveryId == deliveryId } ?: return
        var deliveryState = delivery.state

        when (outcome.status) {
            DeliveryStatus.DELIVERED -> {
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
                            evidence = OperationTransitionContext(
                                effectConfirmed = true,
                                reason = "Delivery confirmed via pull request",
                            ),
                            disposition = OperationDisposition.OBSERVED,
                            detail = prNumber?.let { "pr=#$it" } ?: "delivered",
                        ),
                    )
                    if (res is TransitionResult.Applied) version = res.value.recordVersion
                }
                if (deliveryState == DeliveryLifecycleState.AUTHORIZED) {
                    val res = boundary.transitionDelivery(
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
                        ),
                    )
                    if (res is TransitionResult.Applied) {
                        version = res.value.recordVersion
                        deliveryState = res.value.value.state
                    }
                }
                if (deliveryState == DeliveryLifecycleState.PUBLISHING) {
                    val res = boundary.transitionDelivery(
                        TransitionDeliveryCommand(
                            taskId = taskId,
                            expectedRecordVersion = version,
                            deliveryId = deliveryId,
                            expectedState = DeliveryLifecycleState.PUBLISHING,
                            targetState = DeliveryLifecycleState.PUBLISHED_UNVERIFIED,
                            actor = TransitionActor.SYSTEM,
                            evidence = DeliveryTransitionContext(
                                providerCallReturned = true,
                                reason = "Delivery branch commit and PR call returned",
                            ),
                            commitSha = commitSha,
                            pullRequestNumber = prNumber,
                        ),
                    )
                    if (res is TransitionResult.Applied) {
                        version = res.value.recordVersion
                        deliveryState = res.value.value.state
                    }
                }
                if (deliveryState == DeliveryLifecycleState.PUBLISHED_UNVERIFIED) {
                    val res = boundary.transitionDelivery(
                        TransitionDeliveryCommand(
                            taskId = taskId,
                            expectedRecordVersion = version,
                            deliveryId = deliveryId,
                            expectedState = DeliveryLifecycleState.PUBLISHED_UNVERIFIED,
                            targetState = DeliveryLifecycleState.DELIVERED,
                            actor = TransitionActor.SYSTEM,
                            evidence = DeliveryTransitionContext(
                                authoritativelyConfirmed = true,
                                reason = "Delivery verified by Gate P1-P8 and pull request opened",
                            ),
                            commitSha = commitSha,
                            pullRequestNumber = prNumber,
                        ),
                    )
                    if (res is TransitionResult.Applied) {
                        version = res.value.recordVersion
                        deliveryState = res.value.value.state
                    }
                }
                val deliveryBranchSnapshot = boundary.getSnapshot(taskId, DELIVERY_BRANCH_ROLE)
                if ((deliveryBranchSnapshot?.branch?.state ?: BranchState.ABSENT) == BranchState.ABSENT &&
                    !commitSha.isNullOrBlank()
                ) {
                    val res = boundary.transitionBranch(
                        TransitionBranchCommand(
                            taskId = taskId,
                            expectedRecordVersion = version,
                            role = DELIVERY_BRANCH_ROLE,
                            repositorySlug = repository.fullName,
                            fullName = outcome.record.deliveryBranch,
                            baseSha = outcome.record.deliveryBaseSha,
                            expectedState = BranchState.ABSENT,
                            targetState = BranchState.PRESENT,
                            actor = TransitionActor.SYSTEM,
                            evidence = BranchTransitionContext(
                                readBackVerified = true,
                                adoptionVerifiedRcv2 = true,
                                observedHead = commitSha,
                                reason = "Delivery branch verified",
                            ),
                        ),
                    )
                    if (res is TransitionResult.Applied) version = res.value.recordVersion
                }
                if (phase == TaskPhase.DELIVERING && deliveryState == DeliveryLifecycleState.DELIVERED) {
                    boundary.transitionPhase(
                        TransitionPhaseCommand(
                            taskId = taskId,
                            expectedPhase = TaskPhase.DELIVERING,
                            expectedRecordVersion = version,
                            targetPhase = TaskPhase.COMPLETE,
                            actor = TransitionActor.SYSTEM,
                            context = PhaseTransitionEvidence(
                                deliveryConfirmed = true,
                                deliveryRecordId = outcome.record?.recordId ?: deliveryId,
                                reason = "Delivery confirmed via pull request",
                            ),
                            detail = prNumber?.let { "pr=#$it" },
                        ),
                    )
                }
            }

            DeliveryStatus.PAUSED_STALE_MAIN -> {
                val observedTarget = outcome.staleMainRecord?.observedTargetSha ?: "unknown"
                val reason = "Target branch $targetBranch moved to $observedTarget; delivery paused pending rebuild authorization (STA-4)."
                if (operationId != null) {
                    val res = boundary.transitionOperation(
                        TransitionOperationCommand(
                            taskId = taskId,
                            expectedRecordVersion = version,
                            operationId = operationId,
                            expectedState = OperationState.STARTED,
                            targetState = OperationState.FAILED,
                            actor = TransitionActor.SYSTEM,
                            evidence = OperationTransitionContext(confirmedFailure = true, reason = reason),
                            detail = reason,
                        ),
                    )
                    if (res is TransitionResult.Applied) version = res.value.recordVersion
                }
                if (deliveryState == DeliveryLifecycleState.AUTHORIZED || deliveryState == DeliveryLifecycleState.PUBLISHING) {
                    val paused = boundary.transitionDelivery(
                        TransitionDeliveryCommand(
                            taskId = taskId,
                            expectedRecordVersion = version,
                            deliveryId = deliveryId,
                            expectedState = deliveryState,
                            targetState = DeliveryLifecycleState.PAUSED_STALE_BASE,
                            actor = TransitionActor.SYSTEM,
                            evidence = DeliveryTransitionContext(
                                targetBranchMoved = true,
                                reason = reason,
                            ),
                        ),
                    )
                    if (paused is TransitionResult.Applied) {
                        version = paused.value.recordVersion
                    }
                }
                if (phase == TaskPhase.DELIVERING) {
                    val back = boundary.transitionPhase(
                        TransitionPhaseCommand(
                            taskId = taskId,
                            expectedPhase = TaskPhase.DELIVERING,
                            expectedRecordVersion = version,
                            targetPhase = TaskPhase.COLLECTING,
                            actor = TransitionActor.SYSTEM,
                            context = PhaseTransitionEvidence(reason = reason),
                        ),
                    )
                    if (back is TransitionResult.Applied) {
                        version = back.value.recordVersion
                    }
                }
                boundary.recordAttention(
                    RecordAttentionCommand(
                        taskId = taskId,
                        expectedRecordVersion = version,
                        code = "STALE_MAIN_PAUSED",
                        message = reason,
                        actor = TransitionActor.SYSTEM,
                    ),
                )
            }

            DeliveryStatus.CONFLICT, DeliveryStatus.REFUSED, DeliveryStatus.FAILED -> {
                val reason = when (outcome.status) {
                    DeliveryStatus.CONFLICT -> outcome.conflicts.joinToString("; ") { "Conflict on $it" }
                        .ifBlank { "Delivery met a conflict" }
                    else -> outcome.failures.joinToString("; ") { "${it.gate} ${it.code}: ${it.message}" }
                        .ifBlank { "Delivery ended as ${outcome.status}" }
                }
                if (operationId != null) {
                    val isUnknown = outcome.status == DeliveryStatus.FAILED
                    val res = boundary.transitionOperation(
                        TransitionOperationCommand(
                            taskId = taskId,
                            expectedRecordVersion = version,
                            operationId = operationId,
                            expectedState = OperationState.STARTED,
                            targetState = if (isUnknown) OperationState.OUTCOME_UNKNOWN else OperationState.FAILED,
                            actor = TransitionActor.SYSTEM,
                            evidence = if (isUnknown) {
                                OperationTransitionContext(restartOrUnconfirmable = true, reason = reason)
                            } else {
                                OperationTransitionContext(confirmedFailure = true, reason = reason)
                            },
                            disposition = if (isUnknown) OperationDisposition.RESTART else null,
                            detail = reason,
                        ),
                    )
                    if (res is TransitionResult.Applied) version = res.value.recordVersion
                }
                if (phase == TaskPhase.DELIVERING) {
                    val back = boundary.transitionPhase(
                        TransitionPhaseCommand(
                            taskId = taskId,
                            expectedPhase = TaskPhase.DELIVERING,
                            expectedRecordVersion = version,
                            targetPhase = TaskPhase.COLLECTING,
                            actor = TransitionActor.SYSTEM,
                            context = PhaseTransitionEvidence(reason = reason),
                        ),
                    )
                    if (back is TransitionResult.Applied) {
                        version = back.value.recordVersion
                    }
                }
                boundary.recordAttention(
                    RecordAttentionCommand(
                        taskId = taskId,
                        expectedRecordVersion = version,
                        code = "DELIVERY_${outcome.status.name}",
                        message = reason,
                        actor = TransitionActor.SYSTEM,
                    ),
                )
            }
        }
    }

    /**
     * Transitions a `PAUSED_STALE_BASE` delivery back to `AUTHORIZED` after verified operator
     * rebuild authorization (STA-4).
     */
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

    private fun requireApplied(result: TransitionResult<com.inscopexlabs.gitana.bbranch.application.TransitionOutcome<*>>): Long =
        when (result) {
            is TransitionResult.Applied -> result.value.recordVersion
            is TransitionResult.Rejected -> throw IllegalStateException(result.error.message)
        }

    private fun unfinishedExclusionReason(
        operations: List<com.inscopexlabs.gitana.bbranch.application.OperationSnapshot>,
    ): String? {
        val unfinished = operations.firstOrNull {
            it.operationType in EXCLUSION_OPERATION_TYPES && it.state in UNFINISHED_OPERATION_STATES
        } ?: return null
        return "Unfinished ${unfinished.operationType} operation (${unfinished.operationId}) is ${unfinished.state.wireName}; " +
            "reconcile before starting another transfer or delivery."
    }

    sealed class FreezePrep {
        data class Ready(val operationId: String) : FreezePrep()
        data object AlreadyActive : FreezePrep()
        data class Refused(val reason: String) : FreezePrep()
    }

    sealed class TransferPrep {
        data class Ready(val operationId: String) : TransferPrep()
        data object Untracked : TransferPrep()
        data class Refused(val reason: String) : TransferPrep()
    }

    sealed class DeliveryPrep {
        data class Ready(val deliveryId: String, val operationId: String? = null) : DeliveryPrep()
        data object Untracked : DeliveryPrep()
        data class Refused(val reason: String) : DeliveryPrep()
    }

    companion object {
        const val DELIVERY_BRANCH_ROLE: String = "delivery"
        private const val OP_PROVISION_DOSSIER = "provision_dossier"
        private const val OP_TRANSFER_RESPONSE = "transfer_response"
        private const val OP_DELIVER = "deliver"
        private const val DELIVERY_MODE_PULL_REQUEST = "pull_request"

        private val EXCLUSION_OPERATION_TYPES = setOf(OP_TRANSFER_RESPONSE, OP_DELIVER)
        private val UNFINISHED_OPERATION_STATES = setOf(OperationState.STARTED, OperationState.OUTCOME_UNKNOWN)

        private val AWAITING_ACTION_ATTEMPT_STATES = setOf(
            AttemptState.SUBMITTED,
            AttemptState.VALIDATED,
            AttemptState.SIGNED_OFF,
            AttemptState.QUEUED,
        )

        fun responseBranchRole(responseId: String): String = "response:$responseId"

        fun deliveryIdFor(taskId: String, targetBranch: String): String = "delivery-$taskId-$targetBranch"
    }
}
