package com.inscopexlabs.gitana.bbranch.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.LinearProgressIndicator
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.inscopexlabs.gitana.bbranch.R
import com.inscopexlabs.gitana.bbranch.github.CredentialStatus
import com.inscopexlabs.gitana.bbranch.model.BuildBranchNotice
import com.inscopexlabs.gitana.bbranch.model.BuildBranchTaskView
import com.inscopexlabs.gitana.bbranch.model.BuildBranchUiState
import com.inscopexlabs.gitana.bbranch.model.DeliveryState

/**
 * The Build Branch screen.
 *
 * One screen carries the whole POC (POC plan, section 8): the operator input, the state of
 * the task, the branch reference, the agent handoff, the discovered outputs, the collected
 * artifacts and the cleanup action.
 *
 * The screen renders the state it is given and dispatches the operator actions. It holds no
 * task state of its own.
 *
 * Standard 1, Stage 2: the state is collected with [collectAsStateWithLifecycle], the
 * loading, empty, error and success states are all rendered, and every operator action is
 * dispatched as a call on the ViewModel.
 */
@Composable
fun BuildBranchScreen(
    viewModel: BuildBranchViewModel,
    modifier: Modifier = Modifier,
    onStartSetup: () -> Unit = {},
    onOpenDraft: (String) -> Unit = {},
    onOpenOperator: (taskId: String, repositoryOwner: String, repositoryName: String) -> Unit = { _, _, _ -> },
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val form by viewModel.form.collectAsStateWithLifecycle()
    val token by viewModel.token.collectAsStateWithLifecycle()
    val credentialStatus by viewModel.credentialStatus.collectAsStateWithLifecycle()
    val credentialStatusMessage by viewModel.credentialStatusMessage.collectAsStateWithLifecycle()
    val hasSavedToken by viewModel.hasSavedToken.collectAsStateWithLifecycle()
    val hasUnsavedTokenInput by viewModel.hasUnsavedTokenInput.collectAsStateWithLifecycle()
    val credentialNotice by viewModel.credentialNotice.collectAsStateWithLifecycle()
    val credentialActionError by viewModel.credentialActionError.collectAsStateWithLifecycle()
    val drafts by viewModel.drafts.collectAsStateWithLifecycle()
    var deleteConfirmationVisible by remember { mutableStateOf(false) }

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 12.dp)
            .testTag("bbranch_screen"),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            text = stringResource(R.string.bbranch_title),
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.SemiBold,
        )

        BuildBranchSetupSection(
            drafts = drafts,
            onStartSetup = onStartSetup,
            onOpenDraft = onOpenDraft,
        )

        BuildBranchInputSection(
            form = form,
            token = token,
            credentialStatus = credentialStatus,
            credentialStatusMessage = credentialStatusMessage,
            hasSavedToken = hasSavedToken,
            hasUnsavedTokenInput = hasUnsavedTokenInput,
            credentialNotice = credentialNotice,
            credentialActionError = credentialActionError,
            busy = (state as? BuildBranchUiState.Success)?.view?.busy == true,
            onRepositoryChanged = viewModel::onRepositoryChanged,
            onTitleChanged = viewModel::onTitleChanged,
            onObjectiveChanged = viewModel::onObjectiveChanged,
            onOutputFileNameChanged = viewModel::onOutputFileNameChanged,
            onTokenChanged = viewModel::onTokenChanged,
            onSaveToken = viewModel::saveToken,
            onForgetSavedToken = viewModel::forgetSavedToken,
            onCreateTask = viewModel::createTask,
        )

        when (val current = state) {
            is BuildBranchUiState.Loading -> Text(
                text = stringResource(R.string.bbranch_state_loading),
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.testTag("bbranch_state_loading"),
            )

            is BuildBranchUiState.Empty -> Text(
                text = stringResource(R.string.bbranch_state_empty),
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.testTag("bbranch_state_empty"),
            )

            is BuildBranchUiState.Error -> BuildBranchErrorSection(
                failure = current.failure,
                onRetry = viewModel::retry,
            )

            is BuildBranchUiState.Success -> BuildBranchTaskSection(
                view = current.view,
                onCopyInstructions = viewModel::copyAgentInstructions,
                onRefresh = viewModel::refreshTask,
                onCollect = viewModel::collectOutput,
                onOpen = viewModel::openCollectedOutput,
                onDismissPreview = viewModel::dismissPreview,
                onRequestDelete = { deleteConfirmationVisible = true },
                onOpenOperator = {
                    val t = current.view.task
                    onOpenOperator(t.taskId, t.repository.owner, t.repository.name)
                },
            )
        }
    }

    if (deleteConfirmationVisible) {
        val task = (state as? BuildBranchUiState.Success)?.view?.task
        if (task != null) {
            AlertDialog(
                onDismissRequest = { deleteConfirmationVisible = false },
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
                        onClick = {
                            deleteConfirmationVisible = false
                            viewModel.deleteTaskBranch()
                        },
                        modifier = Modifier.testTag("bbranch_delete_confirm_button"),
                    ) {
                        Text(stringResource(R.string.bbranch_confirm_delete))
                    }
                },
                dismissButton = {
                    TextButton(onClick = { deleteConfirmationVisible = false }) {
                        Text(stringResource(R.string.bbranch_cancel))
                    }
                },
            )
        }
    }
}

