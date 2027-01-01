package com.inscopexlabs.gitana.bbranch.ui.task

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import com.inscopexlabs.gitana.bbranch.R
import com.inscopexlabs.gitana.bbranch.provision.ProvisionedTask
import com.inscopexlabs.gitana.bbranch.ui.CopyTextIconButton

@Composable
internal fun TaskContractPreviewDialog(
    preview: String,
    onHide: () -> Unit,
    onCopy: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onHide,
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
            TextButton(onClick = onHide) {
                Text(stringResource(R.string.bbranch_setup_hide_contract))
            }
        },
        dismissButton = {
            CopyTextIconButton(
                onClick = onCopy,
                contentDescription = stringResource(R.string.bbranch_copy_contract),
                testTag = "bbranch_contract_copy_icon",
            )
        },
    )
}

@Composable
internal fun TaskUnmergedDeleteDialog(
    reason: UnmergedDelete,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag("bbranch_delete_unmerged_dialog"),
        title = { Text(stringResource(R.string.bbranch_delete_unmerged_title)) },
        text = {
            Text(
                stringResource(
                    when (reason) {
                        UnmergedDelete.NOT_MERGED -> R.string.bbranch_delete_unmerged_body
                        UnmergedDelete.NOT_CHECKED -> R.string.bbranch_delete_unchecked_body
                    },
                ),
            )
        },
        confirmButton = {
            TextButton(
                onClick = onConfirm,
                modifier = Modifier.testTag("bbranch_delete_unmerged_button"),
            ) {
                Text(stringResource(R.string.bbranch_delete_anyway))
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.testTag("bbranch_delete_unmerged_cancel_button"),
            ) {
                Text(stringResource(R.string.bbranch_cancel))
            }
        },
    )
}

@Composable
internal fun TaskDeleteConfirmDialog(
    task: ProvisionedTask,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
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
                onClick = onConfirm,
                modifier = Modifier.testTag("bbranch_delete_confirm_button"),
            ) {
                Text(stringResource(R.string.bbranch_confirm_delete))
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.testTag("bbranch_delete_cancel_button"),
            ) {
                Text(stringResource(R.string.bbranch_cancel))
            }
        },
    )
}
