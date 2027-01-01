package com.inscopexlabs.gitana.bbranch.ui.task

import com.inscopexlabs.gitana.bbranch.application.GuidedSetupTransitionAdapter
import com.inscopexlabs.gitana.bbranch.application.StagedPatchFileSummary
import com.inscopexlabs.gitana.bbranch.contract.BuildTaskContract
import com.inscopexlabs.gitana.bbranch.delivery.patch.AdmittedPatchSet
import com.inscopexlabs.gitana.bbranch.delivery.patch.OperatorAuthorization
import com.inscopexlabs.gitana.bbranch.delivery.patch.PatchAdmissionOutcome
import com.inscopexlabs.gitana.bbranch.delivery.patch.PatchAdmissionService
import com.inscopexlabs.gitana.bbranch.delivery.patch.PatchApplicationOutcome
import com.inscopexlabs.gitana.bbranch.delivery.patch.PatchApplicationService
import com.inscopexlabs.gitana.bbranch.github.BBranchGitHubPort
import com.inscopexlabs.gitana.bbranch.setup.SetupFailure
import com.inscopexlabs.gitana.bbranch.setup.SetupNotice
import com.inscopexlabs.gitana.bbranch.state.DeliveryState
import com.inscopexlabs.gitana.bbranch.state.ExecutionState
import com.inscopexlabs.gitana.bbranch.state.PatchDeliveryStatus
import com.inscopexlabs.gitana.bbranch.state.RepositoryState

/**
 * Coordinates Phase A non-mutating patch admission and Phase B atomic patch application.
 */
