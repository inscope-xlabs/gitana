package com.inscopexlabs.gitana.bbranch.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.inscopexlabs.gitana.bbranch.R
import com.inscopexlabs.gitana.bbranch.github.CredentialStatus
import com.inscopexlabs.gitana.bbranch.model.BuildBranchFailure
import com.inscopexlabs.gitana.bbranch.model.BuildBranchNotice
import com.inscopexlabs.gitana.bbranch.model.BuildBranchTask
import com.inscopexlabs.gitana.bbranch.model.BuildBranchUiState

@Composable
internal fun LegacyTaskOverlay(
    viewModel: BuildBranchViewModel,
    state: BuildBranchUiState,
    homeTasks: List<HomeTaskItem>,
    token: String,
    credentialStatus: CredentialStatus,
    credentialStatusMessage: String?,
    hasSavedToken: Boolean,
    hasUnsavedTokenInput: Boolean,
    credentialNotice: BuildBranchCredentialNotice?,
    credentialActionError: String?,
    onClose: () -> Unit,
    onRequestDelete: () -> Unit,
    onOpenOperator: (taskId: String, repositoryOwner: String, repositoryName: String) -> Unit,
    taskExtras: @Composable (BuildBranchTask) -> Unit,
    modifier: Modifier = Modifier,
) {
    val legacyItem = homeTasks.firstOrNull { it.kind == HomeTaskKind.LEGACY }
    val legacyTask = (state as? BuildBranchUiState.Success)?.view?.task
    val displayTitle = legacyTask?.title?.takeIf { it.isNotBlank() }
        ?: legacyItem?.title?.takeIf { it.isNotBlank() }
        ?: stringResource(R.string.bbranch_home_untitled)
    val displayRepo = legacyTask?.repository?.fullName?.takeIf { it.isNotBlank() }
        ?: legacyItem?.repository
        ?: ""

    Column(
        modifier = modifier
            .fillMaxSize()
            .testTag("bbranch_legacy_task_screen"),
    ) {
        Surface(
            modifier = Modifier.fillMaxWidth(),
            tonalElevation = 2.dp,
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .padding(end = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = displayTitle,
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.testTag("bbranch_legacy_task_title"),
                    )
                    if (displayRepo.isNotBlank()) {
                        Text(
                            text = displayRepo,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                OutlinedButton(
                    onClick = onClose,
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("bbranch_legacy_close"),
                ) {
                    Text(stringResource(R.string.bbranch_close))
                }
            }
        }

        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            when (val current = state) {
                is BuildBranchUiState.Loading -> Text(
                    text = stringResource(R.string.bbranch_state_loading),
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.testTag("bbranch_state_loading"),
                )

                is BuildBranchUiState.Empty -> Text(
                    text = stringResource(R.string.bbranch_home_empty),
                    style = MaterialTheme.typography.bodyMedium,
                )

                is BuildBranchUiState.Error -> BuildBranchErrorSection(
                    failure = current.failure,
                    onRetry = viewModel::retry,
                )

                is BuildBranchUiState.Success -> {
                    taskExtras(current.view.task)
                    BuildBranchTaskSection(
                        view = current.view,
                        onCopyInstructions = viewModel::copyAgentInstructions,
                        onRefresh = viewModel::refreshTask,
                        onCollect = viewModel::collectOutput,
                        onOpen = viewModel::openCollectedOutput,
                        onDismissPreview = viewModel::dismissPreview,
                        onRequestDelete = onRequestDelete,
                        onOpenOperator = {
                            val t = current.view.task
                            onOpenOperator(t.taskId, t.repository.owner, t.repository.name)
                        },
                    )
                }
            }

            LegacyTokenCard(
                token = token,
                credentialStatus = credentialStatus,
                credentialStatusMessage = credentialStatusMessage,
                hasSavedToken = hasSavedToken,
                hasUnsavedTokenInput = hasUnsavedTokenInput,
                credentialNotice = credentialNotice,
                credentialActionError = credentialActionError,
                busy = (state as? BuildBranchUiState.Success)?.view?.busy == true,
                onTokenChanged = viewModel::onTokenChanged,
                onSaveToken = viewModel::saveToken,
                onForgetSavedToken = viewModel::forgetSavedToken,
            )
        }
    }
}

