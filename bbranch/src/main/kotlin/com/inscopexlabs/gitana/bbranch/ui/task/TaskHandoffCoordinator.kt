package com.inscopexlabs.gitana.bbranch.ui.task

import com.inscopexlabs.gitana.bbranch.application.ProvisionedTaskRepository
import com.inscopexlabs.gitana.bbranch.contract.BuildTaskContract
import com.inscopexlabs.gitana.bbranch.github.BBranchGitHubPort
import com.inscopexlabs.gitana.bbranch.github.CredentialPersistence
import com.inscopexlabs.gitana.bbranch.provision.ProvisionedTask
import com.inscopexlabs.gitana.bbranch.rorg.HandoffAccessProvider
import com.inscopexlabs.gitana.bbranch.rorg.HandoffAccessResult
import com.inscopexlabs.gitana.bbranch.setup.SetupFailure
import com.inscopexlabs.gitana.bbranch.setup.TaskInputStore
import com.inscopexlabs.gitana.bbranch.setup.TaskPackageExportPreparation
import com.inscopexlabs.gitana.bbranch.setup.TaskPackageExportPrepareResult
import com.inscopexlabs.gitana.bbranch.setup.TaskPackageExporter
import com.inscopexlabs.gitana.bbranch.task.TaskIdentityGenerator
import kotlinx.coroutines.CancellationException

internal sealed interface ExportPrepareOutcome {
    data class Ready(val preparation: TaskPackageExportPreparation) : ExportPrepareOutcome
    data class Failed(val failure: SetupFailure) : ExportPrepareOutcome
}

/**
 * Resolves optional repository access blocks for handoff text and prepares task package exports.
 */
internal class TaskHandoffCoordinator(
    private val taskId: String,
    private val provisionedTaskRepository: ProvisionedTaskRepository,
    private val gitHub: BBranchGitHubPort,
    private val credentialPersistence: CredentialPersistence,
    private val identity: TaskIdentityGenerator,
    private val inputStore: TaskInputStore,
    private val handoffAccess: HandoffAccessProvider?,
) {

    suspend fun loadAccessEnabled(): Boolean? = handoffAccess?.isEnabled(taskId)

    suspend fun saveAccessEnabled(enabled: Boolean) {
        handoffAccess?.setEnabled(taskId, enabled)
    }

    suspend fun fetchAccessBlock(
        task: ProvisionedTask,
        contract: BuildTaskContract,
        frozenContractJson: String?,
    ): HandoffAccessResult {
        val access = handoffAccess ?: return HandoffAccessResult.Unavailable("Access is not configured.")
        return try {
            access.accessFor(task, contract, frozenContractJson)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            HandoffAccessResult.Unavailable("Access could not be requested.")
        }
    }

    suspend fun prepareExport(): ExportPrepareOutcome {
        credentialPersistence.awaitLoaded()
        val record = runCatching { provisionedTaskRepository.load(taskId) }.getOrNull()
            ?: return ExportPrepareOutcome.Failed(
                SetupFailure(
                    code = "EXPORT_TASK_NOT_FOUND",
                    message = "The task to export could not be found.",
                    retryable = false,
                ),
            )
        return when (
            val result = TaskPackageExporter.fromProvisionedRecord(
                record = record,
                readInputFile = { repository, branch, path -> gitHub.downloadFile(repository, branch, path) },
                identity = identity,
                storedInputs = inputStore.load(record.taskId),
            )
        ) {
            is TaskPackageExportPrepareResult.Refused -> ExportPrepareOutcome.Failed(
                SetupFailure(
                    code = "EXPORT_REFUSED",
                    message = result.reason,
                    retryable = true,
                ),
            )
            is TaskPackageExportPrepareResult.Ready -> ExportPrepareOutcome.Ready(result.preparation)
        }
    }

    fun applyCopyPendingExport(
        state: TaskUiState,
        copy: ((String) -> Boolean)?,
    ): TaskUiState {
        val pending = state.pendingExport ?: return state
        return if (copy != null && copy(pending.renderedJson)) {
            state.copy(pendingExport = null, notice = com.inscopexlabs.gitana.bbranch.setup.SetupNotice.TASK_EXPORTED_COPIED, failure = null)
        } else {
            state.copy(
                pendingExport = null,
                failure = SetupFailure("EXPORT_NOT_COPIED", "The task package could not be copied to the clipboard."),
            )
        }
    }

    fun applySharePendingExport(
        state: TaskUiState,
        share: ((String, String) -> Boolean)?,
    ): TaskUiState {
        val pending = state.pendingExport ?: return state
        return if (share != null && share(pending.title, pending.renderedJson)) {
            state.copy(pendingExport = null, notice = com.inscopexlabs.gitana.bbranch.setup.SetupNotice.TASK_EXPORTED_SHARED, failure = null)
        } else {
            state.copy(
                pendingExport = null,
                failure = SetupFailure("EXPORT_NOT_SHARED", "The task package could not be handed to another application."),
            )
        }
    }
}
