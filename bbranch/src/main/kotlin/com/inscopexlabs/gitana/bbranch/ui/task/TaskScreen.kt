package com.inscopexlabs.gitana.bbranch.ui.task

import androidx.compose.material3.Switch
import java.time.format.DateTimeFormatter
import java.time.ZoneId
import java.time.Instant
import com.inscopexlabs.gitana.bbranch.rorg.HandoffAccessResult
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.inscopexlabs.gitana.bbranch.R
import com.inscopexlabs.gitana.bbranch.ui.CopyTextIconButton
import com.inscopexlabs.gitana.bbranch.contract.BuildTaskContract
import com.inscopexlabs.gitana.bbranch.contract.Transport
import com.inscopexlabs.gitana.bbranch.delivery.AttestationPanel
import com.inscopexlabs.gitana.bbranch.delivery.DeliveryIntakeSection
import com.inscopexlabs.gitana.bbranch.delivery.patch.PatchInputMethod
import com.inscopexlabs.gitana.bbranch.delivery.patch.PatchIntakeSection
import com.inscopexlabs.gitana.bbranch.provision.ProvisionedTask
import com.inscopexlabs.gitana.bbranch.provision.ProvisionedTaskSection
import com.inscopexlabs.gitana.bbranch.setup.SetupNotice
import com.inscopexlabs.gitana.bbranch.setup.TaskPackageExportDialog
import com.inscopexlabs.gitana.bbranch.setup.steps.SetupLabelledValue
import com.inscopexlabs.gitana.bbranch.setup.steps.SetupSection
import com.inscopexlabs.gitana.bbranch.state.TaskStatePanel
import com.inscopexlabs.gitana.bbranch.domain.TaskProfile
import com.inscopexlabs.gitana.bbranch.ui.workspace.ActionOrigin
import com.inscopexlabs.gitana.bbranch.ui.workspace.ActionOriginBadge
import com.inscopexlabs.gitana.bbranch.ui.workspace.AttemptsSnapshotList
import com.inscopexlabs.gitana.bbranch.ui.workspace.BranchSnapshotSummary
import com.inscopexlabs.gitana.bbranch.ui.workspace.LastCommandMetaLine
import com.inscopexlabs.gitana.bbranch.ui.workspace.OperationsSnapshotList
import com.inscopexlabs.gitana.bbranch.ui.workspace.TokenWaitingBanner
import com.inscopexlabs.gitana.bbranch.ui.workspace.WorkspaceRecordBadge
import com.inscopexlabs.gitana.bbranch.ui.workspace.WorkspaceSection
import com.inscopexlabs.gitana.bbranch.ui.workspace.WorkspaceSectionCard
import com.inscopexlabs.gitana.bbranch.ui.workspace.WorkspaceSectionChipBar

