package com.inscopexlabs.gitana.bbranch.setup.steps

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.material3.Surface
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
import com.inscopexlabs.gitana.bbranch.github.CredentialStatus
import com.inscopexlabs.gitana.bbranch.github.RepositoryAccess
import com.inscopexlabs.gitana.bbranch.setup.RepositoryHistoryEntry
import com.inscopexlabs.gitana.bbranch.setup.RepositoryHistoryStatus
import com.inscopexlabs.gitana.bbranch.setup.SetupIssue
import com.inscopexlabs.gitana.bbranch.setup.TaskSetupDraft
import com.inscopexlabs.gitana.bbranch.ui.CredentialLifecycleControls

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
    historyStatus: RepositoryHistoryStatus = RepositoryHistoryStatus.EMPTY,
    historyErrorMessage: String? = null,
    credentialStatus: CredentialStatus = CredentialStatus.NO_SAVED_TOKEN,
    credentialStatusMessage: String? = null,
    hasSavedToken: Boolean = false,
    hasUnsavedTokenInput: Boolean = false,
    onReloadHistory: () -> Unit = {},
    onSaveToken: () -> Unit = {},
    onForgetSavedToken: () -> Unit = {},
    repositoryReadOnly: Boolean = false,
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
                onValueChange = { if (!repositoryReadOnly) onRepositoryChanged(it) },
                readOnly = repositoryReadOnly,
                label = { Text(stringResource(R.string.bbranch_repository_label)) },
                supportingText = {
                    Text(
                        stringResource(
                            if (repositoryReadOnly) {
                                R.string.bbranch_setup_repository_readonly_help
                            } else {
                                R.string.bbranch_setup_repository_help
                            },
                        ),
                    )
                },
                singleLine = true,
                trailingIcon = if (repositoryReadOnly) {
                    null
                } else {
                    {
                        IconButton(
                            onClick = { showHistory = true },
                            modifier = Modifier.testTag("bbranch_setup_repository_history"),
                        ) {
                            Icon(
                                imageVector = Icons.Filled.MoreVert,
                                contentDescription = stringResource(R.string.bbranch_setup_repository_history_open),
                            )
                        }
                    }
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("bbranch_setup_repository_field"),
            )

            if (historyStatus.isFailureStatus()) {
                RepositoryHistoryWarningCard(
                    status = historyStatus,
                    errorMessage = historyErrorMessage,
                    onRetry = onReloadHistory,
                    cardTag = "bbranch_setup_history_warning",
                    retryTag = "bbranch_setup_history_retry",
                )
            }

            OutlinedTextField(
                value = token,
                onValueChange = onTokenChanged,
                label = { Text(stringResource(R.string.bbranch_token_label)) },
                placeholder = if (hasSavedToken && token.isBlank()) {
                    { Text(stringResource(R.string.bbranch_credential_token_input_placeholder)) }
                } else {
                    null
                },
                supportingText = { Text(stringResource(R.string.bbranch_setup_token_help)) },
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("bbranch_setup_token_field"),
            )

            CredentialLifecycleControls(
                token = token,
                credentialStatus = credentialStatus,
                credentialStatusMessage = credentialStatusMessage,
                hasSavedToken = hasSavedToken,
                hasUnsavedTokenInput = hasUnsavedTokenInput,
                busy = busy,
                tagPrefix = "bbranch_setup",
                onSaveToken = onSaveToken,
                onForgetSavedToken = onForgetSavedToken,
            )

            Text(
                text = stringResource(R.string.bbranch_setup_last_repository),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Button(
                onClick = onTestConnection,
                enabled = !busy,
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("bbranch_setup_test_connection"),
            ) {
                Text(stringResource(R.string.bbranch_setup_test_connection))
            }
            if (access == null) {
                val hintRes = when {
                    credentialStatus == CredentialStatus.LOADING && token.isBlank() ->
                        R.string.bbranch_setup_token_loading_hint
                    credentialStatus == CredentialStatus.SAVED_AVAILABLE && !hasUnsavedTokenInput ->
                        R.string.bbranch_setup_token_ready_hint
                    else -> R.string.bbranch_setup_token_missing
                }
                Text(
                    text = stringResource(hintRes),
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
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        ) {
            RepositoryHistorySheet(
                history = history,
                historyStatus = historyStatus,
                historyErrorMessage = historyErrorMessage,
                onSelect = { entry ->
                    onSelectHistory(entry)
                    showHistory = false
                },
                onDelete = onDeleteHistory,
                onRetry = onReloadHistory,
            )
        }
    }
}

private fun RepositoryHistoryStatus.isFailureStatus(): Boolean =
    this == RepositoryHistoryStatus.CORRUPT ||
        this == RepositoryHistoryStatus.UNSUPPORTED ||
        this == RepositoryHistoryStatus.IO_ERROR

@Composable
private fun RepositoryHistoryWarningCard(
    status: RepositoryHistoryStatus,
    errorMessage: String?,
    onRetry: () -> Unit,
    cardTag: String,
    retryTag: String,
) {
    val titleRes = when (status) {
        RepositoryHistoryStatus.CORRUPT -> R.string.bbranch_setup_repository_history_corrupt_title
        RepositoryHistoryStatus.UNSUPPORTED -> R.string.bbranch_setup_repository_history_unsupported_title
        else -> R.string.bbranch_setup_repository_history_io_title
    }
    val fallbackBody = when (status) {
        RepositoryHistoryStatus.CORRUPT -> stringResource(R.string.bbranch_setup_repository_history_corrupt_body)
        RepositoryHistoryStatus.UNSUPPORTED -> stringResource(R.string.bbranch_setup_repository_history_unsupported_body)
        else -> errorMessage.orEmpty()
    }
    Surface(
        color = MaterialTheme.colorScheme.errorContainer,
        shape = MaterialTheme.shapes.small,
        modifier = Modifier
            .fillMaxWidth()
            .testTag(cardTag),
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                text = stringResource(titleRes),
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onErrorContainer,
            )
            Text(
                text = if (!errorMessage.isNullOrBlank()) errorMessage else fallbackBody,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onErrorContainer,
            )
            TextButton(
                onClick = onRetry,
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag(retryTag),
            ) {
                Text(stringResource(R.string.bbranch_setup_repository_history_retry))
            }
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
    historyStatus: RepositoryHistoryStatus,
    historyErrorMessage: String?,
    onSelect: (String) -> Unit,
    onDelete: (String) -> Unit,
    onRetry: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp)
            .padding(bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(
            text = stringResource(R.string.bbranch_setup_repository_history_title),
            style = MaterialTheme.typography.titleSmall,
            modifier = Modifier.testTag("bbranch_setup_repository_history_title"),
        )
        if (historyStatus.isFailureStatus()) {
            RepositoryHistoryWarningCard(
                status = historyStatus,
                errorMessage = historyErrorMessage,
                onRetry = onRetry,
                cardTag = "bbranch_setup_repository_history_error",
                retryTag = "bbranch_setup_repository_history_retry",
            )
        } else if (history.isEmpty()) {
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