@Composable
internal fun LegacyTokenCard(
    token: String,
    credentialStatus: CredentialStatus,
    credentialStatusMessage: String?,
    hasSavedToken: Boolean,
    hasUnsavedTokenInput: Boolean,
    credentialNotice: BuildBranchCredentialNotice?,
    credentialActionError: String?,
    busy: Boolean,
    onTokenChanged: (String) -> Unit,
    onSaveToken: () -> Unit,
    onForgetSavedToken: () -> Unit,
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            OutlinedTextField(
                value = token,
                onValueChange = onTokenChanged,
                label = { Text(stringResource(R.string.bbranch_token_label)) },
                placeholder = if (hasSavedToken && token.isBlank()) {
                    { Text(stringResource(R.string.bbranch_credential_token_input_placeholder)) }
                } else {
                    null
                },
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                supportingText = { Text(stringResource(R.string.bbranch_token_help)) },
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("bbranch_token_field"),
            )
            CredentialLifecycleControls(
                token = token,
                credentialStatus = credentialStatus,
                credentialStatusMessage = credentialStatusMessage,
                hasSavedToken = hasSavedToken,
                hasUnsavedTokenInput = hasUnsavedTokenInput,
                busy = busy,
                tagPrefix = "bbranch",
                onSaveToken = onSaveToken,
                onForgetSavedToken = onForgetSavedToken,
            )
            credentialNotice?.let { notice ->
                val text = when (notice) {
                    BuildBranchCredentialNotice.TOKEN_SAVED -> stringResource(R.string.bbranch_credential_notice_saved)
                    BuildBranchCredentialNotice.TOKEN_REMOVED -> stringResource(R.string.bbranch_credential_notice_removed)
                }
                Text(
                    text = text,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.testTag("bbranch_credential_notice"),
                )
            }
            credentialActionError?.let { error ->
                Text(
                    text = error,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.testTag("bbranch_credential_error"),
                )
            }
        }
    }
}

@Composable
internal fun BuildBranchErrorSection(
    failure: BuildBranchFailure,
    onRetry: () -> Unit,
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("bbranch_state_error"),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = stringResource(R.string.bbranch_state_error_heading),
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.error,
            )
            Text(
                text = failure.message,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.testTag("bbranch_error_message"),
            )
            Text(
                text = failure.code.name + " / " + failure.operation,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (failure.retryable) {
                Button(
                    onClick = onRetry,
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("bbranch_retry_button"),
                ) {
                    Text(stringResource(R.string.bbranch_retry))
                }
            }
        }
    }
}

@Composable
internal fun LabelledValue(label: String, value: String) {
    Column {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium,
            fontFamily = FontFamily.Monospace,
        )
    }
}

@Composable
internal fun noticeText(notice: BuildBranchNotice): String = when (notice) {
    BuildBranchNotice.RESTORED -> stringResource(R.string.bbranch_notice_restored)
    BuildBranchNotice.CREATED -> stringResource(R.string.bbranch_notice_created)
    BuildBranchNotice.COPIED -> stringResource(R.string.bbranch_notice_copied)
    BuildBranchNotice.REFRESHED -> stringResource(R.string.bbranch_notice_refreshed)
    BuildBranchNotice.COLLECTED -> stringResource(R.string.bbranch_notice_collected)
    BuildBranchNotice.DELETED -> stringResource(R.string.bbranch_notice_deleted)
    BuildBranchNotice.OPENED -> stringResource(R.string.bbranch_notice_opened)
}

internal fun openUrl(context: Context, url: String) {
    runCatching {
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
    }
}