/**
 * Operator workspace for a single provisioned task (workflow merge Stage 2).
 *
 * Keyed strictly by `taskId` via [TaskViewModel] and driven by the stored frozen contract
 * and persisted progress — never by any setup wizard draft.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TaskScreen(
    viewModel: TaskViewModel,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    onEditTask: (String) -> Unit = {},
    onCopyTask: (String) -> Unit = {},
    onOpenLedger: (String) -> Unit = {},
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var deleteConfirmationVisible by remember { mutableStateOf(false) }

    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        val text = runCatching {
            context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
        }.getOrNull()
        if (text != null) {
            viewModel.onDeliveryTextChanged(text)
        }
    }
    val patchFilePicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        val text = runCatching {
            context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
        }.getOrNull()
        if (text != null) {
            viewModel.onPatchTextChanged(text, PatchInputMethod.FILE_PICKER)
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 12.dp)
            .testTag("bbranch_task_screen"),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (!state.loaded) {
            Text(
                text = stringResource(R.string.bbranch_task_loading),
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.testTag("bbranch_task_loading"),
            )
            return@Column
        }

        val task = state.provisioned
        val contract = state.contract
        if (state.notFound || task == null || contract == null) {
            Text(
                text = stringResource(R.string.bbranch_task_not_found),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.testTag("bbranch_task_not_found"),
            )
            OutlinedButton(
                onClick = onClose,
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("bbranch_task_close"),
            ) {
                Text(stringResource(R.string.bbranch_close))
            }
            return@Column
        }

        TaskHeader(
            task = task,
            statusDisplay = state.taskStatusLabel.displayName,
            recordVersion = state.recordVersion,
            primaryAction = state.primaryAction,
            busy = state.busy,
            onPrimaryAction = viewModel::performPrimaryAction,
            committed = state.commitSha.isNotBlank(),
            onEditTask = { onEditTask(task.taskId) },
            onCopyTask = { onCopyTask(task.taskId) },
            onOpenLedger = { onOpenLedger(task.taskId) },
            onClose = onClose,
        )

        state.lastCommandMeta?.let { meta ->
            LastCommandMetaLine(meta = meta)
        }

        state.tokenWaiting?.let { waiting ->
            TokenWaitingBanner(waitingState = waiting)
        }

        if (state.busy) {
            LinearProgressIndicator(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("bbranch_task_busy"),
            )
        }

        state.notice?.let { notice ->
            Text(
                text = noticeText(notice),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.testTag("bbranch_setup_notice"),
            )
        }

        state.failure?.let { failure ->
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("bbranch_setup_failure"),
            ) {
                Text(
                    text = stringResource(R.string.bbranch_setup_failure_heading),
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.error,
                )
                Text(
                    text = failure.message,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                )
                Text(
                    text = failure.code,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        TabRow(
            selectedTabIndex = state.selectedTab.ordinal,
            modifier = Modifier
                .fillMaxWidth()
                .testTag("bbranch_task_tabs"),
        ) {
            Tab(
                selected = state.selectedTab == TaskTab.HANDOFF,
                onClick = { viewModel.selectTab(TaskTab.HANDOFF) },
                text = { Text(stringResource(R.string.bbranch_task_tab_handoff)) },
                modifier = Modifier.testTag("bbranch_task_tab_handoff"),
            )
            Tab(
                selected = state.selectedTab == TaskTab.DELIVERY,
                onClick = { viewModel.selectTab(TaskTab.DELIVERY) },
                text = { Text(stringResource(R.string.bbranch_task_tab_delivery)) },
                modifier = Modifier.testTag("bbranch_task_tab_delivery"),
            )
            Tab(
                selected = state.selectedTab == TaskTab.DETAILS,
                onClick = { viewModel.selectTab(TaskTab.DETAILS) },
                text = { Text(stringResource(R.string.bbranch_task_tab_details)) },
                modifier = Modifier.testTag("bbranch_task_tab_details"),
            )
        }

        when (state.selectedTab) {
            TaskTab.HANDOFF -> {
                if (state.accessAvailable) {
                    RepositoryAccessRow(
                        enabled = state.includeAccess,
                        busy = state.busy,
                        result = state.accessResult,
                        onEnabledChange = viewModel::setIncludeAccess,
                    )
                }
                ProvisionedTaskSection(
                    task = task,
                    onCopyInstructions = viewModel::copyInstructions,
                    onShareInstructions = viewModel::shareInstructions,
                    onMarkAgentStarted = viewModel::markAgentStarted,
                    onOpenBranch = { url -> openUrl(context, url) },
                )
            }

            TaskTab.DELIVERY -> {
                DeliveryTabContent(
                    contract = contract,
                    task = task,
                    state = state,
                    activeTransport = viewModel.activeDeliveryTransport(contract),
                    onTransportSelected = viewModel::onTransportSelected,
                    onDeliveryTextChanged = viewModel::onDeliveryTextChanged,
                    onPasteFromClipboard = viewModel::pasteFromClipboard,
                    onChooseFile = { filePicker.launch("text/*") },
                    onValidateDelivery = viewModel::validateDelivery,
                    onBuildCorrectionPrompt = viewModel::buildCorrectionPrompt,
                    onClearDelivery = viewModel::clearDelivery,
                    onCommitDelivery = viewModel::commitDelivery,
                    onPatchTextChanged = viewModel::onPatchTextChanged,
                    onPastePatch = viewModel::pastePatchFromClipboard,
                    onChoosePatchFile = { patchFilePicker.launch("*/*") },
                    onValidatePatch = viewModel::validatePatch,
                    onClearPatch = viewModel::clearPatch,
                    onApplyPatch = viewModel::applyPatch,
                    onCopyValidationReport = viewModel::copyValidationReport,
                    onCopyCorrectionPrompt = viewModel::copyCorrectionPrompt,
                    onCopyPatchValidationReport = viewModel::copyPatchValidationReport,
                )
            }

            TaskTab.DETAILS -> {
                DetailsTabContent(
                    task = task,
                    state = state,
                    onSectionSelected = viewModel::selectSection,
                    onViewContract = viewModel::viewContract,
                    onExportTask = viewModel::requestExport,
                    onCollectDelivery = viewModel::collectDelivery,
                    onRefreshTierA = viewModel::refreshTierA,
                    onRequestDeleteBranch = { deleteConfirmationVisible = true },
                )
            }
        }
    }

    state.contractPreview?.let { preview ->
        AlertDialog(
            onDismissRequest = viewModel::hideContract,
            modifier = Modifier.testTag("bbranch_setup_contract_dialog"),
            title = { Text(stringResource(R.string.bbranch_setup_contract_preview)) },
            text = {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    Text(
                        text = preview,
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace,
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = viewModel::hideContract) {
                    Text(stringResource(R.string.bbranch_setup_hide_contract))
                }
            },
            dismissButton = {
                CopyTextIconButton(
                    onClick = viewModel::copyContract,
                    contentDescription = stringResource(R.string.bbranch_copy_contract),
                    testTag = "bbranch_contract_copy_icon",
                )
            },
        )
    }

    state.pendingExport?.let { preparation ->
        TaskPackageExportDialog(
            preparation = preparation,
            onCopy = viewModel::copyPendingExport,
            onShare = viewModel::sharePendingExport,
            onDismiss = viewModel::dismissExport,
        )
    }

    val unmergedDelete = state.unmergedDelete
    if (unmergedDelete != null) {
        AlertDialog(
            onDismissRequest = viewModel::dismissUnmergedDelete,
            modifier = Modifier.testTag("bbranch_delete_unmerged_dialog"),
            title = { Text(stringResource(R.string.bbranch_delete_unmerged_title)) },
            text = {
                Text(
                    stringResource(
                        when (unmergedDelete) {
                            UnmergedDelete.NOT_MERGED -> R.string.bbranch_delete_unmerged_body
                            UnmergedDelete.NOT_CHECKED -> R.string.bbranch_delete_unchecked_body
                        },
                    ),
                )
            },
            confirmButton = {
                TextButton(
                    onClick = { viewModel.deleteTaskBranch(confirmedUnmerged = true) },
                    modifier = Modifier.testTag("bbranch_delete_unmerged_button"),
                ) {
                    Text(stringResource(R.string.bbranch_delete_anyway))
                }
            },
            dismissButton = {
                TextButton(
                    onClick = viewModel::dismissUnmergedDelete,
                    modifier = Modifier.testTag("bbranch_delete_unmerged_cancel_button"),
                ) {
                    Text(stringResource(R.string.bbranch_cancel))
                }
            },
        )
    }

    if (deleteConfirmationVisible && state.provisioned != null) {
        val task = state.provisioned!!
        AlertDialog(
            onDismissRequest = { deleteConfirmationVisible = false },
            modifier = Modifier.testTag("bbranch_delete_confirm_dialog"),
            title = { Text(stringResource(R.string.bbranch_delete_confirm_title)) },
            text = {
                Text(
                    stringResource(
                        R.string.bbranch_delete_confirm_body,
                        task.branch,
                        task.repository,
                    ),
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        deleteConfirmationVisible = false
                        viewModel.deleteTaskBranch()
                    },
                    modifier = Modifier.testTag("bbranch_delete_confirm_button"),
                ) {
                    Text(stringResource(R.string.bbranch_confirm_delete))
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { deleteConfirmationVisible = false },
                    modifier = Modifier.testTag("bbranch_delete_cancel_button"),
                ) {
                    Text(stringResource(R.string.bbranch_cancel))
                }
            },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TaskHeader(
    task: ProvisionedTask,
    statusDisplay: String,
    recordVersion: Long?,
    primaryAction: TaskPrimaryAction?,
    busy: Boolean,
    onPrimaryAction: () -> Unit,
    committed: Boolean,
    onEditTask: () -> Unit,
    onCopyTask: () -> Unit,
    onOpenLedger: () -> Unit,
    onClose: () -> Unit,
) {
    ElevatedCard(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("bbranch_task_header"),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = task.title.ifBlank { task.taskId },
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("bbranch_task_title"),
                )
                Surface(
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                    shape = MaterialTheme.shapes.small,
                    modifier = Modifier
                        .semantics(mergeDescendants = true) {}
                        .testTag("bbranch_task_status_label"),
                ) {
                    Text(
                        text = statusDisplay,
                        style = MaterialTheme.typography.labelMedium,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                    )
                }
                TaskOptionsMenu(onOpenLedger = onOpenLedger, onDuplicateTask = onCopyTask)
            }
            WorkspaceRecordBadge(
                taskId = task.taskId,
                recordVersion = recordVersion,
                profile = TaskProfile.SINGLE_BRANCH,
            )
            Text(
                text = task.repository,
                style = MaterialTheme.typography.bodyMedium,
                fontFamily = FontFamily.Monospace,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag("bbranch_task_repository"),
            )
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                primaryAction?.let { action ->
                    Button(
                        onClick = onPrimaryAction,
                        enabled = !busy,
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("bbranch_task_primary_action"),
                    ) {
                        Text(primaryActionLabel(action))
                    }
                }
                // A committed task cannot be updated, so it offers a copy instead of a refusal later.
                OutlinedButton(
                    onClick = if (committed) onCopyTask else onEditTask,
                    enabled = !busy,
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag(if (committed) "bbranch_task_copy" else "bbranch_task_edit"),
                ) {
                    Text(
                        stringResource(
                            if (committed) R.string.bbranch_setup_copy_as_new else R.string.bbranch_task_edit,
                        ),
                    )
                }
                OutlinedButton(
                    onClick = onClose,
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("bbranch_task_close"),
                ) {
                    Text(stringResource(R.string.bbranch_close))
                }
            }
        }
    }
}

