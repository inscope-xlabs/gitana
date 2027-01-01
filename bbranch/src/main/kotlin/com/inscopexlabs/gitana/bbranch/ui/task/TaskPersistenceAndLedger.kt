package com.inscopexlabs.gitana.bbranch.ui.task

import com.inscopexlabs.gitana.bbranch.application.PilotTaskPhase
import com.inscopexlabs.gitana.bbranch.application.ProvisionedTaskRepository
import com.inscopexlabs.gitana.bbranch.application.StagedPatchFileSummary
import com.inscopexlabs.gitana.bbranch.application.StaleRecordVersionException
import com.inscopexlabs.gitana.bbranch.application.derivePilotPhase
import com.inscopexlabs.gitana.bbranch.ledger.AuditEntry
import com.inscopexlabs.gitana.bbranch.ledger.AuditLedger
import com.inscopexlabs.gitana.bbranch.ledger.LedgerCategory
import com.inscopexlabs.gitana.bbranch.setup.SetupFailure
import com.inscopexlabs.gitana.bbranch.state.ExecutionState
import com.inscopexlabs.gitana.bbranch.state.PatchDeliveryStatus
import com.inscopexlabs.gitana.bbranch.ui.workspace.TokenWaitingBannerState
import com.inscopexlabs.gitana.bbranch.ui.workspace.WorkspaceCommandMeta
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Persists task snapshots under optimistic concurrency and mirrors task workflow transitions
 * into the [AuditLedger].
 */
internal class TaskPersistenceAndLedger(
    private val taskId: String,
    private val provisionedTaskRepository: ProvisionedTaskRepository,
    private val ledger: AuditLedger,
) {
    private val persistMutex = Mutex()

    suspend fun audit(
        category: LedgerCategory,
        event: String,
        summary: String,
        actor: String = AuditEntry.ACTOR_SYSTEM,
        detail: String? = null,
    ) {
        ledger.record(taskId, category, event, summary, actor, detail)
    }

    suspend fun observeStateChanges(stateFlow: StateFlow<TaskUiState>) {
        var previous: TaskUiState? = null
        stateFlow.collect { current ->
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
            current.notice?.takeIf { it != before.notice }?.let { notice ->
                audit(LedgerCategory.NOTIFICATION, "notice", "Notice shown: ${notice.name}")
            }
            current.failure?.takeIf { it != before.failure }?.let { failure ->
                audit(
                    LedgerCategory.NOTIFICATION, "failure",
                    "Failure shown: ${failure.message}", detail = "code=${failure.code}",
                )
            }
            if (current.selectedTab != before.selectedTab) {
                audit(
                    LedgerCategory.USER_ACTION, "tab_selected",
                    "Tab selected: ${current.selectedTab.name}", actor = AuditEntry.ACTOR_USER,
                )
            }
        }
    }

    suspend fun persistSnapshot(
        eventKind: String,
        eventDetail: String,
        currentState: () -> TaskUiState,
        updateState: (TaskUiState) -> Unit,
        loadTokenWaiting: () -> TokenWaitingBannerState?,
        report: (SetupFailure) -> Unit,
    ) {
        auditStep(eventKind, eventDetail, currentState())
        persistMutex.withLock {
            val state = currentState()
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

            val commandMeta = WorkspaceCommandMeta(
                taskId = task.taskId,
                expectedRecordVersion = version,
                attemptId = state.patchAttempt.takeIf { it > 0 }?.let { "patch-$it" },
            )
            updateState(currentState().copy(lastCommandMeta = commandMeta))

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
                    updateState(
                        currentState().copy(
                            recordVersion = saved.recordVersion,
                            taskPhase = saved.phase,
                            taskStatusLabel = saved.statusLabel(),
                            lastCommandMeta = commandMeta,
                            tokenWaiting = loadTokenWaiting(),
                        ),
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

    private suspend fun auditStep(kind: String, detail: String, state: TaskUiState) {
        if (kind == "delivery_input_changed") return
        val operatorSteps = setOf(
            "instructions_copied", "instructions_shared", "agent_started",
            "delivery_cleared", "patch_cleared", "transport_selected",
        )
        val patch = state.lastPatchMetadata
        val extra = when (kind) {
            "patch_validated", "patch_rejected", "patch_apply_failed" ->
                patch?.let { "patchSetId=${it.patchSetId} payloadSha256=${it.payloadSha256}" }
            "patch_applied" -> listOfNotNull(
                patch?.let { "patchSetId=${it.patchSetId} payloadSha256=${it.payloadSha256}" },
                state.commitSha.takeIf { it.isNotBlank() }?.let { "commit=$it" },
            ).joinToString(" ").ifBlank { null }
            "delivery_committed" -> state.commitSha.takeIf { it.isNotBlank() }?.let { "commit=$it" }
            else -> null
        }
        val category = if (kind in operatorSteps) LedgerCategory.USER_ACTION else LedgerCategory.PROCESS
        val actor = if (kind in operatorSteps) AuditEntry.ACTOR_USER else AuditEntry.ACTOR_SYSTEM
        audit(category, kind, detail, actor = actor, detail = extra)
    }
}
