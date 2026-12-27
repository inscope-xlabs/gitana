package com.inscopexlabs.gitana.bbranch.ui

import com.inscopexlabs.gitana.bbranch.model.BuildBranchTask
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.inscopexlabs.gitana.bbranch.R
import com.inscopexlabs.gitana.bbranch.application.TaskStatusLabel
import com.inscopexlabs.gitana.bbranch.github.CredentialStatus
import com.inscopexlabs.gitana.bbranch.model.BuildBranchNotice
import com.inscopexlabs.gitana.bbranch.model.BuildBranchTaskView
import com.inscopexlabs.gitana.bbranch.model.BuildBranchUiState
import com.inscopexlabs.gitana.bbranch.model.DeliveryState
import com.inscopexlabs.gitana.bbranch.setup.TaskPackageExportDialog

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
    onStartImport: () -> Unit = {},
    onOpenDraft: (String) -> Unit = {},
    onOpenTask: (String) -> Unit = {},
    onOpenOperator: (taskId: String, repositoryOwner: String, repositoryName: String) -> Unit = { _, _, _ -> },
    taskExtras: @Composable (BuildBranchTask) -> Unit = {},
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val token by viewModel.token.collectAsStateWithLifecycle()
    val credentialStatus by viewModel.credentialStatus.collectAsStateWithLifecycle()
    val credentialStatusMessage by viewModel.credentialStatusMessage.collectAsStateWithLifecycle()
    val hasSavedToken by viewModel.hasSavedToken.collectAsStateWithLifecycle()
    val hasUnsavedTokenInput by viewModel.hasUnsavedTokenInput.collectAsStateWithLifecycle()
    val credentialNotice by viewModel.credentialNotice.collectAsStateWithLifecycle()
    val credentialActionError by viewModel.credentialActionError.collectAsStateWithLifecycle()
    val homeTasks by viewModel.homeTasks.collectAsStateWithLifecycle()
    val homeError by viewModel.homeError.collectAsStateWithLifecycle()
    val homeNotice by viewModel.homeNotice.collectAsStateWithLifecycle()
    val pendingDraftExport by viewModel.pendingDraftExport.collectAsStateWithLifecycle()
    var deleteConfirmationVisible by remember { mutableStateOf(false) }
    var discardCandidate by remember { mutableStateOf<HomeTaskItem?>(null) }
    var openedLegacyTaskId by rememberSaveable { mutableStateOf<String?>(null) }

    LaunchedEffect(viewModel) {
        viewModel.refreshTasks()
    }

    if (openedLegacyTaskId != null) {
        BackHandler { openedLegacyTaskId = null }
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
                        onClick = { openedLegacyTaskId = null },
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
                        onRequestDelete = { deleteConfirmationVisible = true },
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
    } else {
        Column(
            modifier = modifier
                .fillMaxSize()
                .testTag("bbranch_screen"),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = stringResource(R.string.bbranch_title),
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.SemiBold,
                )
                homeNotice?.let { noticeText ->
                    Surface(
                        color = MaterialTheme.colorScheme.primaryContainer,
                        shape = MaterialTheme.shapes.small,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("bbranch_home_notice"),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = noticeText,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onPrimaryContainer,
                                modifier = Modifier.weight(1f),
                            )
                            TextButton(
                                onClick = viewModel::dismissHomeNotice,
                                modifier = Modifier.heightIn(min = 48.dp),
                            ) {
                                Text(stringResource(R.string.bbranch_close))
                            }
                        }
                    }
                }
                homeError?.let { errorText ->
                    Surface(
                        color = MaterialTheme.colorScheme.errorContainer,
                        shape = MaterialTheme.shapes.small,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("bbranch_home_error"),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = errorText,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onErrorContainer,
                                modifier = Modifier.weight(1f),
                            )
                            TextButton(
                                onClick = viewModel::dismissHomeError,
                                modifier = Modifier.heightIn(min = 48.dp),
                            ) {
                                Text(stringResource(R.string.bbranch_close))
                            }
                        }
                    }
                }
            }

            LazyColumn(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .testTag("bbranch_home_list"),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (homeTasks.isEmpty()) {
                    item(key = "home_empty") {
                        Card(
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("bbranch_home_empty"),
                        ) {
                            Text(
                                text = stringResource(R.string.bbranch_home_empty),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(16.dp),
                            )
                        }
                    }
                } else {
                    items(
                        items = homeTasks,
                        key = { item -> item.id },
                    ) { item ->
                        HomeTaskCard(
                            item = item,
                            onOpen = {
                                when (item.kind) {
                                    HomeTaskKind.DRAFT -> onOpenDraft(item.id)
                                    HomeTaskKind.PROVISIONED -> onOpenTask(item.id)
                                    HomeTaskKind.LEGACY -> openedLegacyTaskId = item.id
                                }
                            },
                            onRequestExport = { viewModel.requestDraftExport(item.id) },
                            onRequestDiscard = { discardCandidate = item },
                        )
                    }
                }
            }

            Surface(
                modifier = Modifier.fillMaxWidth(),
                tonalElevation = 3.dp,
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    OutlinedButton(
                        onClick = onStartImport,
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .testTag("bbranch_import_package"),
                    ) {
                        Text(
                            text = stringResource(R.string.bbranch_import_action),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Button(
                        onClick = onStartSetup,
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .testTag("bbranch_start_setup"),
                    ) {
                        Text(
                            text = stringResource(R.string.bbranch_create_task),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }

    pendingDraftExport?.let { preparation ->
        TaskPackageExportDialog(
            preparation = preparation,
            onCopy = viewModel::copyPendingDraftExport,
            onShare = viewModel::sharePendingDraftExport,
            onDismiss = viewModel::dismissDraftExport,
        )
    }

    discardCandidate?.let { draft ->
        val displayTitle = draft.title.ifBlank { stringResource(R.string.bbranch_home_untitled) }
        AlertDialog(
            onDismissRequest = { discardCandidate = null },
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
                    onClick = {
                        val id = draft.id
                        discardCandidate = null
                        viewModel.discardDraft(id)
                    },
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("bbranch_discard_draft_confirm"),
                ) {
                    Text(stringResource(R.string.bbranch_setup_discard))
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { discardCandidate = null },
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("bbranch_discard_draft_cancel"),
                ) {
                    Text(stringResource(R.string.bbranch_cancel))
                }
            },
        )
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
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("bbranch_delete_confirm_button"),
                    ) {
                        Text(stringResource(R.string.bbranch_confirm_delete))
                    }
                },
                dismissButton = {
                    TextButton(
                        onClick = { deleteConfirmationVisible = false },
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text(stringResource(R.string.bbranch_cancel))
                    }
                },
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun HomeTaskCard(
    item: HomeTaskItem,
    onOpen: () -> Unit,
    onRequestExport: () -> Unit,
    onRequestDiscard: () -> Unit,
) {
    val displayTitle = item.title.ifBlank { stringResource(R.string.bbranch_home_untitled) }
    val displayRepository = item.repository.ifBlank { stringResource(R.string.bbranch_home_repository_unset) }
    val (containerColor, contentColor) = when (item.statusLabel) {
        TaskStatusLabel.DRAFT -> MaterialTheme.colorScheme.surfaceVariant to MaterialTheme.colorScheme.onSurfaceVariant
        TaskStatusLabel.PROVISIONED -> MaterialTheme.colorScheme.secondaryContainer to MaterialTheme.colorScheme.onSecondaryContainer
        TaskStatusLabel.SUBMITTED -> MaterialTheme.colorScheme.tertiaryContainer to MaterialTheme.colorScheme.onTertiaryContainer
        TaskStatusLabel.COMMITTED -> MaterialTheme.colorScheme.primaryContainer to MaterialTheme.colorScheme.onPrimaryContainer
        TaskStatusLabel.ABORTED -> MaterialTheme.colorScheme.errorContainer to MaterialTheme.colorScheme.onErrorContainer
    }

    Card(
        onClick = onOpen,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("bbranch_home_item_" + item.id),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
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
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Medium,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.testTag("bbranch_home_title_" + item.id),
                    )
                    Text(
                        text = displayRepository,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.testTag("bbranch_home_repo_" + item.id),
                    )
                }
                Surface(
                    color = containerColor,
                    contentColor = contentColor,
                    shape = MaterialTheme.shapes.small,
                ) {
                    Text(
                        text = item.statusLabel.displayName,
                        style = MaterialTheme.typography.labelMedium,
                        modifier = Modifier
                            .padding(horizontal = 10.dp, vertical = 6.dp)
                            .testTag("bbranch_home_status_" + item.id),
                    )
                }
            }
            if (item.kind == HomeTaskKind.DRAFT) {
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    TextButton(
                        onClick = onRequestExport,
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("bbranch_draft_export_" + item.id),
                    ) {
                        Text(text = stringResource(R.string.bbranch_export_task))
                    }
                    TextButton(
                        onClick = onRequestDiscard,
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("bbranch_draft_discard_" + item.id),
                    ) {
                        Text(
                            text = stringResource(R.string.bbranch_setup_discard),
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun LegacyTokenCard(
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
