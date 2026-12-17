package com.inscopexlabs.gitana.bbranch.delivery

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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

/**
 * The intake of a delivery of a text agent.
 *
 * The three ways of handing the answer in — the clipboard, a file and the share target
 * of Android — end in the same text field, so that the check sees the same thing in every
 * case (decision D1 of the addendum).
 *
 * The check is a dry run: nothing is written, and the result is a checklist of the files
 * with the reason of every refusal.
 */
@Composable
fun DeliveryIntakeSection(
    text: String,
    outcome: DeliveryOutcome?,
    correctionPrompt: String?,
    busy: Boolean,
    onTextChanged: (String) -> Unit,
    onPasteFromClipboard: () -> Unit,
    onChooseFile: () -> Unit,
    onValidate: () -> Unit,
    onBuildCorrectionPrompt: () -> Unit,
    onClear: () -> Unit,
    onCommit: () -> Unit,
    onCopyValidationReport: (() -> Unit)? = null,
    onCopyCorrectionPrompt: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    var previewVisible by remember { mutableStateOf(false) }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .testTag("bbranch_delivery_intake"),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = stringResource(R.string.bbranch_delivery_heading),
            style = MaterialTheme.typography.titleSmall,
        )
        Text(
            text = stringResource(R.string.bbranch_delivery_help),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        OutlinedTextField(
            value = text,
            onValueChange = onTextChanged,
            label = { Text(stringResource(R.string.bbranch_delivery_text_label)) },
            minLines = 4,
            modifier = Modifier
                .fillMaxWidth()
                .testTag("bbranch_delivery_text_field"),
        )
        Text(
            text = stringResource(R.string.bbranch_delivery_length, text.length),
            style = MaterialTheme.typography.labelSmall,
            color = if (text.length > MAX_DELIVERY_CHARACTERS) {
                MaterialTheme.colorScheme.error
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            },
            modifier = Modifier.testTag("bbranch_delivery_length"),
        )
        if (text.length > MAX_DELIVERY_CHARACTERS) {
            Text(
                text = stringResource(R.string.bbranch_delivery_truncated),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.testTag("bbranch_delivery_truncated"),
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedButton(
                onClick = onPasteFromClipboard,
                modifier = Modifier.testTag("bbranch_delivery_paste"),
            ) {
                Text(stringResource(R.string.bbranch_delivery_paste))
            }
            OutlinedButton(
                onClick = onChooseFile,
                modifier = Modifier.testTag("bbranch_delivery_choose_file"),
            ) {
                Text(stringResource(R.string.bbranch_delivery_choose_file))
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Button(
                onClick = onValidate,
                enabled = !busy,
                modifier = Modifier.testTag("bbranch_delivery_validate"),
            ) {
                Text(stringResource(R.string.bbranch_delivery_validate))
            }
            OutlinedButton(
                onClick = onClear,
                modifier = Modifier.testTag("bbranch_delivery_clear"),
            ) {
                Text(stringResource(R.string.bbranch_setup_remove))
            }
        }

        outcome?.let { result ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = if (result.accepted) {
                        stringResource(R.string.bbranch_delivery_accepted)
                    } else {
                        stringResource(R.string.bbranch_delivery_refused)
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (result.accepted) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.error
                    },
                    modifier = Modifier
                        .weight(1f)
                        .testTag("bbranch_delivery_result"),
                )
                if (onCopyValidationReport != null) {
                    CopyTextIconButton(
                        onClick = onCopyValidationReport,
                        contentDescription = stringResource(R.string.bbranch_copy_validation_report),
                        testTag = "bbranch_delivery_validation_copy_icon",
                    )
                }
            }
            result.files.forEach { file ->
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("bbranch_delivery_file_" + file.path),
                ) {
                    Text(
                        text = file.state.name + " — " + file.path,
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace,
                    )
                    Text(
                        text = file.message +
                            (file.line?.let { " (line " + it + ")" } ?: ""),
                        style = MaterialTheme.typography.labelSmall,
                        color = if (file.state == DeliveryFileState.FAILED) {
                            MaterialTheme.colorScheme.error
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                    )
                }
            }
            result.rejections.forEach { rejection ->
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("bbranch_delivery_rejection_" + rejection.code),
                ) {
                    Text(
                        text = rejection.message,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                    Text(
                        text = rejection.code.name + " / " + rejection.component +
                            " / " + rejection.operation + " / " + rejection.correlationId,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedButton(
                    onClick = { previewVisible = true },
                    modifier = Modifier.testTag("bbranch_delivery_preview"),
                ) {
                    Text(stringResource(R.string.bbranch_delivery_preview))
                }
                OutlinedButton(
                    onClick = onBuildCorrectionPrompt,
                    modifier = Modifier.testTag("bbranch_delivery_correction"),
                ) {
                    Text(stringResource(R.string.bbranch_delivery_correction))
                }
            }
            Button(
                onClick = onCommit,
                enabled = result.accepted,
                modifier = Modifier.testTag("bbranch_delivery_commit"),
            ) {
                Text(stringResource(R.string.bbranch_delivery_commit))
            }
        }

        correctionPrompt?.let { prompt ->
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("bbranch_delivery_correction_prompt"),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                ) {
                    if (onCopyCorrectionPrompt != null) {
                        CopyTextIconButton(
                            onClick = onCopyCorrectionPrompt,
                            contentDescription = stringResource(R.string.bbranch_copy_correction_prompt),
                            testTag = "bbranch_delivery_correction_copy_icon",
                        )
                    }
                }
                Text(
                    text = prompt,
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = FontFamily.Monospace,
                )
            }
        }
    }

    outcome?.let { result ->
        if (previewVisible) {
            AlertDialog(
                onDismissRequest = { previewVisible = false },
                modifier = Modifier.testTag("bbranch_delivery_preview_dialog"),
                title = { Text(stringResource(R.string.bbranch_delivery_preview)) },
                text = {
                    Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                        result.files.forEach { file ->
                            Text(
                                text = file.path,
                                style = MaterialTheme.typography.labelSmall,
                                fontFamily = FontFamily.Monospace,
                            )
                            Text(
                                text = file.content,
                                style = MaterialTheme.typography.bodySmall,
                                fontFamily = FontFamily.Monospace,
                            )
                        }
                    }
                },
                confirmButton = {
                    TextButton(onClick = { previewVisible = false }) {
                        Text(stringResource(R.string.bbranch_close))
                    }
                },
            )
        }
    }
}

/**
 * The number of characters that the intake accepts before it warns the operator.
 */
const val MAX_DELIVERY_CHARACTERS: Int = 400_000
