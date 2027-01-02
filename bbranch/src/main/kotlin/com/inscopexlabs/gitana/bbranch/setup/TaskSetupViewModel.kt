package com.inscopexlabs.gitana.bbranch.setup

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.inscopexlabs.gitana.bbranch.application.GuidedSetupTransitionAdapter
import com.inscopexlabs.gitana.bbranch.application.PilotTaskPhase
import com.inscopexlabs.gitana.bbranch.application.ProvisionedTaskRecord
import com.inscopexlabs.gitana.bbranch.application.ProvisionedTaskRepository
import com.inscopexlabs.gitana.bbranch.application.TaskStatusLabel
import com.inscopexlabs.gitana.bbranch.application.TaskTransitionBoundary
import com.inscopexlabs.gitana.bbranch.application.deriveStatusLabel
import com.inscopexlabs.gitana.bbranch.contract.Btc13Mapper
import com.inscopexlabs.gitana.bbranch.contract.BuildBranchContract
import com.inscopexlabs.gitana.bbranch.ui.BuildBranchClipboard
import com.inscopexlabs.gitana.bbranch.contract.BuildTaskContract
import com.inscopexlabs.gitana.bbranch.contract.ContractBlock
import com.inscopexlabs.gitana.bbranch.contract.ContractValidator
import com.inscopexlabs.gitana.bbranch.contract.Json
import com.inscopexlabs.gitana.bbranch.contract.MediaTypeInference
import com.inscopexlabs.gitana.bbranch.contract.asObject
import com.inscopexlabs.gitana.bbranch.contract.obj
import com.inscopexlabs.gitana.bbranch.contract.string
import com.inscopexlabs.gitana.bbranch.github.BBranchGitHubPort
import com.inscopexlabs.gitana.bbranch.ledger.AuditEntry
import com.inscopexlabs.gitana.bbranch.ledger.AuditLedger
import com.inscopexlabs.gitana.bbranch.ledger.LedgerCategory
import com.inscopexlabs.gitana.bbranch.ledger.NoOpAuditLedger
import com.inscopexlabs.gitana.bbranch.github.CredentialPersistence
import com.inscopexlabs.gitana.bbranch.github.CredentialStatus
import com.inscopexlabs.gitana.bbranch.github.GitHubProviderException
import com.inscopexlabs.gitana.bbranch.github.GitHubTokenSource
import com.inscopexlabs.gitana.bbranch.github.NoOpCredentialPersistence
import com.inscopexlabs.gitana.bbranch.github.RepositoryAccess
import com.inscopexlabs.gitana.bbranch.github.TokenDeleteResult
import com.inscopexlabs.gitana.bbranch.github.TokenWriteResult
import com.inscopexlabs.gitana.bbranch.model.RepositoryRef
import com.inscopexlabs.gitana.bbranch.provision.ContractProvisioner
import com.inscopexlabs.gitana.bbranch.provision.OperationJournal
import com.inscopexlabs.gitana.bbranch.provision.ProvisionedTask
import com.inscopexlabs.gitana.bbranch.provision.TaskUpdatePreconditions
import com.inscopexlabs.gitana.bbranch.provision.TaskUpdateRefusal
import com.inscopexlabs.gitana.bbranch.provision.TaskUpdateRefusalReason
import com.inscopexlabs.gitana.bbranch.provision.TaskUpdateRefusedException
import com.inscopexlabs.gitana.bbranch.state.DeliveryState
import com.inscopexlabs.gitana.bbranch.state.ExecutionState
import com.inscopexlabs.gitana.bbranch.state.PatchDeliveryStatus
import com.inscopexlabs.gitana.bbranch.state.RepositoryState
import com.inscopexlabs.gitana.bbranch.state.TaskState
import com.inscopexlabs.gitana.bbranch.task.TaskIdentityGenerator
import com.inscopexlabs.gitana.bbranch.v31.github.GitHubOperatorIdentityVerifier
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.time.Instant

/**
 * What the last successful operation of the setup or task workspace did.
 */
enum class SetupNotice {

    /** The draft was saved. */
    DRAFT_SAVED,

    /** The connection to the repository was checked. */
    CONNECTION_CHECKED,

    /** The template was applied to the draft. */
    TEMPLATE_APPLIED,

    /** The template was saved by the operator. */
    TEMPLATE_SAVED,

    /** The contract was published and frozen. */
    CONTRACT_PUBLISHED,

    /** The task branch was provisioned from the frozen contract. */
    TASK_PROVISIONED,

    /** The provisioned task was updated with a new contract revision and voiding handoff. */
    TASK_UPDATED,

    /** The agent instructions were copied to the clipboard. */
    INSTRUCTIONS_COPIED,

    /** The agent instructions were handed to another application. */
    INSTRUCTIONS_SHARED,

    /** The agent confirmed that it started. */
    AGENT_STARTED,

    /** The delivery was committed to the branch. */
    DELIVERY_COMMITTED,

    /** The collected files were verified on the device. */
    ARCHIVE_VERIFIED,

    /** The collected files could not be verified. */
    ARCHIVE_NOT_VERIFIED,

    /** The task branch was deleted and the files stay on the device. */
    BRANCH_DELETED,

    /** The changes of a tier A agent passed the policy. */
    TIER_A_ACCEPTED,

    /** The changes of a tier A agent broke the policy. */
    TIER_A_REFUSED,

    /** A patch passed Phase A non-mutating admission and awaits operator confirmation. */
    PATCH_ADMITTED,

    /** An authorized patch was atomically committed and verified on the task branch. */
    PATCH_APPLIED,

    /** The GitHub token was encrypted and saved on the device. */
    TOKEN_SAVED,

    /** The saved GitHub token and its Keystore key were removed from the device. */
    TOKEN_REMOVED,

    /** The task was exported as a package JSON to the clipboard. */
    TASK_EXPORTED_COPIED,

    /** The task was exported as a package JSON via the share sheet. */
    TASK_EXPORTED_SHARED,
}

/**
 * The failure of an operation of the setup or task workspace.
 *
 * @property code the stable code of the failure.
 * @property message what went wrong, in plain language.
 * @property retryable true when repeating the operation is safe.
 */
data class SetupFailure(
    val code: String,
    val message: String,
    val retryable: Boolean = true,
)

/**
 * Everything the setup wizard draws.
 */
data class TaskSetupUiState(
    val step: SetupStep = SetupStep.REPOSITORY,
    val draft: TaskSetupDraft = TaskSetupDraft(id = ""),
    val issues: List<SetupIssue> = emptyList(),
    val drafts: List<DraftSummary> = emptyList(),
    val templates: List<TaskTemplate> = emptyList(),
    val repositoryHistory: List<RepositoryHistoryEntry> = emptyList(),
    val repositoryHistoryStatus: RepositoryHistoryStatus = RepositoryHistoryStatus.EMPTY,
    val repositoryHistoryErrorMessage: String? = null,
    val credentialStatus: CredentialStatus = CredentialStatus.NO_SAVED_TOKEN,
    val credentialStatusMessage: String? = null,
    val hasSavedToken: Boolean = false,
    val hasUnsavedTokenInput: Boolean = false,
    val access: RepositoryAccess? = null,
    val busy: Boolean = false,
    val notice: SetupNotice? = null,
    val failure: SetupFailure? = null,
    val contractPreview: String? = null,
    val published: PublishedContract? = null,
    val provisioned: ProvisionedTask? = null,
    val uploadedBy: String = "",
    val loaded: Boolean = false,
    val taskPhase: String = PilotTaskPhase.DRAFT,
    val taskStatusLabel: TaskStatusLabel = TaskStatusLabel.DRAFT,
    val provisionedTaskIdToOpen: String? = null,
    val editingTaskId: String? = null,
    val editingBaseSha: String = "",
    val editingBranch: String = "",
    val editingBranchHeadSha: String = "",
    val updateRefusal: TaskUpdateRefusal? = null,
) {
    val isEditingProvisioned: Boolean
        get() = editingTaskId != null
}

