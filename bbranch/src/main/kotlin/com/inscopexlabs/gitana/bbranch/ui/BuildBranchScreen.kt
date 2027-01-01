package com.inscopexlabs.gitana.bbranch.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.inscopexlabs.gitana.bbranch.R
import com.inscopexlabs.gitana.bbranch.model.BuildBranchTask
import com.inscopexlabs.gitana.bbranch.model.BuildBranchUiState
import com.inscopexlabs.gitana.bbranch.setup.TaskPackageExportDialog
import com.inscopexlabs.gitana.bbranch.ui.dashboard.ArchiveTaskDialog
import com.inscopexlabs.gitana.bbranch.ui.dashboard.DashboardControlsHeader
import com.inscopexlabs.gitana.bbranch.ui.dashboard.DashboardFilteredEmptyCard
import com.inscopexlabs.gitana.bbranch.ui.dashboard.DashboardTaskCard
import com.inscopexlabs.gitana.bbranch.ui.workspace.TokenWaitingBanner
import com.inscopexlabs.gitana.bbranch.ui.workspace.TokenWaitingBannerState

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
    onStartDossier: () -> Unit = {},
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
    val credentialResumeReport by viewModel.credentialResumeReport.collectAsStateWithLifecycle()
    val homeTasks by viewModel.homeTasks.collectAsStateWithLifecycle()
    val filteredHomeTasks by viewModel.filteredHomeTasks.collectAsStateWithLifecycle()
    val dashboardQuery by viewModel.dashboardQuery.collectAsStateWithLifecycle()
    val dashboardCounts by viewModel.dashboardCounts.collectAsStateWithLifecycle()
    val homeError by viewModel.homeError.collectAsStateWithLifecycle()
    val homeNotice by viewModel.homeNotice.collectAsStateWithLifecycle()
    val pendingDraftExport by viewModel.pendingDraftExport.collectAsStateWithLifecycle()
    var deleteConfirmationVisible by remember { mutableStateOf(false) }
    var discardCandidate by remember { mutableStateOf<HomeTaskItem?>(null) }
    var archiveCandidate by remember { mutableStateOf<HomeTaskItem?>(null) }
    var openedLegacyTaskId by rememberSaveable { mutableStateOf<String?>(null) }

    LaunchedEffect(viewModel) {
        viewModel.refreshTasks()
    }

    if (openedLegacyTaskId != null) {
        BackHandler { openedLegacyTaskId = null }
        LegacyTaskOverlay(
            viewModel = viewModel,
            state = state,
            homeTasks = homeTasks,
            token = token,
            credentialStatus = credentialStatus,
            credentialStatusMessage = credentialStatusMessage,
            hasSavedToken = hasSavedToken,
            hasUnsavedTokenInput = hasUnsavedTokenInput,
            credentialNotice = credentialNotice,
            credentialActionError = credentialActionError,
            onClose = { openedLegacyTaskId = null },
            onRequestDelete = { deleteConfirmationVisible = true },
            onOpenOperator = onOpenOperator,
            taskExtras = taskExtras,
            modifier = modifier,
        )
    } else {
        Column(
            modifier = modifier
                .fillMaxSize()
                .testTag("bbranch_screen"),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = stringResource(R.string.bbranch_title),
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(
                        onClick = onStartDossier,
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("bbranch_start_dossier"),
                    ) {
                        Text(stringResource(R.string.bbranch_dashboard_new_dossier))
                    }
                }
                TokenWaitingBannerState.fromReport(credentialResumeReport)?.let { waiting ->
                    TokenWaitingBanner(waitingState = waiting)
                }
                homeNotice?.let { noticeText ->
                    HomeBannerSurface(
                        text = noticeText,
                        containerColor = MaterialTheme.colorScheme.primaryContainer,
                        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                        testTag = "bbranch_home_notice",
                        onDismiss = viewModel::dismissHomeNotice,
                    )
                }
                homeError?.let { errorText ->
                    HomeBannerSurface(
                        text = errorText,
                        containerColor = MaterialTheme.colorScheme.errorContainer,
                        contentColor = MaterialTheme.colorScheme.onErrorContainer,
                        testTag = "bbranch_home_error",
                        onDismiss = viewModel::dismissHomeError,
                    )
                }
            }

            if (homeTasks.isNotEmpty() || !dashboardQuery.isDefault) {
                DashboardControlsHeader(
                    query = dashboardQuery,
                    counts = dashboardCounts,
                    onSearchQueryChanged = viewModel::onDashboardSearchQueryChanged,
                    onFilterSelected = viewModel::onDashboardFilterSelected,
                    onSortSelected = viewModel::onDashboardSortSelected,
                    modifier = Modifier.padding(bottom = 4.dp),
                )
            }

            LazyColumn(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .testTag("bbranch_home_list"),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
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
                } else if (filteredHomeTasks.isEmpty()) {
                    item(key = "home_filtered_empty") {
                        DashboardFilteredEmptyCard(
                            onClearFilters = viewModel::clearDashboardFilters,
                        )
                    }
                } else {
                    items(
                        items = filteredHomeTasks,
                        key = { item -> item.id },
                    ) { item ->
                        DashboardTaskCard(
                            item = item,
                            onOpen = {
                                when (item.kind) {
                                    HomeTaskKind.DRAFT -> onOpenDraft(item.id)
                                    HomeTaskKind.PROVISIONED -> onOpenTask(item.id)
                                    HomeTaskKind.LEGACY -> openedLegacyTaskId = item.id
                                    HomeTaskKind.DOSSIER -> {
                                        val owner = item.repository.substringBefore('/', "")
                                        val repo = item.repository.substringAfter('/', "")
                                        onOpenOperator(item.id, owner, repo)
                                    }
                                }
                            },
                            onRequestExport = { viewModel.requestDraftExport(item.id) },
                            onRequestDiscard = { discardCandidate = item },
                            onRequestArchive = { archiveCandidate = item },
                            onRequestUnarchive = { viewModel.unarchiveTask(item.id) },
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
                        .padding(horizontal = 16.dp, vertical = 8.dp),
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
        DiscardDraftDialog(
            draft = draft,
            onConfirm = { id ->
                discardCandidate = null
                viewModel.discardDraft(id)
            },
            onDismiss = { discardCandidate = null },
        )
    }

    archiveCandidate?.let { task ->
        val displayTitle = task.title.ifBlank { stringResource(R.string.bbranch_home_untitled) }
        ArchiveTaskDialog(
            taskTitle = displayTitle,
            onConfirm = {
                val id = task.id
                archiveCandidate = null
                viewModel.archiveTask(id)
            },
            onDismiss = { archiveCandidate = null },
        )
    }

    if (deleteConfirmationVisible) {
        val task = (state as? BuildBranchUiState.Success)?.view?.task
        if (task != null) {
            LegacyDeleteConfirmDialog(
                task = task,
                onConfirm = {
                    deleteConfirmationVisible = false
                    viewModel.deleteTaskBranch()
                },
                onDismiss = { deleteConfirmationVisible = false },
            )
        }
    }
}
