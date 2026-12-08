package com.inscopexlabs.gitana.bbranch.setup.steps

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.inscopexlabs.gitana.bbranch.R
import com.inscopexlabs.gitana.bbranch.github.RepositoryAccess
import com.inscopexlabs.gitana.bbranch.setup.RepositoryHistoryEntry
import com.inscopexlabs.gitana.bbranch.setup.SetupIssue
import com.inscopexlabs.gitana.bbranch.setup.TaskSetupDraft

/**
 * The first step of the wizard: the repository and the token.
 *
 * The step checks the connection before the operator goes on, because a task that names a
 * repository that the token cannot reach would fail much later (addendum, stage 2).
 *
 * The repositories the operator used before are kept out of the way: one icon opens a
 * bottom sheet that lists them, fills the field from an entry and removes entries. The
 * field itself stays freely editable.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RepositoryStep(
    draft: TaskSetupDraft,
    token: String,
    access: RepositoryAccess?,
    busy: Boolean,
    issues: List<SetupIssue>,
    history: List<RepositoryHistoryEntry>,
    onSelectHistory: (String) -> Unit,
    onDeleteHistory: (String) -> Unit,
    onRepositoryChanged: (String) -> Unit,
    onTokenChanged: (String) -> Unit,
    onTestConnection: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var showHistory by remember { mutableStateOf(false) }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        SetupIssuesList(issues = issues)

        SetupSection(title = stringResource(R.string.bbranch_setup_step_repository)) {
            OutlinedTextField(
                value = draft.repository,
                onValueChange = onRepositoryChanged,
                label = { Text(stringResource(R.string.bbranch_repository_label)) },
                supportingText = { Text(stringResource(R.string.bbranch_setup_repository_help)) },
                singleLine = true,
                trailingIcon = {
                    IconButton(
                        onClick = { showHistory = true },
                        modifier = Modifier.testTag("bbranch_setup_repository_history"),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.MoreVert,
                            contentDescription = stringResource(R.string.bbranch_setup_repository_history_open),
                        )
                    }
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("bbranch_setup_repository_field"),
            )
            OutlinedTextField(
                value = token,
                onValueChange = onTokenChanged,
                label = { Text(stringResource(R.string.bbranch_token_label)) },
                supportingText = { Text(stringResource(R.string.bbranch_setup_token_help)) },
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("bbranch_setup_token_field"),
            )
            Text(
                text = stringResource(R.string.bbranch_setup_last_repository),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Button(
                onClick = onTestConnection,
                enabled = !busy,
                modifier = Modifier.testTag("bbranch_setup_test_connection"),
            ) {
                Text(stringResource(R.string.bbranch_setup_test_connection))
            }
            if (access == null) {
                Text(
                    text = stringResource(R.string.bbranch_setup_token_missing),
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.testTag("bbranch_setup_access_hint"),
                )
            } else {
                Text(
                    text = access.message,
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (access.ready) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.error
                    },
                    modifier = Modifier.testTag("bbranch_setup_access_message"),
                )
            }
        }
    }

    if (showHistory) {
        ModalBottomSheet(
            onDismissRequest = { showHistory = false },
            sheetState = rememberModalBottomSheetState(),
        ) {
            RepositoryHistorySheet(
                history = history,
                onSelect = { entry ->
                    onSelectHistory(entry)
                    showHistory = false
                },
                onDelete = onDeleteHistory,
            )
        }
    }
}

/**
 * The bottom sheet with the repositories the operator used before.
 *
 * Selecting an entry fills the repository field of the step. The bin removes the entry
 * from the history; the repository of the running task is not touched.
 */
@Composable
private fun RepositoryHistorySheet(
    history: List<RepositoryHistoryEntry>,
    onSelect: (String) -> Unit,
    onDelete: (String) -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .padding(bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(
            text = stringResource(R.string.bbranch_setup_repository_history_title),
            style = MaterialTheme.typography.titleSmall,
            modifier = Modifier.testTag("bbranch_setup_repository_history_title"),
        )
        if (history.isEmpty()) {
            Text(
                text = stringResource(R.string.bbranch_setup_repository_history_empty),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag("bbranch_setup_repository_history_empty"),
            )
        } else {
            history.forEach { entry ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("bbranch_setup_repository_history_entry_" + entry.repository),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TextButton(
                        onClick = { onSelect(entry.repository) },
                        modifier = Modifier.weight(1f),
                    ) {
                        Text(
                            text = entry.repository,
                            fontFamily = FontFamily.Monospace,
                        )
                    }
                    IconButton(
                        onClick = { onDelete(entry.repository) },
                        modifier = Modifier.testTag("bbranch_setup_repository_history_delete_" + entry.repository),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Delete,
                            contentDescription = stringResource(R.string.bbranch_setup_repository_history_delete),
                        )
                    }
                }
            }
        }
        Text(
            text = stringResource(R.string.bbranch_setup_repository_history_help),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
