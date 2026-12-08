package com.inscopexlabs.gitana.bbranch.setup.steps

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.inscopexlabs.gitana.bbranch.R
import com.inscopexlabs.gitana.bbranch.contract.BuildTaskContract
import com.inscopexlabs.gitana.bbranch.contract.Transport
import com.inscopexlabs.gitana.bbranch.delivery.Attestation
import com.inscopexlabs.gitana.bbranch.delivery.AttestationPanel
import com.inscopexlabs.gitana.bbranch.delivery.ArchiveVerification
import com.inscopexlabs.gitana.bbranch.delivery.DeliveryIntakeSection
import com.inscopexlabs.gitana.bbranch.delivery.DeliveryOutcome
import com.inscopexlabs.gitana.bbranch.delivery.patch.AdmittedPatchSet
import com.inscopexlabs.gitana.bbranch.delivery.patch.PatchAuditEvent
import com.inscopexlabs.gitana.bbranch.delivery.patch.PatchInputMethod
import com.inscopexlabs.gitana.bbranch.delivery.patch.PatchIntakeSection
import com.inscopexlabs.gitana.bbranch.delivery.patch.PatchRejection
import com.inscopexlabs.gitana.bbranch.provision.ProvisionedTask
import com.inscopexlabs.gitana.bbranch.provision.ProvisionedTaskSection
import com.inscopexlabs.gitana.bbranch.setup.PublishedContract
import com.inscopexlabs.gitana.bbranch.setup.SetupIssue
import com.inscopexlabs.gitana.bbranch.setup.TaskSetupDraft
import com.inscopexlabs.gitana.bbranch.state.TaskState
import com.inscopexlabs.gitana.bbranch.state.TaskStatePanel

/**
 * The fifth step of the wizard: the summary of the task and the publication.
 *
 * The step shows what the contract says, and it shows what the agent may not do. The
 * contract is published with one action, and the publication validates it first
 * (addendum, stage 2).
 */
