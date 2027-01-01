package com.inscopexlabs.gitana.bbranch.ui.task

import com.inscopexlabs.gitana.bbranch.application.ProvisionedTaskRepository
import com.inscopexlabs.gitana.bbranch.delivery.ArchiveVerification
import com.inscopexlabs.gitana.bbranch.delivery.DeliveryOutcome
import com.inscopexlabs.gitana.bbranch.delivery.DeliveryPipeline
import com.inscopexlabs.gitana.bbranch.delivery.VerifiedArchive
import com.inscopexlabs.gitana.bbranch.delivery.patch.AdmittedPatchSet
import com.inscopexlabs.gitana.bbranch.delivery.patch.PatchAdmissionOutcome
import com.inscopexlabs.gitana.bbranch.delivery.patch.PatchAdmissionService
import com.inscopexlabs.gitana.bbranch.delivery.patch.PatchRejection
import com.inscopexlabs.gitana.bbranch.github.CredentialPersistence
import com.inscopexlabs.gitana.bbranch.setup.SetupNotice
import com.inscopexlabs.gitana.bbranch.state.DeliveryState
import com.inscopexlabs.gitana.bbranch.state.ExecutionState
import com.inscopexlabs.gitana.bbranch.state.PatchDeliveryStatus
import com.inscopexlabs.gitana.bbranch.ui.workspace.TokenWaitingBannerState

/**
 * Loads a provisioned task record and re-validates uncommitted delivery/patch inputs and archive integrity.
 */
