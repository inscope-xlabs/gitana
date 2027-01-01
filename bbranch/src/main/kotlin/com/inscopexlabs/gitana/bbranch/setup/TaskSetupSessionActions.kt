package com.inscopexlabs.gitana.bbranch.setup

import androidx.lifecycle.SavedStateHandle
import com.inscopexlabs.gitana.bbranch.application.PilotTaskPhase
import com.inscopexlabs.gitana.bbranch.application.deriveStatusLabel
import com.inscopexlabs.gitana.bbranch.application.recovery.CredentialAwareRecoveryCoordinator
import com.inscopexlabs.gitana.bbranch.contract.BuildTaskContract
import com.inscopexlabs.gitana.bbranch.contract.ContractValidator
import com.inscopexlabs.gitana.bbranch.github.CredentialPersistence
import com.inscopexlabs.gitana.bbranch.github.TokenDeleteResult
import com.inscopexlabs.gitana.bbranch.github.TokenWriteResult
import com.inscopexlabs.gitana.bbranch.ledger.AuditEntry
import com.inscopexlabs.gitana.bbranch.ledger.LedgerCategory
import com.inscopexlabs.gitana.bbranch.state.TaskState

/**
 * Coordinates credential actions, draft/template lifecycle actions, state validation,
 * and list refreshes for [TaskSetupViewModel].
 */