@Composable
fun ReviewStep(
    draft: TaskSetupDraft,
    contract: BuildTaskContract,
    issues: List<SetupIssue>,
    published: PublishedContract?,
    contractPreview: String?,
    busy: Boolean,
    provisioned: ProvisionedTask?,
    taskState: TaskState,
    attestation: Attestation?,
    commitSha: String,
    archiveVerification: ArchiveVerification?,
    deliveryText: String,
    deliveryOutcome: DeliveryOutcome?,
    correctionPrompt: String?,
    onViewContract: () -> Unit,
    onHideContract: () -> Unit,
    onPublish: () -> Unit,
    onProvision: () -> Unit,
    onCopyInstructions: () -> Unit,
    onShareInstructions: () -> Unit,
    onMarkAgentStarted: () -> Unit,
    onOpenBranch: (String) -> Unit,
    onDeliveryTextChanged: (String) -> Unit,
    onPasteFromClipboard: () -> Unit,
    onChooseFile: () -> Unit,
    onValidateDelivery: () -> Unit,
    onBuildCorrectionPrompt: () -> Unit,
    onClearDelivery: () -> Unit,
    onCommitDelivery: () -> Unit,
    onCollectDelivery: () -> Unit,
    onDeleteBranch: () -> Unit,
    onRefreshTierA: () -> Unit,
    activeTransport: String = Transport.STRUCTURED_TEXT_V1,
    patchText: String = "",
    patchInputMethod: PatchInputMethod = PatchInputMethod.PASTE,
    admittedPatch: AdmittedPatchSet? = null,
    patchRejections: List<PatchRejection> = emptyList(),
    patchAuditEvents: List<PatchAuditEvent> = emptyList(),
    onTransportSelected: (String) -> Unit = {},
    onPatchTextChanged: (String, PatchInputMethod) -> Unit = { _, _ -> },
    onPastePatch: () -> Unit = {},
    onChoosePatchFile: () -> Unit = {},
    onValidatePatch: () -> Unit = {},
    onClearPatch: () -> Unit = {},
    onApplyPatch: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        SetupIssuesList(issues = issues)

        SetupSection(title = stringResource(R.string.bbranch_setup_step_review)) {
            SetupLabelledValue(
                label = stringResource(R.string.bbranch_setup_review_repository),
                value = draft.repository,
                modifier = Modifier.testTag("bbranch_setup_review_repository"),
            )
            if (draft.description.isNotBlank()) {
                SetupLabelledValue(
                    label = stringResource(R.string.bbranch_setup_review_description),
                    value = draft.description,
                    modifier = Modifier.testTag("bbranch_setup_review_description"),
                )
            }
            SetupLabelledValue(
                label = stringResource(R.string.bbranch_setup_review_branch),
                value = contract.repository.branch,
                modifier = Modifier.testTag("bbranch_setup_review_branch"),
            )
            SetupLabelledValue(
                label = stringResource(R.string.bbranch_setup_review_files),
                value = contract.delivery.requiredArtifacts.joinToString("\n") { it.path },
                modifier = Modifier.testTag("bbranch_setup_review_files"),
            )
            SetupLabelledValue(
                label = stringResource(R.string.bbranch_setup_review_transport),
                value = contract.delivery.transport.preferred +
                    " (" + contract.delivery.transport.allowed.joinToString(", ") + ")",
                modifier = Modifier.testTag("bbranch_setup_review_transport"),
            )
            SetupLabelledValue(
                label = stringResource(R.string.bbranch_setup_review_criteria),
                value = contract.task.successCriteria.joinToString("\n"),
                modifier = Modifier.testTag("bbranch_setup_review_criteria"),
            )
            SetupLabelledValue(
                label = stringResource(R.string.bbranch_setup_review_inputs),
                value = contract.inputs.joinToString("\n") { it.path },
                modifier = Modifier.testTag("bbranch_setup_review_inputs"),
            )
            Text(
                text = if (contract.policy.protectedActions.isEmpty()) {
                    stringResource(R.string.bbranch_setup_review_protected_none)
                } else {
                    stringResource(
                        R.string.bbranch_setup_review_protected,
                        contract.policy.protectedActions.joinToString(", "),
                    )
                },
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.testTag("bbranch_setup_review_protected"),
            )
            Text(
                text = stringResource(R.string.bbranch_setup_publish_help),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            TextButton(
                onClick = onViewContract,
                modifier = Modifier.testTag("bbranch_setup_view_contract"),
            ) {
                Text(stringResource(R.string.bbranch_setup_view_contract))
            }
            Button(
                onClick = onPublish,
                enabled = !busy,
                modifier = Modifier.testTag("bbranch_setup_publish_button"),
            ) {
                Text(stringResource(R.string.bbranch_setup_publish))
            }
            Text(
                text = stringResource(R.string.bbranch_setup_provision_help),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            OutlinedButton(
                onClick = onProvision,
                enabled = !busy,
                modifier = Modifier.testTag("bbranch_setup_provision_button"),
            ) {
                Text(stringResource(R.string.bbranch_setup_provision))
            }
        }

        provisioned?.let { task ->
            ProvisionedTaskSection(
                task = task,
                onCopyInstructions = onCopyInstructions,
                onShareInstructions = onShareInstructions,
                onMarkAgentStarted = onMarkAgentStarted,
                onOpenBranch = onOpenBranch,
            )
        }

        TaskStatePanel(state = taskState)

        attestation?.let { frozen ->
            AttestationPanel(attestation = frozen, commitSha = commitSha)
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedButton(
                onClick = onCollectDelivery,
                modifier = Modifier.testTag("bbranch_delivery_collect"),
            ) {
                Text(stringResource(R.string.bbranch_delivery_collect))
            }
            OutlinedButton(
                onClick = onRefreshTierA,
                modifier = Modifier.testTag("bbranch_tier_a_refresh"),
            ) {
                Text(stringResource(R.string.bbranch_tier_a_refresh))
            }
            OutlinedButton(
                onClick = onDeleteBranch,
                enabled = archiveVerification?.verified == true,
                modifier = Modifier.testTag("bbranch_delete_branch"),
            ) {
                Text(stringResource(R.string.bbranch_delivery_delete_branch))
            }
        }
        if (archiveVerification?.verified != true) {
            Text(
                text = stringResource(R.string.bbranch_delivery_delete_blocked),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag("bbranch_delete_blocked_hint"),
            )
        }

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
                        modifier = Modifier.testTag("bbranch_transport_chip_patch"),
                    )
                    FilterChip(
                        selected = activeTransport == Transport.STRUCTURED_TEXT_V1,
                        onClick = { onTransportSelected(Transport.STRUCTURED_TEXT_V1) },
                        label = { Text(stringResource(R.string.bbranch_transport_structured_text)) },
                        modifier = Modifier.testTag("bbranch_transport_chip_text"),
                    )
                }
            }
        }

        if (activeTransport == Transport.UNIFIED_DIFF_V1 && allowsUnifiedDiff) {
            PatchIntakeSection(
                contract = contract,
                provisioned = provisioned,
                patchText = patchText,
                inputMethod = patchInputMethod,
                patchStatus = taskState.patchStatus,
                admittedPatch = admittedPatch,
                rejections = patchRejections,
                auditEvents = patchAuditEvents,
                commitSha = commitSha,
                busy = busy,
                onPatchTextChanged = onPatchTextChanged,
                onPastePatch = onPastePatch,
                onChoosePatchFile = onChoosePatchFile,
                onValidatePatch = onValidatePatch,
                onClearPatch = onClearPatch,
                onApplyPatch = onApplyPatch,
            )
        } else {
            DeliveryIntakeSection(
                text = deliveryText,
                outcome = deliveryOutcome,
                correctionPrompt = correctionPrompt,
                busy = busy,
                onTextChanged = onDeliveryTextChanged,
                onPasteFromClipboard = onPasteFromClipboard,
                onChooseFile = onChooseFile,
                onValidate = onValidateDelivery,
                onBuildCorrectionPrompt = onBuildCorrectionPrompt,
                onClear = onClearDelivery,
                onCommit = onCommitDelivery,
            )
        }

        published?.let { frozen ->
            SetupSection(title = stringResource(R.string.bbranch_setup_step_review)) {
                Text(
                    text = stringResource(R.string.bbranch_setup_published),
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.testTag("bbranch_setup_published"),
                )
                SetupLabelledValue(
                    label = stringResource(R.string.bbranch_setup_digest_label),
                    value = frozen.digest,
                    modifier = Modifier.testTag("bbranch_setup_digest"),
                )
            }
        }
    }

    contractPreview?.let { preview ->
        AlertDialog(
            onDismissRequest = onHideContract,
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
                TextButton(onClick = onHideContract) {
                    Text(stringResource(R.string.bbranch_setup_hide_contract))
                }
            },
        )
    }
}
