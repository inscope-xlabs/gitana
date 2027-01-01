package com.inscopexlabs.gitana.bbranch.setup

import com.inscopexlabs.gitana.bbranch.application.ProvisionedTaskRecord
import com.inscopexlabs.gitana.bbranch.application.ProvisionedTaskRepository
import com.inscopexlabs.gitana.bbranch.contract.Json
import com.inscopexlabs.gitana.bbranch.contract.asObject
import com.inscopexlabs.gitana.bbranch.github.BBranchGitHubPort
import com.inscopexlabs.gitana.bbranch.ledger.LedgerCategory
import com.inscopexlabs.gitana.bbranch.task.TaskIdentityGenerator
import com.inscopexlabs.gitana.bbranch.ui.workspace.TaskDuplicator
import com.inscopexlabs.gitana.bbranch.v31.contract.Btc12Contract

internal sealed interface CopyProvisionedOutcome {
    data class Copied(val draftId: String) : CopyProvisionedOutcome
    data class Refused(val message: String) : CopyProvisionedOutcome
    data class Failed(val failure: SetupFailure) : CopyProvisionedOutcome
}

internal sealed interface DraftCopyOutcome {
    data class Saved(val draft: TaskSetupDraft) : DraftCopyOutcome
    data class Failed(val failure: SetupFailure) : DraftCopyOutcome
}

/**
 * Handles copying existing drafts, provisioned tasks, and dossier contracts into fresh drafts,
 * as well as reading and keeping task input files.
 */
internal class TaskSetupCopyCoordinator(
    private val draftStore: TaskSetupDraftStore,
    private val provisionedTaskRepository: ProvisionedTaskRepository?,
    private val inputStore: TaskInputStore,
    private val gitHub: BBranchGitHubPort,
    private val identity: TaskIdentityGenerator,
    private val clock: () -> Long,
) {

    suspend fun copyFromDraft(draftId: String): TaskSetupDraft? {
        val source = draftStore.load(draftId) ?: return null
        val taskId = identity.newTaskId()
        return TaskDuplicator.fromDraft(
            source = source,
            newTaskId = taskId,
            newExecutionId = identity.newExecutionId(taskId),
            nowMillis = clock(),
            targetStep = SetupStep.TASK,
        )
    }

    suspend fun copyProvisionedTask(taskId: String): CopyProvisionedOutcome {
        val record = runCatching { provisionedTaskRepository?.load(taskId) }.getOrNull()
            ?: return CopyProvisionedOutcome.Failed(
                SetupFailure("TASK_NOT_FOUND", "The task to copy could not be found.", retryable = false),
            )
        val inputs = loadVerifiedInputs(record, inputStore, gitHub, identity)
        if (inputs.missing.isNotEmpty()) {
            val message = "The task was not copied. These inputs could not be read: " +
                inputs.missing.joinToString(", ") + "."
            return CopyProvisionedOutcome.Refused(message)
        }
        val source = TaskSetupContractBuilder.fromFrozenRecord(record, inputs.contents)
        val newTaskId = identity.newTaskId()
        val copied = source.copy(
            id = newTaskId,
            executionId = identity.newExecutionId(newTaskId),
            updatedAtMillis = clock(),
        )
        return runCatching { draftStore.save(copied) }
            .fold(
                onSuccess = { CopyProvisionedOutcome.Copied(copied.id) },
                onFailure = { failure ->
                    CopyProvisionedOutcome.Failed(
                        SetupFailure("DRAFT_NOT_SAVED", "The copied draft could not be saved: " + failure.message),
                    )
                },
            )
    }

    suspend fun copyDossierTask(
        taskId: String,
        repositorySlug: String,
        contractText: String?,
    ): DraftCopyOutcome {
        val newTaskId = identity.newTaskId()
        val newExecutionId = identity.newExecutionId(newTaskId)
        val parsed = contractText?.takeIf { it.isNotBlank() }?.let { raw ->
            runCatching { Btc12Contract.parse(raw) }.getOrNull()
                ?: runCatching {
                    val obj = Json.parse(raw).asObject()
                    if (obj != null) Btc12Contract(obj) else null
                }.getOrNull()
        }
        val copied = if (parsed != null) {
            TaskDuplicator.fromDossierContract(
                contract = parsed,
                newTaskId = newTaskId,
                newExecutionId = newExecutionId,
                nowMillis = clock(),
                repositoryFallback = repositorySlug,
            )
        } else {
            TaskSetupDraft(
                id = newTaskId,
                executionId = newExecutionId,
                repository = repositorySlug,
                title = taskId,
                step = SetupStep.REPOSITORY,
                publishedDigest = null,
                updatedAtMillis = clock(),
            )
        }
        return saveCopiedDraft(copied)
    }

    suspend fun copyAsNewTask(source: TaskSetupDraft): DraftCopyOutcome {
        val newTaskId = identity.newTaskId()
        val copied = source.copy(
            id = newTaskId,
            executionId = identity.newExecutionId(newTaskId),
            step = SetupStep.REPOSITORY,
            publishedDigest = null,
            updatedAtMillis = clock(),
        )
        return saveCopiedDraft(copied)
    }

    suspend fun loadFrozenInputs(record: ProvisionedTaskRecord): Map<String, String> =
        loadVerifiedInputs(record, inputStore, gitHub, identity).contents

    suspend fun keepInputs(
        taskId: String,
        inputs: Map<String, String>,
        onFailure: (category: LedgerCategory, event: String, summary: String, detail: String?, subjectId: String) -> Unit,
    ) {
        runCatching { inputStore.save(taskId, inputs) }
            .onFailure { failure ->
                onFailure(
                    LedgerCategory.NOTIFICATION,
                    "inputs_not_kept",
                    "The task inputs could not be kept on the device",
                    failure.message?.take(MAX_AUDIT_DETAIL),
                    taskId,
                )
            }
    }

    private suspend fun saveCopiedDraft(copied: TaskSetupDraft): DraftCopyOutcome =
        runCatching { draftStore.save(copied) }
            .fold(
                onSuccess = { DraftCopyOutcome.Saved(copied) },
                onFailure = { failure ->
                    DraftCopyOutcome.Failed(
                        SetupFailure("DRAFT_NOT_SAVED", "The copied draft could not be saved: " + failure.message),
                    )
                },
            )

    private companion object {
        const val MAX_AUDIT_DETAIL: Int = 300
    }
}