/**
 * The options menu of the task: the home of the non-critical components, so that they do not
 * crowd the main screen. It holds the audit ledger for now; more entries are added here.
 */
@Composable
private fun TaskOptionsMenu(
    onOpenLedger: () -> Unit,
    onDuplicateTask: () -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        IconButton(
            onClick = { expanded = true },
            modifier = Modifier
                .size(48.dp)
                .testTag("bbranch_task_options"),
        ) {
            Icon(
                imageVector = Icons.Filled.MoreVert,
                contentDescription = stringResource(R.string.bbranch_task_options),
            )
        }
        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
        ) {
            DropdownMenuItem(
                text = { Text(stringResource(R.string.bbranch_workspace_duplicate)) },
                onClick = {
                    expanded = false
                    onDuplicateTask()
                },
                modifier = Modifier.testTag("bbranch_task_menu_duplicate"),
            )
            DropdownMenuItem(
                text = { Text(stringResource(R.string.bbranch_task_menu_ledger)) },
                onClick = {
                    expanded = false
                    onOpenLedger()
                },
                modifier = Modifier.testTag("bbranch_task_menu_ledger"),
            )
        }
    }
}

@Composable
private fun DeliveryTabContent(
    contract: BuildTaskContract,
    task: ProvisionedTask,
    state: TaskUiState,
    activeTransport: String,
    onTransportSelected: (String) -> Unit,
    onDeliveryTextChanged: (String) -> Unit,
    onPasteFromClipboard: () -> Unit,
    onChooseFile: () -> Unit,
    onValidateDelivery: () -> Unit,
    onBuildCorrectionPrompt: () -> Unit,
    onClearDelivery: () -> Unit,
    onCommitDelivery: () -> Unit,
    onPatchTextChanged: (String, PatchInputMethod) -> Unit,
    onPastePatch: () -> Unit,
    onChoosePatchFile: () -> Unit,
    onValidatePatch: () -> Unit,
    onClearPatch: () -> Unit,
    onApplyPatch: () -> Unit,
    onCopyValidationReport: () -> Unit,
    onCopyCorrectionPrompt: () -> Unit,
    onCopyPatchValidationReport: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("bbranch_task_delivery_tab_content"),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        val allowsStructuredText = contract.delivery.transport.allowed.contains(Transport.STRUCTURED_TEXT_V1)
        val allowsUnifiedDiff = contract.delivery.transport.allowed.contains(Transport.UNIFIED_DIFF_V1)
        if (allowsStructuredText && allowsUnifiedDiff) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("bbranch_transport_selector"),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = stringResource(R.string.bbranch_transport_selector_heading),
                    style = MaterialTheme.typography.titleSmall,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = activeTransport == Transport.UNIFIED_DIFF_V1,
                        onClick = { onTransportSelected(Transport.UNIFIED_DIFF_V1) },
                        label = { Text(stringResource(R.string.bbranch_transport_unified_diff)) },
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("bbranch_transport_chip_patch"),
                    )
                    FilterChip(
                        selected = activeTransport == Transport.STRUCTURED_TEXT_V1,
                        onClick = { onTransportSelected(Transport.STRUCTURED_TEXT_V1) },
                        label = { Text(stringResource(R.string.bbranch_transport_structured_text)) },
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("bbranch_transport_chip_text"),
                    )
                }
            }
        }

        if (activeTransport == Transport.UNIFIED_DIFF_V1 && allowsUnifiedDiff) {
            PatchIntakeSection(
                contract = contract,
                provisioned = task,
                patchText = state.patchText,
                inputMethod = state.patchInputMethod,
                patchStatus = state.taskState.patchStatus,
                admittedPatch = state.admittedPatch,
                rejections = state.patchRejections,
                auditEvents = state.patchAuditEvents,
                commitSha = state.commitSha,
                busy = state.busy,
                onPatchTextChanged = onPatchTextChanged,
                onPastePatch = onPastePatch,
                onChoosePatchFile = onChoosePatchFile,
                onValidatePatch = onValidatePatch,
                onClearPatch = onClearPatch,
                onApplyPatch = onApplyPatch,
                onCopyValidationReport = onCopyPatchValidationReport,
            )
        } else {
            DeliveryIntakeSection(
                text = state.deliveryText,
                outcome = state.deliveryOutcome,
                correctionPrompt = state.correctionPrompt,
                busy = state.busy,
                onTextChanged = onDeliveryTextChanged,
                onPasteFromClipboard = onPasteFromClipboard,
                onChooseFile = onChooseFile,
                onValidate = onValidateDelivery,
                onBuildCorrectionPrompt = onBuildCorrectionPrompt,
                onClear = onClearDelivery,
                onCommit = onCommitDelivery,
                onCopyValidationReport = onCopyValidationReport,
                onCopyCorrectionPrompt = onCopyCorrectionPrompt,
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DetailsTabContent(
    task: ProvisionedTask,
    state: TaskUiState,
    onSectionSelected: (WorkspaceSection?) -> Unit,
    onViewContract: () -> Unit,
    onExportTask: () -> Unit,
    onCollectDelivery: () -> Unit,
    onRefreshTierA: () -> Unit,
    onRequestDeleteBranch: () -> Unit,
) {
    val selected = state.selectedSection
    fun show(section: WorkspaceSection): Boolean = selected == null || selected == section

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("bbranch_task_details_tab_content"),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        WorkspaceSectionChipBar(
            profile = TaskProfile.SINGLE_BRANCH,
            selectedSection = selected,
            onSectionSelected = onSectionSelected,
        )

        if (show(WorkspaceSection.OVERVIEW)) {
            SetupSection(
                title = stringResource(R.string.bbranch_task_details_deliverables_heading),
                modifier = Modifier.testTag("bbranch_task_details_deliverables"),
            ) {
                task.deliverables.forEach { deliverable ->
                    Text(
                        text = "${deliverable.state} — ${deliverable.path}",
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace,
                        modifier = Modifier.testTag("bbranch_task_deliverable_${deliverable.path}"),
                    )
                }
            }
        }

        if (show(WorkspaceSection.CONTRACT)) {
            SetupSection(
                title = stringResource(R.string.bbranch_task_details_contract_heading),
                modifier = Modifier.testTag("bbranch_task_details_contract"),
            ) {
                SetupLabelledValue(
                    label = stringResource(R.string.bbranch_task_details_digest_label),
                    value = task.contractDigest,
                    modifier = Modifier.testTag("bbranch_setup_digest"),
                )
                TextButton(
                    onClick = onViewContract,
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("bbranch_setup_view_contract"),
                ) {
                    Text(stringResource(R.string.bbranch_setup_view_contract))
                }
            }
        }

        if (show(WorkspaceSection.EXECUTION)) {
            WorkspaceSectionCard(
                title = stringResource(R.string.bbranch_workspace_section_execution),
                origin = ActionOrigin.WORKER,
                testTag = "bbranch_task_details_execution",
            ) {
                AttemptsSnapshotList(attempts = state.lifecycleSnapshot?.attempts.orEmpty())
            }
        }

        if (show(WorkspaceSection.BRANCHES)) {
            WorkspaceSectionCard(
                title = stringResource(R.string.bbranch_workspace_section_branches),
                origin = ActionOrigin.AUTOMATIC,
                testTag = "bbranch_task_details_branches",
            ) {
                BranchSnapshotSummary(
                    branch = state.lifecycleSnapshot?.branch,
                    fallbackBranchName = task.branch,
                )
            }
        }

        if (show(WorkspaceSection.VALIDATION) || show(WorkspaceSection.DELIVERY)) {
            TaskStatePanel(state = state.taskState)
            state.attestation?.let { frozen ->
                AttestationPanel(attestation = frozen, commitSha = state.commitSha)
            }
        }

        if (show(WorkspaceSection.ARTIFACTS)) {
            WorkspaceSectionCard(
                title = stringResource(R.string.bbranch_workspace_section_artifacts),
                origin = ActionOrigin.AUTOMATIC,
                testTag = "bbranch_task_details_artifacts",
            ) {
                val archive = state.archive
                if (archive == null) {
                    Text(
                        text = stringResource(R.string.bbranch_workspace_empty_artifacts),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    Text(
                        text = archive.location,
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace,
                    )
                }
            }
        }

        if (show(WorkspaceSection.HISTORY)) {
            WorkspaceSectionCard(
                title = stringResource(R.string.bbranch_workspace_section_history),
                origin = ActionOrigin.AUTOMATIC,
                testTag = "bbranch_task_details_history",
            ) {
                OperationsSnapshotList(operations = state.lifecycleSnapshot?.operations.orEmpty())
            }
        }

        if (show(WorkspaceSection.ACTIONS)) {
            SetupSection(
                title = stringResource(R.string.bbranch_task_details_actions_heading),
                modifier = Modifier.testTag("bbranch_task_details_actions"),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    ActionOriginBadge(origin = ActionOrigin.OPERATOR)
                    ActionOriginBadge(origin = ActionOrigin.AUTOMATIC)
                }
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedButton(
                        onClick = onCollectDelivery,
                        enabled = !state.busy,
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("bbranch_delivery_collect"),
                    ) {
                        Text(stringResource(R.string.bbranch_delivery_collect))
                    }
                    OutlinedButton(
                        onClick = onRefreshTierA,
                        enabled = !state.busy,
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("bbranch_tier_a_refresh"),
                    ) {
                        Text(stringResource(R.string.bbranch_tier_a_refresh))
                    }
                    OutlinedButton(
                        onClick = onExportTask,
                        enabled = !state.busy,
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("bbranch_task_export"),
                    ) {
                        Text(stringResource(R.string.bbranch_export_task))
                    }
                    OutlinedButton(
                        onClick = onRequestDeleteBranch,
                        enabled = state.archiveVerification?.verified == true && !state.busy,
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("bbranch_delete_branch"),
                    ) {
                        Text(stringResource(R.string.bbranch_delivery_delete_branch))
                    }
                }
                if (state.archiveVerification?.verified != true) {
                    Text(
                        text = stringResource(R.string.bbranch_delivery_delete_blocked),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.testTag("bbranch_delete_blocked_hint"),
                    )
                }
            }
        }
    }
}