@Composable
private fun BuildBranchSetupSection(
    drafts: List<com.inscopexlabs.gitana.bbranch.setup.DraftSummary>,
    onStartSetup: () -> Unit,
    onOpenDraft: (String) -> Unit,
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = stringResource(R.string.bbranch_setup_home_heading),
                style = MaterialTheme.typography.titleSmall,
            )
            if (drafts.isEmpty()) {
                Text(
                    text = stringResource(R.string.bbranch_setup_home_empty),
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.testTag("bbranch_drafts_empty"),
                )
            } else {
                drafts.forEach { summary ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("bbranch_draft_" + summary.id),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = summary.title,
                                style = MaterialTheme.typography.bodyMedium,
                            )
                            Text(
                                text = summary.repository +
                                    " — " + summary.step.wireName +
                                    if (summary.published) {
                                        " — " + stringResource(R.string.bbranch_setup_home_published)
                                    } else {
                                        ""
                                    },
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        OutlinedButton(
                            onClick = { onOpenDraft(summary.id) },
                            modifier = Modifier.testTag("bbranch_draft_open_" + summary.id),
                        ) {
                            Text(stringResource(R.string.bbranch_setup_home_open))
                        }
                    }
                }
            }
            Button(
                onClick = onStartSetup,
                modifier = Modifier.testTag("bbranch_start_setup"),
            ) {
                Text(stringResource(R.string.bbranch_setup_home_new))
            }
        }
    }
}

@Composable
private fun BuildBranchInputSection(
    form: com.inscopexlabs.gitana.bbranch.model.BuildBranchForm,
    token: String,
    credentialStatus: CredentialStatus,
    credentialStatusMessage: String?,
    hasSavedToken: Boolean,
    hasUnsavedTokenInput: Boolean,
    credentialNotice: BuildBranchCredentialNotice?,
    credentialActionError: String?,
    busy: Boolean,
    onRepositoryChanged: (String) -> Unit,
    onTitleChanged: (String) -> Unit,
    onObjectiveChanged: (String) -> Unit,
    onOutputFileNameChanged: (String) -> Unit,
    onTokenChanged: (String) -> Unit,
    onSaveToken: () -> Unit,
    onForgetSavedToken: () -> Unit,
    onCreateTask: () -> Unit,
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            OutlinedTextField(
                value = form.repository,
                onValueChange = onRepositoryChanged,
                label = { Text(stringResource(R.string.bbranch_repository_label)) },
                singleLine = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("bbranch_repository_field"),
            )
            OutlinedTextField(
                value = form.title,
                onValueChange = onTitleChanged,
                label = { Text(stringResource(R.string.bbranch_task_title_label)) },
                singleLine = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("bbranch_title_field"),
            )
            OutlinedTextField(
                value = form.objective,
                onValueChange = onObjectiveChanged,
                label = { Text(stringResource(R.string.bbranch_objective_label)) },
                minLines = 3,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("bbranch_objective_field"),
            )
            OutlinedTextField(
                value = form.outputFileName,
                onValueChange = onOutputFileNameChanged,
                label = { Text(stringResource(R.string.bbranch_output_filename_label)) },
                singleLine = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("bbranch_output_field"),
            )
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
            Button(
                onClick = onCreateTask,
                enabled = !busy,
                modifier = Modifier.testTag("bbranch_create_button"),
            ) {
                Text(stringResource(R.string.bbranch_create_task))
            }
        }
    }
}

@Composable
private fun BuildBranchErrorSection(
    failure: com.inscopexlabs.gitana.bbranch.model.BuildBranchFailure,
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
                    modifier = Modifier.testTag("bbranch_retry_button"),
                ) {
                    Text(stringResource(R.string.bbranch_retry))
                }
            }
        }
    }
}

@Composable
private fun BuildBranchTaskSection(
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
                    modifier = Modifier.testTag("bbranch_branch_link"),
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
                modifier = Modifier.testTag("bbranch_copy_button"),
            ) {
                Text(stringResource(R.string.bbranch_copy_instructions))
            }
            OutlinedButton(
                onClick = onRefresh,
                enabled = !view.busy,
                modifier = Modifier.testTag("bbranch_refresh_button"),
            ) {
                Text(stringResource(R.string.bbranch_refresh))
            }
        }

        Button(
            onClick = onOpenOperator,
            enabled = !view.busy,
            modifier = Modifier
                .fillMaxWidth()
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
                                modifier = Modifier.testTag("bbranch_collect_" + fileName),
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
                                modifier = Modifier.testTag("bbranch_open_" + artifact.fileName),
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
                modifier = Modifier.testTag("bbranch_delete_button"),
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
                TextButton(onClick = onDismissPreview) {
                    Text(stringResource(R.string.bbranch_close))
                }
            },
        )
    }
}

@Composable
private fun LabelledValue(label: String, value: String) {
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
private fun noticeText(notice: BuildBranchNotice): String = when (notice) {
    BuildBranchNotice.RESTORED -> stringResource(R.string.bbranch_notice_restored)
    BuildBranchNotice.CREATED -> stringResource(R.string.bbranch_notice_created)
    BuildBranchNotice.COPIED -> stringResource(R.string.bbranch_notice_copied)
    BuildBranchNotice.REFRESHED -> stringResource(R.string.bbranch_notice_refreshed)
    BuildBranchNotice.COLLECTED -> stringResource(R.string.bbranch_notice_collected)
    BuildBranchNotice.DELETED -> stringResource(R.string.bbranch_notice_deleted)
    BuildBranchNotice.OPENED -> stringResource(R.string.bbranch_notice_opened)
}

private fun openUrl(context: Context, url: String) {
    runCatching {
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
    }
}
