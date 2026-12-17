package com.inscopexlabs.gitana.bbranch.delivery.patch

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.inscopexlabs.gitana.bbranch.R
import com.inscopexlabs.gitana.bbranch.ui.CopyTextIconButton
import com.inscopexlabs.gitana.bbranch.contract.BuildTaskContract
import com.inscopexlabs.gitana.bbranch.contract.sha256Hex
import com.inscopexlabs.gitana.bbranch.provision.ProvisionedTask
import com.inscopexlabs.gitana.bbranch.state.PatchDeliveryStatus

/**
 * Operator UI for receiving, validating (Phase A), previewing, and explicitly applying (Phase B)
 * a `unified_diff_v1` patch submission.
 */
@Composable
fun PatchIntakeSection(
    contract: BuildTaskContract,
    provisioned: ProvisionedTask?,
    patchText: String,
    inputMethod: PatchInputMethod,
    patchStatus: PatchDeliveryStatus,
    admittedPatch: AdmittedPatchSet?,
    rejections: List<PatchRejection>,
    auditEvents: List<PatchAuditEvent>,
    commitSha: String,
    busy: Boolean,
    onPatchTextChanged: (String, PatchInputMethod) -> Unit,
    onPastePatch: () -> Unit,
    onChoosePatchFile: () -> Unit,
    onValidatePatch: () -> Unit,
    onClearPatch: () -> Unit,
    onApplyPatch: () -> Unit,
    onCopyValidationReport: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    var diffPreviewFile by remember { mutableStateOf<PatchFilePreview?>(null) }
    var fullDiffDialogVisible by remember { mutableStateOf(false) }

    val baseRevision = provisioned?.branchHeadSha?.takeIf { it.isNotBlank() }
        ?: provisioned?.baseCommitSha?.takeIf { it.isNotBlank() }
        ?: contract.repository.baseRevision
    val payloadBytes = remember(patchText) { patchText.toByteArray(Charsets.UTF_8) }
    val payloadDigest = remember(payloadBytes) {
        if (payloadBytes.isEmpty()) "-" else sha256Hex(payloadBytes).take(16)
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .testTag("bbranch_patch_intake"),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(
            text = stringResource(R.string.bbranch_patch_heading),
            style = MaterialTheme.typography.titleSmall,
        )
        Text(
            text = stringResource(R.string.bbranch_patch_help),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        ElevatedCard(
            modifier = Modifier
                .fillMaxWidth()
                .testTag("bbranch_patch_binding_card"),
        ) {
            Column(
                modifier = Modifier.padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = stringResource(
                        R.string.bbranch_patch_binding_summary,
                        contract.task.taskId,
                        contract.task.executionId,
                        contract.repository.repository,
                        provisioned?.branch ?: contract.repository.branch,
                        baseRevision.take(12).ifBlank { "unpinned" },
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = FontFamily.Monospace,
                    modifier = Modifier.testTag("bbranch_patch_binding_text"),
                )
                Text(
                    text = stringResource(R.string.bbranch_patch_status_label, patchStatus.wireName),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.testTag("bbranch_patch_status"),
                )
            }
        }

        OutlinedCard(
            colors = CardDefaults.outlinedCardColors(
                containerColor = MaterialTheme.colorScheme.surfaceVariant,
            ),
            modifier = Modifier
                .fillMaxWidth()
                .testTag("bbranch_patch_trust_notice"),
        ) {
            Text(
                text = stringResource(R.string.bbranch_patch_trust_notice),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(12.dp),
            )
        }

        OutlinedTextField(
            value = patchText,
            onValueChange = { onPatchTextChanged(it, PatchInputMethod.PASTE) },
            label = { Text(stringResource(R.string.bbranch_patch_text_label)) },
            minLines = 5,
            modifier = Modifier
                .fillMaxWidth()
                .testTag("bbranch_patch_text_field"),
        )

        Text(
            text = stringResource(
                R.string.bbranch_patch_source_label,
                inputMethod.wireName,
                payloadBytes.size,
                payloadDigest,
            ),
            style = MaterialTheme.typography.labelSmall,
            fontFamily = FontFamily.Monospace,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.testTag("bbranch_patch_source_summary"),
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedButton(
                onClick = onPastePatch,
                enabled = !busy,
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("bbranch_patch_paste"),
            ) {
                Text(stringResource(R.string.bbranch_patch_paste))
            }
            OutlinedButton(
                onClick = onChoosePatchFile,
                enabled = !busy,
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("bbranch_patch_choose_file"),
            ) {
                Text(stringResource(R.string.bbranch_patch_choose_file))
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Button(
                onClick = onValidatePatch,
                enabled = !busy,
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("bbranch_patch_validate"),
            ) {
                Text(stringResource(R.string.bbranch_patch_validate))
            }
            OutlinedButton(
                onClick = onClearPatch,
                enabled = !busy,
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("bbranch_patch_clear"),
            ) {
                Text(stringResource(R.string.bbranch_patch_clear))
            }
        }

        if (rejections.isNotEmpty()) {
            OutlinedCard(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("bbranch_patch_rejections"),
            ) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = stringResource(R.string.bbranch_patch_rejected_heading),
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.weight(1f),
                        )
                        if (onCopyValidationReport != null) {
                            CopyTextIconButton(
                                onClick = onCopyValidationReport,
                                contentDescription = stringResource(R.string.bbranch_copy_validation_report),
                                testTag = "bbranch_patch_validation_copy_icon",
                            )
                        }
                    }
                    rejections.forEach { rejection ->
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("bbranch_patch_rejection_" + rejection.code.name),
                        ) {
                            Text(
                                text = rejection.message,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error,
                            )
                            Text(
                                text = listOfNotNull(
                                    rejection.code.name,
                                    rejection.path,
                                    rejection.hunkIndex?.let { "hunk $it" },
                                    rejection.line?.let { "line $it" },
                                ).joinToString(" · "),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }

        admittedPatch?.let { admitted ->
            OutlinedCard(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("bbranch_patch_admitted_card"),
            ) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = stringResource(R.string.bbranch_patch_admitted_heading),
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.weight(1f),
                        )
                        if (onCopyValidationReport != null) {
                            CopyTextIconButton(
                                onClick = onCopyValidationReport,
                                contentDescription = stringResource(R.string.bbranch_copy_validation_report),
                                testTag = "bbranch_patch_admitted_copy_icon",
                            )
                        }
                    }
                    Text(
                        text = stringResource(
                            R.string.bbranch_patch_summary_counts,
                            admitted.preview.totalAddedFiles,
                            admitted.preview.totalModifiedFiles,
                            admitted.preview.totalDeletedFiles,
                            admitted.preview.totalResultBytes,
                        ),
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.testTag("bbranch_patch_summary"),
                    )
                    Text(
                        text = stringResource(
                            R.string.bbranch_patch_staged_digest,
                            admitted.preview.stagedTreeDigest.take(16),
                        ),
                        style = MaterialTheme.typography.labelSmall,
                        fontFamily = FontFamily.Monospace,
                    )
                    admitted.preview.files.forEach { file ->
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("bbranch_patch_file_" + file.path),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Text(
                                text = "${file.changeKind.name} — ${file.path}",
                                style = MaterialTheme.typography.bodySmall,
                                fontFamily = FontFamily.Monospace,
                            )
                            Text(
                                text = "old=${file.oldBytes ?: 0}B -> new=${file.newBytes ?: 0}B " +
                                    "(${file.hunkCount} hunk, +${file.additions}/-${file.deletions}) · ${file.validationState}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            TextButton(
                                onClick = { diffPreviewFile = file },
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag("bbranch_patch_preview_file_" + file.path),
                            ) {
                                Text(stringResource(R.string.bbranch_patch_preview_diff))
                            }
                        }
                    }

                    OutlinedButton(
                        onClick = { fullDiffDialogVisible = true },
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("bbranch_patch_preview_all"),
                    ) {
                        Text(stringResource(R.string.bbranch_patch_preview_diff))
                    }
                }
            }
        }

        val canApply = !busy &&
            admittedPatch != null &&
            commitSha.isBlank() &&
            patchStatus != PatchDeliveryStatus.PATCH_COMMITTED &&
            patchStatus != PatchDeliveryStatus.ARTIFACTS_VERIFIED

        Button(
            onClick = onApplyPatch,
            enabled = canApply,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .testTag("bbranch_patch_apply"),
        ) {
            Text(stringResource(R.string.bbranch_patch_apply))
        }

        if (auditEvents.isNotEmpty()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("bbranch_patch_audit_trail"),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = stringResource(R.string.bbranch_patch_audit_heading),
                    style = MaterialTheme.typography.labelMedium,
                )
                auditEvents.takeLast(6).forEach { event ->
                    Text(
                        text = "${event.type.name}: ${event.message}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }

    diffPreviewFile?.let { file ->
        AlertDialog(
            onDismissRequest = { diffPreviewFile = null },
            modifier = Modifier.testTag("bbranch_patch_diff_dialog"),
            title = { Text(file.path) },
            text = {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    Text(
                        text = file.diffText,
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace,
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = { diffPreviewFile = null }) {
                    Text(stringResource(R.string.bbranch_close))
                }
            },
        )
    }

    if (fullDiffDialogVisible && admittedPatch != null) {
        AlertDialog(
            onDismissRequest = { fullDiffDialogVisible = false },
            modifier = Modifier.testTag("bbranch_patch_diff_dialog"),
            title = { Text(stringResource(R.string.bbranch_patch_diff_dialog_title)) },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    admittedPatch.preview.files.forEach { file ->
                        Text(
                            text = "${file.changeKind.name} ${file.path}",
                            style = MaterialTheme.typography.labelSmall,
                            fontFamily = FontFamily.Monospace,
                        )
                        Text(
                            text = file.diffText,
                            style = MaterialTheme.typography.bodySmall,
                            fontFamily = FontFamily.Monospace,
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { fullDiffDialogVisible = false }) {
                    Text(stringResource(R.string.bbranch_close))
                }
            },
        )
    }
}