internal class TaskPatchCoordinator(
    private val gitHub: BBranchGitHubPort,
    private val patchAdmission: PatchAdmissionService,
    private val patchApplication: PatchApplicationService,
    private val transitionAdapter: GuidedSetupTransitionAdapter?,
    private val clock: () -> Long,
) {

    suspend fun validatePatch(
        contract: BuildTaskContract,
        callbacks: TaskCallbacks,
    ) {
        val current = callbacks.currentState()
        val nextAttempt = current.patchAttempt + 1
        callbacks.updateState(
            current.copy(
                busy = true,
                failure = null,
                patchAttempt = nextAttempt,
                admittedPatch = null,
                patchRejections = emptyList(),
                taskState = current.taskState.copy(
                    execution = ExecutionState.VALIDATING,
                    delivery = DeliveryState.SUBMITTED,
                    patchStatus = PatchDeliveryStatus.PATCH_ADMISSION,
                ),
            ),
        )
        when (
            val outcome = patchAdmission.admit(
                rawPatchText = current.patchText,
                inputMethod = current.patchInputMethod,
                contract = contract,
                provisionedTask = current.provisioned,
                attempt = nextAttempt,
            )
        ) {
            is PatchAdmissionOutcome.Accepted -> {
                val admitted = outcome.admitted
                val latest = callbacks.currentState()
                callbacks.setDerivedState(
                    latest.copy(
                        admittedPatch = admitted,
                        lastPatchMetadata = admitted.metadata,
                        patchRejections = emptyList(),
                        patchAuditEvents = (latest.patchAuditEvents + admitted.auditEvents).distinctBy {
                            it.timestampMillis.toString() + it.type.name + it.message
                        },
                        persistedStagedPatchFiles = admitted.stagedFiles.map { file ->
                            StagedPatchFileSummary(file.path, file.kind, file.validationState)
                        },
                        taskState = latest.taskState.copy(
                            execution = ExecutionState.COMPLETION_REPORTED,
                            delivery = DeliveryState.CHECKS_PASSED,
                            patchStatus = PatchDeliveryStatus.PATCH_READY_FOR_REVIEW,
                        ),
                        notice = SetupNotice.PATCH_ADMITTED,
                    ),
                )
                callbacks.persistSnapshot("patch_validated", "Patch admitted (attempt $nextAttempt)")
                callbacks.updateState(callbacks.currentState().copy(busy = false))
            }

            is PatchAdmissionOutcome.Rejected -> {
                val first = outcome.rejections.firstOrNull()
                val latest = callbacks.currentState()
                callbacks.setDerivedState(
                    latest.copy(
                        admittedPatch = null,
                        lastPatchMetadata = outcome.metadata,
                        patchRejections = outcome.rejections,
                        patchAuditEvents = (latest.patchAuditEvents + outcome.auditEvents).distinctBy {
                            it.timestampMillis.toString() + it.type.name + it.message
                        },
                        persistedStagedPatchFiles = emptyList(),
                        taskState = latest.taskState.copy(
                            execution = ExecutionState.COMPLETION_REPORTED,
                            delivery = DeliveryState.CHECKS_FAILED,
                            patchStatus = PatchDeliveryStatus.PATCH_REJECTED,
                        ),
                        failure = first?.let {
                            SetupFailure(it.code.name, it.message, retryable = it.retryable)
                        },
                    ),
                )
                callbacks.persistSnapshot("patch_rejected", "Patch rejected (attempt $nextAttempt)")
                callbacks.updateState(callbacks.currentState().copy(busy = false))
            }
        }
    }

    suspend fun applyPatch(
        admitted: AdmittedPatchSet,
        contract: BuildTaskContract,
        callbacks: TaskCallbacks,
    ) {
        val current = callbacks.currentState()
        val operatorLogin = current.uploadedBy.ifBlank {
            runCatching { gitHub.readAuthenticatedUser() }.getOrDefault("operator")
        }
        val authorization = OperatorAuthorization(
            operatorLogin = operatorLogin,
            authorizedAtMillis = clock(),
            patchSetId = admitted.metadata.patchSetId,
            payloadSha256 = admitted.metadata.payloadSha256,
            stagedTreeDigest = admitted.preview.stagedTreeDigest,
        )
        callbacks.updateState(
            current.copy(
                busy = true,
                failure = null,
                taskState = current.taskState.copy(patchStatus = PatchDeliveryStatus.PATCH_APPLYING),
            ),
        )
        when (val result = patchApplication.apply(admitted, contract, authorization)) {
            is PatchApplicationOutcome.Applied -> {
                val latest = callbacks.currentState()
                callbacks.setDerivedState(
                    latest.copy(
                        provisioned = latest.provisioned?.copy(branchHeadSha = result.commitSha),
                        uploadedBy = operatorLogin,
                        commitSha = result.commitSha,
                        attestation = result.attestation,
                        lastPatchMetadata = result.metadata,
                        patchRejections = emptyList(),
                        patchAuditEvents = (latest.patchAuditEvents + result.auditEvents).distinctBy {
                            it.timestampMillis.toString() + it.type.name + it.message
                        },
                        persistedStagedPatchFiles = admitted.stagedFiles.map { file ->
                            StagedPatchFileSummary(file.path, file.kind, file.validationState)
                        },
                        taskState = latest.taskState.copy(
                            execution = ExecutionState.COMPLETION_REPORTED,
                            delivery = DeliveryState.DELIVERED,
                            repository = RepositoryState.BRANCH_UPDATED,
                            patchStatus = PatchDeliveryStatus.PATCH_COMMITTED,
                        ),
                        notice = SetupNotice.PATCH_APPLIED,
                    ),
                )
                callbacks.persistSnapshot("patch_applied", "Applied patch commit ${result.commitSha.take(12)}")
                callbacks.updateState(callbacks.currentState().copy(busy = false))
            }

            is PatchApplicationOutcome.Failed -> {
                val latest = callbacks.currentState()
                callbacks.setDerivedState(
                    latest.copy(
                        patchRejections = listOf(result.rejection),
                        patchAuditEvents = (latest.patchAuditEvents + result.auditEvents).distinctBy {
                            it.timestampMillis.toString() + it.type.name + it.message
                        },
                        taskState = latest.taskState.copy(
                            delivery = DeliveryState.CHECKS_FAILED,
                            patchStatus = PatchDeliveryStatus.PATCH_REJECTED,
                        ),
                        failure = SetupFailure(
                            code = result.rejection.code.name,
                            message = result.rejection.message,
                            retryable = result.rejection.retryable,
                        ),
                    ),
                )
                callbacks.persistSnapshot(
                    "patch_apply_failed",
                    "Patch application failed: ${result.rejection.code.name}",
                )
                runCatching {
                    transitionAdapter?.onDeliveryFailed(
                        taskId = latest.taskId,
                        code = result.rejection.code.name,
                        reason = result.rejection.message,
                    )
                }
                callbacks.updateState(callbacks.currentState().copy(busy = false))
            }
        }
    }
}
