package com.inscopexlabs.gitana.bbranch.ui.task

import com.inscopexlabs.gitana.bbranch.rorg.HandoffAccessProvider
import com.inscopexlabs.gitana.bbranch.rorg.HandoffAccessResult
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.inscopexlabs.gitana.bbranch.application.GuidedSetupTransitionAdapter
import com.inscopexlabs.gitana.bbranch.application.PilotTaskPhase
import com.inscopexlabs.gitana.bbranch.application.ProvisionedTaskRecord
import com.inscopexlabs.gitana.bbranch.application.ProvisionedTaskRepository
import com.inscopexlabs.gitana.bbranch.application.StagedPatchFileSummary
import com.inscopexlabs.gitana.bbranch.application.StaleRecordVersionException
import com.inscopexlabs.gitana.bbranch.application.TaskStatusLabel
import com.inscopexlabs.gitana.bbranch.application.TaskTransitionBoundary
import com.inscopexlabs.gitana.bbranch.application.derivePilotPhase
import com.inscopexlabs.gitana.bbranch.application.deriveStatusLabel
import com.inscopexlabs.gitana.bbranch.contract.BuildTaskContract
import com.inscopexlabs.gitana.bbranch.contract.ContractBlock
import com.inscopexlabs.gitana.bbranch.contract.Deliverable
import com.inscopexlabs.gitana.bbranch.contract.DeliveryBlock
import com.inscopexlabs.gitana.bbranch.contract.Json
import com.inscopexlabs.gitana.bbranch.contract.PolicyBlock
import com.inscopexlabs.gitana.bbranch.contract.RepositoryBlock
import com.inscopexlabs.gitana.bbranch.contract.TaskBlock
import com.inscopexlabs.gitana.bbranch.contract.Transport
import com.inscopexlabs.gitana.bbranch.contract.TransportBlock
import com.inscopexlabs.gitana.bbranch.contract.asObject
import com.inscopexlabs.gitana.bbranch.contract.obj
import com.inscopexlabs.gitana.bbranch.contract.sha256Hex
import com.inscopexlabs.gitana.bbranch.contract.string
import com.inscopexlabs.gitana.bbranch.delivery.ArchiveResult
import com.inscopexlabs.gitana.bbranch.delivery.ArchiveVerification
import com.inscopexlabs.gitana.bbranch.delivery.Attestation
import com.inscopexlabs.gitana.bbranch.delivery.CorrectionPromptBuilder
import com.inscopexlabs.gitana.bbranch.delivery.DeliveryOutcome
import com.inscopexlabs.gitana.bbranch.delivery.DeliveryPipeline
import com.inscopexlabs.gitana.bbranch.delivery.EffectiveDiffChecker
import com.inscopexlabs.gitana.bbranch.delivery.GitDataCommitter
import com.inscopexlabs.gitana.bbranch.delivery.VerifiedArchive
import com.inscopexlabs.gitana.bbranch.delivery.patch.AdmittedPatchSet
import com.inscopexlabs.gitana.bbranch.delivery.patch.OperatorAuthorization
import com.inscopexlabs.gitana.bbranch.delivery.patch.PatchAdmissionOutcome
import com.inscopexlabs.gitana.bbranch.delivery.patch.PatchAdmissionService
import com.inscopexlabs.gitana.bbranch.delivery.patch.PatchApplicationOutcome
import com.inscopexlabs.gitana.bbranch.delivery.patch.PatchApplicationService
import com.inscopexlabs.gitana.bbranch.delivery.patch.PatchAuditEvent
import com.inscopexlabs.gitana.bbranch.delivery.patch.PatchChangeKind
import com.inscopexlabs.gitana.bbranch.delivery.patch.PatchInputMethod
import com.inscopexlabs.gitana.bbranch.delivery.patch.PatchMetadata
import com.inscopexlabs.gitana.bbranch.delivery.patch.PatchRejection
import com.inscopexlabs.gitana.bbranch.github.BBranchGitHubPort
import com.inscopexlabs.gitana.bbranch.ledger.AuditEntry
import com.inscopexlabs.gitana.bbranch.ledger.AuditLedger
import com.inscopexlabs.gitana.bbranch.ledger.LedgerCategory
import com.inscopexlabs.gitana.bbranch.ledger.NoOpAuditLedger
import com.inscopexlabs.gitana.bbranch.github.CredentialPersistence
import com.inscopexlabs.gitana.bbranch.github.GitHubProviderException
import com.inscopexlabs.gitana.bbranch.github.NoOpCredentialPersistence
import com.inscopexlabs.gitana.bbranch.model.RepositoryRef
import com.inscopexlabs.gitana.bbranch.provision.InMemoryOperationJournal
import com.inscopexlabs.gitana.bbranch.provision.ProvisionedTask
import com.inscopexlabs.gitana.bbranch.provision.ProvisioningState
import com.inscopexlabs.gitana.bbranch.setup.loadVerifiedInputs
import com.inscopexlabs.gitana.bbranch.setup.TaskInputStore
import com.inscopexlabs.gitana.bbranch.setup.InMemoryTaskInputStore
import com.inscopexlabs.gitana.bbranch.setup.SetupFailure
import com.inscopexlabs.gitana.bbranch.setup.SetupNotice
import com.inscopexlabs.gitana.bbranch.setup.TaskPackageExportPreparation
import com.inscopexlabs.gitana.bbranch.setup.TaskPackageExportPrepareResult
import com.inscopexlabs.gitana.bbranch.setup.TaskPackageExporter
import com.inscopexlabs.gitana.bbranch.state.DeliveryState
import com.inscopexlabs.gitana.bbranch.state.ExecutionState
import com.inscopexlabs.gitana.bbranch.state.PatchDeliveryStatus
import com.inscopexlabs.gitana.bbranch.state.RepositoryState
import com.inscopexlabs.gitana.bbranch.state.TaskState
import com.inscopexlabs.gitana.bbranch.task.DefaultTaskIdentityGenerator
import com.inscopexlabs.gitana.bbranch.task.TaskIdentityGenerator
import com.inscopexlabs.gitana.bbranch.ui.BuildBranchClipboard
import com.inscopexlabs.gitana.bbranch.ui.BuildBranchClipboardReader
import com.inscopexlabs.gitana.bbranch.ui.BuildBranchShare
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * The three tabs of [TaskScreen].
 */
enum class TaskTab {
    HANDOFF,
    DELIVERY,
    DETAILS,
}

/**
 * The single primary action highlighted in the [TaskScreen] header for the task's current state.
 */
enum class TaskPrimaryAction {
    COPY_HANDOFF,
    CHECK_DELIVERY,
    COMMIT,
    COLLECT_FILES,
}

/**
 * UI state of a single provisioned task on [TaskScreen].
 *
 * Driven strictly by [taskId] from [ProvisionedTaskRepository] and the stored frozen contract —
 * never from any setup wizard draft.
 */
data class TaskUiState(
    val taskId: String = "",
    val loaded: Boolean = false,
    val notFound: Boolean = false,
    val busy: Boolean = false,
    val provisioned: ProvisionedTask? = null,
    val contract: BuildTaskContract? = null,
    val frozenContractJson: String? = null,
    val contractPreview: String? = null,
    val selectedTab: TaskTab = TaskTab.HANDOFF,
    val deliveryText: String = "",
    val deliveryOutcome: DeliveryOutcome? = null,
    val correctionPrompt: String? = null,
    val taskState: TaskState = TaskState(),
    val attestation: Attestation? = null,
    val archive: ArchiveResult? = null,
    val archiveVerification: ArchiveVerification? = null,
    val commitSha: String = "",
    val uploadedBy: String = "",
    val selectedTransport: String? = null,
    val patchText: String = "",
    val patchInputMethod: PatchInputMethod = PatchInputMethod.PASTE,
    val patchAttempt: Int = 0,
    val admittedPatch: AdmittedPatchSet? = null,
    val lastPatchMetadata: PatchMetadata? = null,
    val patchRejections: List<PatchRejection> = emptyList(),
    val patchAuditEvents: List<PatchAuditEvent> = emptyList(),
    val persistedStagedPatchFiles: List<StagedPatchFileSummary> = emptyList(),
    val recordVersion: Long? = null,
    val taskPhase: String = PilotTaskPhase.ACTIVE,
    val taskStatusLabel: TaskStatusLabel = TaskStatusLabel.PROVISIONED,
    val primaryAction: TaskPrimaryAction? = null,
    val pendingExport: TaskPackageExportPreparation? = null,
    /** Set when a delete was asked for and the work of the branch is not known to be merged. */
    val unmergedDelete: UnmergedDelete? = null,
    val notice: SetupNotice? = null,
    val failure: SetupFailure? = null,
    /** True when the host can add read-only repository access to the handoff. */
    val accessAvailable: Boolean = false,
    val includeAccess: Boolean = true,
    /** What happened to access at the last copy or share. */
    val accessResult: HandoffAccessResult? = null,
)

