package com.inscopexlabs.gitana.bbranch.v31.workflow

import com.inscopexlabs.gitana.bbranch.application.CreateTaskCommand
import com.inscopexlabs.gitana.bbranch.application.PhaseTransitionEvidence
import com.inscopexlabs.gitana.bbranch.application.RecordAttentionCommand
import com.inscopexlabs.gitana.bbranch.application.RecordOperationCommand
import com.inscopexlabs.gitana.bbranch.application.TaskLifecycleReader
import com.inscopexlabs.gitana.bbranch.application.TaskTransitionBoundary
import com.inscopexlabs.gitana.bbranch.application.TransitionBranchCommand
import com.inscopexlabs.gitana.bbranch.application.TransitionOperationCommand
import com.inscopexlabs.gitana.bbranch.application.TransitionPhaseCommand
import com.inscopexlabs.gitana.bbranch.domain.BranchState
import com.inscopexlabs.gitana.bbranch.domain.BranchTransitionContext
import com.inscopexlabs.gitana.bbranch.domain.OperationState
import com.inscopexlabs.gitana.bbranch.domain.OperationTransitionContext
import com.inscopexlabs.gitana.bbranch.domain.TaskPhase
import com.inscopexlabs.gitana.bbranch.domain.TaskProfile
import com.inscopexlabs.gitana.bbranch.domain.TransitionActor
import com.inscopexlabs.gitana.bbranch.domain.TransitionResult
import com.inscopexlabs.gitana.bbranch.model.RepositoryRef
import com.inscopexlabs.gitana.bbranch.provision.OperationDisposition
import com.inscopexlabs.gitana.bbranch.v31.records.TaskBaselineRecord

/**
 * Handles dossier freeze and provisioning lifecycle transitions through [TaskTransitionBoundary].
 */
internal class V31FreezeTransitions(
    private val boundary: TaskTransitionBoundary,
) {
    suspend fun checkDossierProfile(taskId: String): String? {
        val snapshot = boundary.getSnapshot(taskId) ?: return null
        return if (snapshot.profile != TaskProfile.DOSSIER) {
            "Task $taskId uses profile ${snapshot.profile.wireName}, not dossier."
        } else {
            null
        }
    }

    suspend fun beginFreeze(
        repository: RepositoryRef,
        taskId: String,
        title: String,
        baseSha: String,
        contractDigest: String,
        operatorSubject: String,
    ): V31TransitionAdapter.FreezePrep {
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
                is TransitionResult.Rejected -> return V31TransitionAdapter.FreezePrep.Refused(res.error.message)
            }
            version = freezeFromDraft(taskId, created.recordVersion, contractDigest, operatorSubject)
                ?: return V31TransitionAdapter.FreezePrep.Refused(
                    "Unable to freeze task $taskId.",
                )
        } else {
            if (existing.profile != TaskProfile.DOSSIER) {
                return V31TransitionAdapter.FreezePrep.Refused(
                    "Task $taskId uses profile ${existing.profile.wireName}, not dossier.",
                )
            }
            if (existing.phase == TaskPhase.ACTIVE || existing.phase == TaskPhase.COLLECTING || existing.phase == TaskPhase.DELIVERING) {
                return V31TransitionAdapter.FreezePrep.AlreadyActive
            }
            if (existing.phase.isTerminal) {
                return V31TransitionAdapter.FreezePrep.Refused(
                    "Task $taskId is terminal (${existing.phase.wireName}) and cannot be frozen.",
                )
            }
            version = existing.recordVersion
            if (existing.phase == TaskPhase.DRAFT) {
                val res = boundary.transitionPhase(
                    freezeCommand(taskId, version, contractDigest, operatorSubject),
                )
                version = when (res) {
                    is TransitionResult.Applied -> res.value.recordVersion
                    is TransitionResult.Rejected -> return V31TransitionAdapter.FreezePrep.Refused(res.error.message)
                }
            }
        }

        val opId = "provision-dossier-$taskId-v$version"
        return when (
            val op = boundary.recordOperation(
                RecordOperationCommand(
                    taskId = taskId,
                    expectedRecordVersion = version,
                    operationId = opId,
                    operationType = V31TransitionSupport.OP_PROVISION_DOSSIER,
                    initialState = OperationState.STARTED,
                    intentRecorded = true,
                    actor = TransitionActor.SYSTEM,
                    detail = "Provisioning dossier branch for ${repository.fullName}",
                ),
            )
        ) {
            is TransitionResult.Applied -> V31TransitionAdapter.FreezePrep.Ready(opId)
            is TransitionResult.Rejected -> V31TransitionAdapter.FreezePrep.Refused(op.error.message)
        }
    }

    private suspend fun freezeFromDraft(
        taskId: String,
        version: Long,
        contractDigest: String,
        operatorSubject: String,
    ): Long? {
        val res = boundary.transitionPhase(freezeCommand(taskId, version, contractDigest, operatorSubject))
        return (res as? TransitionResult.Applied)?.value?.recordVersion
    }

    private fun freezeCommand(
        taskId: String,
        version: Long,
        contractDigest: String,
        operatorSubject: String,
    ): TransitionPhaseCommand = TransitionPhaseCommand(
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
    )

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

    suspend fun completeFreeze(
        repository: RepositoryRef,
        baseline: TaskBaselineRecord,
        operationId: String,
        headSha: String,
    ) {
        val snapshot = boundary.getSnapshot(baseline.taskId) ?: return
        var version = snapshot.recordVersion
        val phase = snapshot.phase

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
            version = V31TransitionSupport.requireApplied(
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
            V31TransitionSupport.requireApplied(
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
}