@Composable
private fun primaryActionLabel(action: TaskPrimaryAction): String = when (action) {
    TaskPrimaryAction.COPY_HANDOFF -> stringResource(R.string.bbranch_task_primary_copy_handoff)
    TaskPrimaryAction.CHECK_DELIVERY -> stringResource(R.string.bbranch_task_primary_check_delivery)
    TaskPrimaryAction.COMMIT -> stringResource(R.string.bbranch_task_primary_commit)
    TaskPrimaryAction.COLLECT_FILES -> stringResource(R.string.bbranch_task_primary_collect_files)
}

@Composable
private fun noticeText(notice: SetupNotice): String = when (notice) {
    SetupNotice.DRAFT_SAVED -> stringResource(R.string.bbranch_setup_notice_draft_saved)
    SetupNotice.CONNECTION_CHECKED -> stringResource(R.string.bbranch_setup_notice_connection)
    SetupNotice.TEMPLATE_APPLIED -> stringResource(R.string.bbranch_setup_notice_template)
    SetupNotice.TEMPLATE_SAVED -> stringResource(R.string.bbranch_setup_notice_template_saved)
    SetupNotice.CONTRACT_PUBLISHED -> stringResource(R.string.bbranch_setup_notice_contract)
    SetupNotice.TASK_PROVISIONED -> stringResource(R.string.bbranch_setup_notice_task_provisioned)
    SetupNotice.TASK_UPDATED -> stringResource(R.string.bbranch_setup_notice_task_updated)
    SetupNotice.INSTRUCTIONS_COPIED -> stringResource(R.string.bbranch_setup_notice_instructions_copied)
    SetupNotice.INSTRUCTIONS_SHARED -> stringResource(R.string.bbranch_setup_notice_instructions_shared)
    SetupNotice.AGENT_STARTED -> stringResource(R.string.bbranch_setup_notice_agent_started)
    SetupNotice.DELIVERY_COMMITTED -> stringResource(R.string.bbranch_setup_notice_delivery_committed)
    SetupNotice.ARCHIVE_VERIFIED -> stringResource(R.string.bbranch_setup_notice_archive_verified)
    SetupNotice.ARCHIVE_NOT_VERIFIED -> stringResource(R.string.bbranch_setup_notice_archive_not_verified)
    SetupNotice.BRANCH_DELETED -> stringResource(R.string.bbranch_setup_notice_branch_deleted)
    SetupNotice.TIER_A_ACCEPTED -> stringResource(R.string.bbranch_setup_notice_tier_a_accepted)
    SetupNotice.TIER_A_REFUSED -> stringResource(R.string.bbranch_setup_notice_tier_a_refused)
    SetupNotice.PATCH_ADMITTED -> stringResource(R.string.bbranch_setup_notice_patch_admitted)
    SetupNotice.PATCH_APPLIED -> stringResource(R.string.bbranch_setup_notice_patch_applied)
    SetupNotice.TOKEN_SAVED -> stringResource(R.string.bbranch_credential_notice_saved)
    SetupNotice.TOKEN_REMOVED -> stringResource(R.string.bbranch_credential_notice_removed)
    SetupNotice.TASK_EXPORTED_COPIED -> stringResource(R.string.bbranch_export_notice_copied)
    SetupNotice.TASK_EXPORTED_SHARED -> stringResource(R.string.bbranch_export_notice_shared)
}

