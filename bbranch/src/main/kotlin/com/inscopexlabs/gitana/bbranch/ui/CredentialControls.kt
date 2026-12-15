package com.inscopexlabs.gitana.bbranch.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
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
import androidx.compose.ui.unit.dp
import com.inscopexlabs.gitana.bbranch.R
import com.inscopexlabs.gitana.bbranch.github.CredentialStatus

/**
 * Shared credential lifecycle controls for Build Branch and Task Setup Screen 1.
 *
 * Displays Keystore credential state without pre-filling any decrypted secret, provides explicit
 * Save/Replace and Remove actions, and gates local removal behind a CR-04 confirmation dialog
 * clarifying that GitHub PATs must still be revoked on GitHub.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun CredentialLifecycleControls(
    token: String,
    credentialStatus: CredentialStatus,
    credentialStatusMessage: String?,
    hasSavedToken: Boolean,
    hasUnsavedTokenInput: Boolean,
    busy: Boolean,
    tagPrefix: String,
    onSaveToken: () -> Unit,
    onForgetSavedToken: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var confirmForgetVisible by remember { mutableStateOf(false) }

    val statusText = when (credentialStatus) {
        CredentialStatus.LOADING -> stringResource(R.string.bbranch_credential_status_loading)
        CredentialStatus.NO_SAVED_TOKEN -> stringResource(R.string.bbranch_credential_status_none)
        CredentialStatus.SAVED_AVAILABLE -> stringResource(R.string.bbranch_credential_status_saved)
        CredentialStatus.UNREADABLE -> stringResource(R.string.bbranch_credential_status_unreadable)
        CredentialStatus.REJECTED_BY_GITHUB -> stringResource(R.string.bbranch_credential_status_rejected)
        CredentialStatus.SAVING -> stringResource(R.string.bbranch_credential_status_saving)
        CredentialStatus.DELETING -> stringResource(R.string.bbranch_credential_status_deleting)
    }
    val isErrorState = credentialStatus == CredentialStatus.UNREADABLE ||
        credentialStatus == CredentialStatus.REJECTED_BY_GITHUB
    val isMutating = credentialStatus == CredentialStatus.LOADING ||
        credentialStatus == CredentialStatus.SAVING ||
        credentialStatus == CredentialStatus.DELETING
    val canSave = !busy && !isMutating && (hasUnsavedTokenInput || token.isNotBlank())
    val showForget = hasSavedToken ||
        credentialStatus == CredentialStatus.UNREADABLE ||
        credentialStatus == CredentialStatus.REJECTED_BY_GITHUB

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Surface(
            color = if (isErrorState) {
                MaterialTheme.colorScheme.errorContainer
            } else {
                MaterialTheme.colorScheme.surfaceVariant
            },
            shape = MaterialTheme.shapes.small,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier.padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = statusText,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (isErrorState) {
                        MaterialTheme.colorScheme.onErrorContainer
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    modifier = Modifier.testTag(tagPrefix + "_credential_status"),
                )
                if (isErrorState && !credentialStatusMessage.isNullOrBlank()) {
                    Text(
                        text = credentialStatusMessage,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        modifier = Modifier.testTag(tagPrefix + "_credential_status_detail"),
                    )
                }
            }
        }

        if (hasSavedToken && hasUnsavedTokenInput) {
            Text(
                text = stringResource(R.string.bbranch_credential_unsaved_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.testTag(tagPrefix + "_token_unsaved_hint"),
            )
        }

        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedButton(
                onClick = onSaveToken,
                enabled = canSave,
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag(tagPrefix + "_save_token"),
            ) {
                Icon(
                    imageVector = Icons.Filled.Lock,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = stringResource(
                        if (hasSavedToken) R.string.bbranch_credential_replace else R.string.bbranch_credential_save,
                    ),
                )
            }

            if (showForget) {
                OutlinedButton(
                    onClick = { confirmForgetVisible = true },
                    enabled = !busy && !isMutating,
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag(tagPrefix + "_forget_token"),
                ) {
                    Icon(
                        imageVector = Icons.Filled.Delete,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(stringResource(R.string.bbranch_credential_forget))
                }
            }
        }
    }

    if (confirmForgetVisible) {
        AlertDialog(
            onDismissRequest = { confirmForgetVisible = false },
            modifier = Modifier.testTag(tagPrefix + "_forget_token_dialog"),
            icon = {
                Icon(
                    imageVector = Icons.Filled.Warning,
                    contentDescription = stringResource(R.string.bbranch_credential_forget_title),
                )
            },
            title = { Text(stringResource(R.string.bbranch_credential_forget_title)) },
            text = { Text(stringResource(R.string.bbranch_credential_forget_body)) },
            confirmButton = {
                Button(
                    onClick = {
                        confirmForgetVisible = false
                        onForgetSavedToken()
                    },
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag(tagPrefix + "_forget_token_confirm"),
                ) {
                    Text(stringResource(R.string.bbranch_credential_forget_confirm))
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { confirmForgetVisible = false },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(stringResource(R.string.bbranch_cancel))
                }
            },
        )
    }
}