/**
 * The ViewModel of the guided setup wizard.
 *
 * Owns draft creation/editing, repository checks, validation, contract freeze (BTC 1.3),
 * branch provisioning, updating an existing provisioned task to a new contract revision,
 * and persistence of the provisioned task to [ProvisionedTaskRepository].
 */
class TaskSetupViewModel(
    private val savedStateHandle: SavedStateHandle,
    private val draftStore: TaskSetupDraftStore,
    private val publishedStore: PublishedContractStore,
    private val templateStore: TemplateStore,
    private val repositoryHistory: RepositoryHistoryStore? = null,
    private val gitHub: BBranchGitHubPort,
    private val tokenSource: GitHubTokenSource,
    private val identity: TaskIdentityGenerator,
    private val validator: ContractValidator = ContractValidator(),
    private val provisioner: ContractProvisioner? = null,
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val credentialPersistence: CredentialPersistence = NoOpCredentialPersistence(),
    private val provisionedTaskRepository: ProvisionedTaskRepository? = null,
    private val inputStore: TaskInputStore = InMemoryTaskInputStore(),
    private val operationJournal: OperationJournal? = null,
    private val clipboard: BuildBranchClipboard? = null,
    private val ledger: AuditLedger = NoOpAuditLedger,
    transitionBoundary: TaskTransitionBoundary? = null,
    private val credentialRecovery: com.inscopexlabs.gitana.bbranch.application.recovery.CredentialAwareRecoveryCoordinator? = null,
) : ViewModel() {

    private val transitionAdapter: GuidedSetupTransitionAdapter? =
        transitionBoundary?.let(::GuidedSetupTransitionAdapter)

    private val _state = MutableStateFlow(TaskSetupUiState())

    val uiState: StateFlow<TaskSetupUiState> = _state.stateIn(
        scope = viewModelScope,
        started = SharingStarted.Eagerly,
        initialValue = TaskSetupUiState(),
    )

    private val _token = MutableStateFlow("")
    val token: StateFlow<String> = _token.asStateFlow()

    private val saves = Channel<TaskSetupDraft>(Channel.CONFLATED)

    init {
        viewModelScope.launch {
            for (draft in saves) {
                runCatching { draftStore.save(draft) }
                    .onFailure { failure ->
                        report(SetupFailure("DRAFT_NOT_SAVED", "The draft could not be saved: " + failure.message))
                    }
            }
        }
        viewModelScope.launch {
            combine(
                credentialPersistence.status,
                credentialPersistence.statusMessage,
                credentialPersistence.hasSavedToken,
            ) { status, message, hasSaved ->
                Triple(status, message, hasSaved)
            }.collect { (status, message, hasSaved) ->
                _state.value = _state.value.copy(
                    credentialStatus = status,
                    credentialStatusMessage = message,
                    hasSavedToken = hasSaved,
                )
                recompute()
            }
        }
        viewModelScope.launch {
            credentialPersistence.load()
        }
    }

    /**
     * Opens the wizard on [draftId], on a copy of provisioned [editTaskId], or creates a new draft when both are null.
     */
    fun start(draftId: String?, editTaskId: String? = null) {
        viewModelScope.launch {
            val current = _state.value
            if (editTaskId != null) {
                if (current.loaded && current.editingTaskId == editTaskId && current.draft.id == editTaskId) {
                    return@launch
                }
                val record = runCatching { provisionedTaskRepository?.load(editTaskId) }.getOrNull()
                val historySnapshot = loadRepositoryHistorySnapshot()
                if (record == null) {
                    val missing = TaskUpdateRefusal(
                        reason = TaskUpdateRefusalReason.TASK_NOT_FOUND,
                        message = "The provisioned task '$editTaskId' could not be found.",
                    )
                    savedStateHandle[KEY_EDIT_TASK] = editTaskId
                    savedStateHandle.remove<String>(KEY_DRAFT)
                    _state.value = _state.value.copy(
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
                    )
                    refreshLists(includeHistory = false)
                    recompute()
                    return@launch
                }

                val loadedInputContents = loadFrozenInputs(record)

                val copyDraft = TaskSetupContractBuilder.fromFrozenRecord(record, loadedInputContents)
                val resumed = savedStateHandle.get<String>(KEY_EDIT_TASK) == editTaskId
                val savedStep = if (resumed) {
                    savedStateHandle.get<String>(KEY_STEP)?.let { name ->
                        SetupStep.entries.firstOrNull { it.wireName == name }
                    }
                } else {
                    null
                }
                val step = savedStep ?: SetupStep.REPOSITORY
                savedStateHandle[KEY_EDIT_TASK] = editTaskId
                savedStateHandle[KEY_STEP] = step.wireName
                savedStateHandle.remove<String>(KEY_DRAFT)

                _state.value = _state.value.copy(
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
                )
                refreshLists(includeHistory = false)
                recompute()
                return@launch
            }

            savedStateHandle.remove<String>(KEY_EDIT_TASK)
            val existing = draftId?.let { id -> draftStore.load(id) }
            if (draftId != null &&
                current.loaded &&
                !current.isEditingProvisioned &&
                current.draft.id == draftId &&
                current.provisioned == null &&
                existing != null
            ) {
                return@launch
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
            val historySnapshot = loadRepositoryHistorySnapshot()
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

            val resumed = savedStateHandle.get<String>(KEY_DRAFT) == draft.id
            val savedStep = if (resumed) {
                savedStateHandle.get<String>(KEY_STEP)?.let { name ->
                    SetupStep.entries.firstOrNull { it.wireName == name }
                }
            } else {
                null
            }
            val step = savedStep ?: if (loadedProvisioned != null) SetupStep.REVIEW else draft.step
            savedStateHandle[KEY_DRAFT] = draft.id
            savedStateHandle[KEY_STEP] = step.wireName

            _state.value = _state.value.copy(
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
            )
            refreshLists(includeHistory = false)
            recompute()
            if (loadedProvisioned == null) {
                saves.trySend(draft)
            }
        }
    }

    /** Marks the navigation handoff to `TaskScreen` as consumed. */
    fun consumeProvisionedTaskToOpen() {
        if (_state.value.provisionedTaskIdToOpen != null) {
            _state.value = _state.value.copy(provisionedTaskIdToOpen = null)
        }
    }

    /** Records the GitHub token in memory for the current session without writing it to disk. */
    fun onTokenChanged(value: String) {
        _token.value = value
        tokenSource.setToken(value)
        _state.value = _state.value.copy(hasUnsavedTokenInput = value.isNotBlank())
        recompute()
    }

    /** Explicitly encrypts and persists the active token into Keystore-backed storage. */
    fun saveToken() {
        viewModelScope.launch {
            when (val result = credentialPersistence.saveCurrent()) {
                is TokenWriteResult.Saved -> {
                    audit(
                        LedgerCategory.USER_ACTION, "token_saved", "GitHub token saved to secure storage",
                        actor = AuditEntry.ACTOR_USER,
                    )
                    _token.value = ""
                    _state.value = _state.value.copy(
                        notice = SetupNotice.TOKEN_SAVED,
                        failure = null,
                        hasUnsavedTokenInput = false,
                    )
                    credentialRecovery?.resumePendingWork()
                }

                is TokenWriteResult.Failed -> {
                    report(
                        SetupFailure(
                            code = "CREDENTIAL_NOT_SAVED",
                            message = result.message,
                            retryable = !result.keyUnavailable,
                        ),
                    )
                }
            }
            recompute()
        }
    }

    /** Removes the local encrypted token and its Keystore key, and clears memory. */
    fun forgetSavedToken() {
        viewModelScope.launch {
            when (val result = credentialPersistence.forget()) {
                is TokenDeleteResult.Deleted -> {
                    audit(
                        LedgerCategory.USER_ACTION, "token_forgotten", "Saved GitHub token removed",
                        actor = AuditEntry.ACTOR_USER,
                    )
                    _token.value = ""
                    tokenSource.setToken("")
                    _state.value = _state.value.copy(
                        notice = SetupNotice.TOKEN_REMOVED,
                        failure = null,
                        hasUnsavedTokenInput = false,
                        uploadedBy = "",
                        access = null,
                    )
                }

                is TokenDeleteResult.Failed -> {
                    report(
                        SetupFailure(
                            code = "CREDENTIAL_NOT_DELETED",
                            message = result.message,
                            retryable = true,
                        ),
                    )
                }
            }
            recompute()
        }
    }

    /** Re-reads repository history and updates explicit history status/warnings. */
    fun reloadHistory() {
        viewModelScope.launch {
            val snapshot = loadRepositoryHistorySnapshot()
            _state.value = _state.value.copy(
                repositoryHistory = snapshot.entries,
                repositoryHistoryStatus = snapshot.status,
                repositoryHistoryErrorMessage = snapshot.errorMessage,
            )
        }
    }

    fun onRepositoryChanged(value: String) {
        if (_state.value.isEditingProvisioned) return
        update { it.copy(repository = value) }
    }

    fun onRepositorySelected(repository: String) {
        if (_state.value.isEditingProvisioned) return
        update { it.copy(repository = repository) }
    }

    fun onHistoryEntryDeleted(repository: String) {
        val store = repositoryHistory ?: return
        viewModelScope.launch {
            runCatching { store.delete(repository) }
                .onFailure { failure ->
                    report(
                        SetupFailure(
                            "HISTORY_NOT_DELETED",
                            "The repository could not be removed from the history: " + failure.message,
                        ),
                    )
                }
            refreshLists()
        }
    }

    fun onTitleChanged(value: String) = update { it.copy(title = value) }

    fun onObjectiveChanged(value: String) = update { it.copy(objective = value) }

    fun onDescriptionChanged(value: String) = update { it.copy(description = value) }

    fun onExecutionDurationChanged(value: String) = update { draft ->
        val seconds = value.trim().toIntOrNull() ?: draft.executionMaxDurationSeconds
        draft.copy(executionMaxDurationSeconds = seconds.coerceAtLeast(1))
    }

    fun onMaxAttemptsChanged(value: String) = update { draft ->
        val attempts = value.trim().toIntOrNull() ?: draft.executionMaxAttempts
        draft.copy(executionMaxAttempts = attempts.coerceAtLeast(1))
    }

    fun onAdvancedToggled() = update { it.copy(advancedOpen = !it.advancedOpen) }

    fun onTransportAllowedChanged(value: String) = update { draft ->
        draft.copy(transportAllowed = splitLines(value))
    }

    fun onTransportPreferredChanged(value: String) = update { it.copy(transportPreferred = value.trim()) }

    fun onTransportFallbackChanged(value: String) = update { draft ->
        draft.copy(transportFallbackOrder = splitLines(value))
    }

    fun onApprovedWritePathsChanged(value: String) = update { draft ->
        draft.copy(approvedWritePaths = splitLines(value))
    }

    fun onDeniedPathsChanged(value: String) = update { draft ->
        draft.copy(deniedPaths = splitLines(value))
    }

    fun applyTemplate(templateId: String) {
        val template = TaskTemplates.find(templateId)
            ?: _state.value.templates.firstOrNull { it.id == templateId }
            ?: return
        val previous = _state.value.templates.firstOrNull { it.id == _state.value.draft.templateId }
        update { current ->
            val draft = withoutServiceType(current, previous)
            val applied = draft.copy(
                templateId = template.id,
                title = draft.title.ifBlank { template.title },
                objective = template.objective,
                successCriteria = template.successCriteria,
                deliverables = template.deliverables.map { deliverable ->
                    deliverable.copy(
                        mediaType = deliverable.mediaType ?: MediaTypeInference.suggest(deliverable.path).mediaType,
                    )
                },
            )
            if (template.serviceType) withServiceType(applied, template) else applied
        }
        _state.value = _state.value.copy(notice = SetupNotice.TEMPLATE_APPLIED)
    }

    /** Sets everything a service task type holds beyond an ordinary template. */
    private fun withServiceType(draft: TaskSetupDraft, type: TaskTemplate): TaskSetupDraft = draft.copy(
        description = type.description,
        inputs = type.inputs.map { it.copy(digest = TaskSetupContractBuilder.digestOf(it.content)) },
        approvedWritePaths = type.approvedWritePaths,
        deniedPaths = type.deniedPaths,
        capability = AgentCapability.PATCH_ONLY,
        transportAllowed = emptyList(),
        transportPreferred = "",
        transportFallbackOrder = emptyList(),
    )

    /**
     * Takes back what the previous service task type set and the operator left unchanged, so
     * that its write paths and inputs do not carry over to another template.
     */
    private fun withoutServiceType(draft: TaskSetupDraft, previous: TaskTemplate?): TaskSetupDraft {
        if (previous == null || !previous.serviceType) return draft
        val inputs = previous.inputs.map { it.path to it.content }
        return draft.copy(
            description = if (draft.description == previous.description) "" else draft.description,
            inputs = if (draft.inputs.map { it.path to it.content } == inputs) emptyList() else draft.inputs,
            approvedWritePaths = if (draft.approvedWritePaths == previous.approvedWritePaths) {
                emptyList()
            } else {
                draft.approvedWritePaths
            },
            deniedPaths = if (draft.deniedPaths == previous.deniedPaths) emptyList() else draft.deniedPaths,
            capability = if (draft.capability == AgentCapability.PATCH_ONLY) {
                AgentCapability.UNSURE
            } else {
                draft.capability
            },
        )
    }

    fun copyFromDraft(draftId: String) {
        viewModelScope.launch {
            val source = draftStore.load(draftId) ?: return@launch
            val taskId = identity.newTaskId()
            update { draft ->
                draft.copy(
                    id = taskId,
                    executionId = identity.newExecutionId(taskId),
                    templateId = source.templateId,
                    repository = source.repository,
                    title = source.title,
                    objective = source.objective,
                    description = source.description,
                    successCriteria = source.successCriteria,
                    deliverables = source.deliverables,
                    inputs = source.inputs,
                    capability = source.capability,
                    step = SetupStep.TASK,
                )
            }
        }
    }

    fun onSuccessCriterionAdded(text: String) {
        val value = text.trim()
        if (value.isEmpty()) return
        update { it.copy(successCriteria = it.successCriteria + value) }
    }

    fun onSuccessCriterionChanged(index: Int, text: String) = update { draft ->
        draft.copy(
            successCriteria = draft.successCriteria.mapIndexed { position, item ->
                if (position == index) text else item
            },
        )
    }

    fun onSuccessCriterionRemoved(index: Int) = update { draft ->
        draft.copy(successCriteria = draft.successCriteria.filterIndexed { position, _ -> position != index })
    }

    fun onDeliverableAdded(path: String) {
        val value = path.trim()
        if (value.isEmpty()) return
        val suggestion = MediaTypeInference.suggest(value)
        update { draft ->
            draft.copy(
                deliverables = draft.deliverables + DraftDeliverable(
                    path = value,
                    required = true,
                    mediaType = suggestion.mediaType,
                    validator = suggestion.validator,
                    encoding = suggestion.encoding,
                    maxBytes = suggestion.defaultMaxBytes,
                ),
            )
        }
    }

    fun onDeliverablePathChanged(index: Int, path: String) = update { draft ->
        val suggestion = MediaTypeInference.suggest(path.trim())
        draft.copy(
            deliverables = draft.deliverables.mapIndexed { position, item ->
                if (position != index) {
                    item
                } else {
                    item.copy(
                        path = path.trim(),
                        mediaType = suggestion.mediaType,
                        validator = suggestion.validator,
                        encoding = suggestion.encoding,
                        maxBytes = suggestion.defaultMaxBytes,
                    )
                }
            },
        )
    }

    fun onDeliverableRequiredChanged(index: Int, required: Boolean) = update { draft ->
        draft.copy(
            deliverables = draft.deliverables.mapIndexed { position, item ->
                if (position == index) item.copy(required = required) else item
            },
        )
    }

    fun onDeliverableDescriptionChanged(index: Int, description: String) = update { draft ->
        draft.copy(
            deliverables = draft.deliverables.mapIndexed { position, item ->
                if (position == index) item.copy(description = description) else item
            },
        )
    }

    fun onDeliverableMediaTypeChanged(index: Int, mediaType: String) = update { draft ->
        draft.copy(
            deliverables = draft.deliverables.mapIndexed { position, item ->
                if (position == index) item.copy(mediaType = mediaType.trim().takeIf { it.isNotEmpty() }) else item
            },
        )
    }

    fun onDeliverableValidatorChanged(index: Int, validator: String) = update { draft ->
        draft.copy(
            deliverables = draft.deliverables.mapIndexed { position, item ->
                if (position == index) item.copy(validator = validator.trim().takeIf { it.isNotEmpty() }) else item
            },
        )
    }

    fun onDeliverableMaxBytesChanged(index: Int, maxBytes: String) = update { draft ->
        val bytes = maxBytes.trim().toLongOrNull()?.takeIf { it > 0L }
        draft.copy(
            deliverables = draft.deliverables.mapIndexed { position, item ->
                if (position == index) item.copy(maxBytes = bytes) else item
            },
        )
    }

    fun onDeliverableRemoved(index: Int) = update { draft ->
        draft.copy(deliverables = draft.deliverables.filterIndexed { position, _ -> position != index })
    }

    fun onDeliverableDuplicated(index: Int) = update { draft ->
        val deliverables = draft.deliverables.toMutableList()
        if (index in deliverables.indices) {
            deliverables.add(index + 1, deliverables[index].copy(path = deliverables[index].path + ".copy"))
        }
        draft.copy(deliverables = deliverables)
    }

    fun onDeliverableMoved(index: Int, offset: Int) = update { draft ->
        val deliverables = draft.deliverables.toMutableList()
        val target = index + offset
        if (index in deliverables.indices && target in deliverables.indices) {
            val item = deliverables.removeAt(index)
            deliverables.add(target, item)
        }
        draft.copy(deliverables = deliverables)
    }

    fun onDeliverablesBulkAdded(text: String) {
        val paths = splitLines(text)
        if (paths.isEmpty()) return
        update { draft ->
            val existing = draft.deliverables.map { it.path }.toSet()
            val added = paths.filter { path -> path !in existing }.map { path ->
                val suggestion = MediaTypeInference.suggest(path)
                DraftDeliverable(
                    path = path,
                    required = true,
                    mediaType = suggestion.mediaType,
                    validator = suggestion.validator,
                    encoding = suggestion.encoding,
                    maxBytes = suggestion.defaultMaxBytes,
                )
            }
            draft.copy(deliverables = draft.deliverables + added)
        }
    }

    fun onInputAdded(path: String, content: String) {
        val value = path.trim()
        if (value.isEmpty()) return
        update { draft ->
            draft.copy(
                inputs = draft.inputs + DraftInput(
                    id = "input-" + (draft.inputs.size + 1),
                    path = value,
                    content = content,
                    digest = TaskSetupContractBuilder.digestOf(content),
                ),
            )
        }
    }

    fun onInputRemoved(id: String) = update { draft ->
        draft.copy(inputs = draft.inputs.filter { it.id != id })
    }

    fun onCapabilityChanged(capability: AgentCapability) = update { it.copy(capability = capability) }

    fun testConnection() {
        val draft = _state.value.draft
        val reference = draft.repositoryRef
        if (reference == null) {
            report(SetupFailure("REPOSITORY_MALFORMED", "Write the repository as owner/name first."))
            return
        }
        viewModelScope.launch {
            _state.value = _state.value.copy(busy = true, failure = null)
            credentialPersistence.awaitLoaded()
            if (credentialPersistence.status.value == CredentialStatus.LOADING &&
                tokenSource.currentToken().isNullOrBlank()
            ) {
                _state.value = _state.value.copy(busy = false)
                report(
                    SetupFailure(
                        code = "CREDENTIAL_LOADING",
                        message = "Saved GitHub credential is still loading. Try again in a moment.",
                        retryable = true,
                    ),
                )
                recompute()
                return@launch
            }
            val access = runCatching { gitHub.checkAccess(RepositoryRef(reference.first, reference.second)) }
            val exception = access.exceptionOrNull()
            val authFailure = exception?.let(::findAuthenticationFailure)
            if (authFailure != null) {
                credentialPersistence.markRejectedByGitHub(authFailure.message)
            }
            val identityName = if (access.isSuccess) {
                credentialPersistence.clearRejectedState()
                runCatching { gitHub.readAuthenticatedUser() }.getOrDefault("")
            } else {
                ""
            }
            _state.value = _state.value.copy(
                busy = false,
                uploadedBy = identityName,
                access = access.getOrNull(),
                notice = if (access.isSuccess) SetupNotice.CONNECTION_CHECKED else null,
                failure = when {
                    authFailure != null -> SetupFailure(
                        code = "GITHUB_AUTH_FAILED",
                        message = authFailure.message,
                        retryable = false,
                    )
                    exception != null -> SetupFailure(
                        code = "CONNECTION_FAILED",
                        message = "The repository could not be reached: " + exception.message,
                    )
                    else -> null
                },
            )
            recompute()
        }
    }

    /**
     * Freezes the contract as BTC 1.3 and provisions the task branch in one action.
     *
     * On success, persists the task to [ProvisionedTaskRepository] and emits [provisionedTaskIdToOpen]
     * so the shell closes the wizard and opens `TaskScreen(taskId)`.
     * On freeze or provision failure, stays on Step 5 and reports one error. Any subsequent edit
     * to the draft clears `publishedDigest` so old frozen bytes are never reused.
     */
    fun provision() {
        val worker = provisioner ?: return
        val state = _state.value
        val draft = state.draft
        val existingStoredLegacy = draft.publishedDigest?.let { state.published }
            ?.takeIf { it.taskId == draft.id && !isBtc13(it.contractJson) }
        val legacyStoredRecord = if (existingStoredLegacy == null) {
            state.published?.takeIf { it.taskId == draft.id && !isBtc13(it.contractJson) }
        } else {
            existingStoredLegacy
        }
        if (legacyStoredRecord != null) {
            report(
                SetupFailure(
                    "LEGACY_READ_ONLY",
                    "This task was frozen before BTC 1.3 and opens read-only. Start a new task to continue the work.",
                ),
            )
            return
        }

        val contract = currentContract()
        val issues = validator.validate(contract)
        if (issues.isNotEmpty()) {
            _state.value = state.copy(
                issues = TaskSetupValidation.issues(
                    draft = draft,
                    hasToken = effectiveHasToken(),
                    contractIssues = issues,
                    credentialStatus = state.credentialStatus,
                    hasUnsavedTokenInput = state.hasUnsavedTokenInput,
                ),
            )
            report(SetupFailure("CONTRACT_INVALID", "The contract still has problems. They are shown on their step."))
            return
        }

        viewModelScope.launch {
            _state.value = _state.value.copy(busy = true, failure = null, provisionedTaskIdToOpen = null)
            credentialPersistence.awaitLoaded()
            audit(
                LedgerCategory.PROCESS, "provision_started", "Provisioning started",
                actor = AuditEntry.ACTOR_USER, detail = "repository=${_state.value.draft.repository.trim()}",
            )

            // Freeze as BTC 1.3 unless already frozen for this unedited draft digest.
            val currentDraft = _state.value.draft
            val alreadyFrozen = _state.value.published?.takeIf {
                currentDraft.publishedDigest != null &&
                    it.taskId == currentDraft.id &&
                    it.digest == currentDraft.publishedDigest &&
                    isBtc13(it.contractJson)
            }
            val published: PublishedContract = if (alreadyFrozen != null) {
                alreadyFrozen
            } else {
                val frozenJson = freezeAsBtc13(contract)
                if (frozenJson == null) {
                    _state.value = _state.value.copy(busy = false)
                    recompute()
                    return@launch
                }
                val created = PublishedContract(
                    taskId = currentDraft.id,
                    repository = currentDraft.repository.trim(),
                    branch = contract.repository.branch,
                    title = currentDraft.title.trim(),
                    contractJson = frozenJson,
                    digest = BuildTaskContract.digestOf(frozenJson),
                    publishedAtMillis = clock(),
                )
                val savedPublished = runCatching { publishedStore.save(created) }
                if (savedPublished.isFailure) {
                    _state.value = _state.value.copy(busy = false)
                    report(
                        SetupFailure(
                            "CONTRACT_NOT_PUBLISHED",
                            "The contract could not be published: " + savedPublished.exceptionOrNull()?.message,
                        ),
                    )
                    recompute()
                    return@launch
                }
                update(clearFrozen = false) { it.copy(publishedDigest = created.digest) }
                _state.value = _state.value.copy(published = created)
                audit(
                    LedgerCategory.STATE_CHANGE, "contract_frozen", "Contract frozen",
                    detail = "digest=${created.digest}",
                )
                created
            }

            val frozenBaseSha = runCatching {
                Json.parse(published.contractJson).asObject()?.obj("repository")?.string("base_sha")
            }.getOrNull().orEmpty()
            val frozenContract = buildContractFor(
                draft = _state.value.draft,
                published = published,
                headSha = frozenBaseSha,
                frozenJsonOverride = published.contractJson,
            )

            val provisionOpId = "provision-${published.taskId}-${contract.task.executionId}"
            val creatorSubject = runCatching {
                Json.parse(published.contractJson).asObject()?.obj("contract")?.string("created_by")
            }.getOrNull().orEmpty().ifBlank { _state.value.uploadedBy.ifBlank { "operator" } }
            runCatching {
                transitionAdapter?.beginProvisioning(
                    taskId = published.taskId,
                    title = published.title,
                    repositorySlug = published.repository,
                    baseSha = frozenBaseSha,
                    operationId = provisionOpId,
                    operatorSubject = creatorSubject,
                )
                transitionAdapter?.onContractFrozen(
                    taskId = published.taskId,
                    contractRevision = 1,
                    contractDigest = published.digest,
                    operatorSubject = creatorSubject,
                )
            }

            val inputs = _state.value.draft.inputs.associate { input -> input.path to input.content }
            runCatching { worker.provision(frozenContract, inputs) }
                .onSuccess { task ->
                    keepInputs(task.taskId, inputs)
                    credentialPersistence.clearRejectedState()
                    val provisionedState = TaskState(
                        execution = ExecutionState.READY,
                        repository = RepositoryState.BRANCH_CREATED,
                    )
                    val persistResult = persistNewlyProvisioned(
                        task = task,
                        taskState = provisionedState,
                        frozenContractJson = published.contractJson,
                    )
                    if (persistResult.isFailure) {
                        _state.value = _state.value.copy(busy = false)
                        audit(
                            LedgerCategory.NOTIFICATION, "task_not_saved",
                            "The provisioned task could not be saved",
                            detail = persistResult.exceptionOrNull()?.message?.take(MAX_AUDIT_DETAIL),
                            subjectId = task.taskId,
                        )
                        report(
                            SetupFailure(
                                "TASK_PROGRESS_NOT_SAVED",
                                "The provisioned task progress could not be saved: " +
                                    persistResult.exceptionOrNull()?.message,
                            ),
                        )
                        recompute()
                        return@onSuccess
                    }
                    audit(
                        LedgerCategory.LIFECYCLE, "task_provisioned", "Task provisioned",
                        detail = "branch=${task.branch} base=${task.baseCommitSha} contractDigest=${task.contractDigest}",
                        subjectId = task.taskId,
                    )
                    _state.value = _state.value.copy(
                        provisioned = task,
                        published = published,
                        notice = SetupNotice.TASK_PROVISIONED,
                        busy = false,
                        provisionedTaskIdToOpen = task.taskId,
                    )
                    refreshLists()
                    recompute()
                }
                .onFailure { failure ->
                    val detail = (failure::class.simpleName + ": " + failure.message).take(MAX_AUDIT_DETAIL)
                    runCatching {
                        transitionAdapter?.onProvisionFailed(
                            taskId = published.taskId,
                            operationId = provisionOpId,
                            reason = detail,
                        )
                    }
                    audit(
                        LedgerCategory.NOTIFICATION, "provision_failed", "The task branch could not be provisioned",
                        detail = detail,
                    )
                    _state.value = _state.value.copy(busy = false)
                    reportProviderFailure(
                        fallbackCode = "TASK_NOT_PROVISIONED",
                        fallbackPrefix = "The task branch could not be provisioned: ",
                        failure = failure,
                    )
                }
        }
    }

    /**
     * Updates an already-provisioned task to a new contract revision (CON-7) on the same branch,
     * issuing a new handoff that voids the previous one.
     *
     * Refuses when the delivery is committed, an external operation is unfinished, or the remote
     * branch head does not match the recorded head; offers [copyAsNewTask] instead.
     */
    fun updateTask() {
        val editingId = _state.value.editingTaskId ?: return
        val worker = provisioner ?: return
        val repo = provisionedTaskRepository ?: run {
            report(
                SetupFailure(
                    "UPDATE_UNAVAILABLE",
                    "The task repository is not configured, so updates cannot be saved.",
                    retryable = false,
                ),
            )
            return
        }

        val state = _state.value
        val draft = state.draft
        val contract = currentContract()
        val issues = validator.validate(contract)
        if (issues.isNotEmpty()) {
            _state.value = state.copy(
                issues = TaskSetupValidation.issues(
                    draft = draft,
                    hasToken = effectiveHasToken(),
                    contractIssues = issues,
                    credentialStatus = state.credentialStatus,
                    hasUnsavedTokenInput = state.hasUnsavedTokenInput,
                ),
            )
            report(SetupFailure("CONTRACT_INVALID", "The contract still has problems. They are shown on their step."))
            return
        }

        viewModelScope.launch {
            _state.value = _state.value.copy(
                busy = true,
                failure = null,
                updateRefusal = null,
                provisionedTaskIdToOpen = null,
            )
            credentialPersistence.awaitLoaded()

            val record = runCatching { repo.load(editingId) }.getOrNull()
            if (record == null) {
                val missing = TaskUpdateRefusal(
                    reason = TaskUpdateRefusalReason.TASK_NOT_FOUND,
                    message = "The provisioned task '$editingId' could not be found. Copy as a new task instead.",
                )
                _state.value = _state.value.copy(
                    busy = false,
                    updateRefusal = missing,
                    failure = SetupFailure(missing.reason.code, missing.message, retryable = false),
                )
                recompute()
                return@launch
            }

            val refusal = TaskUpdatePreconditions.evaluate(record, gitHub, operationJournal)
            if (refusal != null) {
                _state.value = _state.value.copy(
                    busy = false,
                    updateRefusal = refusal,
                    failure = SetupFailure(refusal.reason.code, refusal.message, retryable = false),
                )
                recompute()
                return@launch
            }

            val currentDraft = _state.value.draft
            val pinnedContract = TaskSetupContractBuilder.build(
                draft = currentDraft,
                executionId = record.provisioned.executionId,
                branch = record.provisioned.branch,
                baseRevision = record.provisioned.baseCommitSha,
            )
            val frozenJson = freezeAsBtc13(pinnedContract)
            if (frozenJson == null) {
                _state.value = _state.value.copy(busy = false)
                recompute()
                return@launch
            }

            val frozenBaseSha = runCatching {
                Json.parse(frozenJson).asObject()?.obj("repository")?.string("base_sha")
            }.getOrNull().orEmpty().ifBlank { record.provisioned.baseCommitSha }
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
                keepInputs(record.taskId, inputs)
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
                    _state.value = _state.value.copy(busy = false)
                    report(
                        SetupFailure(
                            "TASK_PROGRESS_NOT_SAVED",
                            "The updated task contract could not be saved: " +
                                persistResult.exceptionOrNull()?.message,
                        ),
                    )
                    recompute()
                    return@onSuccess
                }
                savedStateHandle.remove<String>(KEY_EDIT_TASK)
                savedStateHandle.remove<String>(KEY_DRAFT)
                savedStateHandle.remove<String>(KEY_STEP)
                _state.value = _state.value.copy(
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
                )
                refreshLists()
                recompute()
            }.onFailure { failure ->
                _state.value = _state.value.copy(busy = false)
                if (failure is TaskUpdateRefusedException) {
                    _state.value = _state.value.copy(
                        updateRefusal = failure.refusal,
                        failure = SetupFailure(failure.refusal.reason.code, failure.refusal.message, retryable = false),
                    )
                } else {
                    reportProviderFailure(
                        fallbackCode = "TASK_NOT_UPDATED",
                        fallbackPrefix = "The task could not be updated: ",
                        failure = failure,
                    )
                }
                recompute()
            }
        }
    }

    /**
     * Saves a new editable draft carrying the values of provisioned task [taskId] and passes its id to [onCopied].
     * The provisioned task is not changed.
     */
    fun copyProvisionedTask(taskId: String, onRefused: (String) -> Unit = {}, onCopied: (String) -> Unit) {
        viewModelScope.launch {
            val record = runCatching { provisionedTaskRepository?.load(taskId) }.getOrNull()
            if (record == null) {
                report(SetupFailure("TASK_NOT_FOUND", "The task to copy could not be found.", retryable = false))
                return@launch
            }
            val inputs = loadVerifiedInputs(record, inputStore, gitHub, identity)
            if (inputs.missing.isNotEmpty()) {
                val message = "The task was not copied. These inputs could not be read: " +
                    inputs.missing.joinToString(", ") + "."
                report(SetupFailure("INPUT_NOT_AVAILABLE", message))
                onRefused(message)
                return@launch
            }
            val source = TaskSetupContractBuilder.fromFrozenRecord(record, inputs.contents)
            val newTaskId = identity.newTaskId()
            val copied = source.copy(
                id = newTaskId,
                executionId = identity.newExecutionId(newTaskId),
                updatedAtMillis = clock(),
            )
            runCatching { draftStore.save(copied) }
                .onSuccess { onCopied(copied.id) }
                .onFailure { failure ->
                    report(SetupFailure("DRAFT_NOT_SAVED", "The copied draft could not be saved: " + failure.message))
                }
        }
    }

    private suspend fun loadFrozenInputs(record: ProvisionedTaskRecord): Map<String, String> =
        loadVerifiedInputs(record, inputStore, gitHub, identity).contents

    private suspend fun keepInputs(taskId: String, inputs: Map<String, String>) {
        runCatching { inputStore.save(taskId, inputs) }
            .onFailure { failure ->
                audit(
                    LedgerCategory.NOTIFICATION, "inputs_not_kept",
                    "The task inputs could not be kept on the device",
                    detail = failure.message?.take(MAX_AUDIT_DETAIL),
                    subjectId = taskId,
                )
            }
    }

    /**
     * Converts the current wizard values (typically after an update refusal) into a brand-new
     * editable local draft with a fresh [taskId] and [executionId], unlocking repository selection.
     */
    fun copyAsNewTask() {
        viewModelScope.launch {
            val newTaskId = identity.newTaskId()
            val newExecutionId = identity.newExecutionId(newTaskId)
            val source = _state.value.draft
            val copied = source.copy(
                id = newTaskId,
                executionId = newExecutionId,
                step = SetupStep.REPOSITORY,
                publishedDigest = null,
                updatedAtMillis = clock(),
            )
            runCatching { draftStore.save(copied) }
                .onFailure { failure ->
                    report(SetupFailure("DRAFT_NOT_SAVED", "The copied draft could not be saved: " + failure.message))
                    return@launch
                }
            savedStateHandle.remove<String>(KEY_EDIT_TASK)
            savedStateHandle[KEY_DRAFT] = copied.id
            savedStateHandle[KEY_STEP] = SetupStep.REPOSITORY.wireName
            _state.value = _state.value.copy(
                draft = copied,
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
            refreshLists(includeHistory = false)
            recompute()
        }
    }

    /** Shows the canonical document of the contract. */
    fun viewContract() {
        _state.value = _state.value.copy(contractPreview = currentContract().canonicalJson())
    }

    /** Hides the canonical document of the contract. */
    fun hideContract() {
        _state.value = _state.value.copy(contractPreview = null)
    }

    /** Copies the operator-facing review summary (the same fields shown on Review step). */
    fun copyReviewSummary() {
        val board = clipboard ?: return
        val text = formatReviewSummary(draft = _state.value.draft, contract = currentContract())
        if (board.copy(text)) {
            _state.value = _state.value.copy(
                notice = SetupNotice.INSTRUCTIONS_COPIED,
                failure = null,
            )
        } else {
            report(
                SetupFailure(
                    "REVIEW_NOT_COPIED",
                    "The review summary could not be copied to the clipboard.",
                ),
            )
        }
    }

    /** Copies the current contract (preview if open, otherwise freshly rendered) to the clipboard. */
    fun copyContract() {
        val text = _state.value.contractPreview ?: currentContract().canonicalJson()
        val board = clipboard ?: return
        if (board.copy(text)) {
            _state.value = _state.value.copy(
                notice = SetupNotice.INSTRUCTIONS_COPIED,
                failure = null,
            )
        } else {
            report(
                SetupFailure(
                    "CONTRACT_NOT_COPIED",
                    "The contract could not be copied to the clipboard.",
                ),
            )
        }
    }

    fun saveAsTemplate(name: String) {
        val value = name.trim()
        if (value.isEmpty()) {
            report(SetupFailure("TEMPLATE_NAME_MISSING", "Give the template a name before saving it."))
            return
        }
        viewModelScope.launch {
            val template = TaskTemplate(
                id = "saved-" + value.lowercase().replace(" ", "-"),
                name = value,
                title = _state.value.draft.title,
                objective = _state.value.draft.objective,
                deliverables = _state.value.draft.deliverables,
                successCriteria = _state.value.draft.successCriteria,
                builtIn = false,
            )
            store(template)
        }
    }

    /**
     * Saves the draft as a service task type: objective, description, success criteria,
     * deliverables, inputs and paths, delivered by unified diff only.
     */
    fun saveAsServiceType(name: String) {
        val value = name.trim()
        if (value.isEmpty()) {
            report(SetupFailure("TEMPLATE_NAME_MISSING", "Give the template a name before saving it."))
            return
        }
        val draft = _state.value.draft
        val template = TaskTemplate(
            id = "service-" + value.lowercase().replace(" ", "-"),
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
            serviceType = true,
        )
        viewModelScope.launch { store(template) }
    }

    private suspend fun store(template: TaskTemplate) {
        runCatching { templateStore.save(template) }
            .onSuccess {
                _state.value = _state.value.copy(notice = SetupNotice.TEMPLATE_SAVED)
                refreshLists()
            }
            .onFailure { failure ->
                report(SetupFailure("TEMPLATE_NOT_SAVED", "The template could not be saved: " + failure.message))
            }
    }

    fun deleteDraft() {
        val id = _state.value.draft.id
        viewModelScope.launch {
            runCatching { draftStore.delete(id) }
                .onSuccess {
                    savedStateHandle.remove<String>(KEY_DRAFT)
                    savedStateHandle.remove<String>(KEY_STEP)
                    _state.value = TaskSetupUiState()
                }
                .onFailure { failure ->
                    report(SetupFailure("DRAFT_NOT_DELETED", "The draft could not be removed: " + failure.message))
                }
            refreshLists()
        }
    }

    /**
     * Flushes the current local draft to [draftStore] and invokes [onClosed] so Closing on any
     * wizard step returns home while keeping the draft. When editing a provisioned task without
     * updating, nothing is persisted or modified.
     */
    fun closeAndKeepDraft(onClosed: () -> Unit) {
        val current = _state.value
        viewModelScope.launch {
            if (current.isEditingProvisioned) {
                savedStateHandle.remove<String>(KEY_EDIT_TASK)
                savedStateHandle.remove<String>(KEY_DRAFT)
                savedStateHandle.remove<String>(KEY_STEP)
                _state.value = TaskSetupUiState()
                onClosed()
                return@launch
            }
            if (current.loaded && current.draft.id.isNotBlank() && current.provisioned == null) {
                runCatching { draftStore.save(current.draft) }
                    .onFailure { failure ->
                        report(
                            SetupFailure(
                                "DRAFT_NOT_SAVED",
                                "The draft could not be saved: " + failure.message,
                            ),
                        )
                        return@launch
                    }
            }
            savedStateHandle.remove<String>(KEY_DRAFT)
            savedStateHandle.remove<String>(KEY_STEP)
            _state.value = current.copy(loaded = false)
            onClosed()
        }
    }

    /**
     * Deletes only the local draft from [draftStore] and invokes [onClosed]. Never deletes
     * provisioned tasks or remote branches.
     */
    fun discardDraftAndClose(onClosed: () -> Unit) {
        val id = _state.value.draft.id
        if (id.isBlank()) {
            onClosed()
            return
        }
        viewModelScope.launch {
            val deleted = runCatching { draftStore.delete(id) }
            if (deleted.isFailure) {
                report(
                    SetupFailure(
                        "DRAFT_NOT_DELETED",
                        "The draft could not be removed: " + deleted.exceptionOrNull()?.message,
                    ),
                )
                return@launch
            }
            audit(
                LedgerCategory.USER_ACTION, "draft_discarded", "Draft discarded",
                actor = AuditEntry.ACTOR_USER, subjectId = id,
            )
            savedStateHandle.remove<String>(KEY_DRAFT)
            savedStateHandle.remove<String>(KEY_STEP)
            _state.value = TaskSetupUiState()
            refreshLists()
            onClosed()
        }
    }

    fun next() {
        val state = _state.value
        val target = state.step.next() ?: return
        if (!TaskSetupValidation.canLeave(state.issues, state.step)) {
            report(SetupFailure("STEP_BLOCKED", "Fix the problems of this step before you go on."))
            return
        }
        if (state.step == SetupStep.REPOSITORY) {
            recordRepository(state.draft)
        }
        goTo(target)
    }

    fun back() {
        val target = _state.value.step.previous() ?: return
        goTo(target)
    }

    /**
     * Appends one entry to the audit ledger. The subject is the draft id, which is also the task id once
     * the task is provisioned (the contract uses the draft id as its task id), so the wizard and the task
     * share one ledger. Nothing is recorded while there is no draft id. A failing write never stops the
     * wizard, and a secret must never be passed here.
     */
    private fun audit(
        category: LedgerCategory,
        event: String,
        summary: String,
        actor: String = AuditEntry.ACTOR_SYSTEM,
        detail: String? = null,
        subjectId: String = _state.value.draft.id,
    ) {
        if (subjectId.isBlank()) return
        viewModelScope.launch { ledger.record(subjectId, category, event, summary, actor, detail) }
    }

    fun goTo(step: SetupStep) {
        val before = _state.value.step
        if (before != step) {
            audit(
                LedgerCategory.STEP, "wizard_step", "Wizard step: ${before.wireName} -> ${step.wireName}",
                actor = AuditEntry.ACTOR_USER,
            )
        }
        savedStateHandle[KEY_STEP] = step.wireName
        _state.value = _state.value.copy(step = step)
        update(clearFrozen = false) { it.copy(step = step) }
    }

    fun currentContract(): BuildTaskContract {
        val state = _state.value
        val headSha = if (state.isEditingProvisioned && state.editingBaseSha.isNotBlank()) {
            state.editingBaseSha
        } else {
            state.access?.headSha?.takeIf { it.isNotBlank() }
                ?: state.provisioned?.baseCommitSha.orEmpty()
        }
        val branchOverride = state.editingBranch.takeIf { state.isEditingProvisioned && it.isNotBlank() }
        return buildContractFor(
            draft = state.draft,
            published = state.published,
            headSha = headSha,
            branchOverride = branchOverride,
        )
    }

    private fun buildContractFor(
        draft: TaskSetupDraft,
        published: PublishedContract?,
        headSha: String,
        frozenJsonOverride: String? = null,
        branchOverride: String? = null,
    ): BuildTaskContract {
        val built = TaskSetupContractBuilder.build(
            draft = draft,
            executionId = draft.executionId,
            branch = branchOverride ?: ("bbranch/" + draft.id),
            baseRevision = headSha,
        )
        val frozen = published
            ?.takeIf {
                draft.publishedDigest != null &&
                    it.taskId == draft.id &&
                    it.digest == draft.publishedDigest
            }
            ?.contractJson
            ?.takeIf { isBtc13(it) }
            ?: frozenJsonOverride?.takeIf { isBtc13(it) }
            ?: return built
        val base = runCatching { Json.parse(frozen).asObject()?.obj("repository")?.string("base_sha") }.getOrNull()
        return built.copy(
            contract = ContractBlock(version = "1.3"),
            repository = if (!base.isNullOrBlank()) built.repository.copy(baseRevision = base) else built.repository,
            frozenJson = frozen,
        )
    }

    private val GIT_SHA = Regex("^[0-9a-f]{40}([0-9a-f]{24})?$")

    private fun isBtc13(text: String): Boolean =
        runCatching { Json.parse(text).asObject()?.obj("contract")?.string("version") == "1.3" }
            .getOrDefault(false)

    private suspend fun freezeAsBtc13(contract: BuildTaskContract): String? {
        val token = tokenSource.currentToken().orEmpty()
        val operator = GitHubOperatorIdentityVerifier(gitHub).verify(token).getOrNull()
        if (operator == null) {
            report(
                SetupFailure(
                    "OPERATOR_NOT_VERIFIED",
                    "The operator could not be verified with GitHub, so the contract is not frozen. Check the connection and try again.",
                ),
            )
            return null
        }
        val base = if (GIT_SHA.matches(contract.repository.baseRevision)) {
            contract.repository.baseRevision
        } else {
            val parts = contract.repository.repository.split("/")
            val head = if (parts.size == 2) {
                runCatching { gitHub.readRepository(RepositoryRef(parts[0], parts[1])).headSha }.getOrNull()
            } else {
                null
            }
            if (head == null || !GIT_SHA.matches(head)) {
                report(
                    SetupFailure(
                        "BASE_NOT_RESOLVED",
                        "The base commit of the repository could not be read, so the contract is not frozen. Check the connection and try again.",
                    ),
                )
                return null
            }
            head
        }
        val frozenInput = contract.copy(repository = contract.repository.copy(baseRevision = base))
        val draft = Btc13Mapper.toBtc13(frozenInput, operator.subject, Instant.ofEpochMilli(clock()))
        val document = draft.document
        if (document == null) {
            report(SetupFailure("CONTRACT_NOT_PUBLISHED", draft.refusals.joinToString(" ")))
            return null
        }
        val problems = BuildBranchContract.fromBtc13(document).validate()
        if (problems.isNotEmpty()) {
            report(
                SetupFailure(
                    "CONTRACT_INVALID",
                    "The contract is not valid as BTC 1.3: " + problems.joinToString("; ") { it.field + " " + it.message },
                ),
            )
            return null
        }
        return Json.write(document)
    }

    private suspend fun persistNewlyProvisioned(
        task: ProvisionedTask,
        taskState: TaskState,
        frozenContractJson: String,
    ): Result<ProvisionedTaskRecord> {
        val repo = provisionedTaskRepository
            ?: return Result.success(
                ProvisionedTaskRecord(
                    taskId = task.taskId,
                    provisioned = task,
                    taskState = taskState,
                    frozenContractJson = frozenContractJson,
                ),
            )
        return runCatching {
            repo.create(
                record = ProvisionedTaskRecord(
                    taskId = task.taskId,
                    recordVersion = 1L,
                    phase = PilotTaskPhase.ACTIVE,
                    provisioned = task,
                    taskState = taskState,
                    frozenContractJson = frozenContractJson,
                    uploadedBy = _state.value.uploadedBy,
                ),
                eventKind = "task_provisioned",
                eventDetail = "Provisioned branch ${task.branch}",
            )
        }
    }

    private fun newDraft(): TaskSetupDraft {
        val taskId = identity.newTaskId()
        return TaskSetupDraft(
            id = taskId,
            executionId = identity.newExecutionId(taskId),
            updatedAtMillis = clock(),
        )
    }

    private fun update(
        clearFrozen: Boolean = true,
        block: (TaskSetupDraft) -> TaskSetupDraft,
    ) {
        val current = _state.value
        val raw = block(current.draft)
        val updated = if (clearFrozen) {
            raw.copy(publishedDigest = null, updatedAtMillis = clock())
        } else {
            raw.copy(updatedAtMillis = clock())
        }
        _state.value = if (clearFrozen) {
            current.copy(
                draft = updated,
                published = null,
                updateRefusal = null,
                failure = if (current.isEditingProvisioned) null else current.failure,
            )
        } else {
            current.copy(draft = updated)
        }
        if (!current.isEditingProvisioned) {
            saves.trySend(updated)
        }
        recompute()
    }

    private fun effectiveHasToken(): Boolean =
        _token.value.isNotBlank() ||
            !tokenSource.currentToken().isNullOrBlank() ||
            _state.value.hasSavedToken

    private fun recompute() {
        val state = _state.value
        val contract = currentContract()
        val contractIssues = validator.validate(contract)
        val nextPhase = if (state.provisioned == null) {
            if (state.draft.publishedDigest != null && state.published?.taskId == state.draft.id) {
                PilotTaskPhase.FROZEN
            } else {
                PilotTaskPhase.DRAFT
            }
        } else {
            PilotTaskPhase.ACTIVE
        }
        val nextLabel = deriveStatusLabel(
            phase = nextPhase,
            provisioned = state.provisioned,
            taskState = TaskState(),
            commitSha = "",
            deliveryText = "",
            patchText = "",
        )
        _state.value = state.copy(
            issues = TaskSetupValidation.issues(
                draft = state.draft,
                hasToken = effectiveHasToken(),
                contractIssues = contractIssues,
                credentialStatus = state.credentialStatus,
                hasUnsavedTokenInput = state.hasUnsavedTokenInput,
            ),
            taskPhase = nextPhase,
            taskStatusLabel = nextLabel,
        )
    }

    private suspend fun refreshLists(includeHistory: Boolean = true) {
        val drafts = runCatching { draftStore.list() }.getOrDefault(emptyList())
        val templates = runCatching { templateStore.list() }.getOrDefault(emptyList())
        if (includeHistory) {
            val historySnapshot = loadRepositoryHistorySnapshot()
            _state.value = _state.value.copy(
                drafts = drafts,
                templates = templates,
                repositoryHistory = historySnapshot.entries,
                repositoryHistoryStatus = historySnapshot.status,
                repositoryHistoryErrorMessage = historySnapshot.errorMessage,
            )
        } else {
            _state.value = _state.value.copy(drafts = drafts, templates = templates)
        }
    }

    private data class RepositoryHistorySnapshot(
        val entries: List<RepositoryHistoryEntry>,
        val status: RepositoryHistoryStatus,
        val errorMessage: String?,
    )

    private suspend fun loadRepositoryHistorySnapshot(): RepositoryHistorySnapshot {
        val store = repositoryHistory
            ?: return RepositoryHistorySnapshot(emptyList(), RepositoryHistoryStatus.EMPTY, null)
        return when (val result = store.load()) {
            is RepositoryHistoryLoad.Success -> RepositoryHistorySnapshot(
                entries = result.entries,
                status = if (result.entries.isEmpty()) RepositoryHistoryStatus.EMPTY else RepositoryHistoryStatus.OK,
                errorMessage = null,
            )
            is RepositoryHistoryLoad.NotFound -> RepositoryHistorySnapshot(emptyList(), RepositoryHistoryStatus.EMPTY, null)
            is RepositoryHistoryLoad.Corrupt -> RepositoryHistorySnapshot(emptyList(), RepositoryHistoryStatus.CORRUPT, result.message)
            is RepositoryHistoryLoad.UnsupportedVersion -> RepositoryHistorySnapshot(emptyList(), RepositoryHistoryStatus.UNSUPPORTED, result.message)
            is RepositoryHistoryLoad.IoError -> RepositoryHistorySnapshot(emptyList(), RepositoryHistoryStatus.IO_ERROR, result.message)
        }
    }

    private fun recordRepository(draft: TaskSetupDraft) {
        val store = repositoryHistory ?: return
        val reference = draft.repositoryRef ?: return
        viewModelScope.launch {
            runCatching { store.record(reference.first + "/" + reference.second) }
                .onFailure { failure ->
                    report(
                        SetupFailure(
                            "HISTORY_NOT_SAVED",
                            "The repository could not be remembered: " + failure.message,
                        ),
                    )
                }
            refreshLists()
        }
    }

    private fun reportProviderFailure(
        fallbackCode: String,
        fallbackPrefix: String,
        failure: Throwable,
    ) {
        val authFailure = findAuthenticationFailure(failure)
        if (authFailure != null) {
            credentialPersistence.markRejectedByGitHub(authFailure.message)
            recompute()
            report(
                SetupFailure(
                    code = "GITHUB_AUTH_FAILED",
                    message = authFailure.message,
                    retryable = false,
                ),
            )
        } else {
            report(SetupFailure(fallbackCode, fallbackPrefix + failure.message))
        }
    }

    private fun findAuthenticationFailure(throwable: Throwable): GitHubProviderException? {
        var current: Throwable? = throwable
        while (current != null) {
            if (current is GitHubProviderException && current.isAuthenticationFailure) {
                return current
            }
            current = current.cause
        }
        return null
    }

    private fun report(failure: SetupFailure) {
        _state.value = _state.value.copy(failure = failure)
    }

    private fun splitLines(value: String): List<String> =
        value.split("\n", "\r")
            .map { it.trim() }
            .filter { it.isNotEmpty() }


    private fun formatReviewSummary(draft: TaskSetupDraft, contract: BuildTaskContract): String {
        val title = draft.title.ifBlank { contract.task.title }.ifBlank { "—" }
        val lines = mutableListOf<String>()
        lines += "Title: $title"
        lines += "Repository: ${draft.repository}"
        if (draft.description.isNotBlank()) {
            lines += "Description: ${draft.description}"
        }
        lines += "Branch: ${contract.repository.branch}"
        lines += "Files:"
        contract.delivery.requiredArtifacts.forEach { lines += "  ${it.path}" }
        lines += "Transport: ${contract.delivery.transport.preferred} (${contract.delivery.transport.allowed.joinToString(", ")})"
        lines += "Success criteria:"
        contract.task.successCriteria.forEach { lines += "  $it" }
        lines += "Inputs:"
        if (contract.inputs.isEmpty()) {
            lines += "  (none)"
        } else {
            contract.inputs.forEach { lines += "  ${it.path}" }
        }
        if (contract.policy.protectedActions.isEmpty()) {
            lines += "Protected actions: none"
        } else {
            lines += "Protected actions: ${contract.policy.protectedActions.joinToString(", ")}"
        }
        return lines.joinToString("\n")
    }

    companion object {
        const val KEY_STEP: String = "bbranch_setup_step"
        const val KEY_DRAFT: String = "bbranch_setup_draft"
        const val KEY_EDIT_TASK: String = "bbranch_setup_edit_task"

        /** The longest error text that is copied into a ledger entry. */
        private const val MAX_AUDIT_DETAIL: Int = 300
    }
}
