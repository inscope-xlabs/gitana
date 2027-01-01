package com.inscopexlabs.gitana.bbranch.setup

import androidx.lifecycle.SavedStateHandle
import com.inscopexlabs.gitana.bbranch.application.PilotTaskPhase
import com.inscopexlabs.gitana.bbranch.application.ProvisionedTaskRepository
import com.inscopexlabs.gitana.bbranch.contract.ContractBlock
import com.inscopexlabs.gitana.bbranch.github.BBranchGitHubPort
import com.inscopexlabs.gitana.bbranch.github.CredentialPersistence
import com.inscopexlabs.gitana.bbranch.ledger.AuditEntry
import com.inscopexlabs.gitana.bbranch.provision.ContractProvisioner
import com.inscopexlabs.gitana.bbranch.provision.OperationJournal
import com.inscopexlabs.gitana.bbranch.provision.TaskUpdatePreconditions
import com.inscopexlabs.gitana.bbranch.provision.TaskUpdateRefusal
import com.inscopexlabs.gitana.bbranch.provision.TaskUpdateRefusalReason
import com.inscopexlabs.gitana.bbranch.provision.TaskUpdateRefusedException
import com.inscopexlabs.gitana.bbranch.state.DeliveryState
import com.inscopexlabs.gitana.bbranch.state.ExecutionState
import com.inscopexlabs.gitana.bbranch.state.PatchDeliveryStatus
import com.inscopexlabs.gitana.bbranch.state.RepositoryState
import com.inscopexlabs.gitana.bbranch.state.TaskState

/**
 * Coordinates updating an already-provisioned task to a new contract revision (CON-7)
 * on the same branch while preserving precondition checks and revision numbering.
 */
