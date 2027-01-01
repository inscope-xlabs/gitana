package com.inscopexlabs.gitana.bbranch.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.inscopexlabs.gitana.bbranch.R
import com.inscopexlabs.gitana.bbranch.model.BuildBranchTask

@Composable
internal fun HomeBannerSurface(
    text: String,
    containerColor: Color,
    contentColor: Color,
    testTag: String,
    onDismiss: () -> Unit,
) {
    Surface(
        color = containerColor,
        shape = MaterialTheme.shapes.small,
        modifier = Modifier
            .fillMaxWidth()
            .testTag(testTag),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = text,
                style = MaterialTheme.typography.bodySmall,
                color = contentColor,
                modifier = Modifier.weight(1f),
            )
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(stringResource(R.string.bbranch_close))
            }
        }
    }
}

@Composable
internal fun DiscardDraftDialog(
    draft: HomeTaskItem,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val displayTitle = draft.title.ifBlank { stringResource(R.string.bbranch_home_untitled) }
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag("bbranch_discard_draft_dialog"),
        title = { Text(stringResource(R.string.bbranch_discard_draft_title)) },
        text = {
            Text(
                stringResource(
                    R.string.bbranch_discard_draft_body,
                    displayTitle,
                ),
            )
        },
        confirmButton = {
            Button(
                onClick = { onConfirm(draft.id) },
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("bbranch_discard_draft_confirm"),
            ) {
                Text(stringResource(R.string.bbranch_setup_discard))
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("bbranch_discard_draft_cancel"),
            ) {
                Text(stringResource(R.string.bbranch_cancel))
            }
        },
    )
}

@Composable
internal fun LegacyDeleteConfirmDialog(
    task: BuildBranchTask,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag("bbranch_delete_dialog"),
        title = { Text(stringResource(R.string.bbranch_delete_confirm_title)) },
        text = {
            Text(
                stringResource(
                    R.string.bbranch_delete_confirm_body,
                    task.branch,
                    task.repository.fullName,
                ),
            )
        },
        confirmButton = {
            Button(
                onClick = onConfirm,
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("bbranch_delete_confirm_button"),
            ) {
                Text(stringResource(R.string.bbranch_confirm_delete))
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(stringResource(R.string.bbranch_cancel))
            }
        },
    )
}
