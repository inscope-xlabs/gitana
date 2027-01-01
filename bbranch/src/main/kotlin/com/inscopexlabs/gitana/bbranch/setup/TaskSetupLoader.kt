package com.inscopexlabs.gitana.bbranch.setup

import androidx.lifecycle.SavedStateHandle
import com.inscopexlabs.gitana.bbranch.application.PilotTaskPhase
import com.inscopexlabs.gitana.bbranch.application.ProvisionedTaskRepository
import com.inscopexlabs.gitana.bbranch.application.TaskStatusLabel
import com.inscopexlabs.gitana.bbranch.provision.TaskUpdateRefusal
import com.inscopexlabs.gitana.bbranch.provision.TaskUpdateRefusalReason
import com.inscopexlabs.gitana.bbranch.task.TaskIdentityGenerator

internal data class StartLoadOutcome(
    val nextState: TaskSetupUiState,
    val draftToSave: TaskSetupDraft? = null,
)

internal data class WizardLists(
    val drafts: List<DraftSummary>,
    val templates: List<TaskTemplate>,
    val history: RepositoryHistorySnapshot?,
)

/**
 * Loads initial wizard state for new drafts, resumed drafts, and editing provisioned tasks,
 * and reads saved draft/template lists.
 */
internal class TaskSetupLoader(
    private val savedStateHandle: SavedStateHandle,
    private val draftStore: TaskSetupDraftStore,
    private val publishedStore: PublishedContractStore,
    private val templateStore: TemplateStore,
    private val provisionedTaskRepository: ProvisionedTaskRepository?,
    private val repositoryService: TaskSetupRepositoryService,
    private val copyCoordinator: TaskSetupCopyCoordinator,
    private val identity: TaskIdentityGenerator,
    private val clock: () -> Long,
) {

    suspend fun loadForStart(
        draftId: String?,
        editTaskId: String?,
        current: TaskSetupUiState,
    ): StartLoadOutcome? {
        if (editTaskId != null) {
            return loadProvisionedForEdit(editTaskId, current)
        }
        return loadDraftOrNew(draftId, current)
    }

    private suspend fun loadProvisionedForEdit(
        editTaskId: String,
        current: TaskSetupUiState,
    ): StartLoadOutcome? {
        if (current.loaded && current.editingTaskId == editTaskId && current.draft.id == editTaskId) {
            return null
        }
        val record = runCatching { provisionedTaskRepository?.load(editTaskId) }.getOrNull()
        val historySnapshot = repositoryService.loadHistorySnapshot()
        if (record == null) {
            val missing = TaskUpdateRefusal(
                reason = TaskUpdateRefusalReason.TASK_NOT_FOUND,
                message = "The provisioned task '$editTaskId' could not be found.",
            )
            savedStateHandle[TaskSetupViewModel.KEY_EDIT_TASK] = editTaskId
            savedStateHandle.remove<String>(TaskSetupViewModel.KEY_DRAFT)
            return StartLoadOutcome(
                nextState = current.copy(
                    loaded = true,
                    editingTaskId = editTaskId,
                    editingBaseSha = "",
                    editingBranch = "",
                    editingBranchHeadSha = "",
                    updateRefusal = missing,
                    failure = SetupFailure(missing.reason.code, missing.message, retryable = false),
                    step = SetupStep.REPOSITORY,
                    repositoryHistory = historySnapshot.entries,
                    repositoryHistoryStatus = historySnapshot.status,
                    repositoryHistoryErrorMessage = historySnapshot.errorMessage,
                ),
            )
        }

        val loadedInputContents = copyCoordinator.loadFrozenInputs(record)
        val copyDraft = TaskSetupContractBuilder.fromFrozenRecord(record, loadedInputContents)
        val resumed = savedStateHandle.get<String>(TaskSetupViewModel.KEY_EDIT_TASK) == editTaskId
        val step = savedStep(resumed) ?: SetupStep.REPOSITORY
        savedStateHandle[TaskSetupViewModel.KEY_EDIT_TASK] = editTaskId
        savedStateHandle[TaskSetupViewModel.KEY_STEP] = step.wireName
        savedStateHandle.remove<String>(TaskSetupViewModel.KEY_DRAFT)

        return StartLoadOutcome(
            nextState = current.copy(
                draft = copyDraft,
                step = step,
                issues = emptyList(),
                access = null,
                busy = false,
                contractPreview = null,
                published = null,
                provisioned = null,
                uploadedBy = record.uploadedBy,
                taskPhase = record.phase,
                taskStatusLabel = record.statusLabel(),
                provisionedTaskIdToOpen = null,
                editingTaskId = editTaskId,
                editingBaseSha = record.provisioned.baseCommitSha,
                editingBranch = record.provisioned.branch,
                editingBranchHeadSha = record.provisioned.branchHeadSha,
                updateRefusal = null,
                loaded = true,
                notice = null,
                failure = null,
                repositoryHistory = historySnapshot.entries,
                repositoryHistoryStatus = historySnapshot.status,
                repositoryHistoryErrorMessage = historySnapshot.errorMessage,
            ),
        )
    }

    private suspend fun loadDraftOrNew(
        draftId: String?,
        current: TaskSetupUiState,
    ): StartLoadOutcome? {
        savedStateHandle.remove<String>(TaskSetupViewModel.KEY_EDIT_TASK)
        val existing = draftId?.let { id -> draftStore.load(id) }
        if (draftId != null &&
            current.loaded &&
            !current.isEditingProvisioned &&
            current.draft.id == draftId &&
            current.provisioned == null &&
            existing != null
        ) {
            return null
        }
        val loadedProvisioned = if (existing == null && draftId != null) {
            runCatching { provisionedTaskRepository?.load(draftId) }.getOrNull()
        } else {
            null
        }
        val base = existing ?: loadedProvisioned?.let { recovered ->
            TaskSetupDraft(
                id = recovered.taskId,
                executionId = recovered.provisioned.executionId,
                repository = recovered.provisioned.repository,
                title = recovered.provisioned.title,
                deliverables = recovered.provisioned.deliverables.map { item ->
                    DraftDeliverable(
                        path = item.path,
                        mediaType = item.mediaType,
                        required = item.required,
                    )
                },
                publishedDigest = recovered.provisioned.contractDigest,
                step = SetupStep.REVIEW,
            )
        } ?: newDraft()
        val historySnapshot = repositoryService.loadHistorySnapshot()
        val draft = if (existing == null && loadedProvisioned == null && base.repository.isBlank()) {
            historySnapshot.entries.firstOrNull()?.repository?.let { base.copy(repository = it) } ?: base
        } else {
            base
        }
        val storedPublished = draft.publishedDigest?.let { publishedStore.load(draft.id) }
            ?.takeIf { it.digest == draft.publishedDigest }
        val effectivePublished = storedPublished ?: loadedProvisioned?.frozenContractJson
            ?.takeIf { it.isNotBlank() }
            ?.let { frozenJson ->
                PublishedContract(
                    taskId = draft.id,
                    repository = loadedProvisioned.provisioned.repository,
                    branch = loadedProvisioned.provisioned.branch,
                    title = loadedProvisioned.provisioned.title,
                    contractJson = frozenJson,
                    digest = loadedProvisioned.provisioned.contractDigest,
                    publishedAtMillis = loadedProvisioned.createdAtMillis,
                )
            }

        val resumed = savedStateHandle.get<String>(TaskSetupViewModel.KEY_DRAFT) == draft.id
        val step = savedStep(resumed) ?: if (loadedProvisioned != null) SetupStep.REVIEW else draft.step
        savedStateHandle[TaskSetupViewModel.KEY_DRAFT] = draft.id
        savedStateHandle[TaskSetupViewModel.KEY_STEP] = step.wireName

        return StartLoadOutcome(
            nextState = current.copy(
                draft = draft,
                step = step,
                issues = emptyList(),
                access = null,
                busy = false,
                contractPreview = null,
                published = effectivePublished,
                provisioned = loadedProvisioned?.provisioned,
                uploadedBy = loadedProvisioned?.uploadedBy.orEmpty(),
                taskPhase = loadedProvisioned?.phase ?: if (effectivePublished != null) {
                    PilotTaskPhase.FROZEN
                } else {
                    PilotTaskPhase.DRAFT
                },
                taskStatusLabel = if (loadedProvisioned != null) {
                    loadedProvisioned.statusLabel()
                } else {
                    TaskStatusLabel.DRAFT
                },
                provisionedTaskIdToOpen = null,
                editingTaskId = null,
                editingBaseSha = "",
                editingBranch = "",
                editingBranchHeadSha = "",
                updateRefusal = null,
                loaded = true,
                notice = SetupNotice.DRAFT_SAVED,
                failure = null,
                repositoryHistory = historySnapshot.entries,
                repositoryHistoryStatus = historySnapshot.status,
                repositoryHistoryErrorMessage = historySnapshot.errorMessage,
            ),
            draftToSave = if (loadedProvisioned == null) draft else null,
        )
    }

    suspend fun loadLists(includeHistory: Boolean): WizardLists {
        val drafts = runCatching { draftStore.list() }.getOrDefault(emptyList())
        val templates = runCatching { templateStore.list() }.getOrDefault(emptyList())
        val history = if (includeHistory) repositoryService.loadHistorySnapshot() else null
        return WizardLists(drafts = drafts, templates = templates, history = history)
    }

    private fun savedStep(resumed: Boolean): SetupStep? =
        if (resumed) {
            savedStateHandle.get<String>(TaskSetupViewModel.KEY_STEP)?.let { name ->
                SetupStep.entries.firstOrNull { it.wireName == name }
            }
        } else {
            null
        }

    private fun newDraft(): TaskSetupDraft {
        val taskId = identity.newTaskId()
        return TaskSetupDraft(
            id = taskId,
            executionId = identity.newExecutionId(taskId),
            updatedAtMillis = clock(),
        )
    }
}