internal class TaskSetupUpdateCoordinator(
    private val savedStateHandle: SavedStateHandle,
    private val gitHub: BBranchGitHubPort,
    private val provisioner: ContractProvisioner?,
    private val credentialPersistence: CredentialPersistence,
    private val provisionedTaskRepository: ProvisionedTaskRepository?,
    private val operationJournal: OperationJournal?,
    private val freezer: TaskSetupContractFreezer,
    private val copyCoordinator: TaskSetupCopyCoordinator,
) {

    suspend fun updateTask(
        editingId: String,
        callbacks: ProvisionCallbacks,
    ) {
        val worker = provisioner ?: return
        val repo = provisionedTaskRepository ?: run {
            callbacks.report(
                SetupFailure(
                    "UPDATE_UNAVAILABLE",
                    "The task repository is not configured, so updates cannot be saved.",
                    retryable = false,
                ),
            )
            return
        }

        callbacks.updateState(
            callbacks.currentState().copy(
                busy = true,
                failure = null,
                updateRefusal = null,
                provisionedTaskIdToOpen = null,
            ),
        )
        credentialPersistence.awaitLoaded()

        val record = runCatching { repo.load(editingId) }.getOrNull()
        if (record == null) {
            val missing = TaskUpdateRefusal(
                reason = TaskUpdateRefusalReason.TASK_NOT_FOUND,
                message = "The provisioned task '$editingId' could not be found. Copy as a new task instead.",
            )
            callbacks.updateState(
                callbacks.currentState().copy(
                    busy = false,
                    updateRefusal = missing,
                    failure = SetupFailure(missing.reason.code, missing.message, retryable = false),
                ),
            )
            callbacks.recompute()
            return
        }

        val refusal = TaskUpdatePreconditions.evaluate(record, gitHub, operationJournal)
        if (refusal != null) {
            callbacks.updateState(
                callbacks.currentState().copy(
                    busy = false,
                    updateRefusal = refusal,
                    failure = SetupFailure(refusal.reason.code, refusal.message, retryable = false),
                ),
            )
            callbacks.recompute()
            return
        }

        val currentDraft = callbacks.currentState().draft
        val pinnedContract = TaskSetupContractBuilder.build(
            draft = currentDraft,
            executionId = record.provisioned.executionId,
            branch = record.provisioned.branch,
            baseRevision = record.provisioned.baseCommitSha,
        )
        val frozenJson = when (val result = freezer.freezeAsBtc13(pinnedContract)) {
            is FreezeResult.Frozen -> result.json
            is FreezeResult.Failed -> {
                callbacks.updateState(callbacks.currentState().copy(busy = false))
                callbacks.report(result.failure)
                callbacks.recompute()
                return
            }
        }

        val frozenBaseSha = freezer.extractBaseSha(frozenJson)
            .ifBlank { record.provisioned.baseCommitSha }
        val frozenContract = pinnedContract.copy(
            contract = ContractBlock(version = "1.3"),
            repository = pinnedContract.repository.copy(baseRevision = frozenBaseSha),
            frozenJson = frozenJson,
        )

        val revisions = runCatching { repo.listContractRevisions(record.taskId) }.getOrDefault(emptyList())
        val nextRevision = maxOf(2, (revisions.maxOfOrNull { it.revision } ?: 1) + 1)
        val inputs = currentDraft.inputs
            .filter { input ->
                input.content.isNotEmpty() ||
                    input.digest == null ||
                    input.digest == TaskSetupContractBuilder.digestOf(input.content)
            }
            .associate { input -> input.path to input.content }

        runCatching {
            worker.update(
                contract = frozenContract,
                expectedBranchHeadSha = record.provisioned.branchHeadSha,
                revision = nextRevision,
                previousDigestVoided = record.provisioned.contractDigest,
                previousWrittenPaths = record.provisioned.writtenPaths,
                inputs = inputs,
            )
        }.onSuccess { updatedTask ->
            credentialPersistence.clearRejectedState()
            copyCoordinator.keepInputs(record.taskId, inputs) { category, event, summary, detail, subjectId ->
                callbacks.audit(category, event, summary, AuditEntry.ACTOR_SYSTEM, detail, subjectId)
            }
            val persistResult = runCatching {
                repo.update(
                    taskId = record.taskId,
                    expectedRecordVersion = record.recordVersion,
                    eventKind = "contract_updated",
                    eventDetail = "Updated contract to revision $nextRevision",
                ) { existing ->
                    existing.copy(
                        phase = PilotTaskPhase.ACTIVE,
                        provisioned = updatedTask,
                        taskState = TaskState(
                            execution = ExecutionState.READY,
                            delivery = DeliveryState.PENDING,
                            repository = RepositoryState.BRANCH_CREATED,
                            patchStatus = PatchDeliveryStatus.NOT_RECEIVED,
                        ),
                        frozenContractJson = frozenJson,
                        deliveryText = "",
                        patchText = "",
                        patchAttempt = 0,
                        lastPatchMetadata = null,
                        stagedPatchFiles = emptyList(),
                        attestation = null,
                        archive = null,
                    )
                }
            }
            if (persistResult.isFailure) {
                callbacks.updateState(callbacks.currentState().copy(busy = false))
                callbacks.report(
                    SetupFailure(
                        "TASK_PROGRESS_NOT_SAVED",
                        "The updated task contract could not be saved: " +
                            persistResult.exceptionOrNull()?.message,
                    ),
                )
                callbacks.recompute()
                return@onSuccess
            }
            savedStateHandle.remove<String>(TaskSetupViewModel.KEY_EDIT_TASK)
            savedStateHandle.remove<String>(TaskSetupViewModel.KEY_DRAFT)
            savedStateHandle.remove<String>(TaskSetupViewModel.KEY_STEP)
            callbacks.updateState(
                callbacks.currentState().copy(
                    provisioned = updatedTask,
                    published = null,
                    editingTaskId = null,
                    editingBaseSha = "",
                    editingBranch = "",
                    editingBranchHeadSha = "",
                    updateRefusal = null,
                    notice = SetupNotice.TASK_UPDATED,
                    busy = false,
                    provisionedTaskIdToOpen = updatedTask.taskId,
                ),
            )
            callbacks.refreshLists()
            callbacks.recompute()
        }.onFailure { failure ->
            callbacks.updateState(callbacks.currentState().copy(busy = false))
            if (failure is TaskUpdateRefusedException) {
                callbacks.updateState(
                    callbacks.currentState().copy(
                        updateRefusal = failure.refusal,
                        failure = SetupFailure(failure.refusal.reason.code, failure.refusal.message, retryable = false),
                    ),
                )
            } else {
                callbacks.reportProviderFailure(
                    "TASK_NOT_UPDATED",
                    "The task could not be updated: ",
                    failure,
                )
            }
            callbacks.recompute()
        }
    }
}
