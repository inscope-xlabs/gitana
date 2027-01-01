package com.inscopexlabs.gitana.bbranch.ui.task

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.inscopexlabs.gitana.bbranch.application.GuidedSetupTransitionAdapter
import com.inscopexlabs.gitana.bbranch.application.ProvisionedTaskRepository
import com.inscopexlabs.gitana.bbranch.application.StagedPatchFileSummary
import com.inscopexlabs.gitana.bbranch.application.TaskTransitionBoundary
import com.inscopexlabs.gitana.bbranch.application.recovery.CredentialAwareRecoveryCoordinator
import com.inscopexlabs.gitana.bbranch.contract.BuildTaskContract
import com.inscopexlabs.gitana.bbranch.contract.Transport
import com.inscopexlabs.gitana.bbranch.delivery.CorrectionPromptBuilder
import com.inscopexlabs.gitana.bbranch.delivery.DeliveryPipeline
import com.inscopexlabs.gitana.bbranch.delivery.EffectiveDiffChecker
import com.inscopexlabs.gitana.bbranch.delivery.GitDataCommitter
import com.inscopexlabs.gitana.bbranch.delivery.VerifiedArchive
import com.inscopexlabs.gitana.bbranch.delivery.patch.PatchAdmissionService
import com.inscopexlabs.gitana.bbranch.delivery.patch.PatchApplicationService
import com.inscopexlabs.gitana.bbranch.delivery.patch.PatchInputMethod
import com.inscopexlabs.gitana.bbranch.github.BBranchGitHubPort
import com.inscopexlabs.gitana.bbranch.github.CredentialPersistence
import com.inscopexlabs.gitana.bbranch.github.NoOpCredentialPersistence
import com.inscopexlabs.gitana.bbranch.ledger.AuditEntry
import com.inscopexlabs.gitana.bbranch.ledger.AuditLedger
import com.inscopexlabs.gitana.bbranch.ledger.LedgerCategory
import com.inscopexlabs.gitana.bbranch.ledger.NoOpAuditLedger
import com.inscopexlabs.gitana.bbranch.provision.InMemoryOperationJournal
import com.inscopexlabs.gitana.bbranch.provision.ProvisionedTask
import com.inscopexlabs.gitana.bbranch.provision.ProvisioningState
import com.inscopexlabs.gitana.bbranch.rorg.HandoffAccessProvider
import com.inscopexlabs.gitana.bbranch.rorg.HandoffAccessResult
import com.inscopexlabs.gitana.bbranch.setup.InMemoryTaskInputStore
import com.inscopexlabs.gitana.bbranch.setup.SetupFailure
import com.inscopexlabs.gitana.bbranch.setup.SetupNotice
import com.inscopexlabs.gitana.bbranch.setup.TaskInputStore
import com.inscopexlabs.gitana.bbranch.state.DeliveryState
import com.inscopexlabs.gitana.bbranch.state.ExecutionState
import com.inscopexlabs.gitana.bbranch.state.PatchDeliveryStatus
import com.inscopexlabs.gitana.bbranch.task.DefaultTaskIdentityGenerator
import com.inscopexlabs.gitana.bbranch.task.TaskIdentityGenerator
import com.inscopexlabs.gitana.bbranch.ui.BuildBranchClipboard
import com.inscopexlabs.gitana.bbranch.ui.BuildBranchClipboardReader
import com.inscopexlabs.gitana.bbranch.ui.BuildBranchShare
import com.inscopexlabs.gitana.bbranch.ui.workspace.TokenWaitingBannerState
import com.inscopexlabs.gitana.bbranch.ui.workspace.WorkspaceSection
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * ViewModel for a single provisioned task, keyed strictly by [taskId].
 *
 * Delegates reload, handoff/export, delivery commit, patch admission/application, archive/deletion,
 * and snapshot persistence/ledger concerns to cohesive internal coordinators.
 */
