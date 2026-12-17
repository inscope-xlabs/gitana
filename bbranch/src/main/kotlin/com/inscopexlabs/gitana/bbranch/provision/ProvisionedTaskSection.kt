package com.inscopexlabs.gitana.bbranch.provision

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
 * The card that shows the task after the branch was provisioned.
 *
 * The card shows the branch, the state of the execution, the checklist of the files that
 * the task has to deliver, and the three actions of the handoff: copy the instructions,
 * share them and mark the agent as started (addendum, stage 3).
 */
@Composable
fun ProvisionedTaskSection(
    task: ProvisionedTask,
    onCopyInstructions: () -> Unit,
    onShareInstructions: () -> Unit,
    onMarkAgentStarted: () -> Unit,
    onOpenBranch: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    var previewVisible by remember { mutableStateOf(false) }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .testTag("bbranch_provisioned"),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = stringResource(R.string.bbranch_setup_provisioned_heading),
            style = MaterialTheme.typography.titleSmall,
        )
        Text(
            text = stringResource(R.string.bbranch_setup_state_label) + ": " + task.state.name,
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.testTag("bbranch_provisioned_state"),
        )
        Text(
            text = task.branch,
            style = MaterialTheme.typography.bodyMedium,
            fontFamily = FontFamily.Monospace,
            modifier = Modifier.testTag("bbranch_provisioned_branch"),
        )
        Text(
            text = stringResource(R.string.bbranch_setup_base_commit) + ": " + task.baseCommitSha,
            style = MaterialTheme.typography.labelSmall,
        )
        Text(
            text = stringResource(R.string.bbranch_setup_template_revision) + ": " + task.templateRevision,
            style = MaterialTheme.typography.labelSmall,
        )
        Text(
            text = stringResource(R.string.bbranch_setup_digest_label) + ": " + task.contractDigest,
            style = MaterialTheme.typography.labelSmall,
            fontFamily = FontFamily.Monospace,
            modifier = Modifier.testTag("bbranch_provisioned_digest"),
        )
        TextButton(
            onClick = { onOpenBranch(task.branchUrl) },
            modifier = Modifier.testTag("bbranch_provisioned_branch_link"),
        ) {
            Text(stringResource(R.string.bbranch_setup_branch_link))
        }
        Text(
            text = stringResource(R.string.bbranch_setup_deliverable_checklist),
            style = MaterialTheme.typography.titleSmall,
        )
        task.deliverables.forEach { deliverable ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("bbranch_provisioned_deliverable_" + deliverable.path),
            ) {
                Text(
                    text = deliverable.state + " — " + deliverable.path,
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = FontFamily.Monospace,
                )
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Button(
                onClick = onCopyInstructions,
                modifier = Modifier.testTag("bbranch_provisioned_copy"),
            ) {
                Text(stringResource(R.string.bbranch_setup_copy_instructions))
            }
            CopyTextIconButton(
                onClick = onCopyInstructions,
                testTag = "bbranch_provisioned_copy_icon",
            )
            OutlinedButton(
                onClick = onShareInstructions,
                modifier = Modifier.testTag("bbranch_provisioned_share"),
            ) {
                Text(stringResource(R.string.bbranch_setup_share_instructions))
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedButton(
                onClick = onMarkAgentStarted,
                modifier = Modifier.testTag("bbranch_provisioned_mark_started"),
            ) {
                Text(
                    if (task.state == ProvisioningState.ACCEPTED) {
                        stringResource(R.string.bbranch_setup_mark_working)
                    } else {
                        stringResource(R.string.bbranch_setup_mark_started)
                    },
                )
            }
            OutlinedButton(
                onClick = { previewVisible = true },
                modifier = Modifier.testTag("bbranch_provisioned_preview"),
            ) {
                Text(stringResource(R.string.bbranch_setup_prompt_preview))
            }
        }
    }

    if (previewVisible) {
        AlertDialog(
            onDismissRequest = { previewVisible = false },
            modifier = Modifier.testTag("bbranch_provisioned_preview_dialog"),
            title = { Text(stringResource(R.string.bbranch_setup_prompt_preview)) },
            text = {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    Text(
                        text = task.prompt,
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace,
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = { previewVisible = false }) {
                    Text(stringResource(R.string.bbranch_setup_hide_contract))
                }
            },
        )
    }
}