/** Why deleting the task branch needs a second confirmation. */
enum class UnmergedDelete {
    /** No merged pull request holds the latest commit of the branch. */
    NOT_MERGED,

    /** The provider could not say whether the work was merged. */
    NOT_CHECKED,
}

/**
 * ViewModel for a single provisioned task, keyed strictly by [taskId].
 *
 * Owns handoff, delivery intake (structured text and unified diff patch), Tier A policy check,
 * archive collection/verification, and confirmed branch deletion using the stored frozen contract.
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
        gitHub = gitHub,
        journal = InMemoryOperationJournal(),
        clock = clock,
    ),
    private val credentialPersistence: CredentialPersistence = NoOpCredentialPersistence(),
    private val ledger: AuditLedger = NoOpAuditLedger,
    private val identity: TaskIdentityGenerator = DefaultTaskIdentityGenerator(),
    transitionBoundary: TaskTransitionBoundary? = null,
    private val inputStore: TaskInputStore = InMemoryTaskInputStore(),
    private val handoffAccess: HandoffAccessProvider? = null,
) : ViewModel() {

    private val transitionAdapter: GuidedSetupTransitionAdapter? =
        transitionBoundary?.let(::GuidedSetupTransitionAdapter)

    private val initialTab = savedStateHandle.get<String>(KEY_SELECTED_TAB)
        ?.let { name -> TaskTab.entries.firstOrNull { it.name == name } }
        ?: TaskTab.HANDOFF

    private val _state = MutableStateFlow(TaskUiState(taskId = taskId, selectedTab = initialTab))
    private val persistMutex = Mutex()
    private var inputSaveJob: Job? = null

    val uiState: StateFlow<TaskUiState> = _state.stateIn(
        scope = viewModelScope,
        started = SharingStarted.Eagerly,
        initialValue = _state.value,
    )

    init {
        reload()
        observeForLedger()
        loadAccessPreference()
    }

    /**
     * Writes the audit ledger from the changes of the state, so that every notice, failure,
     * status change, start and end of work, and tab switch is recorded without a call at each
     * place that changes the state.
     *
     * A state flow keeps only the latest value, so two changes that follow each other faster than
     * this collector runs can be recorded as one. The explicit calls of [audit] do not have that limit.
     */
    private fun observeForLedger() {
        viewModelScope.launch {
            var previous: TaskUiState? = null
            _state.collect { current ->
                val before = previous
                previous = current
                if (!current.loaded || current.notFound) return@collect
                if (before == null || !before.loaded) {
                    audit(
                        LedgerCategory.LIFECYCLE, "task_opened", "Task opened",
                        detail = "status=${current.taskStatusLabel.displayName}",
                    )
                    return@collect
                }
                if (current.taskStatusLabel != before.taskStatusLabel) {
                    audit(
                        LedgerCategory.STATE_CHANGE, "status_changed",
                        "Status changed: ${before.taskStatusLabel.displayName} -> ${current.taskStatusLabel.displayName}",
                    )
                }
                if (current.busy != before.busy) {
                    audit(
                        LedgerCategory.PROCESS,
                        if (current.busy) "work_started" else "work_finished",
                        if (current.busy) "Work started" else "Work finished",
                    )
                }
                current.notice?.let { notice ->
                    if (notice != before.notice) {
                        audit(LedgerCategory.NOTIFICATION, "notice", "Notice shown: ${notice.name}")
                    }
                }
                current.failure?.let { failure ->
                    if (failure != before.failure) {
                        audit(LedgerCategory.NOTIFICATION, "failure", "Failure shown: ${failure.message}", detail = "code=${failure.code}")
                    }
                }
                if (current.selectedTab != before.selectedTab) {
                    audit(
                        LedgerCategory.USER_ACTION, "tab_selected", "Tab selected: ${current.selectedTab.name}",
                        actor = AuditEntry.ACTOR_USER,
                    )
                }
            }
        }
    }

    /**
     * Records a persisted step of the task (copy, agent start, check, commit, patch, collection,
     * branch deletion) in the audit ledger. Every such step goes through [persistSnapshot], so this is
     * the one place that covers them. The autosave of unchecked input is left out: it is noise.
     */
    private suspend fun auditStep(kind: String, detail: String) {
        val operatorSteps = setOf(
            "instructions_copied", "instructions_shared", "agent_started",
            "delivery_cleared", "patch_cleared", "transport_selected",
        )
        if (kind == "delivery_input_changed") return
        val patch = _state.value.lastPatchMetadata
        val extra = when (kind) {
            "patch_validated", "patch_rejected", "patch_apply_failed" ->
                patch?.let { "patchSetId=${it.patchSetId} payloadSha256=${it.payloadSha256}" }
            "patch_applied" ->
                listOfNotNull(
                    patch?.let { "patchSetId=${it.patchSetId} payloadSha256=${it.payloadSha256}" },
                    _state.value.commitSha.takeIf { it.isNotBlank() }?.let { "commit=$it" },
                ).joinToString(" ").ifBlank { null }
            "delivery_committed" ->
                _state.value.commitSha.takeIf { it.isNotBlank() }?.let { "commit=$it" }
            else -> null
        }
        if (kind in operatorSteps) {
            audit(LedgerCategory.USER_ACTION, kind, detail, actor = AuditEntry.ACTOR_USER, detail = extra)
        } else {
            audit(LedgerCategory.PROCESS, kind, detail, detail = extra)
        }
    }

    /** Appends one entry to the audit ledger of this task. A failing write never stops the workflow. */
    private suspend fun audit(
        category: LedgerCategory,
        event: String,
        summary: String,
        actor: String = AuditEntry.ACTOR_SYSTEM,
        detail: String? = null,
    ) {
        ledger.record(taskId, category, event, summary, actor, detail)
    }

    /** Loads or reloads the provisioned task from [provisionedTaskRepository] and re-validates uncommitted inputs. */
    fun reload() {
        viewModelScope.launch {
            val loadedRecord = runCatching { provisionedTaskRepository.load(taskId) }.getOrNull()
            if (loadedRecord == null) {
                _state.value = _state.value.copy(
                    taskId = taskId,
                    loaded = true,
                    notFound = true,
                    busy = false,
                    primaryAction = null,
                )
                return@launch
            }

            val frozenContract = buildContractFromRecord(loadedRecord)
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
                        delivery = if (freshOutcome.accepted) {
                            DeliveryState.CHECKS_PASSED
                        } else {
                            DeliveryState.CHECKS_FAILED
                        },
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
            ) || (loadedRecord.patchText.isNotBlank() &&
                restoredTaskState.delivery == DeliveryState.CHECKS_PASSED)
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
                    runCatching {
                        archive.verify(loadedRecord.taskId, loadedRecord.provisioned.executionId)
                    }.getOrNull()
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

            val contractUpdatedOnReload = _state.value.provisioned != null &&
                _state.value.provisioned?.contractDigest != loadedRecord.provisioned.contractDigest
            setStateWithDerived(
                _state.value.copy(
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
                    notice = if (contractUpdatedOnReload) SetupNotice.TASK_UPDATED else _state.value.notice,
                    failure = null,
                ),
            )
        }
    }

    /** Switches the visible tab on [TaskScreen]. */
    fun selectTab(tab: TaskTab) {
        savedStateHandle[KEY_SELECTED_TAB] = tab.name
        _state.value = _state.value.copy(selectedTab = tab)
    }

    /** Dispatches the single primary button shown in the [TaskScreen] header. */
    fun performPrimaryAction() {
        val action = _state.value.primaryAction ?: return
        viewModelScope.launch {
            audit(
                LedgerCategory.USER_ACTION, "primary_action", "Operator pressed: ${action.name}",
                actor = AuditEntry.ACTOR_USER,
            )
        }
        when (action) {
            TaskPrimaryAction.COPY_HANDOFF -> copyInstructions()
            TaskPrimaryAction.CHECK_DELIVERY -> {
                if (activeDeliveryTransport() == Transport.UNIFIED_DIFF_V1) {
                    validatePatch()
                } else {
                    validateDelivery()
                }
            }
            TaskPrimaryAction.COMMIT -> {
                if (activeDeliveryTransport() == Transport.UNIFIED_DIFF_V1) {
                    applyPatch()
                } else {
                    commitDelivery()
                }
            }
            TaskPrimaryAction.COLLECT_FILES -> collectDelivery()
        }
    }

    private fun loadAccessPreference() {
        val access = handoffAccess ?: return
        viewModelScope.launch {
            val enabled = access.isEnabled(taskId)
            _state.value = _state.value.copy(accessAvailable = true, includeAccess = enabled)
        }
    }

    /** Turns automatic repository access on or off for this task. */
    fun setIncludeAccess(enabled: Boolean) {
        val access = handoffAccess ?: return
        _state.value = _state.value.copy(includeAccess = enabled, accessResult = null)
        viewModelScope.launch { access.setEnabled(taskId, enabled) }
    }

    /**
     * Gives [deliver] the handoff, with repository access appended when it is on. A failure to
     * get access never stops the handoff. The appended link is not kept in the task.
     */
    private fun withHandoffText(task: ProvisionedTask, deliver: (String) -> Unit) {
        val access = handoffAccess
        val contract = _state.value.contract
        if (access == null || contract == null || !_state.value.includeAccess) {
            deliver(task.prompt)
            return
        }
        if (_state.value.busy) return
        _state.value = _state.value.copy(busy = true, accessResult = null)
        viewModelScope.launch {
            val result = try {
                access.accessFor(task, contract, _state.value.frozenContractJson)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                HandoffAccessResult.Unavailable("Access could not be requested.")
            }
            _state.value = _state.value.copy(busy = false, accessResult = result)
            val block = (result as? HandoffAccessResult.Attached)?.block
            deliver(if (block == null) task.prompt else task.prompt + "\n\n" + block)
        }
    }

    /**
     * Copies the instructions for the agent to the clipboard.
     */
    fun copyInstructions() {
        val task = _state.value.provisioned ?: return
        val board = clipboard ?: return
        withHandoffText(task) { text ->
            if (board.copy(text)) {
                setStateWithDerived(
                    _state.value.copy(
                        provisioned = task.copy(state = ProvisioningState.SUBMITTED),
                        taskState = _state.value.taskState.copy(execution = ExecutionState.SUBMITTED),
                        notice = SetupNotice.INSTRUCTIONS_COPIED,
                        failure = null,
                    ),
                )
                schedulePersist("instructions_copied", "Handoff instructions copied")
            } else {
                report(
                    SetupFailure(
                        "INSTRUCTIONS_NOT_COPIED",
                        "The agent instructions could not be copied to the clipboard.",
                    ),
                )
            }
        }
    }

    /** Copies the frozen contract preview (or stored JSON) to the clipboard. */
    fun copyContract() {
        val text = _state.value.contractPreview
            ?: _state.value.frozenContractJson
            ?: return
        val board = clipboard ?: return
        if (board.copy(text)) {
            setStateWithDerived(
                _state.value.copy(
                    notice = SetupNotice.INSTRUCTIONS_COPIED,
                    failure = null,
                ),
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

    /** Copies the structured-text delivery validation report to the clipboard. */
    fun copyValidationReport() {
        val outcome = _state.value.deliveryOutcome ?: return
        val board = clipboard ?: return
        if (board.copy(formatDeliveryValidationReport(outcome))) {
            setStateWithDerived(
                _state.value.copy(
                    notice = SetupNotice.INSTRUCTIONS_COPIED,
                    failure = null,
                ),
            )
        } else {
            report(
                SetupFailure(
                    "VALIDATION_NOT_COPIED",
                    "The validation report could not be copied to the clipboard.",
                ),
            )
        }
    }

    /** Copies the correction prompt to the clipboard. */
    fun copyCorrectionPrompt() {
        val prompt = _state.value.correctionPrompt ?: return
        val board = clipboard ?: return
        if (board.copy(prompt)) {
            setStateWithDerived(
                _state.value.copy(
                    notice = SetupNotice.INSTRUCTIONS_COPIED,
                    failure = null,
                ),
            )
        } else {
            report(
                SetupFailure(
                    "CORRECTION_NOT_COPIED",
                    "The correction prompt could not be copied to the clipboard.",
                ),
            )
        }
    }

    /** Copies patch validation rejections or admission summary to the clipboard. */
    fun copyPatchValidationReport() {
        val board = clipboard ?: return
        val current = _state.value
        val text = formatPatchValidationReport(
            rejections = current.patchRejections,
            admitted = current.admittedPatch,
        )
        if (text.isBlank()) return
        if (board.copy(text)) {
            setStateWithDerived(
                _state.value.copy(
                    notice = SetupNotice.INSTRUCTIONS_COPIED,
                    failure = null,
                ),
            )
        } else {
            report(
                SetupFailure(
                    "VALIDATION_NOT_COPIED",
                    "The validation report could not be copied to the clipboard.",
                ),
            )
        }
    }

    /** Hands the instructions for the agent to another application. */
    fun shareInstructions() {
        val task = _state.value.provisioned ?: return
        val board = share ?: return
        withHandoffText(task) { text ->
            if (board.share(task.title, text)) {
                setStateWithDerived(
                    _state.value.copy(
                        provisioned = task.copy(state = ProvisioningState.SUBMITTED),
                        taskState = _state.value.taskState.copy(execution = ExecutionState.SUBMITTED),
                        notice = SetupNotice.INSTRUCTIONS_SHARED,
                        failure = null,
                    ),
                )
                schedulePersist("instructions_shared", "Handoff instructions shared")
            } else {
                report(
                    SetupFailure(
                        "INSTRUCTIONS_NOT_SHARED",
                        "The agent instructions could not be handed to another application.",
                    ),
                )
            }
        }
    }

    /** Marks the agent as started or running. */
    fun markAgentStarted() {
        val task = _state.value.provisioned ?: return
        val next = when (task.state) {
            ProvisioningState.PROVISIONED, ProvisioningState.SUBMITTED -> ProvisioningState.ACCEPTED
            ProvisioningState.ACCEPTED -> ProvisioningState.RUNNING
            else -> task.state
        }
        val nextExecution = when (next) {
            ProvisioningState.ACCEPTED -> ExecutionState.ACCEPTED
            ProvisioningState.RUNNING -> ExecutionState.RUNNING
            else -> _state.value.taskState.execution
        }
        setStateWithDerived(
            _state.value.copy(
                provisioned = task.copy(state = next),
                taskState = _state.value.taskState.copy(execution = nextExecution),
                notice = SetupNotice.AGENT_STARTED,
                failure = null,
            ),
        )
        schedulePersist("agent_started", "Agent state set to ${next.name}")
    }

    /** Records the answer of the agent as typed/pasted into structured text intake. */
    fun onDeliveryTextChanged(value: String) {
        val current = _state.value
        val nextDelivery = if (current.commitSha.isBlank() && current.taskState.delivery != DeliveryState.DELIVERED) {
            DeliveryState.PENDING
        } else {
            current.taskState.delivery
        }
        setStateWithDerived(
            current.copy(
                deliveryText = value,
                deliveryOutcome = null,
                correctionPrompt = null,
                taskState = current.taskState.copy(delivery = nextDelivery),
            ),
        )
        scheduleInputSave()
    }

    /** Puts the text of the clipboard into structured text intake. */
    fun pasteFromClipboard() {
        val reader = clipboardReader ?: return
        val text = reader.read()
        if (text.isNullOrBlank()) {
            report(SetupFailure("CLIPBOARD_EMPTY", "The clipboard holds no text."))
            return
        }
        onDeliveryTextChanged(text)
    }

    /** Dry-run checks the delivery against the stored frozen contract. */
    fun validateDelivery() {
        val text = _state.value.deliveryText
        if (text.isBlank()) {
            report(SetupFailure("DELIVERY_EMPTY", "Paste the answer of the agent first."))
            return
        }
        val contract = currentContract() ?: return
        val outcome = deliveryPipeline.run(text, contract)
        setStateWithDerived(
            _state.value.copy(
                deliveryOutcome = outcome,
                correctionPrompt = null,
                failure = null,
                taskState = _state.value.taskState.copy(
                    execution = ExecutionState.COMPLETION_REPORTED,
                    delivery = if (outcome.accepted) DeliveryState.CHECKS_PASSED else DeliveryState.CHECKS_FAILED,
                ),
            ),
        )
        schedulePersist(
            eventKind = "delivery_validated",
            eventDetail = if (outcome.accepted) "Text delivery checks passed" else "Text delivery checks failed",
        )
    }

    /** Builds the correction prompt for refusals of the checked delivery. */
    fun buildCorrectionPrompt() {
        val outcome = _state.value.deliveryOutcome ?: return
        val contract = currentContract() ?: return
        setStateWithDerived(
            _state.value.copy(
                correctionPrompt = CorrectionPromptBuilder.build(outcome, contract),
            ),
        )
    }

    /** Clears checked delivery text and resets uncommitted delivery state. */
    fun clearDelivery() {
        setStateWithDerived(
            _state.value.copy(
                deliveryText = "",
                deliveryOutcome = null,
                correctionPrompt = null,
                taskState = _state.value.taskState.copy(delivery = DeliveryState.PENDING),
            ),
        )
        schedulePersist("delivery_cleared", "Cleared text delivery")
    }

    /** Commits the accepted structured-text delivery to the task branch. */
    fun commitDelivery() {
        val worker = committer ?: return
        val outcome = _state.value.deliveryOutcome
        if (outcome == null) {
            report(SetupFailure("DELIVERY_NOT_CHECKED", "Check the delivery first."))
            return
        }
        if (!outcome.accepted) {
            report(SetupFailure("DELIVERY_REFUSED", "The delivery still has problems. Fix them first."))
            return
        }
        val task = _state.value.provisioned ?: return
        val contract = currentContract() ?: return
        viewModelScope.launch {
            _state.value = _state.value.copy(busy = true, failure = null)
            val files = outcome.files.associate { file ->
                file.path to file.content.toByteArray(Charsets.UTF_8)
            }
            val attestation = buildAttestation(contract)
            val message = attestation.commitMessage(
                "Build Branch delivery of " + contract.task.taskId + " (" + files.size + " files)",
            )
            val repository = contract.repository.repository.split("/")
            runCatching {
                worker.commit(
                    repository = RepositoryRef(repository[0], repository[1]),
                    branch = task.branch,
                    files = files,
                    message = message,
                    parentSha = task.baseCommitSha,
                    operationId = "commit-" + contract.task.taskId + "-" + deliveryDigest(),
                )
            }.onSuccess { result ->
                credentialPersistence.clearRejectedState()
                val currentTask = _state.value.provisioned
                setStateWithDerived(
                    _state.value.copy(
                        provisioned = currentTask?.copy(branchHeadSha = result.sha),
                        commitSha = result.sha,
                        attestation = attestation,
                        taskState = _state.value.taskState.copy(
                            execution = ExecutionState.COMPLETION_REPORTED,
                            delivery = DeliveryState.DELIVERED,
                            repository = RepositoryState.BRANCH_UPDATED,
                        ),
                        notice = SetupNotice.DELIVERY_COMMITTED,
                    ),
                )
                persistSnapshot(
                    eventKind = "delivery_committed",
                    eventDetail = "Committed delivery ${result.sha.take(12)}",
                )
                _state.value = _state.value.copy(busy = false)
            }.onFailure { failure ->
                runCatching {
                    transitionAdapter?.onDeliveryFailed(
                        taskId = task.taskId,
                        code = "DELIVERY_NOT_COMMITTED",
                        reason = failure.message ?: "The delivery could not be committed.",
                    )
                }
                _state.value = _state.value.copy(busy = false)
                reportProviderFailure(
                    fallbackCode = "DELIVERY_NOT_COMMITTED",
                    fallbackPrefix = "The delivery could not be committed: ",
                    failure = failure,
                )
            }
        }
    }

    /** Selects the active C-tier delivery intake UI transport. */
    fun onTransportSelected(transport: String) {
        setStateWithDerived(_state.value.copy(selectedTransport = transport))
        schedulePersist("transport_selected", "Selected delivery transport $transport")
    }

    /** Returns the active Tier C delivery transport for this task's frozen contract. */
    fun activeDeliveryTransport(contract: BuildTaskContract? = currentContract()): String {
        val allowed = contract?.delivery?.transport?.allowed.orEmpty()
        val preferred = contract?.delivery?.transport?.preferred.orEmpty()
        val chosen = _state.value.selectedTransport
        return when {
            chosen != null && (allowed.isEmpty() || allowed.contains(chosen)) -> chosen
            preferred == Transport.UNIFIED_DIFF_V1 && allowed.contains(Transport.UNIFIED_DIFF_V1) ->
                Transport.UNIFIED_DIFF_V1
            allowed.contains(Transport.STRUCTURED_TEXT_V1) -> Transport.STRUCTURED_TEXT_V1
            allowed.contains(Transport.UNIFIED_DIFF_V1) -> Transport.UNIFIED_DIFF_V1
            preferred.isNotBlank() -> preferred
            else -> Transport.STRUCTURED_TEXT_V1
        }
    }

    /** Routes Android share-target text directly to this open task's active intake. */
    fun onSharedDeliveryText(value: String) {
        selectTab(TaskTab.DELIVERY)
        if (activeDeliveryTransport() == Transport.UNIFIED_DIFF_V1) {
            onPatchTextChanged(value, PatchInputMethod.SHARE_TARGET)
        } else {
            onDeliveryTextChanged(value)
        }
    }

    /** Records patch text and input method while invalidating stale admission preview. */
    fun onPatchTextChanged(value: String, method: PatchInputMethod = PatchInputMethod.PASTE) {
        val prev = _state.value
        val nextPatchStatus = if (prev.commitSha.isBlank()) {
            if (value.isBlank()) {
                PatchDeliveryStatus.NOT_RECEIVED
            } else {
                PatchDeliveryStatus.PATCH_RECEIVED
            }
        } else {
            prev.taskState.patchStatus
        }
        setStateWithDerived(
            prev.copy(
                patchText = value,
                patchInputMethod = method,
                admittedPatch = null,
                patchRejections = emptyList(),
                taskState = prev.taskState.copy(
                    delivery = if (prev.commitSha.isBlank()) DeliveryState.PENDING else prev.taskState.delivery,
                    patchStatus = nextPatchStatus,
                ),
            ),
        )
        scheduleInputSave()
    }

    /** Reads patch text from the clipboard into patch intake. */
    fun pastePatchFromClipboard() {
        val reader = clipboardReader ?: return
        val text = reader.read()
        if (text.isNullOrBlank()) {
            report(SetupFailure("CLIPBOARD_EMPTY", "The clipboard holds no text."))
            return
        }
        onPatchTextChanged(text, PatchInputMethod.PASTE)
    }

    /** Clears current patch text and any pending admission preview. */
    fun clearPatch() {
        val prev = _state.value
        setStateWithDerived(
            prev.copy(
                patchText = "",
                admittedPatch = null,
                patchRejections = emptyList(),
                persistedStagedPatchFiles = emptyList(),
                taskState = prev.taskState.copy(patchStatus = PatchDeliveryStatus.NOT_RECEIVED),
            ),
        )
        schedulePersist("patch_cleared", "Cleared patch intake")
    }

    /** Runs Phase A non-mutating patch admission against the stored frozen contract. */
    fun validatePatch() {
        val current = _state.value
        val contract = currentContract() ?: return
        val nextAttempt = current.patchAttempt + 1
        viewModelScope.launch {
            _state.value = _state.value.copy(
                busy = true,
                failure = null,
                patchAttempt = nextAttempt,
                admittedPatch = null,
                patchRejections = emptyList(),
                taskState = _state.value.taskState.copy(
                    execution = ExecutionState.VALIDATING,
                    delivery = DeliveryState.SUBMITTED,
                    patchStatus = PatchDeliveryStatus.PATCH_ADMISSION,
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
                    setStateWithDerived(
                        _state.value.copy(
                            admittedPatch = admitted,
                            lastPatchMetadata = admitted.metadata,
                            patchRejections = emptyList(),
                            patchAuditEvents = (_state.value.patchAuditEvents + admitted.auditEvents).distinctBy {
                                it.timestampMillis.toString() + it.type.name + it.message
                            },
                            persistedStagedPatchFiles = admitted.stagedFiles.map { file ->
                                StagedPatchFileSummary(file.path, file.kind, file.validationState)
                            },
                            taskState = _state.value.taskState.copy(
                                execution = ExecutionState.COMPLETION_REPORTED,
                                delivery = DeliveryState.CHECKS_PASSED,
                                patchStatus = PatchDeliveryStatus.PATCH_READY_FOR_REVIEW,
                            ),
                            notice = SetupNotice.PATCH_ADMITTED,
                        ),
                    )
                    persistSnapshot(
                        eventKind = "patch_validated",
                        eventDetail = "Patch admitted (attempt $nextAttempt)",
                    )
                    _state.value = _state.value.copy(busy = false)
                }

                is PatchAdmissionOutcome.Rejected -> {
                    val first = outcome.rejections.firstOrNull()
                    setStateWithDerived(
                        _state.value.copy(
                            admittedPatch = null,
                            lastPatchMetadata = outcome.metadata,
                            patchRejections = outcome.rejections,
                            patchAuditEvents = (_state.value.patchAuditEvents + outcome.auditEvents).distinctBy {
                                it.timestampMillis.toString() + it.type.name + it.message
                            },
                            persistedStagedPatchFiles = emptyList(),
                            taskState = _state.value.taskState.copy(
                                execution = ExecutionState.COMPLETION_REPORTED,
                                delivery = DeliveryState.CHECKS_FAILED,
                                patchStatus = PatchDeliveryStatus.PATCH_REJECTED,
                            ),
                            failure = first?.let {
                                SetupFailure(it.code.name, it.message, retryable = it.retryable)
                            },
                        ),
                    )
                    persistSnapshot(
                        eventKind = "patch_rejected",
                        eventDetail = "Patch rejected (attempt $nextAttempt)",
                    )
                    _state.value = _state.value.copy(busy = false)
                }
            }
        }
    }

    /** Runs Phase B atomic patch application after explicit operator confirmation. */
    fun applyPatch() {
        val current = _state.value
        val admitted = current.admittedPatch
        if (admitted == null) {
            report(SetupFailure("PATCH_NOT_ADMITTED", "Validate the patch before applying it to the branch."))
            return
        }
        val contract = currentContract() ?: return
        viewModelScope.launch {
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
            _state.value = _state.value.copy(
                busy = true,
                failure = null,
                taskState = _state.value.taskState.copy(
                    patchStatus = PatchDeliveryStatus.PATCH_APPLYING,
                ),
            )
            when (
                val result = patchApplication.apply(
                    admitted = admitted,
                    contract = contract,
                    authorization = authorization,
                )
            ) {
                is PatchApplicationOutcome.Applied -> {
                    val currentTask = _state.value.provisioned
                    setStateWithDerived(
                        _state.value.copy(
                            provisioned = currentTask?.copy(branchHeadSha = result.commitSha),
                            uploadedBy = operatorLogin,
                            commitSha = result.commitSha,
                            attestation = result.attestation,
                            lastPatchMetadata = result.metadata,
                            patchRejections = emptyList(),
                            patchAuditEvents = (_state.value.patchAuditEvents + result.auditEvents).distinctBy {
                                it.timestampMillis.toString() + it.type.name + it.message
                            },
                            persistedStagedPatchFiles = admitted.stagedFiles.map { file ->
                                StagedPatchFileSummary(file.path, file.kind, file.validationState)
                            },
                            taskState = _state.value.taskState.copy(
                                execution = ExecutionState.COMPLETION_REPORTED,
                                delivery = DeliveryState.DELIVERED,
                                repository = RepositoryState.BRANCH_UPDATED,
                                patchStatus = PatchDeliveryStatus.PATCH_COMMITTED,
                            ),
                            notice = SetupNotice.PATCH_APPLIED,
                        ),
                    )
                    persistSnapshot(
                        eventKind = "patch_applied",
                        eventDetail = "Applied patch commit ${result.commitSha.take(12)}",
                    )
                    _state.value = _state.value.copy(busy = false)
                }

                is PatchApplicationOutcome.Failed -> {
                    setStateWithDerived(
                        _state.value.copy(
                            patchRejections = listOf(result.rejection),
                            patchAuditEvents = (_state.value.patchAuditEvents + result.auditEvents).distinctBy {
                                it.timestampMillis.toString() + it.type.name + it.message
                            },
                            taskState = _state.value.taskState.copy(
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
                    persistSnapshot(
                        eventKind = "patch_apply_failed",
                        eventDetail = "Patch application failed: ${result.rejection.code.name}",
                    )
                    runCatching {
                        transitionAdapter?.onDeliveryFailed(
                            taskId = _state.value.taskId,
                            code = result.rejection.code.name,
                            reason = result.rejection.message,
                        )
                    }
                    _state.value = _state.value.copy(busy = false)
                }
            }
        }
    }

    /** Collects the delivered files into the archive on device and verifies it. */
    fun collectDelivery() {
        val worker = archive ?: return
        val task = _state.value.provisioned ?: return
        val outcome = _state.value.deliveryOutcome
        val admittedPatch = _state.value.admittedPatch
        val contract = currentContract() ?: return
        if (outcome != null && _state.value.taskState.patchStatus == PatchDeliveryStatus.NOT_RECEIVED) {
            if (!outcome.accepted) {
                report(SetupFailure("DELIVERY_REFUSED", "Only a delivery that passed every check can be collected."))
                return
            }
            viewModelScope.launch {
                _state.value = _state.value.copy(busy = true, failure = null)
                val files = outcome.files.associate { file ->
                    file.path to file.content.toByteArray(Charsets.UTF_8)
                }
                val mediaTypes = contract.delivery.requiredArtifacts.associate { it.path to it.mediaType.orEmpty() }
                val validation = outcome.files.associate { it.path to it.state.name.lowercase() }
                runCatching {
                    worker.archive(
                        taskId = task.taskId,
                        attemptId = task.executionId,
                        executionId = task.executionId,
                        files = files,
                        mediaTypes = mediaTypes,
                        validation = validation,
                    )
                }.onSuccess { result ->
                    val verification = worker.verify(task.taskId, task.executionId)
                    setStateWithDerived(
                        _state.value.copy(
                            archive = result,
                            archiveVerification = verification,
                            taskState = _state.value.taskState.copy(
                                execution = if (verification.verified) {
                                    ExecutionState.COMPLETED
                                } else {
                                    ExecutionState.VALIDATING
                                },
                            ),
                            notice = if (verification.verified) {
                                SetupNotice.ARCHIVE_VERIFIED
                            } else {
                                SetupNotice.ARCHIVE_NOT_VERIFIED
                            },
                        ),
                    )
                    persistSnapshot(
                        eventKind = "delivery_collected",
                        eventDetail = if (verification.verified) {
                            "Collected and verified archive (${result.manifest.size} files)"
                        } else {
                            "Collected archive but verification reported problems"
                        },
                    )
                    if (!verification.verified) {
                        runCatching {
                            transitionAdapter?.onArchiveVerificationFailed(
                                taskId = task.taskId,
                                reason = "Collected archive failed verification.",
                            )
                        }
                    }
                    _state.value = _state.value.copy(busy = false)
                }.onFailure { failure ->
                    _state.value = _state.value.copy(busy = false)
                    report(
                        SetupFailure(
                            "ARCHIVE_NOT_WRITTEN",
                            "The files could not be collected: " + failure.message,
                        ),
                    )
                }
            }
            return
        }
        val patchFilesForCollection: List<StagedPatchFileSummary> = admittedPatch?.stagedFiles?.map {
            StagedPatchFileSummary(it.path, it.kind, it.validationState)
        } ?: _state.value.persistedStagedPatchFiles
        if (_state.value.taskState.patchStatus == PatchDeliveryStatus.PATCH_COMMITTED &&
            (admittedPatch != null || _state.value.commitSha.isNotBlank())
        ) {
            viewModelScope.launch {
                _state.value = _state.value.copy(busy = true, failure = null)
                val repoParts = task.repository.split("/")
                val repoRef = RepositoryRef(repoParts[0], repoParts[1])
                runCatching {
                    val filesToArchive = linkedMapOf<String, ByteArray>()
                    patchFilesForCollection
                        .filter { it.kind != PatchChangeKind.DELETE }
                        .forEach { file ->
                            filesToArchive[file.path] = gitHub.downloadFile(repoRef, task.branch, file.path)
                        }
                    if (filesToArchive.isEmpty()) {
                        contract.delivery.requiredArtifacts.forEach { artifact ->
                            gitHub.readFileAtCommit(repoRef, _state.value.commitSha, artifact.path)?.let { bytes ->
                                filesToArchive[artifact.path] = bytes
                            }
                        }
                    }
                    val mediaTypes = contract.delivery.requiredArtifacts.associate { it.path to it.mediaType.orEmpty() }
                    val validation = patchFilesForCollection.associate { it.path to it.validationState }
                    worker.archive(
                        taskId = task.taskId,
                        attemptId = task.executionId,
                        executionId = task.executionId,
                        files = filesToArchive,
                        mediaTypes = mediaTypes,
                        validation = validation,
                    )
                }.onSuccess { result ->
                    val verification = worker.verify(task.taskId, task.executionId)
                    setStateWithDerived(
                        _state.value.copy(
                            archive = result,
                            archiveVerification = verification,
                            taskState = _state.value.taskState.copy(
                                execution = if (verification.verified) ExecutionState.COMPLETED else ExecutionState.VALIDATING,
                                patchStatus = if (verification.verified) {
                                    PatchDeliveryStatus.ARTIFACTS_VERIFIED
                                } else {
                                    _state.value.taskState.patchStatus
                                },
                            ),
                            notice = if (verification.verified) {
                                SetupNotice.ARCHIVE_VERIFIED
                            } else {
                                SetupNotice.ARCHIVE_NOT_VERIFIED
                            },
                        ),
                    )
                    persistSnapshot(
                        eventKind = "patch_collected",
                        eventDetail = if (verification.verified) {
                            "Collected and verified patched archive (${result.manifest.size} files)"
                        } else {
                            "Collected patched archive but verification reported problems"
                        },
                    )
                    if (!verification.verified) {
                        runCatching {
                            transitionAdapter?.onArchiveVerificationFailed(
                                taskId = task.taskId,
                                reason = "Collected patched archive failed verification.",
                            )
                        }
                    }
                    _state.value = _state.value.copy(busy = false)
                }.onFailure { failure ->
                    _state.value = _state.value.copy(busy = false)
                    report(
                        SetupFailure(
                            "ARCHIVE_NOT_WRITTEN",
                            "The patched files could not be collected: " + failure.message,
                        ),
                    )
                }
            }
        }
    }

    fun dismissUnmergedDelete() {
        _state.value = _state.value.copy(unmergedDelete = null)
    }

    /**
     * Deletes the task branch after archive verification succeeded. Unless [confirmedUnmerged], a branch whose latest commit is not
     * part of a merged pull request is kept and [TaskUiState.unmergedDelete] is set.
     */
    fun deleteTaskBranch(confirmedUnmerged: Boolean = false) {
        val verification = _state.value.archiveVerification
        if (verification == null || !verification.verified) {
            report(
                SetupFailure(
                    "ARCHIVE_NOT_VERIFIED",
                    "The branch may only be deleted after the collected files were verified on the device.",
                ),
            )
            return
        }
        val task = _state.value.provisioned ?: return
        viewModelScope.launch {
            _state.value = _state.value.copy(busy = true, failure = null, unmergedDelete = null)
            val repository = task.repository.split("/")
            if (!confirmedUnmerged) {
                val blocked = unmergedReason(RepositoryRef(repository[0], repository[1]), task.branch)
                if (blocked != null) {
                    _state.value = _state.value.copy(busy = false, unmergedDelete = blocked)
                    return@launch
                }
            }
            // Tasks provisioned before inputs were kept get them now, while the branch still exists.
            runCatching {
                provisionedTaskRepository.load(taskId)?.let { record ->
                    loadVerifiedInputs(record, inputStore, gitHub, identity)
                }
            }
            runCatching {
                gitHub.deleteBranch(RepositoryRef(repository[0], repository[1]), task.branch)
            }.onSuccess {
                credentialPersistence.clearRejectedState()
                setStateWithDerived(
                    _state.value.copy(
                        taskState = _state.value.taskState.copy(repository = RepositoryState.BRANCH_DELETED),
                        notice = SetupNotice.BRANCH_DELETED,
                    ),
                )
                persistSnapshot(
                    eventKind = "branch_deleted",
                    eventDetail = "Deleted remote branch ${task.branch}",
                )
                _state.value = _state.value.copy(busy = false)
            }.onFailure { failure ->
                runCatching {
                    transitionAdapter?.onBranchDeleteFailed(
                        taskId = task.taskId,
                        reason = failure.message ?: "The task branch could not be deleted.",
                    )
                }
                _state.value = _state.value.copy(busy = false)
                reportProviderFailure(
                    fallbackCode = "BRANCH_NOT_DELETED",
                    fallbackPrefix = "The task branch could not be deleted: ",
                    failure = failure,
                )
            }
        }
    }

    /** Null when the delete may go ahead without a second confirmation. */
    private suspend fun unmergedReason(repository: RepositoryRef, branch: String): UnmergedDelete? =
        try {
            val head = gitHub.readBranchHead(repository, branch)
            when {
                // Nothing is left to lose; the delete reports what it finds.
                head == null -> null
                gitHub.listPullRequests(repository, head = branch, base = null, state = "closed")
                    .any { it.merged && it.headSha == head } -> null
                else -> UnmergedDelete.NOT_MERGED
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            UnmergedDelete.NOT_CHECKED
        }

    /** Checks the changes pushed by a Tier A agent against the frozen contract policy. */
    fun refreshTierA() {
        val checker = diffChecker ?: return
        val task = _state.value.provisioned ?: return
        val contract = currentContract() ?: return
        viewModelScope.launch {
            _state.value = _state.value.copy(busy = true, failure = null)
            val repository = task.repository.split("/")
            val repositoryRef = RepositoryRef(repository[0], repository[1])
            // Compare from the head the app last wrote, so the app's own task files are not judged as agent changes.
            val checkedFrom = task.branchHeadSha.ifBlank { task.baseCommitSha }
            runCatching {
                val head = checkNotNull(gitHub.readBranchHead(repositoryRef, task.branch)) {
                    "The task branch no longer exists."
                }
                if (head == checkedFrom) {
                    null
                } else {
                    checker.check(
                        repository = repositoryRef,
                        branch = task.branch,
                        baseSha = checkedFrom,
                        headSha = head,
                        contract = contract,
                    )
                }
            }.onSuccess { result ->
                if (result == null) {
                    _state.value = _state.value.copy(busy = false, notice = null)
                    report(
                        SetupFailure(
                            "TIER_A_NO_CHANGES",
                            "The agent has not pushed anything to the task branch yet.",
                        ),
                    )
                    return@onSuccess
                }
                setStateWithDerived(
                    _state.value.copy(
                        taskState = _state.value.taskState.copy(
                            delivery = if (result.accepted) {
                                DeliveryState.CHECKS_PASSED
                            } else {
                                DeliveryState.CHECKS_FAILED
                            },
                        ),
                        notice = if (result.accepted) {
                            SetupNotice.TIER_A_ACCEPTED
                        } else {
                            SetupNotice.TIER_A_REFUSED
                        },
                    ),
                )
                persistSnapshot(
                    eventKind = "tier_a_checked",
                    eventDetail = if (result.accepted) "Tier A branch check accepted" else "Tier A branch check refused",
                )
                _state.value = _state.value.copy(busy = false)
                if (!result.accepted) {
                    report(
                        SetupFailure(
                            "TIER_A_VIOLATION",
                            result.violations.joinToString(" ") { it.message },
                        ),
                    )
                }
            }.onFailure { failure ->
                _state.value = _state.value.copy(busy = false)
                reportProviderFailure(
                    fallbackCode = "TIER_A_NOT_CHECKED",
                    fallbackPrefix = "The changes of the agent could not be checked: ",
                    failure = failure,
                )
            }
        }
    }

    /** Opens the canonical frozen contract dialog. */
    fun viewContract() {
        val text = _state.value.frozenContractJson?.takeIf { it.isNotBlank() }
            ?: currentContract()?.canonicalJson()
            ?: return
        _state.value = _state.value.copy(contractPreview = text)
    }

    /** Closes the canonical frozen contract dialog. */
    fun hideContract() {
        _state.value = _state.value.copy(contractPreview = null)
    }

    /**
     * Prepares a `bbranch-task-package` export from the stored frozen contract without changing
     * any task state. Reads any declared input files via GitHub and refuses if any cannot be read.
     */
    fun requestExport() {
        if (_state.value.busy) return
        viewModelScope.launch {
            _state.value = _state.value.copy(
                busy = true,
                pendingExport = null,
                notice = null,
                failure = null,
            )
            credentialPersistence.awaitLoaded()
            val record = runCatching { provisionedTaskRepository.load(taskId) }.getOrNull()
            if (record == null) {
                _state.value = _state.value.copy(
                    busy = false,
                    failure = SetupFailure(
                        code = "EXPORT_TASK_NOT_FOUND",
                        message = "The task to export could not be found.",
                        retryable = false,
                    ),
                )
                return@launch
            }
            when (
                val result = TaskPackageExporter.fromProvisionedRecord(
                    record = record,
                    readInputFile = { repository, branch, path ->
                        gitHub.downloadFile(repository, branch, path)
                    },
                    identity = identity,
                    storedInputs = inputStore.load(record.taskId),
                )
            ) {
                is TaskPackageExportPrepareResult.Refused -> {
                    _state.value = _state.value.copy(
                        busy = false,
                        pendingExport = null,
                        failure = SetupFailure(
                            code = "EXPORT_REFUSED",
                            message = result.reason,
                            retryable = true,
                        ),
                    )
                }
                is TaskPackageExportPrepareResult.Ready -> {
                    _state.value = _state.value.copy(
                        busy = false,
                        pendingExport = result.preparation,
                        failure = null,
                    )
                }
            }
        }
    }

    /** Copies the prepared task package JSON to the clipboard without mutating the task. */
    fun copyPendingExport() {
        val pending = _state.value.pendingExport ?: return
        val board = clipboard
        if (board != null && board.copy(pending.renderedJson)) {
            _state.value = _state.value.copy(
                pendingExport = null,
                notice = SetupNotice.TASK_EXPORTED_COPIED,
                failure = null,
            )
        } else {
            _state.value = _state.value.copy(
                pendingExport = null,
                failure = SetupFailure(
                    code = "EXPORT_NOT_COPIED",
                    message = "The task package could not be copied to the clipboard.",
                ),
            )
        }
    }

    /** Shares the prepared task package JSON via Android share without mutating the task. */
    fun sharePendingExport() {
        val pending = _state.value.pendingExport ?: return
        val port = share
        if (port != null && port.share(pending.title, pending.renderedJson)) {
            _state.value = _state.value.copy(
                pendingExport = null,
                notice = SetupNotice.TASK_EXPORTED_SHARED,
                failure = null,
            )
        } else {
            _state.value = _state.value.copy(
                pendingExport = null,
                failure = SetupFailure(
                    code = "EXPORT_NOT_SHARED",
                    message = "The task package could not be handed to another application.",
                ),
            )
        }
    }

    /** Closes the export dialog without copying or sharing. */
    fun dismissExport() {
        _state.value = _state.value.copy(pendingExport = null)
    }

    /** Returns the stored frozen contract for this task (never rebuilt from any draft). */
    fun currentContract(): BuildTaskContract? = _state.value.contract

    private fun buildContractFromRecord(record: ProvisionedTaskRecord): BuildTaskContract {
        val frozenJson = record.frozenContractJson?.takeIf { it.isNotBlank() }
        if (frozenJson != null) {
            val parsed = BuildTaskContract.parse(frozenJson).contract
            if (parsed != null) {
                val baseSha = runCatching {
                    Json.parse(frozenJson).asObject()?.obj("repository")?.string("base_sha")
                }.getOrNull()?.takeIf { it.isNotBlank() }
                    ?: parsed.repository.baseRevision.ifBlank { record.provisioned.baseCommitSha }
                return parsed.copy(
                    repository = parsed.repository.copy(
                        baseRevision = baseSha,
                        branch = parsed.repository.branch.ifBlank { record.provisioned.branch },
                        repository = parsed.repository.repository.ifBlank { record.provisioned.repository },
                    ),
                    frozenJson = frozenJson,
                )
            }
        }
        val provisioned = record.provisioned
        return BuildTaskContract(
            task = TaskBlock(
                taskId = provisioned.taskId,
                executionId = provisioned.executionId,
                attempt = 1,
                title = provisioned.title,
                objective = provisioned.title,
                successCriteria = emptyList(),
            ),
            repository = RepositoryBlock(
                provider = "github",
                repository = provisioned.repository,
                branch = provisioned.branch,
                baseRevision = provisioned.baseCommitSha,
                templateRevision = provisioned.templateRevision,
            ),
            policy = PolicyBlock(
                approvedWritePaths = emptyList(),
                deniedPaths = PolicyBlock.DEFAULT_DENIED_PATHS,
            ),
            delivery = DeliveryBlock(
                transport = TransportBlock(
                    allowed = listOf(Transport.STRUCTURED_TEXT_V1),
                    preferred = Transport.STRUCTURED_TEXT_V1,
                ),
                requiredArtifacts = provisioned.deliverables.map { item ->
                    Deliverable(
                        path = item.path,
                        required = item.required,
                        mediaType = item.mediaType.takeIf { it.isNotBlank() },
                    )
                },
            ),
        )
    }

    private fun buildAttestation(contract: BuildTaskContract): Attestation {
        val transport = contract.delivery.transport.preferred.ifEmpty { Transport.STRUCTURED_TEXT_V1 }
        val reason = if (contract.delivery.transport.allowed.size == 1) {
            "The operator answered that the agent can only reply with text."
        } else {
            "The operator answered that the agent can run git and push to GitHub."
        }
        return Attestation(
            transport = transport,
            agentId = agentIdOfDelivery(),
            envelopeDigest = deliveryDigest(),
            contractDigest = contract.digest(),
            uploadedBy = _state.value.uploadedBy,
            capabilityReason = reason,
        )
    }

    private fun deliveryDigest(): String =
        sha256Hex(_state.value.deliveryText.toByteArray(Charsets.UTF_8))

    private fun agentIdOfDelivery(): String {
        val line = _state.value.deliveryText.lines().firstOrNull { it.trim().startsWith("agent_id:") }
        return line?.substringAfter(":")?.trim()?.takeIf { it.isNotEmpty() } ?: "unknown"
    }

    private fun setStateWithDerived(candidate: TaskUiState) {
        val archiveVerified = candidate.archiveVerification?.verified
            ?: if (candidate.archive == null) false else null
        val nextPhase = derivePilotPhase(
            provisioned = candidate.provisioned,
            taskState = candidate.taskState,
            commitSha = candidate.commitSha,
            deliveryText = candidate.deliveryText,
            patchText = candidate.patchText,
            archiveVerified = archiveVerified,
            aborted = candidate.taskPhase == PilotTaskPhase.ABORTED,
        )
        val nextLabel = deriveStatusLabel(
            phase = nextPhase,
            provisioned = candidate.provisioned,
            taskState = candidate.taskState,
            commitSha = candidate.commitSha,
            deliveryText = candidate.deliveryText,
            patchText = candidate.patchText,
        )
        val primary = derivePrimaryAction(candidate)
        _state.value = candidate.copy(
            taskPhase = nextPhase,
            taskStatusLabel = nextLabel,
            primaryAction = primary,
        )
    }

    private fun derivePrimaryAction(state: TaskUiState): TaskPrimaryAction? {
        if (state.provisioned == null || state.notFound) return null
        val archiveVerified = state.archiveVerification?.verified == true ||
            state.taskState.execution == ExecutionState.COMPLETED ||
            state.taskState.patchStatus == PatchDeliveryStatus.ARTIFACTS_VERIFIED
        if (archiveVerified) return null

        val isCommitted = state.commitSha.isNotBlank() ||
            state.taskState.delivery == DeliveryState.DELIVERED ||
            state.taskState.patchStatus == PatchDeliveryStatus.PATCH_COMMITTED
        if (isCommitted) return TaskPrimaryAction.COLLECT_FILES

        val transport = activeTransportFor(state)
        val checkPassed = if (transport == Transport.UNIFIED_DIFF_V1) {
            state.admittedPatch != null
        } else {
            state.deliveryOutcome?.accepted == true
        }
        if (checkPassed) return TaskPrimaryAction.COMMIT

        val deliveryEntered = if (transport == Transport.UNIFIED_DIFF_V1) {
            state.patchText.isNotBlank()
        } else {
            state.deliveryText.isNotBlank()
        }
        if (deliveryEntered) return TaskPrimaryAction.CHECK_DELIVERY

        return TaskPrimaryAction.COPY_HANDOFF
    }

    private fun activeTransportFor(state: TaskUiState): String {
        val contract = state.contract
        val allowed = contract?.delivery?.transport?.allowed.orEmpty()
        val preferred = contract?.delivery?.transport?.preferred.orEmpty()
        val chosen = state.selectedTransport
        return when {
            chosen != null && (allowed.isEmpty() || allowed.contains(chosen)) -> chosen
            preferred == Transport.UNIFIED_DIFF_V1 && allowed.contains(Transport.UNIFIED_DIFF_V1) ->
                Transport.UNIFIED_DIFF_V1
            allowed.contains(Transport.STRUCTURED_TEXT_V1) -> Transport.STRUCTURED_TEXT_V1
            allowed.contains(Transport.UNIFIED_DIFF_V1) -> Transport.UNIFIED_DIFF_V1
            preferred.isNotBlank() -> preferred
            else -> Transport.STRUCTURED_TEXT_V1
        }
    }

    private fun schedulePersist(eventKind: String, eventDetail: String) {
        if (_state.value.provisioned == null || _state.value.recordVersion == null) return
        viewModelScope.launch {
            persistSnapshot(eventKind = eventKind, eventDetail = eventDetail)
        }
    }

    /**
     * Saves pasted or typed delivery input shortly after it changes, so it survives a restart before it is checked.
     * Nothing is saved once a delivery is committed, because the saved input then records what was committed.
     */
    private fun scheduleInputSave() {
        inputSaveJob?.cancel()
        if (_state.value.commitSha.isNotBlank()) return
        inputSaveJob = viewModelScope.launch {
            delay(INPUT_SAVE_DELAY_MILLIS)
            schedulePersist("delivery_input_changed", "Saved unchecked delivery input")
        }
    }

    private suspend fun persistSnapshot(eventKind: String, eventDetail: String) {
        auditStep(eventKind, eventDetail)
        persistMutex.withLock {
            val state = _state.value
            val task = state.provisioned ?: return@withLock
            val version = state.recordVersion ?: return@withLock
            val archivedVerified = state.archiveVerification?.verified
                ?: (state.taskState.execution == ExecutionState.COMPLETED ||
                    state.taskState.patchStatus == PatchDeliveryStatus.ARTIFACTS_VERIFIED)
            val derivedPhase = derivePilotPhase(
                provisioned = task,
                taskState = state.taskState,
                commitSha = state.commitSha,
                deliveryText = state.deliveryText,
                patchText = state.patchText,
                archiveVerified = archivedVerified,
                aborted = state.taskPhase == PilotTaskPhase.ABORTED,
            )
            val stagedPatchSummaries = state.admittedPatch?.stagedFiles?.map { file ->
                StagedPatchFileSummary(file.path, file.kind, file.validationState)
            } ?: state.persistedStagedPatchFiles

            val savedResult = runCatching {
                provisionedTaskRepository.update(
                    taskId = task.taskId,
                    expectedRecordVersion = version,
                    eventKind = eventKind,
                    eventDetail = eventDetail,
                ) { current ->
                    current.copy(
                        phase = derivedPhase,
                        provisioned = task,
                        taskState = state.taskState,
                        selectedTransport = state.selectedTransport,
                        deliveryText = state.deliveryText,
                        patchText = state.patchText,
                        patchInputMethod = state.patchInputMethod,
                        patchAttempt = state.patchAttempt,
                        commitSha = state.commitSha,
                        uploadedBy = state.uploadedBy,
                        attestation = state.attestation,
                        archive = state.archive,
                        lastPatchMetadata = state.lastPatchMetadata,
                        patchAuditEvents = state.patchAuditEvents,
                        stagedPatchFiles = stagedPatchSummaries,
                    )
                }
            }
            savedResult
                .onSuccess { saved ->
                    _state.value = _state.value.copy(
                        recordVersion = saved.recordVersion,
                        taskPhase = saved.phase,
                        taskStatusLabel = saved.statusLabel(),
                    )
                }
                .onFailure { failure ->
                    val code = if (failure is StaleRecordVersionException) {
                        "STALE_TASK_VERSION"
                    } else {
                        "TASK_PROGRESS_NOT_SAVED"
                    }
                    report(
                        SetupFailure(
                            code = code,
                            message = "The provisioned task progress could not be saved: " + failure.message,
                        ),
                    )
                }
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


    private fun formatDeliveryValidationReport(outcome: DeliveryOutcome): String {
        val lines = mutableListOf<String>()
        lines += if (outcome.accepted) {
            "Delivery validation: ACCEPTED"
        } else {
            "Delivery validation: REFUSED"
        }
        lines += "totalBytes=${outcome.totalBytes}"
        outcome.files.forEach { file ->
            val linePart = file.line?.let { " (line $it)" } ?: ""
            lines += "${file.state.name} — ${file.path}$linePart"
            lines += "  ${file.message}"
        }
        outcome.rejections.forEach { rejection ->
            lines += rejection.message
            lines += "  ${rejection.code.name} / ${rejection.component} / ${rejection.operation} / ${rejection.correlationId}"
        }
        return lines.joinToString("\n")
    }

    private fun formatPatchValidationReport(
        rejections: List<PatchRejection>,
        admitted: AdmittedPatchSet?,
    ): String {
        val lines = mutableListOf<String>()
        if (rejections.isNotEmpty()) {
            lines += "Patch validation: REJECTED"
            rejections.forEach { rejection ->
                lines += rejection.message
                val detail = listOfNotNull(
                    rejection.code.name,
                    rejection.path,
                    rejection.hunkIndex?.let { "hunk $it" },
                    rejection.line?.let { "line $it" },
                ).joinToString(" · ")
                if (detail.isNotBlank()) {
                    lines += "  $detail"
                }
            }
        }
        admitted?.let { set ->
            lines += "Patch validation: ADMITTED"
            val preview = set.preview
            lines += "+${preview.totalAddedFiles} added, ~${preview.totalModifiedFiles} modified, -${preview.totalDeletedFiles} deleted · ${preview.totalResultBytes} bytes"
            lines += "stagedTreeDigest=${preview.stagedTreeDigest}"
            preview.files.forEach { file ->
                lines += "${file.changeKind.name} — ${file.path}"
                lines += "  old=${file.oldBytes ?: 0}B -> new=${file.newBytes ?: 0}B (${file.hunkCount} hunk, +${file.additions}/-${file.deletions}) · ${file.validationState}"
            }
        }
        return lines.joinToString("\n")
    }

    companion object {
        const val KEY_SELECTED_TAB: String = "bbranch_task_tab"
        const val INPUT_SAVE_DELAY_MILLIS: Long = 400L
    }
}
