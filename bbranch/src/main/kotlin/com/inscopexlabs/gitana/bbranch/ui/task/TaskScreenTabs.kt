package com.inscopexlabs.gitana.bbranch.ui.task

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.inscopexlabs.gitana.bbranch.R
import com.inscopexlabs.gitana.bbranch.contract.BuildTaskContract
import com.inscopexlabs.gitana.bbranch.contract.Transport
import com.inscopexlabs.gitana.bbranch.delivery.AttestationPanel
import com.inscopexlabs.gitana.bbranch.delivery.DeliveryIntakeSection
import com.inscopexlabs.gitana.bbranch.delivery.patch.PatchInputMethod
import com.inscopexlabs.gitana.bbranch.delivery.patch.PatchIntakeSection
import com.inscopexlabs.gitana.bbranch.domain.TaskProfile
import com.inscopexlabs.gitana.bbranch.provision.ProvisionedTask
import com.inscopexlabs.gitana.bbranch.setup.steps.SetupLabelledValue
import com.inscopexlabs.gitana.bbranch.setup.steps.SetupSection
import com.inscopexlabs.gitana.bbranch.state.TaskStatePanel
import com.inscopexlabs.gitana.bbranch.ui.workspace.ActionOrigin
import com.inscopexlabs.gitana.bbranch.ui.workspace.ActionOriginBadge
import com.inscopexlabs.gitana.bbranch.ui.workspace.AttemptsSnapshotList
import com.inscopexlabs.gitana.bbranch.ui.workspace.BranchSnapshotSummary
import com.inscopexlabs.gitana.bbranch.ui.workspace.OperationsSnapshotList
import com.inscopexlabs.gitana.bbranch.ui.workspace.WorkspaceSection
import com.inscopexlabs.gitana.bbranch.ui.workspace.WorkspaceSectionCard
import com.inscopexlabs.gitana.bbranch.ui.workspace.WorkspaceSectionChipBar

@Composable
internal fun DeliveryTabContent(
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
internal fun DetailsTabContent(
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
