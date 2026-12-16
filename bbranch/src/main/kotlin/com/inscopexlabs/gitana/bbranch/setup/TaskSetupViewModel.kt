package com.inscopexlabs.gitana.bbranch.setup

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.inscopexlabs.gitana.bbranch.contract.Btc13Mapper
import com.inscopexlabs.gitana.bbranch.contract.BuildBranchContract
import com.inscopexlabs.gitana.bbranch.contract.ContractBlock
import com.inscopexlabs.gitana.bbranch.contract.Json
import com.inscopexlabs.gitana.bbranch.contract.asObject
import com.inscopexlabs.gitana.bbranch.contract.obj
import com.inscopexlabs.gitana.bbranch.contract.string
import com.inscopexlabs.gitana.bbranch.v31.github.GitHubOperatorIdentityVerifier
import java.time.Instant
import com.inscopexlabs.gitana.bbranch.contract.BuildTaskContract
import com.inscopexlabs.gitana.bbranch.contract.ContractIssue
import com.inscopexlabs.gitana.bbranch.contract.ContractValidator
import com.inscopexlabs.gitana.bbranch.contract.MediaTypeInference
import com.inscopexlabs.gitana.bbranch.contract.Transport
import com.inscopexlabs.gitana.bbranch.delivery.Attestation
import com.inscopexlabs.gitana.bbranch.delivery.ArchiveResult
import com.inscopexlabs.gitana.bbranch.delivery.ArchiveVerification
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
import com.inscopexlabs.gitana.bbranch.provision.InMemoryOperationJournal
import com.inscopexlabs.gitana.bbranch.provision.ProvisionedTask
import com.inscopexlabs.gitana.bbranch.provision.ProvisioningState
import com.inscopexlabs.gitana.bbranch.state.DeliveryState
import com.inscopexlabs.gitana.bbranch.state.ExecutionState
import com.inscopexlabs.gitana.bbranch.state.PatchDeliveryStatus
import com.inscopexlabs.gitana.bbranch.state.RepositoryState
import com.inscopexlabs.gitana.bbranch.state.TaskState
import com.inscopexlabs.gitana.bbranch.task.TaskIdentityGenerator
import com.inscopexlabs.gitana.bbranch.ui.BuildBranchClipboard
import com.inscopexlabs.gitana.bbranch.ui.BuildBranchClipboardReader
import com.inscopexlabs.gitana.bbranch.ui.BuildBranchShare
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * What the last successful operation of the setup did.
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
}