private fun openUrl(context: Context, url: String) {
    runCatching {
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
    }
}

/** The switch for automatic read-only access, and what the last handoff got. */
@Composable
private fun RepositoryAccessRow(
    enabled: Boolean,
    busy: Boolean,
    result: HandoffAccessResult?,
    onEnabledChange: (Boolean) -> Unit,
) {
    Column(modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = stringResource(R.string.bbranch_task_access_switch),
                modifier = Modifier.weight(1f),
            )
            Switch(
                checked = enabled,
                onCheckedChange = onEnabledChange,
                enabled = !busy,
                modifier = Modifier.testTag("bbranch_task_access_switch"),
            )
        }
        val status = when {
            !enabled -> stringResource(R.string.bbranch_task_access_off)
            result is HandoffAccessResult.Attached -> stringResource(
                if (result.shortened) {
                    R.string.bbranch_task_access_shortened
                } else {
                    R.string.bbranch_task_access_added
                },
                localTime(result.expiresAtIso),
            )
            result is HandoffAccessResult.TimeOver -> stringResource(R.string.bbranch_task_access_time_over)
            result is HandoffAccessResult.Unavailable ->
                stringResource(R.string.bbranch_task_access_unavailable, result.message)
            else -> stringResource(R.string.bbranch_task_access_on)
        }
        Text(
            text = status,
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.testTag("bbranch_task_access_status"),
        )
    }
}

private fun localTime(iso: String): String = runCatching {
    DateTimeFormatter.ofPattern("d MMM HH:mm").withZone(ZoneId.systemDefault()).format(Instant.parse(iso))
}.getOrDefault(iso)