class TaskViewModel(
    private val taskId: String,
    private val savedStateHandle: SavedStateHandle,
    private val provisionedTaskRepository: ProvisionedTaskRepository,
    private val gitHub: BBranchGitHubPort,
    private val clipboard: BuildBranchClipboard? = null,
    private val share: BuildBranchShare? = null,
    private val clipboardReader: BuildBranchClipboardReader? = null,
    private val deliveryPipeline: DeliveryPipeline = DeliveryPipeline(),
    private val committer: GitDataCommitter? = null,
    private val archive: VerifiedArchive? = null,
    private val diffChecker: EffectiveDiffChecker? = null,
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val patchAdmission: PatchAdmissionService = PatchAdmissionService(gitHub = gitHub, clock = clock),
    private val patchApplication: PatchApplicationService = PatchApplicationService(
        gitHub = gitHub, journal = InMemoryOperationJournal(), clock = clock,
    ),
    private val credentialPersistence: CredentialPersistence = NoOpCredentialPersistence(),
    private val ledger: AuditLedger = NoOpAuditLedger,
    private val identity: TaskIdentityGenerator = DefaultTaskIdentityGenerator(),
    private val transitionBoundary: TaskTransitionBoundary? = null,
    private val inputStore: TaskInputStore = InMemoryTaskInputStore(),
    private val handoffAccess: HandoffAccessProvider? = null,
    private val credentialRecovery: CredentialAwareRecoveryCoordinator? = null,
) : ViewModel() {

    private val transitionAdapter = transitionBoundary?.let(::GuidedSetupTransitionAdapter)
    private val persistence = TaskPersistenceAndLedger(taskId, provisionedTaskRepository, ledger)
    private val loader = TaskLoader(taskId, provisionedTaskRepository, deliveryPipeline, patchAdmission, archive, credentialPersistence)
    private val handoffCoordinator = TaskHandoffCoordinator(taskId, provisionedTaskRepository, gitHub, credentialPersistence, identity, inputStore, handoffAccess)
    private val deliveryCoordinator = TaskDeliveryCoordinator(committer, credentialPersistence, transitionAdapter)
    private val patchCoordinator = TaskPatchCoordinator(gitHub, patchAdmission, patchApplication, transitionAdapter, clock)
    private val archiveCoordinator = TaskArchiveCoordinator(taskId, provisionedTaskRepository, gitHub, archive, diffChecker, credentialPersistence, identity, transitionAdapter, inputStore)

    private val _state = MutableStateFlow(
        TaskUiState(
            taskId = taskId,
            selectedTab = savedStateHandle.get<String>(KEY_SELECTED_TAB)?.let { n -> TaskTab.entries.firstOrNull { it.name == n } } ?: TaskTab.HANDOFF,
            selectedSection = savedStateHandle.get<String>(KEY_SELECTED_SECTION)?.let { w -> WorkspaceSection.entries.firstOrNull { it.wireName == w } },
        ),
    )
    private var inputSaveJob: Job? = null

    val uiState: StateFlow<TaskUiState> = _state.stateIn(viewModelScope, SharingStarted.Eagerly, _state.value)

    private val callbacks = TaskCallbacks(
        currentState = { _state.value },
        updateState = { _state.value = it },
        setDerivedState = ::setStateWithDerived,
        persistSnapshot = { kind, detail ->
            persistence.persistSnapshot(kind, detail, { _state.value }, { _state.value = it }, ::loadTokenWaiting, ::report)
        },
        report = ::report,
        reportProviderFailure = ::reportProviderFailure,
    )

    init {
        reload()
        viewModelScope.launch { persistence.observeStateChanges(_state) }
        if (handoffAccess != null) viewModelScope.launch {
            handoffCoordinator.loadAccessEnabled()?.let { enabled -> _state.value = _state.value.copy(accessAvailable = true, includeAccess = enabled) }
        }
    }

    fun reload() {
        viewModelScope.launch {
            val loaded = loader.loadState(_state.value, loadTokenWaiting())
            _state.value = loaded
            if (!loaded.notFound) {
                // Load boundary snapshot after publishing loaded=true to avoid Room transaction contention.
                transitionBoundary?.let { boundary ->
                    runCatching { boundary.getSnapshot(loaded.taskId) }.getOrNull()?.let { snapshot ->
                        _state.value = _state.value.copy(lifecycleSnapshot = snapshot)
                    }
                }
            }
        }
    }

    fun selectTab(tab: TaskTab) { savedStateHandle[KEY_SELECTED_TAB] = tab.name; _state.value = _state.value.copy(selectedTab = tab) }
    fun selectSection(section: WorkspaceSection?) {
        if (section == null) savedStateHandle.remove<String>(KEY_SELECTED_SECTION) else savedStateHandle[KEY_SELECTED_SECTION] = section.wireName
        _state.value = _state.value.copy(selectedSection = section)
    }

    fun performPrimaryAction() {
        val action = _state.value.primaryAction ?: return
        viewModelScope.launch { persistence.audit(LedgerCategory.USER_ACTION, "primary_action", "Operator pressed: ${action.name}", AuditEntry.ACTOR_USER) }
        when (action) {
            TaskPrimaryAction.COPY_HANDOFF -> copyInstructions()
            TaskPrimaryAction.CHECK_DELIVERY -> if (activeDeliveryTransport() == Transport.UNIFIED_DIFF_V1) validatePatch() else validateDelivery()
            TaskPrimaryAction.COMMIT -> if (activeDeliveryTransport() == Transport.UNIFIED_DIFF_V1) applyPatch() else commitDelivery()
            TaskPrimaryAction.COLLECT_FILES -> collectDelivery()
        }
    }

    fun setIncludeAccess(enabled: Boolean) {
        if (handoffAccess == null) return
        _state.value = _state.value.copy(includeAccess = enabled, accessResult = null)
        viewModelScope.launch { handoffCoordinator.saveAccessEnabled(enabled) }
    }

    fun copyInstructions() {
        val task = _state.value.provisioned ?: return
        val board = clipboard ?: return
        withHandoffText(task) { text ->
            if (board.copy(text)) { markSubmitted(task, SetupNotice.INSTRUCTIONS_COPIED); schedulePersist("instructions_copied", "Handoff instructions copied") }
            else report(SetupFailure("INSTRUCTIONS_NOT_COPIED", "The agent instructions could not be copied to the clipboard."))
        }
    }

    fun shareInstructions() {
        val task = _state.value.provisioned ?: return
        val port = share ?: return
        withHandoffText(task) { text ->
            if (port.share(task.title, text)) { markSubmitted(task, SetupNotice.INSTRUCTIONS_SHARED); schedulePersist("instructions_shared", "Handoff instructions shared") }
            else report(SetupFailure("INSTRUCTIONS_NOT_SHARED", "The agent instructions could not be handed to another application."))
        }
    }

    fun copyContract() { copyText(_state.value.contractPreview ?: _state.value.frozenContractJson ?: return, "CONTRACT_NOT_COPIED", "The contract could not be copied to the clipboard.") }
    fun copyValidationReport() { copyText(TaskReportFormatter.formatDeliveryValidationReport(_state.value.deliveryOutcome ?: return), "VALIDATION_NOT_COPIED", "The validation report could not be copied to the clipboard.") }
    fun copyCorrectionPrompt() { copyText(_state.value.correctionPrompt ?: return, "CORRECTION_NOT_COPIED", "The correction prompt could not be copied to the clipboard.") }
    fun copyPatchValidationReport() {
        val text = TaskReportFormatter.formatPatchValidationReport(_state.value.patchRejections, _state.value.admittedPatch)
        if (text.isNotBlank()) copyText(text, "VALIDATION_NOT_COPIED", "The validation report could not be copied to the clipboard.")
    }

    fun markAgentStarted() {
        val task = _state.value.provisioned ?: return
        val next = when (task.state) {
            ProvisioningState.PROVISIONED, ProvisioningState.SUBMITTED -> ProvisioningState.ACCEPTED
            ProvisioningState.ACCEPTED -> ProvisioningState.RUNNING
            else -> task.state
        }
        val nextExec = when (next) { ProvisioningState.ACCEPTED -> ExecutionState.ACCEPTED; ProvisioningState.RUNNING -> ExecutionState.RUNNING; else -> _state.value.taskState.execution }
        setStateWithDerived(_state.value.copy(provisioned = task.copy(state = next), taskState = _state.value.taskState.copy(execution = nextExec), notice = SetupNotice.AGENT_STARTED, failure = null))
        schedulePersist("agent_started", "Agent state set to ${next.name}")
    }

    fun onDeliveryTextChanged(value: String) {
        val cur = _state.value
        val nextDelivery = if (cur.commitSha.isBlank() && cur.taskState.delivery != DeliveryState.DELIVERED) DeliveryState.PENDING else cur.taskState.delivery
        setStateWithDerived(cur.copy(deliveryText = value, deliveryOutcome = null, correctionPrompt = null, taskState = cur.taskState.copy(delivery = nextDelivery)))
        scheduleInputSave()
    }

    fun pasteFromClipboard() = readClipboardOrReport()?.let(::onDeliveryTextChanged)
    fun pastePatchFromClipboard() = readClipboardOrReport()?.let { onPatchTextChanged(it, PatchInputMethod.PASTE) }

    fun validateDelivery() {
        val text = _state.value.deliveryText
        if (text.isBlank()) return report(SetupFailure("DELIVERY_EMPTY", "Paste the answer of the agent first."))
        val outcome = deliveryPipeline.run(text, currentContract() ?: return)
        setStateWithDerived(_state.value.copy(deliveryOutcome = outcome, correctionPrompt = null, failure = null, taskState = _state.value.taskState.copy(execution = ExecutionState.COMPLETION_REPORTED, delivery = if (outcome.accepted) DeliveryState.CHECKS_PASSED else DeliveryState.CHECKS_FAILED)))
        schedulePersist("delivery_validated", if (outcome.accepted) "Text delivery checks passed" else "Text delivery checks failed")
    }

    fun buildCorrectionPrompt() {
        val outcome = _state.value.deliveryOutcome ?: return
        val contract = currentContract() ?: return
        setStateWithDerived(_state.value.copy(correctionPrompt = CorrectionPromptBuilder.build(outcome, contract)))
    }

    fun clearDelivery() {
        setStateWithDerived(_state.value.copy(deliveryText = "", deliveryOutcome = null, correctionPrompt = null, taskState = _state.value.taskState.copy(delivery = DeliveryState.PENDING)))
        schedulePersist("delivery_cleared", "Cleared text delivery")
    }

    fun commitDelivery() {
        if (committer == null) return
        val outcome = _state.value.deliveryOutcome ?: return report(SetupFailure("DELIVERY_NOT_CHECKED", "Check the delivery first."))
        if (!outcome.accepted) return report(SetupFailure("DELIVERY_REFUSED", "The delivery still has problems. Fix them first."))
        val task = _state.value.provisioned ?: return
        val contract = currentContract() ?: return
        viewModelScope.launch { deliveryCoordinator.commitDelivery(task, contract, outcome, _state.value.deliveryText, _state.value.uploadedBy, callbacks) }
    }

    fun onTransportSelected(transport: String) { setStateWithDerived(_state.value.copy(selectedTransport = transport)); schedulePersist("transport_selected", "Selected delivery transport $transport") }
    fun activeDeliveryTransport(contract: BuildTaskContract? = currentContract()): String = TaskStateDeriver.activeTransportFor(contract, _state.value.selectedTransport)
    fun onSharedDeliveryText(value: String) {
        selectTab(TaskTab.DELIVERY)
        if (activeDeliveryTransport() == Transport.UNIFIED_DIFF_V1) onPatchTextChanged(value, PatchInputMethod.SHARE_TARGET) else onDeliveryTextChanged(value)
    }

    fun onPatchTextChanged(value: String, method: PatchInputMethod = PatchInputMethod.PASTE) {
        val prev = _state.value
        val nextPatch = if (prev.commitSha.isBlank()) if (value.isBlank()) PatchDeliveryStatus.NOT_RECEIVED else PatchDeliveryStatus.PATCH_RECEIVED else prev.taskState.patchStatus
        setStateWithDerived(prev.copy(patchText = value, patchInputMethod = method, admittedPatch = null, patchRejections = emptyList(), taskState = prev.taskState.copy(delivery = if (prev.commitSha.isBlank()) DeliveryState.PENDING else prev.taskState.delivery, patchStatus = nextPatch)))
        scheduleInputSave()
    }

    fun clearPatch() {
        setStateWithDerived(_state.value.copy(patchText = "", admittedPatch = null, patchRejections = emptyList(), persistedStagedPatchFiles = emptyList(), taskState = _state.value.taskState.copy(patchStatus = PatchDeliveryStatus.NOT_RECEIVED)))
        schedulePersist("patch_cleared", "Cleared patch intake")
    }

    fun validatePatch() { val contract = currentContract() ?: return; viewModelScope.launch { patchCoordinator.validatePatch(contract, callbacks) } }
    fun applyPatch() {
        val admitted = _state.value.admittedPatch ?: return report(SetupFailure("PATCH_NOT_ADMITTED", "Validate the patch before applying it to the branch."))
        val contract = currentContract() ?: return
        viewModelScope.launch { patchCoordinator.applyPatch(admitted, contract, callbacks) }
    }

    fun collectDelivery() {
        if (archive == null) return
        val task = _state.value.provisioned ?: return
        val contract = currentContract() ?: return
        val outcome = _state.value.deliveryOutcome
        if (outcome != null && _state.value.taskState.patchStatus == PatchDeliveryStatus.NOT_RECEIVED) {
            if (!outcome.accepted) return report(SetupFailure("DELIVERY_REFUSED", "Only a delivery that passed every check can be collected."))
            viewModelScope.launch { archiveCoordinator.collectTextDelivery(task, contract, outcome, callbacks) }
            return
        }
        val admitted = _state.value.admittedPatch
        val files = admitted?.stagedFiles?.map { StagedPatchFileSummary(it.path, it.kind, it.validationState) } ?: _state.value.persistedStagedPatchFiles
        if (_state.value.taskState.patchStatus == PatchDeliveryStatus.PATCH_COMMITTED && (admitted != null || _state.value.commitSha.isNotBlank())) {
            viewModelScope.launch { archiveCoordinator.collectPatchDelivery(task, contract, files, callbacks) }
        }
    }

    fun dismissUnmergedDelete() { _state.value = _state.value.copy(unmergedDelete = null) }
    fun deleteTaskBranch(confirmedUnmerged: Boolean = false) {
        if (_state.value.archiveVerification?.verified != true) return report(SetupFailure("ARCHIVE_NOT_VERIFIED", "The branch may only be deleted after the collected files were verified on the device."))
        val task = _state.value.provisioned ?: return
        viewModelScope.launch { archiveCoordinator.deleteTaskBranch(task, confirmedUnmerged, callbacks) }
    }

    fun refreshTierA() {
        if (diffChecker == null) return
        val task = _state.value.provisioned ?: return
        val contract = currentContract() ?: return
        viewModelScope.launch { archiveCoordinator.refreshTierA(task, contract, callbacks) }
    }

    fun viewContract() {
        val text = _state.value.frozenContractJson?.takeIf(String::isNotBlank) ?: currentContract()?.canonicalJson() ?: return
        _state.value = _state.value.copy(contractPreview = text)
    }
    fun hideContract() { _state.value = _state.value.copy(contractPreview = null) }
    fun dismissExport() { _state.value = _state.value.copy(pendingExport = null) }
    fun currentContract(): BuildTaskContract? = _state.value.contract

    fun requestExport() {
        if (_state.value.busy) return
        viewModelScope.launch {
            _state.value = _state.value.copy(busy = true, pendingExport = null, notice = null, failure = null)
            _state.value = when (val result = handoffCoordinator.prepareExport()) {
                is ExportPrepareOutcome.Failed -> _state.value.copy(busy = false, pendingExport = null, failure = result.failure)
                is ExportPrepareOutcome.Ready -> _state.value.copy(busy = false, pendingExport = result.preparation, failure = null)
            }
        }
    }

    fun copyPendingExport() { _state.value = handoffCoordinator.applyCopyPendingExport(_state.value, clipboard?.let { it::copy }) }
    fun sharePendingExport() { _state.value = handoffCoordinator.applySharePendingExport(_state.value, share?.let { it::share }) }

    private fun withHandoffText(task: ProvisionedTask, deliver: (String) -> Unit) {
        val contract = _state.value.contract
        if (handoffAccess == null || contract == null || !_state.value.includeAccess) return deliver(task.prompt)
        if (_state.value.busy) return
        _state.value = _state.value.copy(busy = true, accessResult = null)
        viewModelScope.launch {
            val result = handoffCoordinator.fetchAccessBlock(task, contract, _state.value.frozenContractJson)
            _state.value = _state.value.copy(busy = false, accessResult = result)
            deliver((result as? HandoffAccessResult.Attached)?.block?.let { task.prompt + "\n\n" + it } ?: task.prompt)
        }
    }

    private fun markSubmitted(task: ProvisionedTask, notice: SetupNotice) = setStateWithDerived(
        _state.value.copy(provisioned = task.copy(state = ProvisioningState.SUBMITTED), taskState = _state.value.taskState.copy(execution = ExecutionState.SUBMITTED), notice = notice, failure = null),
    )
    private fun readClipboardOrReport(): String? = clipboardReader?.let { r -> r.read()?.takeIf(String::isNotBlank) ?: null.also { report(SetupFailure("CLIPBOARD_EMPTY", "The clipboard holds no text.")) } }
    private fun copyText(text: String, code: String, message: String) {
        val board = clipboard ?: return
        if (board.copy(text)) setStateWithDerived(_state.value.copy(notice = SetupNotice.INSTRUCTIONS_COPIED, failure = null)) else report(SetupFailure(code, message))
    }
    private fun loadTokenWaiting(): TokenWaitingBannerState? = credentialRecovery?.resumeState?.value?.let { TokenWaitingBannerState.fromReport(it, taskIdFilter = taskId) }
    private fun setStateWithDerived(candidate: TaskUiState) { _state.value = TaskStateDeriver.withDerived(candidate) }
    private fun schedulePersist(kind: String, detail: String) {
        if (_state.value.provisioned != null && _state.value.recordVersion != null) viewModelScope.launch { callbacks.persistSnapshot(kind, detail) }
    }
    private fun scheduleInputSave() {
        inputSaveJob?.cancel()
        if (_state.value.commitSha.isBlank()) inputSaveJob = viewModelScope.launch { delay(INPUT_SAVE_DELAY_MILLIS); schedulePersist("delivery_input_changed", "Saved unchecked delivery input") }
    }
    private fun reportProviderFailure(code: String, prefix: String, failure: Throwable) {
        val auth = TaskStateDeriver.findAuthenticationFailure(failure)
        if (auth != null) { credentialPersistence.markRejectedByGitHub(auth.message); report(SetupFailure("GITHUB_AUTH_FAILED", auth.message, retryable = false)) }
        else report(SetupFailure(code, prefix + failure.message))
    }
    private fun report(failure: SetupFailure) { _state.value = _state.value.copy(failure = failure) }

    companion object {
        const val KEY_SELECTED_TAB: String = "bbranch_task_tab"
        const val KEY_SELECTED_SECTION: String = "bbranch_task_section"
        const val INPUT_SAVE_DELAY_MILLIS: Long = 400L
    }
}