internal class TaskSetupSessionActions(
    private val savedStateHandle: SavedStateHandle,
    private val draftStore: TaskSetupDraftStore,
    private val templateStore: TemplateStore,
    private val validator: ContractValidator,
    private val credentialPersistence: CredentialPersistence,
    private val credentialRecovery: CredentialAwareRecoveryCoordinator?,
    private val loader: TaskSetupLoader,
    private val freezer: TaskSetupContractFreezer,
) {

    suspend fun saveToken(
        callbacks: ProvisionCallbacks,
        clearTokenField: () -> Unit,
    ) {
        when (val result = credentialPersistence.saveCurrent()) {
            is TokenWriteResult.Saved -> {
                callbacks.audit(
                    LedgerCategory.USER_ACTION, "token_saved", "GitHub token saved to secure storage",
                    AuditEntry.ACTOR_USER, null, callbacks.currentState().draft.id,
                )
                clearTokenField()
                callbacks.updateState(
                    callbacks.currentState().copy(
                        notice = SetupNotice.TOKEN_SAVED,
                        failure = null,
                        hasUnsavedTokenInput = false,
                    ),
                )
                credentialRecovery?.resumePendingWork()
            }
            is TokenWriteResult.Failed -> callbacks.report(
                SetupFailure("CREDENTIAL_NOT_SAVED", result.message, !result.keyUnavailable),
            )
        }
        callbacks.recompute()
    }

    suspend fun forgetSavedToken(
        callbacks: ProvisionCallbacks,
        clearTokens: () -> Unit,
    ) {
        when (val result = credentialPersistence.forget()) {
            is TokenDeleteResult.Deleted -> {
                callbacks.audit(
                    LedgerCategory.USER_ACTION, "token_forgotten", "Saved GitHub token removed",
                    AuditEntry.ACTOR_USER, null, callbacks.currentState().draft.id,
                )
                clearTokens()
                callbacks.updateState(
                    callbacks.currentState().copy(
                        notice = SetupNotice.TOKEN_REMOVED,
                        failure = null,
                        hasUnsavedTokenInput = false,
                        uploadedBy = "",
                        access = null,
                    ),
                )
            }
            is TokenDeleteResult.Failed -> callbacks.report(
                SetupFailure("CREDENTIAL_NOT_DELETED", result.message),
            )
        }
        callbacks.recompute()
    }

    suspend fun saveAsTemplate(name: String, draft: TaskSetupDraft, callbacks: ProvisionCallbacks) {
        val value = name.trim()
        if (value.isEmpty()) {
            callbacks.report(SetupFailure("TEMPLATE_NAME_MISSING", "Give the template a name before saving it."))
            return
        }
        val template = TaskTemplate(
            id = "saved-${value.lowercase().replace(" ", "-")}",
            name = value,
            title = draft.title,
            objective = draft.objective,
            description = draft.description,
            deliverables = draft.deliverables,
            successCriteria = draft.successCriteria,
            inputs = draft.inputs,
            approvedWritePaths = draft.approvedWritePaths,
            deniedPaths = draft.deniedPaths,
            builtIn = false,
        )
        runCatching { templateStore.save(template) }
            .onSuccess {
                callbacks.updateState(callbacks.currentState().copy(notice = SetupNotice.TEMPLATE_SAVED))
                callbacks.refreshLists()
            }
            .onFailure {
                callbacks.report(SetupFailure("TEMPLATE_NOT_SAVED", "The template could not be saved: ${it.message}"))
            }
    }

    suspend fun deleteDraft(id: String, callbacks: ProvisionCallbacks) {
        runCatching { draftStore.delete(id) }
            .onSuccess {
                clearDraftKeys()
                callbacks.updateState(TaskSetupUiState())
            }
            .onFailure {
                callbacks.report(SetupFailure("DRAFT_NOT_DELETED", "The draft could not be removed: ${it.message}"))
            }
        callbacks.refreshLists()
    }

    suspend fun closeAndKeepDraft(current: TaskSetupUiState, callbacks: ProvisionCallbacks): Boolean {
        if (current.isEditingProvisioned) {
            savedStateHandle.remove<String>(TaskSetupViewModel.KEY_EDIT_TASK)
            clearDraftKeys()
            callbacks.updateState(TaskSetupUiState())
            return true
        }
        if (current.loaded && current.draft.id.isNotBlank() && current.provisioned == null) {
            runCatching { draftStore.save(current.draft) }.onFailure {
                callbacks.report(SetupFailure("DRAFT_NOT_SAVED", "The draft could not be saved: ${it.message}"))
                return false
            }
        }
        clearDraftKeys()
        callbacks.updateState(current.copy(loaded = false))
        return true
    }

    suspend fun discardDraftAndClose(id: String, callbacks: ProvisionCallbacks): Boolean {
        if (id.isBlank()) return true
        val deleted = runCatching { draftStore.delete(id) }
        if (deleted.isFailure) {
            callbacks.report(
                SetupFailure("DRAFT_NOT_DELETED", "The draft could not be removed: ${deleted.exceptionOrNull()?.message}"),
            )
            return false
        }
        callbacks.audit(
            LedgerCategory.USER_ACTION, "draft_discarded", "Draft discarded",
            AuditEntry.ACTOR_USER, null, id,
        )
        clearDraftKeys()
        callbacks.updateState(TaskSetupUiState())
        callbacks.refreshLists()
        return true
    }

    fun applyCopiedDraft(draft: TaskSetupDraft, current: TaskSetupUiState): TaskSetupUiState {
        savedStateHandle.remove<String>(TaskSetupViewModel.KEY_EDIT_TASK)
        savedStateHandle[TaskSetupViewModel.KEY_DRAFT] = draft.id
        savedStateHandle[TaskSetupViewModel.KEY_STEP] = SetupStep.REPOSITORY.wireName
        return current.copy(
            draft = draft,
            step = SetupStep.REPOSITORY,
            editingTaskId = null,
            editingBaseSha = "",
            editingBranch = "",
            editingBranchHeadSha = "",
            updateRefusal = null,
            failure = null,
            published = null,
            provisioned = null,
            contractPreview = null,
            provisionedTaskIdToOpen = null,
            loaded = true,
            notice = SetupNotice.DRAFT_SAVED,
        )
    }

    fun recomputeState(state: TaskSetupUiState, hasToken: Boolean): TaskSetupUiState {
        val contractIssues = validator.validate(freezer.currentContract(state))
        val nextPhase = when {
            state.provisioned != null -> PilotTaskPhase.ACTIVE
            state.draft.publishedDigest != null && state.published?.taskId == state.draft.id -> PilotTaskPhase.FROZEN
            else -> PilotTaskPhase.DRAFT
        }
        return state.copy(
            issues = TaskSetupValidation.issues(
                state.draft, hasToken, contractIssues, state.credentialStatus, state.hasUnsavedTokenInput,
            ),
            taskPhase = nextPhase,
            taskStatusLabel = deriveStatusLabel(nextPhase, state.provisioned, TaskState(), "", "", ""),
        )
    }

    fun validateForSubmit(state: TaskSetupUiState, hasToken: Boolean): Pair<BuildTaskContract?, TaskSetupUiState?> {
        val contract = freezer.currentContract(state)
        val issues = validator.validate(contract)
        if (issues.isNotEmpty()) {
            val updated = state.copy(
                issues = TaskSetupValidation.issues(
                    state.draft, hasToken, issues, state.credentialStatus, state.hasUnsavedTokenInput,
                ),
            )
            return null to updated
        }
        return contract to null
    }

    suspend fun refreshLists(current: TaskSetupUiState, includeHistory: Boolean): TaskSetupUiState {
        val lists = loader.loadLists(includeHistory)
        val history = lists.history
        return if (history != null) {
            current.copy(
                drafts = lists.drafts,
                templates = lists.templates,
                repositoryHistory = history.entries,
                repositoryHistoryStatus = history.status,
                repositoryHistoryErrorMessage = history.errorMessage,
            )
        } else {
            current.copy(drafts = lists.drafts, templates = lists.templates)
        }
    }

    private fun clearDraftKeys() {
        savedStateHandle.remove<String>(TaskSetupViewModel.KEY_DRAFT)
        savedStateHandle.remove<String>(TaskSetupViewModel.KEY_STEP)
    }
}
