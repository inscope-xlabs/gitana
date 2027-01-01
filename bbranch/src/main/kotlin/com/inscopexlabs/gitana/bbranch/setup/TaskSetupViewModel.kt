package com.inscopexlabs.gitana.bbranch.setup

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.inscopexlabs.gitana.bbranch.application.GuidedSetupTransitionAdapter
import com.inscopexlabs.gitana.bbranch.application.ProvisionedTaskRepository
import com.inscopexlabs.gitana.bbranch.application.TaskTransitionBoundary
import com.inscopexlabs.gitana.bbranch.application.recovery.CredentialAwareRecoveryCoordinator
import com.inscopexlabs.gitana.bbranch.contract.BuildTaskContract
import com.inscopexlabs.gitana.bbranch.contract.ContractValidator
import com.inscopexlabs.gitana.bbranch.github.BBranchGitHubPort
import com.inscopexlabs.gitana.bbranch.github.CredentialPersistence
import com.inscopexlabs.gitana.bbranch.github.GitHubTokenSource
import com.inscopexlabs.gitana.bbranch.github.NoOpCredentialPersistence
import com.inscopexlabs.gitana.bbranch.ledger.AuditEntry
import com.inscopexlabs.gitana.bbranch.ledger.AuditLedger
import com.inscopexlabs.gitana.bbranch.ledger.LedgerCategory
import com.inscopexlabs.gitana.bbranch.ledger.NoOpAuditLedger
import com.inscopexlabs.gitana.bbranch.provision.ContractProvisioner
import com.inscopexlabs.gitana.bbranch.provision.OperationJournal
import com.inscopexlabs.gitana.bbranch.task.TaskIdentityGenerator
import com.inscopexlabs.gitana.bbranch.ui.BuildBranchClipboard
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * The ViewModel of the guided setup wizard.
 *
 * Delegates domain workflows to cohesive internal coordinators while exposing the wizard
 * state and public actions to Compose screens and tests.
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
    private val credentialRecovery: CredentialAwareRecoveryCoordinator? = null,
) : ViewModel() {

    private val transitionAdapter = transitionBoundary?.let(::GuidedSetupTransitionAdapter)
    private val freezer = TaskSetupContractFreezer(gitHub, tokenSource, clock)
    private val repositoryService = TaskSetupRepositoryService(
        repositoryHistory, gitHub, tokenSource, credentialPersistence,
    )
    private val copyCoordinator = TaskSetupCopyCoordinator(
        draftStore, provisionedTaskRepository, inputStore, gitHub, identity, clock,
    )
    private val loader = TaskSetupLoader(
        savedStateHandle, draftStore, publishedStore, templateStore,
        provisionedTaskRepository, repositoryService, copyCoordinator, identity, clock,
    )
    private val provisioningCoordinator = TaskSetupProvisioningCoordinator(
        publishedStore, provisioner, credentialPersistence, provisionedTaskRepository,
        transitionAdapter, freezer, copyCoordinator, clock,
    )
    private val updateCoordinator = TaskSetupUpdateCoordinator(
        savedStateHandle, gitHub, provisioner, credentialPersistence,
        provisionedTaskRepository, operationJournal, freezer, copyCoordinator,
    )
    private val session = TaskSetupSessionActions(
        savedStateHandle, draftStore, templateStore, validator,
        credentialPersistence, credentialRecovery, loader, freezer,
    )

    private val _state = MutableStateFlow(TaskSetupUiState())
    val uiState: StateFlow<TaskSetupUiState> = _state.stateIn(viewModelScope, SharingStarted.Eagerly, TaskSetupUiState())
    private val _token = MutableStateFlow("")
    val token: StateFlow<String> = _token.asStateFlow()
    private val saves = Channel<TaskSetupDraft>(Channel.CONFLATED)

    private val callbacks = ProvisionCallbacks(
        currentState = { _state.value },
        updateState = { _state.value = it },
        updateDraftUnfrozen = { created ->
            update(clearFrozen = false) { it.copy(publishedDigest = created.digest) }
            _state.value = _state.value.copy(published = created)
        },
        audit = ::audit,
        report = ::report,
        reportProviderFailure = ::reportProviderFailure,
        recompute = ::recompute,
        refreshLists = { refreshLists() },
    )

    init {
        viewModelScope.launch {
            for (draft in saves) {
                runCatching { draftStore.save(draft) }.onFailure {
                    report(SetupFailure("DRAFT_NOT_SAVED", "The draft could not be saved: ${it.message}"))
                }
            }
        }
        viewModelScope.launch {
            combine(credentialPersistence.status, credentialPersistence.statusMessage, credentialPersistence.hasSavedToken) { s, m, h -> Triple(s, m, h) }
                .collect { (status, message, hasSaved) ->
                    _state.value = _state.value.copy(credentialStatus = status, credentialStatusMessage = message, hasSavedToken = hasSaved)
                    recompute()
                }
        }
        viewModelScope.launch { credentialPersistence.load() }
    }

    fun start(draftId: String?, editTaskId: String? = null) = viewModelScope.launch {
        val outcome = loader.loadForStart(draftId, editTaskId, _state.value) ?: return@launch
        _state.value = outcome.nextState
        refreshLists(includeHistory = false)
        recompute()
        outcome.draftToSave?.let(saves::trySend)
    }.let {}

    fun consumeProvisionedTaskToOpen() {
        if (_state.value.provisionedTaskIdToOpen != null) _state.value = _state.value.copy(provisionedTaskIdToOpen = null)
    }

    fun onTokenChanged(value: String) {
        _token.value = value; tokenSource.setToken(value)
        _state.value = _state.value.copy(hasUnsavedTokenInput = value.isNotBlank()); recompute()
    }

    fun saveToken() { viewModelScope.launch { session.saveToken(callbacks) { _token.value = "" } } }
    fun forgetSavedToken() { viewModelScope.launch { session.forgetSavedToken(callbacks) { _token.value = ""; tokenSource.setToken("") } } }

    fun reloadHistory() {
        viewModelScope.launch {
            val s = repositoryService.loadHistorySnapshot()
            _state.value = _state.value.copy(repositoryHistory = s.entries, repositoryHistoryStatus = s.status, repositoryHistoryErrorMessage = s.errorMessage)
        }
    }

    fun onRepositoryChanged(value: String) { if (!_state.value.isEditingProvisioned) update { it.copy(repository = value) } }
    fun onRepositorySelected(repository: String) { if (!_state.value.isEditingProvisioned) update { it.copy(repository = repository) } }
    fun onHistoryEntryDeleted(repository: String) {
        if (repositoryHistory == null) return
        viewModelScope.launch { repositoryService.deleteHistoryEntry(repository)?.let(::report); refreshLists() }
    }

    fun onTitleChanged(value: String) = update { it.copy(title = value) }
    fun onObjectiveChanged(value: String) = update { it.copy(objective = value) }
    fun onDescriptionChanged(value: String) = update { it.copy(description = value) }
    fun onExecutionDurationChanged(value: String) = update { TaskSetupDraftEditor.withExecutionDuration(it, value) }
    fun onMaxAttemptsChanged(value: String) = update { TaskSetupDraftEditor.withMaxAttempts(it, value) }
    fun onAdvancedToggled() = update { it.copy(advancedOpen = !it.advancedOpen) }
    fun onTransportAllowedChanged(value: String) = update { it.copy(transportAllowed = TaskSetupDraftEditor.splitLines(value)) }
    fun onTransportPreferredChanged(value: String) = update { it.copy(transportPreferred = value.trim()) }
    fun onTransportFallbackChanged(value: String) = update { it.copy(transportFallbackOrder = TaskSetupDraftEditor.splitLines(value)) }
    fun onApprovedWritePathsChanged(value: String) = update { it.copy(approvedWritePaths = TaskSetupDraftEditor.splitLines(value)) }
    fun onDeniedPathsChanged(value: String) = update { it.copy(deniedPaths = TaskSetupDraftEditor.splitLines(value)) }
    fun onCapabilityChanged(capability: AgentCapability) = update { it.copy(capability = capability) }

    fun applyTemplate(templateId: String) {
        val template = TaskTemplates.find(templateId) ?: _state.value.templates.firstOrNull { it.id == templateId } ?: return
        update { TaskSetupDraftEditor.withTemplate(it, template) }
        _state.value = _state.value.copy(notice = SetupNotice.TEMPLATE_APPLIED)
    }

    fun copyFromDraft(draftId: String) {
        viewModelScope.launch { copyCoordinator.copyFromDraft(draftId)?.let { copied -> update { copied } } }
    }

    fun onSuccessCriterionAdded(text: String) { text.trim().takeIf(String::isNotEmpty)?.let { v -> update { TaskSetupDraftEditor.withCriterionAdded(it, v) } } }
    fun onSuccessCriterionChanged(index: Int, text: String) = update { TaskSetupDraftEditor.withCriterionChanged(it, index, text) }
    fun onSuccessCriterionRemoved(index: Int) = update { TaskSetupDraftEditor.withCriterionRemoved(it, index) }
    fun onDeliverableAdded(path: String) { path.trim().takeIf(String::isNotEmpty)?.let { v -> update { TaskSetupDraftEditor.withDeliverableAdded(it, v) } } }
    fun onDeliverablePathChanged(index: Int, path: String) = update { TaskSetupDraftEditor.withDeliverablePathChanged(it, index, path) }
    fun onDeliverableRequiredChanged(index: Int, required: Boolean) = update { TaskSetupDraftEditor.updateDeliverable(it, index) { d -> d.copy(required = required) } }
    fun onDeliverableDescriptionChanged(index: Int, description: String) = update { TaskSetupDraftEditor.updateDeliverable(it, index) { d -> d.copy(description = description) } }
    fun onDeliverableMediaTypeChanged(index: Int, mediaType: String) = update { TaskSetupDraftEditor.updateDeliverable(it, index) { d -> d.copy(mediaType = mediaType.trim().takeIf(String::isNotEmpty)) } }
    fun onDeliverableValidatorChanged(index: Int, validator: String) = update { TaskSetupDraftEditor.updateDeliverable(it, index) { d -> d.copy(validator = validator.trim().takeIf(String::isNotEmpty)) } }
    fun onDeliverableMaxBytesChanged(index: Int, maxBytes: String) = update { TaskSetupDraftEditor.withDeliverableMaxBytesChanged(it, index, maxBytes) }
    fun onDeliverableRemoved(index: Int) = update { it.copy(deliverables = it.deliverables.filterIndexed { pos, _ -> pos != index }) }
    fun onDeliverableDuplicated(index: Int) = update { TaskSetupDraftEditor.withDeliverableDuplicated(it, index) }
    fun onDeliverableMoved(index: Int, offset: Int) = update { TaskSetupDraftEditor.withDeliverableMoved(it, index, offset) }
    fun onDeliverablesBulkAdded(text: String) { TaskSetupDraftEditor.withDeliverablesBulkAdded(_state.value.draft, text)?.let { updated -> update { updated } } }
    fun onInputAdded(path: String, content: String) { path.trim().takeIf(String::isNotEmpty)?.let { v -> update { TaskSetupDraftEditor.withInputAdded(it, v, content) } } }
    fun onInputRemoved(id: String) = update { it.copy(inputs = it.inputs.filter { input -> input.id != id }) }

    fun testConnection() {
        val reference = _state.value.draft.repositoryRef
            ?: return report(SetupFailure("REPOSITORY_MALFORMED", "Write the repository as owner/name first."))
        viewModelScope.launch {
            _state.value = _state.value.copy(busy = true, failure = null)
            val outcome = repositoryService.testConnection(reference)
            _state.value = _state.value.copy(busy = false, uploadedBy = outcome.uploadedBy, access = outcome.access, notice = outcome.notice, failure = outcome.failure)
            recompute()
        }
    }

    fun provision() {
        if (provisioner == null) return
        if (provisioningCoordinator.isLegacyReadOnly(_state.value)) {
            return report(SetupFailure("LEGACY_READ_ONLY", "This task was frozen before BTC 1.3 and opens read-only. Start a new task to continue the work."))
        }
        val contract = validateBeforeSubmit() ?: return
        viewModelScope.launch { provisioningCoordinator.provision(contract, callbacks) }
    }

    fun updateTask() {
        val editingId = _state.value.editingTaskId ?: return
        if (provisioner == null || validateBeforeSubmit() == null) return
        viewModelScope.launch { updateCoordinator.updateTask(editingId, callbacks) }
    }

    fun copyProvisionedTask(taskId: String, onRefused: (String) -> Unit = {}, onCopied: (String) -> Unit) {
        viewModelScope.launch {
            when (val result = copyCoordinator.copyProvisionedTask(taskId)) {
                is CopyProvisionedOutcome.Copied -> onCopied(result.draftId)
                is CopyProvisionedOutcome.Refused -> { report(SetupFailure("INPUT_NOT_AVAILABLE", result.message)); onRefused(result.message) }
                is CopyProvisionedOutcome.Failed -> report(result.failure)
            }
        }
    }

    fun copyDossierTask(taskId: String, repositorySlug: String, contractText: String?, onCopied: (String) -> Unit) {
        viewModelScope.launch {
            when (val result = copyCoordinator.copyDossierTask(taskId, repositorySlug, contractText)) {
                is DraftCopyOutcome.Saved -> onCopied(result.draft.id)
                is DraftCopyOutcome.Failed -> report(result.failure)
            }
        }
    }

    fun copyAsNewTask() {
        viewModelScope.launch {
            when (val result = copyCoordinator.copyAsNewTask(_state.value.draft)) {
                is DraftCopyOutcome.Failed -> report(result.failure)
                is DraftCopyOutcome.Saved -> {
                    _state.value = session.applyCopiedDraft(result.draft, _state.value)
                    refreshLists(includeHistory = false); recompute()
                }
            }
        }
    }

    fun viewContract() { _state.value = _state.value.copy(contractPreview = currentContract().canonicalJson()) }
    fun hideContract() { _state.value = _state.value.copy(contractPreview = null) }
    fun copyReviewSummary() = copyText(TaskSetupDraftEditor.formatReviewSummary(_state.value.draft, currentContract()), "REVIEW_NOT_COPIED", "The review summary could not be copied to the clipboard.")
    fun copyContract() = copyText(_state.value.contractPreview ?: currentContract().canonicalJson(), "CONTRACT_NOT_COPIED", "The contract could not be copied to the clipboard.")
    fun saveAsTemplate(name: String) { viewModelScope.launch { session.saveAsTemplate(name, _state.value.draft, callbacks) } }
    fun deleteDraft() { viewModelScope.launch { session.deleteDraft(_state.value.draft.id, callbacks) } }
    fun closeAndKeepDraft(onClosed: () -> Unit) { viewModelScope.launch { if (session.closeAndKeepDraft(_state.value, callbacks)) onClosed() } }
    fun discardDraftAndClose(onClosed: () -> Unit) { viewModelScope.launch { if (session.discardDraftAndClose(_state.value.draft.id, callbacks)) onClosed() } }

    fun next() {
        val state = _state.value
        val target = state.step.next() ?: return
        if (!TaskSetupValidation.canLeave(state.issues, state.step)) return report(SetupFailure("STEP_BLOCKED", "Fix the problems of this step before you go on."))
        if (state.step == SetupStep.REPOSITORY) viewModelScope.launch { repositoryService.recordRepository(state.draft)?.let(::report); refreshLists() }
        goTo(target)
    }

    fun back() { _state.value.step.previous()?.let(::goTo) }
    fun goTo(step: SetupStep) {
        val before = _state.value.step
        if (before != step) audit(LedgerCategory.STEP, "wizard_step", "Wizard step: ${before.wireName} -> ${step.wireName}", AuditEntry.ACTOR_USER)
        savedStateHandle[KEY_STEP] = step.wireName
        _state.value = _state.value.copy(step = step)
        update(clearFrozen = false) { it.copy(step = step) }
    }

    fun currentContract(): BuildTaskContract = freezer.currentContract(_state.value)

    private fun validateBeforeSubmit(): BuildTaskContract? {
        val (contract, invalidState) = session.validateForSubmit(_state.value, effectiveHasToken())
        if (invalidState != null) {
            _state.value = invalidState
            report(SetupFailure("CONTRACT_INVALID", "The contract still has problems. They are shown on their step."))
        }
        return contract
    }

    private fun copyText(text: String, errorCode: String, errorMessage: String) {
        val board = clipboard ?: return
        if (board.copy(text)) _state.value = _state.value.copy(notice = SetupNotice.INSTRUCTIONS_COPIED, failure = null)
        else report(SetupFailure(errorCode, errorMessage))
    }

    private fun audit(category: LedgerCategory, event: String, summary: String, actor: String = AuditEntry.ACTOR_SYSTEM, detail: String? = null, subjectId: String = _state.value.draft.id) {
        if (subjectId.isNotBlank()) viewModelScope.launch { ledger.record(subjectId, category, event, summary, actor, detail) }
    }

    private fun update(clearFrozen: Boolean = true, block: (TaskSetupDraft) -> TaskSetupDraft) {
        val current = _state.value
        val raw = block(current.draft)
        val updated = raw.copy(publishedDigest = if (clearFrozen) null else raw.publishedDigest, updatedAtMillis = clock())
        _state.value = if (clearFrozen) current.copy(draft = updated, published = null, updateRefusal = null, failure = if (current.isEditingProvisioned) null else current.failure) else current.copy(draft = updated)
        if (!current.isEditingProvisioned) saves.trySend(updated)
        recompute()
    }

    private fun effectiveHasToken(): Boolean = _token.value.isNotBlank() || !tokenSource.currentToken().isNullOrBlank() || _state.value.hasSavedToken
    private fun recompute() { _state.value = session.recomputeState(_state.value, effectiveHasToken()) }
    private suspend fun refreshLists(includeHistory: Boolean = true) { _state.value = session.refreshLists(_state.value, includeHistory) }
    private fun report(failure: SetupFailure) { _state.value = _state.value.copy(failure = failure) }

    private fun reportProviderFailure(fallbackCode: String, fallbackPrefix: String, failure: Throwable) {
        val auth = TaskSetupContractFreezer.findAuthenticationFailure(failure)
        if (auth != null) { credentialPersistence.markRejectedByGitHub(auth.message); recompute(); report(SetupFailure("GITHUB_AUTH_FAILED", auth.message, retryable = false)) }
        else report(SetupFailure(fallbackCode, fallbackPrefix + failure.message))
    }

    companion object {
        const val KEY_STEP: String = "bbranch_setup_step"
        const val KEY_DRAFT: String = "bbranch_setup_draft"
        const val KEY_EDIT_TASK: String = "bbranch_setup_edit_task"
    }
}