/**
 * The failure of an operation of the setup.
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
 *
 * @property step the step the operator is on.
 * @property draft the draft of the task.
 * @property issues the problems of the draft, each one pointing at the step that owns it.
 * @property drafts the drafts that are stored, for the list on the home screen.
 * @property templates the templates that the operator can start from.
 * @property repositoryHistory the repositories the operator used before, most recent first.
 * @property access the result of the last connection check.
 * @property busy true while an operation is running.
 * @property notice what the last successful operation did.
 * @property failure the last failure, when there was one.
 * @property contractPreview the canonical document of the contract, when it is shown.
 * @property published the contract that was published, when it was published.
 * @property provisioned the task after the branch was provisioned.
 * @property deliveryText the answer of the agent, as the operator pasted it.
 * @property deliveryOutcome the result of the check of the delivery.
 * @property correctionPrompt the message that fixes the refusals of the delivery.
 * @property taskState the state of the task in the three dimensions.
 * @property attestation how the delivery arrived.
 * @property archive the archive of the collected files.
 * @property archiveVerification the result of the verification of the archive.
 * @property commitSha the identifier of the commit of the delivery.
 * @property uploadedBy the identity of the operator, as the token of the operator sees it.
 * @property loaded true when the draft was read.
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
    val deliveryText: String = "",
    val deliveryOutcome: DeliveryOutcome? = null,
    val correctionPrompt: String? = null,
    val taskState: TaskState = TaskState(),
    val attestation: Attestation? = null,
    val archive: ArchiveResult? = null,
    val archiveVerification: ArchiveVerification? = null,
    val commitSha: String = "",
    val uploadedBy: String = "",
    val loaded: Boolean = false,
    val selectedTransport: String? = null,
    val patchText: String = "",
    val patchInputMethod: PatchInputMethod = PatchInputMethod.PASTE,
    val patchAttempt: Int = 0,
    val admittedPatch: AdmittedPatchSet? = null,
    val lastPatchMetadata: PatchMetadata? = null,
    val patchRejections: List<PatchRejection> = emptyList(),
    val patchAuditEvents: List<PatchAuditEvent> = emptyList(),
)

/**
 * The ViewModel of the guided setup.
 *
 * The ViewModel owns the draft of the operator, the problems of the draft and the result
 * of the last operation. The screen observes one [StateFlow] and dispatches the operator
 * actions as calls on this class (coding standards, Standard 1, Stage 2).
 *
 * The draft is written on every change, so that the operator loses nothing when the app is
 * closed (addendum, stage 2: "drafts survive").
 *
 * Standard 1, Stage 3: every failure is reported with a stable code and a plain message,
 * and the problems of the contract point at the step that owns the field.
 * Standard 2, Stage 4: the draft identity and the step live in the [SavedStateHandle], so
 * that the wizard survives the process death of the app; every coroutine runs in
 * [viewModelScope].
 * Standard 2, Stage 5: every dependency is a constructor parameter, so the wizard can be
 * driven by fakes without Robolectric.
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
) : ViewModel() {

    private val _state = MutableStateFlow(TaskSetupUiState())

    /**
     * The state the wizard draws.
     *
     * The state is shared with [SharingStarted.Eagerly], because the draft has to be in
     * the store of the ViewModel from the first moment, also while no screen observes it:
     * the wizard writes the draft on every change, and the screen may come back to it
     * later.
     */
    val uiState: StateFlow<TaskSetupUiState> = _state.stateIn(
        scope = viewModelScope,
        started = SharingStarted.Eagerly,
        initialValue = TaskSetupUiState(),
    )

    private val _token = MutableStateFlow("")

    /**
     * The GitHub token typed into the current session field.
     *
     * Held in this dedicated stream and in [tokenSource] (in memory only until the operator
     * explicitly chooses Save token). It is never written into a draft and never part of
     * [uiState] (ADD-004).
     */
    val token: StateFlow<String> = _token.asStateFlow()

    /** The drafts that have to be written. The channel keeps the last one. */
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
     * Opens the wizard.
     *
     * @param draftId the draft to resume, or null to start a new one.
     */
    fun start(draftId: String?) {
        viewModelScope.launch {
            val current = _state.value
            if (draftId != null && current.loaded && current.draft.id == draftId) {
                // The wizard is already showing this draft. Coming back to it (from the
                // share target, or from another tab) must keep the task that is live in
                // it: the provisioned branch, the delivery, the attestation, the archive.
                return@launch
            }
            val existing = draftId?.let { id -> draftStore.load(id) }
            val base = existing ?: newDraft()
            val historySnapshot = loadRepositoryHistorySnapshot()
            // A new task starts with the repository the operator used last, so that the
            // first step of the wizard is already filled for the common case. Saved tokens
            // remain encrypted until unlocked in memory and are never pre-filled into inputs.
            val draft = if (existing == null && base.repository.isBlank()) {
                historySnapshot.entries.firstOrNull()?.repository?.let { base.copy(repository = it) } ?: base
            } else {
                base
            }
            val published = publishedStore.load(draft.id)
            // The saved step belongs to the draft it was saved for. A new draft starts at
            // the first step, whatever step the previous task ended on.
            val resumed = savedStateHandle.get<String>(KEY_DRAFT) == draft.id
            val savedStep = if (resumed) {
                savedStateHandle.get<String>(KEY_STEP)?.let { name ->
                    SetupStep.entries.firstOrNull { it.wireName == name }
                }
            } else {
                null
            }
            val step = savedStep ?: draft.step
            savedStateHandle[KEY_DRAFT] = draft.id
            savedStateHandle[KEY_STEP] = step.wireName
            // Everything that belongs to the task that was open before is dropped, so a new
            // draft never shows the branch, the delivery or the state of another task.
            _state.value = _state.value.copy(
                draft = draft,
                step = step,
                issues = emptyList(),
                access = null,
                busy = false,
                contractPreview = null,
                published = published,
                provisioned = null,
                deliveryText = "",
                deliveryOutcome = null,
                correctionPrompt = null,
                taskState = TaskState(),
                attestation = null,
                archive = null,
                archiveVerification = null,
                commitSha = "",
                uploadedBy = "",
                loaded = true,
                notice = SetupNotice.DRAFT_SAVED,
                failure = null,
                repositoryHistory = historySnapshot.entries,
                repositoryHistoryStatus = historySnapshot.status,
                repositoryHistoryErrorMessage = historySnapshot.errorMessage,
            )
            refreshLists(includeHistory = false)
            recompute()
            saves.trySend(draft)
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
                    _token.value = ""
                    _state.value = _state.value.copy(
                        notice = SetupNotice.TOKEN_SAVED,
                        failure = null,
                        hasUnsavedTokenInput = false,
                    )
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

    /** Records the repository the operator typed, in the owner/name form. */
    fun onRepositoryChanged(value: String) = update { it.copy(repository = value) }

    /** Fills the repository field from an entry of the history. */
    fun onRepositorySelected(repository: String) = update { it.copy(repository = repository) }

    /** Removes one entry of the repository history. The draft itself is not touched. */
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

    /** Records the title the operator typed. */
    fun onTitleChanged(value: String) = update { it.copy(title = value) }

    /** Records the objective the operator typed. */
    fun onObjectiveChanged(value: String) = update { it.copy(objective = value) }

    /** Records the guided description of the task (requirements, constraints, context). */
    fun onDescriptionChanged(value: String) = update { it.copy(description = value) }

    /** Records the time the agent may take. */
    fun onExecutionDurationChanged(value: String) = update { draft ->
        val seconds = value.trim().toIntOrNull() ?: draft.executionMaxDurationSeconds
        draft.copy(executionMaxDurationSeconds = seconds.coerceAtLeast(1))
    }

    /** Records how often the task may be repeated. */
    fun onMaxAttemptsChanged(value: String) = update { draft ->
        val attempts = value.trim().toIntOrNull() ?: draft.executionMaxAttempts
        draft.copy(executionMaxAttempts = attempts.coerceAtLeast(1))
    }

    /** Opens or closes the advanced section. */
    fun onAdvancedToggled() = update { it.copy(advancedOpen = !it.advancedOpen) }

    /** Records the raw allowlist of the transport. */
    fun onTransportAllowedChanged(value: String) = update { draft ->
        draft.copy(transportAllowed = splitLines(value))
    }

    /** Records the raw preferred transport. */
    fun onTransportPreferredChanged(value: String) = update { it.copy(transportPreferred = value.trim()) }

    /** Records the raw order of the transports. */
    fun onTransportFallbackChanged(value: String) = update { draft ->
        draft.copy(transportFallbackOrder = splitLines(value))
    }

    /** Records the raw approved write paths. */
    fun onApprovedWritePathsChanged(value: String) = update { draft ->
        draft.copy(approvedWritePaths = splitLines(value))
    }

    /** Records the raw denied paths. */
    fun onDeniedPathsChanged(value: String) = update { draft ->
        draft.copy(deniedPaths = splitLines(value))
    }

    /**
     * Starts the draft from a template.
     *
     * The template fills the objective, the deliverables and the success criteria. The
     * title of the operator is kept, so that a template never overwrites what was typed.
     */
    fun applyTemplate(templateId: String) {
        val template = TaskTemplates.find(templateId)
            ?: _state.value.templates.firstOrNull { it.id == templateId }
            ?: return
        update { draft ->
            draft.copy(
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
        }
        _state.value = _state.value.copy(notice = SetupNotice.TEMPLATE_APPLIED)
    }

    /** Copies the shape of another draft into this one, under a new identity. */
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
                    publishedDigest = null,
                )
            }
        }
    }

    /** Adds a success criterion to the checklist. */
    fun onSuccessCriterionAdded(text: String) {
        val value = text.trim()
        if (value.isEmpty()) {
            return
        }
        update { it.copy(successCriteria = it.successCriteria + value) }
    }

    /** Replaces a success criterion of the checklist. */
    fun onSuccessCriterionChanged(index: Int, text: String) = update { draft ->
        draft.copy(
            successCriteria = draft.successCriteria.mapIndexed { position, item ->
                if (position == index) text else item
            },
        )
    }

    /** Removes a success criterion from the checklist. */
    fun onSuccessCriterionRemoved(index: Int) = update { draft ->
        draft.copy(successCriteria = draft.successCriteria.filterIndexed { position, _ -> position != index })
    }

    /**
     * Adds a file to the list of the deliverables.
     *
     * The media type, the validator and the encoding are inferred from the extension of
     * the path, and the operator may change them afterwards.
     */
    fun onDeliverableAdded(path: String) {
        val value = path.trim()
        if (value.isEmpty()) {
            return
        }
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

    /** Replaces the path of a deliverable and infers the values that follow it again. */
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

    /** Turns the required flag of a deliverable on or off. */
    fun onDeliverableRequiredChanged(index: Int, required: Boolean) = update { draft ->
        draft.copy(
            deliverables = draft.deliverables.mapIndexed { position, item ->
                if (position == index) item.copy(required = required) else item
            },
        )
    }

    /** Changes the description of a deliverable. */
    fun onDeliverableDescriptionChanged(index: Int, description: String) = update { draft ->
        draft.copy(
            deliverables = draft.deliverables.mapIndexed { position, item ->
                if (position == index) item.copy(description = description) else item
            },
        )
    }

    /** Changes the media type of a deliverable. */
    fun onDeliverableMediaTypeChanged(index: Int, mediaType: String) = update { draft ->
        draft.copy(
            deliverables = draft.deliverables.mapIndexed { position, item ->
                if (position == index) item.copy(mediaType = mediaType.trim().takeIf { it.isNotEmpty() }) else item
            },
        )
    }

    /** Changes the validator of a deliverable. */
    fun onDeliverableValidatorChanged(index: Int, validator: String) = update { draft ->
        draft.copy(
            deliverables = draft.deliverables.mapIndexed { position, item ->
                if (position == index) item.copy(validator = validator.trim().takeIf { it.isNotEmpty() }) else item
            },
        )
    }

    /** Changes the size cap of a deliverable. */
    fun onDeliverableMaxBytesChanged(index: Int, maxBytes: String) = update { draft ->
        val bytes = maxBytes.trim().toLongOrNull()?.takeIf { it > 0L }
        draft.copy(
            deliverables = draft.deliverables.mapIndexed { position, item ->
                if (position == index) item.copy(maxBytes = bytes) else item
            },
        )
    }

    /** Removes a deliverable from the list. */
    fun onDeliverableRemoved(index: Int) = update { draft ->
        draft.copy(deliverables = draft.deliverables.filterIndexed { position, _ -> position != index })
    }

    /** Duplicates a deliverable, so that the operator can change the copy. */
    fun onDeliverableDuplicated(index: Int) = update { draft ->
        val deliverables = draft.deliverables.toMutableList()
        if (index in deliverables.indices) {
            deliverables.add(index + 1, deliverables[index].copy(path = deliverables[index].path + ".copy"))
        }
        draft.copy(deliverables = deliverables)
    }

    /** Moves a deliverable one place up or down in the list. */
    fun onDeliverableMoved(index: Int, offset: Int) = update { draft ->
        val deliverables = draft.deliverables.toMutableList()
        val target = index + offset
        if (index in deliverables.indices && target in deliverables.indices) {
            val item = deliverables.removeAt(index)
            deliverables.add(target, item)
        }
        draft.copy(deliverables = deliverables)
    }

    /** Adds a list of paths, one path per line. */
    fun onDeliverablesBulkAdded(text: String) {
        val paths = splitLines(text)
        if (paths.isEmpty()) {
            return
        }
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

    /** Attaches a small text file to the task, as data and not as an instruction. */
    fun onInputAdded(path: String, content: String) {
        val value = path.trim()
        if (value.isEmpty()) {
            return
        }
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

    /** Removes an attached input. */
    fun onInputRemoved(id: String) = update { draft ->
        draft.copy(inputs = draft.inputs.filter { it.id != id })
    }

    /** Records what the agent of the operator can do. */
    fun onCapabilityChanged(capability: AgentCapability) = update { it.copy(capability = capability) }

    /**
     * Checks the connection to the repository.
     *
     * The check says what is missing: that the repository does not exist, that the token
     * cannot read it or that the token cannot write its contents.
     */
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
            val identity = if (access.isSuccess) {
                credentialPersistence.clearRejectedState()
                runCatching { gitHub.readAuthenticatedUser() }.getOrDefault("")
            } else {
                ""
            }
            _state.value = _state.value.copy(
                busy = false,
                uploadedBy = identity,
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
     * Publishes the contract.
     *
     * The contract is validated first. A contract with a problem is not published, and the
     * problems are shown on the step that owns them.
     */
    fun publish() {
        val state = _state.value
        val draft = state.draft
        val frozenBefore = state.published?.takeIf { it.taskId == draft.id }
        if (frozenBefore != null && !isBtc13(frozenBefore.contractJson)) {
            // A task frozen before BTC 1.3 opens read-only. Continuing it needs a new revision
            // that the operator confirms; nothing is converted or invented (CON-5).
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
            _state.value = _state.value.copy(busy = true, failure = null)
            val frozenJson = freezeAsBtc13(contract)
            if (frozenJson == null) {
                _state.value = _state.value.copy(busy = false)
                return@launch
            }
            val published = PublishedContract(
                taskId = draft.id,
                repository = draft.repository.trim(),
                branch = contract.repository.branch,
                title = draft.title.trim(),
                contractJson = frozenJson,
                digest = BuildTaskContract.digestOf(frozenJson),
                publishedAtMillis = clock(),
            )
            runCatching { publishedStore.save(published) }
                .onSuccess {
                    _state.value = _state.value.copy(step = SetupStep.REVIEW)
                    update { it.copy(publishedDigest = published.digest, step = SetupStep.REVIEW) }
                    _state.value = _state.value.copy(
                        busy = false,
                        published = published,
                        notice = SetupNotice.CONTRACT_PUBLISHED,
                    )
                    refreshLists()
                }
                .onFailure { failure ->
                    _state.value = _state.value.copy(busy = false)
                    report(SetupFailure("CONTRACT_NOT_PUBLISHED", "The contract could not be published: " + failure.message))
                }
        }
    }

    /**
     * Provisions the task branch from the frozen contract.
     *
     * The provisioning creates the branch, writes the contract, the task sheet and the
     * attached inputs onto it, and reads every file back (addendum, stage 3).
     */
    fun provision() {
        val worker = provisioner ?: return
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
            _state.value = _state.value.copy(busy = true, failure = null)
            val inputs = draft.inputs.associate { input -> input.path to input.content }
            runCatching { worker.provision(contract, inputs) }
                .onSuccess { task ->
                    credentialPersistence.clearRejectedState()
                    _state.value = _state.value.copy(
                        busy = false,
                        provisioned = task,
                        notice = SetupNotice.TASK_PROVISIONED,
                    )
                    recompute()
                }
                .onFailure { failure ->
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
     * Copies the instructions for the agent to the clipboard.
     *
     * The instructions are handed over, so the execution stands at `submitted` until the
     * operator marks the agent as started.
     */
    fun copyInstructions() {
        val task = _state.value.provisioned ?: return
        val board = clipboard ?: return
        if (board.copy(task.prompt)) {
            _state.value = _state.value.copy(
                provisioned = task.copy(state = ProvisioningState.SUBMITTED),
                notice = SetupNotice.INSTRUCTIONS_COPIED,
            )
        } else {
            report(
                SetupFailure(
                    "INSTRUCTIONS_NOT_COPIED",
                    "The agent instructions could not be copied to the clipboard.",
                ),
            )
        }
    }

    /** Hands the instructions for the agent to another application. */
    fun shareInstructions() {
        val task = _state.value.provisioned ?: return
        val board = share ?: return
        if (board.share(task.title, task.prompt)) {
            _state.value = _state.value.copy(
                provisioned = task.copy(state = ProvisioningState.SUBMITTED),
                notice = SetupNotice.INSTRUCTIONS_SHARED,
            )
        } else {
            report(
                SetupFailure(
                    "INSTRUCTIONS_NOT_SHARED",
                    "The agent instructions could not be handed to another application.",
                ),
            )
        }
    }

    /**
     * Marks the agent as started.
     *
     * The execution stands at `accepted` after the agent confirmed that it started, and
     * at `running` after the operator marked it as working.
     */
    fun markAgentStarted() {
        val task = _state.value.provisioned ?: return
        val next = when (task.state) {
            ProvisioningState.PROVISIONED, ProvisioningState.SUBMITTED -> ProvisioningState.ACCEPTED
            ProvisioningState.ACCEPTED -> ProvisioningState.RUNNING
            else -> task.state
        }
        _state.value = _state.value.copy(
            provisioned = task.copy(state = next),
            notice = SetupNotice.AGENT_STARTED,
        )
    }

    /**
     * Records the answer of the agent, as the operator pasted it.
     */
    fun onDeliveryTextChanged(value: String) {
        _state.value = _state.value.copy(deliveryText = value, deliveryOutcome = null, correctionPrompt = null)
    }

    /**
     * Puts the text of the clipboard into the intake.
     */
    fun pasteFromClipboard() {
        val reader = clipboardReader ?: return
        val text = reader.read()
        if (text.isNullOrBlank()) {
            report(SetupFailure("CLIPBOARD_EMPTY", "The clipboard holds no text."))
            return
        }
        onDeliveryTextChanged(text)
    }

    /**
     * Checks the delivery against the contract.
     *
     * The check writes nothing: it is a dry run, and the operator still has to press
     * **Commit to branch** (addendum, stage 4).
     */
    fun validateDelivery() {
        val text = _state.value.deliveryText
        if (text.isBlank()) {
            report(SetupFailure("DELIVERY_EMPTY", "Paste the answer of the agent first."))
            return
        }
        val outcome = deliveryPipeline.run(text, currentContract())
        _state.value = _state.value.copy(deliveryOutcome = outcome, correctionPrompt = null)
    }

    /**
     * Builds the message that fixes the refusals of the delivery.
     */
    fun buildCorrectionPrompt() {
        val outcome = _state.value.deliveryOutcome ?: return
        _state.value = _state.value.copy(
            correctionPrompt = CorrectionPromptBuilder.build(outcome, currentContract()),
        )
    }

    /**
     * Throws the checked delivery away.
     */
    fun clearDelivery() {
        _state.value = _state.value.copy(deliveryText = "", deliveryOutcome = null, correctionPrompt = null)
    }

    /**
     * The commit of the delivery.
     *
     * The files of the delivery are written in one atomic commit: a blob per file, one
     * tree, one commit and one update of the branch. The commit carries the attestation
     * in its trailers, and every file is read back afterwards.
     */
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
        val contract = currentContract()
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
                _state.value = _state.value.copy(
                    busy = false,
                    commitSha = result.sha,
                    attestation = attestation,
                    taskState = _state.value.taskState.copy(
                        execution = ExecutionState.COMPLETION_REPORTED,
                        delivery = DeliveryState.DELIVERED,
                        repository = RepositoryState.BRANCH_UPDATED,
                    ),
                    notice = SetupNotice.DELIVERY_COMMITTED,
                )
            }.onFailure { failure ->
                _state.value = _state.value.copy(busy = false)
                reportProviderFailure(
                    fallbackCode = "DELIVERY_NOT_COMMITTED",
                    fallbackPrefix = "The delivery could not be committed: ",
                    failure = failure,
                )
            }
        }
    }

    /** Selects which allowed C-tier delivery intake UI is active on the Review step. */
    fun onTransportSelected(transport: String) {
        _state.value = _state.value.copy(selectedTransport = transport)
    }

    /** Returns the active Tier C delivery transport for intake UI. */
    fun activeDeliveryTransport(contract: BuildTaskContract = currentContract()): String {
        val allowed = contract.delivery.transport.allowed
        val chosen = _state.value.selectedTransport
        return when {
            chosen != null && allowed.contains(chosen) -> chosen
            contract.delivery.transport.preferred == Transport.UNIFIED_DIFF_V1 &&
                allowed.contains(Transport.UNIFIED_DIFF_V1) -> Transport.UNIFIED_DIFF_V1
            allowed.contains(Transport.STRUCTURED_TEXT_V1) -> Transport.STRUCTURED_TEXT_V1
            allowed.contains(Transport.UNIFIED_DIFF_V1) -> Transport.UNIFIED_DIFF_V1
            else -> contract.delivery.transport.preferred
        }
    }

    /** Routes Android share-target text to either patch intake or structured text intake. */
    fun onSharedDeliveryText(value: String) {
        if (activeDeliveryTransport() == Transport.UNIFIED_DIFF_V1) {
            onPatchTextChanged(value, PatchInputMethod.SHARE_TARGET)
        } else {
            onDeliveryTextChanged(value)
        }
    }

    /** Records patch text and input method while invalidating stale admission/authorization. */
    fun onPatchTextChanged(value: String, method: PatchInputMethod = PatchInputMethod.PASTE) {
        val prev = _state.value
        val nextPatchStatus = if (value.isBlank()) {
            PatchDeliveryStatus.NOT_RECEIVED
        } else {
            PatchDeliveryStatus.PATCH_RECEIVED
        }
        _state.value = prev.copy(
            patchText = value,
            patchInputMethod = method,
            admittedPatch = null,
            patchRejections = emptyList(),
            taskState = prev.taskState.copy(patchStatus = nextPatchStatus),
        )
    }

    /** Reads patch text from the device clipboard into patch intake. */
    fun pastePatchFromClipboard() {
        val reader = clipboardReader ?: return
        val text = reader.read()
        if (text.isNullOrBlank()) {
            report(SetupFailure("CLIPBOARD_EMPTY", "The clipboard holds no text."))
            return
        }
        onPatchTextChanged(text, PatchInputMethod.PASTE)
    }

    /** Clears the current patch text and any pending admission preview. */
    fun clearPatch() {
        val prev = _state.value
        _state.value = prev.copy(
            patchText = "",
            admittedPatch = null,
            patchRejections = emptyList(),
            taskState = prev.taskState.copy(patchStatus = PatchDeliveryStatus.NOT_RECEIVED),
        )
    }

    /**
     * Runs Phase A non-mutating patch admission.
     *
     * Never mutates the task branch; produces a preview and requires explicit operator
     * confirmation before Phase B can run.
     */
    fun validatePatch() {
        val current = _state.value
        val contract = currentContract()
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
                    _state.value = _state.value.copy(
                        busy = false,
                        admittedPatch = admitted,
                        lastPatchMetadata = admitted.metadata,
                        patchRejections = emptyList(),
                        patchAuditEvents = (_state.value.patchAuditEvents + admitted.auditEvents).distinctBy {
                            it.timestampMillis.toString() + it.type.name + it.message
                        },
                        taskState = _state.value.taskState.copy(
                            execution = ExecutionState.COMPLETION_REPORTED,
                            delivery = DeliveryState.CHECKS_PASSED,
                            patchStatus = PatchDeliveryStatus.PATCH_READY_FOR_REVIEW,
                        ),
                        notice = SetupNotice.PATCH_ADMITTED,
                    )
                }
                is PatchAdmissionOutcome.Rejected -> {
                    val first = outcome.rejections.firstOrNull()
                    _state.value = _state.value.copy(
                        busy = false,
                        admittedPatch = null,
                        lastPatchMetadata = outcome.metadata,
                        patchRejections = outcome.rejections,
                        patchAuditEvents = (_state.value.patchAuditEvents + outcome.auditEvents).distinctBy {
                            it.timestampMillis.toString() + it.type.name + it.message
                        },
                        taskState = _state.value.taskState.copy(
                            execution = ExecutionState.COMPLETION_REPORTED,
                            delivery = DeliveryState.CHECKS_FAILED,
                            patchStatus = PatchDeliveryStatus.PATCH_REJECTED,
                        ),
                        failure = first?.let {
                            SetupFailure(it.code.name, it.message, retryable = it.retryable)
                        },
                    )
                }
            }
        }
    }

    /**
     * Runs Phase B atomic patch application after explicit operator confirmation.
     */
    fun applyPatch() {
        val current = _state.value
        val admitted = current.admittedPatch
        if (admitted == null) {
            report(SetupFailure("PATCH_NOT_ADMITTED", "Validate the patch before applying it to the branch."))
            return
        }
        val contract = currentContract()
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
                    _state.value = _state.value.copy(
                        busy = false,
                        uploadedBy = operatorLogin,
                        commitSha = result.commitSha,
                        attestation = result.attestation,
                        lastPatchMetadata = result.metadata,
                        patchRejections = emptyList(),
                        patchAuditEvents = (_state.value.patchAuditEvents + result.auditEvents).distinctBy {
                            it.timestampMillis.toString() + it.type.name + it.message
                        },
                        taskState = _state.value.taskState.copy(
                            execution = ExecutionState.COMPLETION_REPORTED,
                            delivery = DeliveryState.DELIVERED,
                            repository = RepositoryState.BRANCH_UPDATED,
                            patchStatus = PatchDeliveryStatus.PATCH_COMMITTED,
                        ),
                        notice = SetupNotice.PATCH_APPLIED,
                    )
                }
                is PatchApplicationOutcome.Failed -> {
                    _state.value = _state.value.copy(
                        busy = false,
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
                    )
                }
            }
        }
    }

    /**
     * Collects the delivered files into the archive of the app and verifies it.
     *
     * The archive holds the manifest of the artifacts, and the branch may only be deleted
     * after the archive was verified against it.
     */
    fun collectDelivery() {
        val worker = archive ?: return
        val task = _state.value.provisioned ?: return
        val outcome = _state.value.deliveryOutcome
        val admittedPatch = _state.value.admittedPatch
        val contract = currentContract()
        if (outcome != null) {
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
                        files, mediaTypes, validation)
                }.onSuccess { result ->
                    val verification = worker.verify(task.taskId, task.executionId)
                    _state.value = _state.value.copy(
                        busy = false,
                        archive = result,
                        archiveVerification = verification,
                        taskState = _state.value.taskState.copy(execution = ExecutionState.VALIDATING),
                        notice = if (verification.verified) {
                            SetupNotice.ARCHIVE_VERIFIED
                        } else {
                            SetupNotice.ARCHIVE_NOT_VERIFIED
                        },
                    )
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
        if (admittedPatch != null &&
            _state.value.taskState.patchStatus == PatchDeliveryStatus.PATCH_COMMITTED
        ) {
            viewModelScope.launch {
                _state.value = _state.value.copy(busy = true, failure = null)
                val repoParts = task.repository.split("/")
                val repoRef = RepositoryRef(repoParts[0], repoParts[1])
                runCatching {
                    val filesToArchive = linkedMapOf<String, ByteArray>()
                    admittedPatch.stagedFiles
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
                    val validation = admittedPatch.stagedFiles.associate { it.path to it.validationState }
                    worker.archive(
                        taskId = task.taskId,
                        attemptId = task.executionId,
                        executionId = task.executionId,
                        filesToArchive, mediaTypes, validation)
                }.onSuccess { result ->
                    val verification = worker.verify(task.taskId, task.executionId)
                    _state.value = _state.value.copy(
                        busy = false,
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
                    )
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

    /**
     * Deletes the branch of the task.
     *
     * The deletion is only allowed after the archive was verified, because the archive is
     * the only copy that stays.
     */
    fun deleteTaskBranch() {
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
            _state.value = _state.value.copy(busy = true, failure = null)
            val repository = task.repository.split("/")
            runCatching {
                gitHub.deleteBranch(RepositoryRef(repository[0], repository[1]), task.branch)
            }.onSuccess {
                credentialPersistence.clearRejectedState()
                _state.value = _state.value.copy(
                    busy = false,
                    taskState = _state.value.taskState.copy(repository = RepositoryState.BRANCH_DELETED),
                    notice = SetupNotice.BRANCH_DELETED,
                )
            }.onFailure { failure ->
                _state.value = _state.value.copy(busy = false)
                reportProviderFailure(
                    fallbackCode = "BRANCH_NOT_DELETED",
                    fallbackPrefix = "The task branch could not be deleted: ",
                    failure = failure,
                )
            }
        }
    }

    /**
     * Checks the changes that a tier A agent pushed itself.
     *
     * The changes are compared against the commit the branch was cut from, and every
     * change is checked against the frozen policy (addendum, stage 5).
     */
    fun refreshTierA() {
        val checker = diffChecker ?: return
        val task = _state.value.provisioned ?: return
        val contract = currentContract()
        viewModelScope.launch {
            _state.value = _state.value.copy(busy = true, failure = null)
            val repository = task.repository.split("/")
            runCatching {
                checker.check(
                    repository = RepositoryRef(repository[0], repository[1]),
                    branch = task.branch,
                    baseSha = task.baseCommitSha,
                    headSha = task.baseCommitSha,
                    contract = contract,
                )
            }.onSuccess { result ->
                _state.value = _state.value.copy(
                    busy = false,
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
                )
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

    /**
     * The attestation of the delivery.
     *
     * The agent id is the one the envelope declared, and it is unverified: the report of
     * an agent is not a fact (decision D2).
     */
    private fun buildAttestation(contract: BuildTaskContract): Attestation {
        val transport = contract.delivery.transport.preferred.ifEmpty { "structured_text_v1" }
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

    /** The digest of the answer of the agent. */
    private fun deliveryDigest(): String =
        com.inscopexlabs.gitana.bbranch.contract.sha256Hex(
            _state.value.deliveryText.toByteArray(Charsets.UTF_8),
        )

    /** The identity that the envelope declared, or "unknown". */
    private fun agentIdOfDelivery(): String {
        val line = _state.value.deliveryText.lines().firstOrNull { it.trim().startsWith("agent_id:") }
        return line?.substringAfter(":")?.trim()?.takeIf { it.isNotEmpty() } ?: "unknown"
    }

    /** Shows the canonical document of the contract. */
    fun viewContract() {
        _state.value = _state.value.copy(contractPreview = currentContract().canonicalJson())
    }

    /** Hides the canonical document of the contract. */
    fun hideContract() {
        _state.value = _state.value.copy(contractPreview = null)
    }

    /** Saves the shape of the draft as a template of the operator. */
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
            runCatching { templateStore.save(template) }
                .onSuccess {
                    _state.value = _state.value.copy(notice = SetupNotice.TEMPLATE_SAVED)
                    refreshLists()
                }
                .onFailure { failure ->
                    report(SetupFailure("TEMPLATE_NOT_SAVED", "The template could not be saved: " + failure.message))
                }
        }
    }

    /** Removes the draft and closes it. */
    fun deleteDraft() {
        val id = _state.value.draft.id
        viewModelScope.launch {
            runCatching { draftStore.delete(id) }
                .onFailure { failure ->
                    report(SetupFailure("DRAFT_NOT_DELETED", "The draft could not be removed: " + failure.message))
                }
            refreshLists()
        }
    }

    /** Moves to the next step, when the current step has no problem that blocks it. */
    fun next() {
        val state = _state.value
        val target = state.step.next() ?: return
        if (!TaskSetupValidation.canLeave(state.issues, state.step)) {
            report(SetupFailure("STEP_BLOCKED", "Fix the problems of this step before you go on."))
            return
        }
        // Leaving the first step is the moment the repository was used deliberately, so
        // the wizard remembers it for the next task.
        if (state.step == SetupStep.REPOSITORY) {
            recordRepository(state.draft)
        }
        goTo(target)
    }

    /** Moves to the previous step. */
    fun back() {
        val target = _state.value.step.previous() ?: return
        goTo(target)
    }

    /** Moves to a step of the wizard. */
    fun goTo(step: SetupStep) {
        savedStateHandle[KEY_STEP] = step.wireName
        _state.value = _state.value.copy(step = step)
        update { it.copy(step = step) }
    }

    /** The contract that the draft describes right now. */
    fun currentContract(): BuildTaskContract {
        val state = _state.value
        val draft = state.draft
        val built = TaskSetupContractBuilder.build(
            draft = draft,
            executionId = draft.executionId,
            branch = "bbranch/" + draft.id,
            baseRevision = state.access?.headSha.orEmpty(),
        )
        // A task that was frozen as BTC 1.3 keeps the stored bytes and their digest (CON-7).
        val frozen = state.published
            ?.takeIf { it.taskId == draft.id && it.digest == draft.publishedDigest }
            ?.contractJson
            ?.takeIf { isBtc13(it) }
            ?: return built
        val base = runCatching { Json.parse(frozen).asObject()?.obj("repository")?.string("base_sha") }.getOrNull()
        return built.copy(
            contract = ContractBlock(version = "1.3"),
            repository = if (base != null) built.repository.copy(baseRevision = base) else built.repository,
            frozenJson = frozen,
        )
    }

    private val GIT_SHA = Regex("^[0-9a-f]{40}([0-9a-f]{24})?$")

    private fun isBtc13(text: String): Boolean =
        runCatching { Json.parse(text).asObject()?.obj("contract")?.string("version") == "1.3" }
            .getOrDefault(false)

    /**
     * Freezes [contract] as a BTC 1.3 document, or reports why it cannot be frozen.
     *
     * `created_by` is the operator that the token resolves to at the provider. Without a
     * verified operator the freeze is refused and nothing is invented (design section 7).
     */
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
            // The base commit is part of the frozen document, so it is read now, not at provisioning.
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

    private fun newDraft(): TaskSetupDraft {
        val taskId = identity.newTaskId()
        return TaskSetupDraft(
            id = taskId,
            executionId = identity.newExecutionId(taskId),
            updatedAtMillis = clock(),
        )
    }

    private fun update(block: (TaskSetupDraft) -> TaskSetupDraft) {
        val updated = block(_state.value.draft).copy(updatedAtMillis = clock())
        _state.value = _state.value.copy(draft = updated)
        saves.trySend(updated)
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
        _state.value = state.copy(
            issues = TaskSetupValidation.issues(
                draft = state.draft,
                hasToken = effectiveHasToken(),
                contractIssues = contractIssues,
                credentialStatus = state.credentialStatus,
                hasUnsavedTokenInput = state.hasUnsavedTokenInput,
            ),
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

            is RepositoryHistoryLoad.NotFound -> RepositoryHistorySnapshot(
                entries = emptyList(),
                status = RepositoryHistoryStatus.EMPTY,
                errorMessage = null,
            )

            is RepositoryHistoryLoad.Corrupt -> RepositoryHistorySnapshot(
                entries = emptyList(),
                status = RepositoryHistoryStatus.CORRUPT,
                errorMessage = result.message,
            )

            is RepositoryHistoryLoad.UnsupportedVersion -> RepositoryHistorySnapshot(
                entries = emptyList(),
                status = RepositoryHistoryStatus.UNSUPPORTED,
                errorMessage = result.message,
            )

            is RepositoryHistoryLoad.IoError -> RepositoryHistorySnapshot(
                entries = emptyList(),
                status = RepositoryHistoryStatus.IO_ERROR,
                errorMessage = result.message,
            )
        }
    }

    /**
     * Remembers the repository of the draft for the next task, when it is a readable
     * owner/name pair.
     */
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

    companion object {
        /** The key of the step in the saved state of the screen. */
        const val KEY_STEP: String = "bbranch_setup_step"

        /** The key of the draft that the saved step belongs to. */
        const val KEY_DRAFT: String = "bbranch_setup_draft"
    }
}
