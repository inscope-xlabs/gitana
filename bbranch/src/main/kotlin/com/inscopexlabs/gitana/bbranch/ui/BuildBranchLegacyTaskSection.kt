package com.inscopexlabs.gitana.bbranch.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.inscopexlabs.gitana.bbranch.R
import com.inscopexlabs.gitana.bbranch.model.BuildBranchTaskView
import com.inscopexlabs.gitana.bbranch.model.DeliveryState

@Composable
internal fun BuildBranchTaskSection(
    view: BuildBranchTaskView,
    onCopyInstructions: () -> Unit,
    onRefresh: () -> Unit,
    onCollect: (String) -> Unit,
    onOpen: (String) -> Unit,
    onDismissPreview: () -> Unit,
    onRequestDelete: () -> Unit,
    onOpenOperator: () -> Unit = {},
) {
    val context = LocalContext.current
    val task = view.task

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("bbranch_state_success"),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (view.busy) {
            LinearProgressIndicator(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("bbranch_busy_indicator"),
            )
        }

        view.notice?.let { notice ->
            Text(
                text = noticeText(notice),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.testTag("bbranch_notice_banner"),
            )
        }

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                LabelledValue(stringResource(R.string.bbranch_state_label), task.lifecycle.name)
                LabelledValue(stringResource(R.string.bbranch_branch_label), task.branch)
                LabelledValue(stringResource(R.string.bbranch_task_id_label), task.taskId)
                LabelledValue(stringResource(R.string.bbranch_output_path_label), task.outputPath)
                LabelledValue(stringResource(R.string.bbranch_contract_digest_label), task.contractDigest)
                TextButton(
                    onClick = { openUrl(context, task.branchUrl) },
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("bbranch_branch_link"),
                ) {
                    Text(stringResource(R.string.bbranch_branch_link))
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Button(
                onClick = onCopyInstructions,
                enabled = !view.busy && view.prompt != null,
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("bbranch_copy_button"),
            ) {
                Text(stringResource(R.string.bbranch_copy_instructions))
            }
            OutlinedButton(
                onClick = onRefresh,
                enabled = !view.busy,
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("bbranch_refresh_button"),
            ) {
                Text(stringResource(R.string.bbranch_refresh))
            }
        }

        Button(
            onClick = onOpenOperator,
            enabled = !view.busy,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .testTag("bbranch_open_operator"),
        ) {
            Text(stringResource(R.string.v31_operator_open_controls))
        }

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = stringResource(R.string.bbranch_outputs_heading),
                    style = MaterialTheme.typography.titleSmall,
                )
                if (view.outputs.isEmpty()) {
                    Text(
                        text = stringResource(R.string.bbranch_no_outputs),
                        style = MaterialTheme.typography.bodySmall,
                    )
                } else {
                    view.outputs.forEach { output ->
                        val fileName = output.path.substringAfterLast('/')
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("bbranch_output_" + fileName),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                text = fileName + " (" + output.sizeBytes + " B)",
                                style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier.weight(1f),
                            )
                            Button(
                                onClick = { onCollect(fileName) },
                                enabled = !view.busy,
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag("bbranch_collect_" + fileName),
                            ) {
                                Text(stringResource(R.string.bbranch_collect_output))
                            }
                        }
                    }
                }
                if (view.rejected.isNotEmpty()) {
                    Text(
                        text = stringResource(R.string.bbranch_rejected_heading),
                        style = MaterialTheme.typography.titleSmall,
                    )
                    view.rejected.forEach { rejected ->
                        Text(
                            text = rejected.path + " — " + rejected.reason,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.testTag("bbranch_rejected_" + rejected.path),
                        )
                    }
                }
            }
        }

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = stringResource(R.string.bbranch_collected_heading),
                    style = MaterialTheme.typography.titleSmall,
                )
                if (view.artifacts.isEmpty()) {
                    Text(
                        text = stringResource(R.string.bbranch_no_collected),
                        style = MaterialTheme.typography.bodySmall,
                    )
                } else {
                    view.artifacts.forEach { artifact ->
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("bbranch_artifact_" + artifact.fileName),
                        ) {
                            Text(
                                text = artifact.fileName + " (" + artifact.sizeBytes + " B)",
                                style = MaterialTheme.typography.bodyMedium,
                            )
                            Text(
                                text = stringResource(R.string.bbranch_digest_label) + ": " + artifact.sha256,
                                style = MaterialTheme.typography.labelSmall,
                                fontFamily = FontFamily.Monospace,
                            )
                            Text(
                                text = stringResource(R.string.bbranch_local_path_label) + ": " + artifact.localPath,
                                style = MaterialTheme.typography.labelSmall,
                            )
                            OutlinedButton(
                                onClick = { onOpen(artifact.fileName) },
                                enabled = !view.busy,
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag("bbranch_open_" + artifact.fileName),
                            ) {
                                Text(stringResource(R.string.bbranch_open_output))
                            }
                        }
                    }
                }
            }
        }

        val canDelete = task.deliveryState == DeliveryState.DELIVERED
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Button(
                onClick = onRequestDelete,
                enabled = canDelete && !view.busy,
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("bbranch_delete_button"),
            ) {
                Text(stringResource(R.string.bbranch_delete_branch))
            }
            if (!canDelete) {
                Text(
                    text = stringResource(R.string.bbranch_delete_blocked_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("bbranch_delete_blocked_hint"),
                )
            }
        }
    }

    view.preview?.let { preview ->
        AlertDialog(
            onDismissRequest = onDismissPreview,
            modifier = Modifier.testTag("bbranch_preview_dialog"),
            title = { Text(stringResource(R.string.bbranch_output_preview_title)) },
            text = {
                Text(
                    text = preview,
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = FontFamily.Monospace,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = onDismissPreview,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(stringResource(R.string.bbranch_close))
                }
            },
        )
    }
}