internal class TaskLoader(
    private val taskId: String,
    private val provisionedTaskRepository: ProvisionedTaskRepository,
    private val deliveryPipeline: DeliveryPipeline,
    private val patchAdmission: PatchAdmissionService,
    private val archive: VerifiedArchive?,
    private val credentialPersistence: CredentialPersistence,
) {

    suspend fun loadState(
        current: TaskUiState,
        tokenWaiting: TokenWaitingBannerState?,
    ): TaskUiState {
        val loadedRecord = runCatching { provisionedTaskRepository.load(taskId) }.getOrNull()
            ?: return current.copy(
                taskId = taskId,
                loaded = true,
                notFound = true,
                busy = false,
                primaryAction = null,
            )

        val frozenContract = TaskStateDeriver.buildContractFromRecord(loadedRecord)
        val isTextCommitted = loadedRecord.commitSha.isNotBlank() &&
            loadedRecord.deliveryText.isNotBlank() &&
            (loadedRecord.taskState.delivery == DeliveryState.DELIVERED ||
                loadedRecord.patchText.isBlank())
        val isPatchCommitted = loadedRecord.commitSha.isNotBlank() &&
            (loadedRecord.taskState.patchStatus == PatchDeliveryStatus.PATCH_COMMITTED ||
                loadedRecord.taskState.patchStatus == PatchDeliveryStatus.ARTIFACTS_VERIFIED)

        var restoredTaskState = loadedRecord.taskState
        var restoredOutcome: DeliveryOutcome? = null
        var restoredAdmittedPatch: AdmittedPatchSet? = null
        var restoredRejections: List<PatchRejection> = emptyList()

        if (loadedRecord.deliveryText.isNotBlank() &&
            (isTextCommitted || restoredTaskState.delivery != DeliveryState.PENDING)
        ) {
            val freshOutcome = deliveryPipeline.run(loadedRecord.deliveryText, frozenContract)
            restoredOutcome = freshOutcome
            if (!isTextCommitted) {
                restoredTaskState = restoredTaskState.copy(
                    delivery = if (freshOutcome.accepted) DeliveryState.CHECKS_PASSED else DeliveryState.CHECKS_FAILED,
                )
            }
        } else if (loadedRecord.commitSha.isBlank() &&
            restoredTaskState.delivery == DeliveryState.CHECKS_PASSED &&
            loadedRecord.patchText.isBlank()
        ) {
            restoredTaskState = restoredTaskState.copy(delivery = DeliveryState.PENDING)
        }

        val patchWasChecked = restoredTaskState.patchStatus in setOf(
            PatchDeliveryStatus.PATCH_ADMISSION,
            PatchDeliveryStatus.PATCH_READY_FOR_REVIEW,
            PatchDeliveryStatus.PATCH_AUTHORIZED,
            PatchDeliveryStatus.PATCH_REJECTED,
        ) || (loadedRecord.patchText.isNotBlank() && restoredTaskState.delivery == DeliveryState.CHECKS_PASSED)
        if (loadedRecord.patchText.isNotBlank() && !isPatchCommitted && patchWasChecked) {
            credentialPersistence.awaitLoaded()
            val recheckAttempt = loadedRecord.patchAttempt.coerceAtLeast(1)
            when (
                val outcome = runCatching {
                    patchAdmission.admit(
                        rawPatchText = loadedRecord.patchText,
                        inputMethod = loadedRecord.patchInputMethod,
                        contract = frozenContract,
                        provisionedTask = loadedRecord.provisioned,
                        attempt = recheckAttempt,
                    )
                }.getOrNull()
            ) {
                is PatchAdmissionOutcome.Accepted -> {
                    restoredAdmittedPatch = outcome.admitted
                    restoredRejections = emptyList()
                    restoredTaskState = restoredTaskState.copy(
                        execution = ExecutionState.COMPLETION_REPORTED,
                        delivery = DeliveryState.CHECKS_PASSED,
                        patchStatus = PatchDeliveryStatus.PATCH_READY_FOR_REVIEW,
                    )
                }
                is PatchAdmissionOutcome.Rejected -> {
                    restoredAdmittedPatch = null
                    restoredRejections = outcome.rejections
                    restoredTaskState = restoredTaskState.copy(
                        execution = ExecutionState.COMPLETION_REPORTED,
                        delivery = DeliveryState.CHECKS_FAILED,
                        patchStatus = PatchDeliveryStatus.PATCH_REJECTED,
                    )
                }
                null -> {
                    restoredAdmittedPatch = null
                    restoredRejections = emptyList()
                    restoredTaskState = restoredTaskState.copy(
                        delivery = DeliveryState.SUBMITTED,
                        patchStatus = PatchDeliveryStatus.PATCH_RECEIVED,
                    )
                }
            }
        }

        val restoredArchiveVerification: ArchiveVerification? =
            if (loadedRecord.archive != null && archive != null) {
                runCatching { archive?.verify(loadedRecord.taskId, loadedRecord.provisioned.executionId) }.getOrNull()
            } else {
                null
            }
        if (loadedRecord.archive != null && archive != null && restoredArchiveVerification?.verified != true) {
            restoredTaskState = restoredTaskState.copy(
                execution = if (restoredTaskState.execution == ExecutionState.COMPLETED) {
                    ExecutionState.VALIDATING
                } else {
                    restoredTaskState.execution
                },
                patchStatus = if (restoredTaskState.patchStatus == PatchDeliveryStatus.ARTIFACTS_VERIFIED) {
                    PatchDeliveryStatus.PATCH_COMMITTED
                } else {
                    restoredTaskState.patchStatus
                },
            )
        }

        val contractUpdatedOnReload = current.provisioned != null &&
            current.provisioned.contractDigest != loadedRecord.provisioned.contractDigest
        return TaskStateDeriver.withDerived(
            current.copy(
                taskId = loadedRecord.taskId,
                loaded = true,
                notFound = false,
                busy = false,
                provisioned = loadedRecord.provisioned,
                contract = frozenContract,
                frozenContractJson = loadedRecord.frozenContractJson,
                deliveryText = loadedRecord.deliveryText,
                deliveryOutcome = restoredOutcome,
                correctionPrompt = null,
                taskState = restoredTaskState,
                attestation = loadedRecord.attestation,
                archive = loadedRecord.archive,
                archiveVerification = restoredArchiveVerification,
                commitSha = loadedRecord.commitSha,
                uploadedBy = loadedRecord.uploadedBy,
                selectedTransport = loadedRecord.selectedTransport,
                patchText = loadedRecord.patchText,
                patchInputMethod = loadedRecord.patchInputMethod,
                patchAttempt = loadedRecord.patchAttempt,
                admittedPatch = restoredAdmittedPatch,
                lastPatchMetadata = loadedRecord.lastPatchMetadata,
                patchRejections = restoredRejections,
                patchAuditEvents = loadedRecord.patchAuditEvents,
                persistedStagedPatchFiles = loadedRecord.stagedPatchFiles,
                recordVersion = loadedRecord.recordVersion,
                taskPhase = loadedRecord.phase,
                tokenWaiting = tokenWaiting,
                notice = if (contractUpdatedOnReload) SetupNotice.TASK_UPDATED else current.notice,
                failure = null,
            ),
        )
    }
}
