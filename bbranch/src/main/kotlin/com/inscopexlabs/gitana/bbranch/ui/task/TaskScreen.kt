package com.inscopexlabs.gitana.bbranch.ui.task

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.inscopexlabs.gitana.bbranch.R
import com.inscopexlabs.gitana.bbranch.delivery.patch.PatchInputMethod
import com.inscopexlabs.gitana.bbranch.provision.ProvisionedTaskSection
import com.inscopexlabs.gitana.bbranch.setup.TaskPackageExportDialog
import com.inscopexlabs.gitana.bbranch.ui.workspace.LastCommandMetaLine
import com.inscopexlabs.gitana.bbranch.ui.workspace.TokenWaitingBanner

/**
 * Operator workspace for a single provisioned task (workflow merge Stage 2).
 *
 * Keyed strictly by `taskId` via [TaskViewModel] and driven by the stored frozen contract
 * and persisted progress — never by any setup wizard draft.
 */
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
        runCatching {
            context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
        }.getOrNull()?.let(viewModel::onDeliveryTextChanged)
    }
    val patchFilePicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        runCatching {
            context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
        }.getOrNull()?.let { text -> viewModel.onPatchTextChanged(text, PatchInputMethod.FILE_PICKER) }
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

        state.lastCommandMeta?.let { meta -> LastCommandMetaLine(meta = meta) }
        state.tokenWaiting?.let { waiting -> TokenWaitingBanner(waitingState = waiting) }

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

            TaskTab.DELIVERY -> DeliveryTabContent(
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

            TaskTab.DETAILS -> DetailsTabContent(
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

    state.contractPreview?.let { preview ->
        TaskContractPreviewDialog(
            preview = preview,
            onHide = viewModel::hideContract,
            onCopy = viewModel::copyContract,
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

    state.unmergedDelete?.let { reason ->
        TaskUnmergedDeleteDialog(
            reason = reason,
            onConfirm = { viewModel.deleteTaskBranch(confirmedUnmerged = true) },
            onDismiss = viewModel::dismissUnmergedDelete,
        )
    }

    val provisioned = state.provisioned
    if (deleteConfirmationVisible && provisioned != null) {
        TaskDeleteConfirmDialog(
            task = provisioned,
            onConfirm = {
                deleteConfirmationVisible = false
                viewModel.deleteTaskBranch()
            },
            onDismiss = { deleteConfirmationVisible = false },
        )
    }
}
