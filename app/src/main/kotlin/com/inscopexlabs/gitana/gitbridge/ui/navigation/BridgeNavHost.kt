package com.inscopexlabs.gitana.gitbridge.ui.navigation

import androidx.compose.ui.platform.LocalContext
import android.widget.Toast
import com.inscopexlabs.gitana.gitbridge.ui.session.FlowResult
import com.inscopexlabs.gitana.gitbridge.rorg.TaskAccessState
import com.inscopexlabs.gitana.gitbridge.rorg.RorgTaskAccess
import com.inscopexlabs.gitana.gitbridge.rorg.RorgAccessDialog
import com.inscopexlabs.gitana.gitbridge.rorg.AccessTarget
import kotlinx.coroutines.launch
import androidx.compose.runtime.rememberCoroutineScope
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.inscopexlabs.gitana.bbranch.application.ProvisionedTaskRecord
import com.inscopexlabs.gitana.bbranch.di.BuildBranchGraph
import com.inscopexlabs.gitana.bbranch.model.RepositoryRef
import com.inscopexlabs.gitana.bbranch.setup.TaskPackageImportScreen
import com.inscopexlabs.gitana.bbranch.setup.TaskPackageImportViewModel
import com.inscopexlabs.gitana.bbranch.setup.TaskSetupScreen
import com.inscopexlabs.gitana.bbranch.setup.TaskSetupViewModel
import com.inscopexlabs.gitana.bbranch.ui.BuildBranchScreen
import com.inscopexlabs.gitana.bbranch.ui.BuildBranchViewModel
import com.inscopexlabs.gitana.bbranch.ui.ledger.LedgerScreen
import com.inscopexlabs.gitana.bbranch.ui.ledger.LedgerViewModel
import com.inscopexlabs.gitana.bbranch.ui.task.TaskScreen
import com.inscopexlabs.gitana.bbranch.ui.task.TaskViewModel
import com.inscopexlabs.gitana.bbranch.v31.ui.V31OperatorScreen
import com.inscopexlabs.gitana.bbranch.v31.workflow.V31ViewModel
import com.inscopexlabs.gitana.gitbridge.R
import com.inscopexlabs.gitana.gitbridge.approval.ApprovalDecider
import com.inscopexlabs.gitana.gitbridge.service.ServiceHealth
import com.inscopexlabs.gitana.gitbridge.ui.approvals.ApprovalsScreen
import com.inscopexlabs.gitana.gitbridge.ui.approvals.ApprovalsViewModel
import com.inscopexlabs.gitana.gitbridge.ui.audit.AuditHistoryPort
import com.inscopexlabs.gitana.gitbridge.ui.audit.AuditScreen
import com.inscopexlabs.gitana.gitbridge.ui.audit.AuditViewModel
import com.inscopexlabs.gitana.gitbridge.ui.common.SensitiveClipboardCopier
import com.inscopexlabs.gitana.gitbridge.ui.session.SessionFlowPort
import com.inscopexlabs.gitana.gitbridge.ui.session.SessionFlowScreen
import com.inscopexlabs.gitana.gitbridge.ui.session.SessionFlowViewModel
import com.inscopexlabs.gitana.gitbridge.ui.setup.SetupPort
import com.inscopexlabs.gitana.gitbridge.ui.setup.SetupScreen
import com.inscopexlabs.gitana.gitbridge.ui.setup.SetupViewModel
import com.inscopexlabs.gitana.gitbridge.ui.status.ServiceControl
import com.inscopexlabs.gitana.gitbridge.ui.status.StatusScreen
import com.inscopexlabs.gitana.gitbridge.ui.status.StatusViewModel
import com.inscopexlabs.gitana.rorg.RorgInstallEntry
import com.inscopexlabs.gitana.rorg.RorgVaultEntry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.StateFlow
import com.inscopexlabs.gitana.bbranch.R as BBranchR

private enum class BridgeDestination {
    STATUS,
    SESSION,
    APPROVALS,
    AUDIT,
    SETUP,
    BBRANCH,
    BBRANCH_IMPORT,
    BBRANCH_SETUP,
    BBRANCH_TASK,
    BBRANCH_TASK_LEDGER,
    BBRANCH_OPERATOR,
    RORG_VAULT,
    RORG_INSTALL,
}

/**
 * The application navigation shell.
 */
@Composable
fun BridgeNavHost(
    approvalDecider: ApprovalDecider,
    auditPort: AuditHistoryPort,
    setupPort: SetupPort,
    sessionFlowPort: SessionFlowPort,
    serviceHealth: StateFlow<ServiceHealth>,
    serviceControl: ServiceControl,
    clipboardCopier: SensitiveClipboardCopier,
    buildBranchGraph: BuildBranchGraph,
    sharedDeliveryText: String? = null,
    onSharedDeliveryTextConsumed: () -> Unit = {},
    rorgAccess: RorgTaskAccess? = null,
) {
    var accessTarget by remember { mutableStateOf<AccessTarget?>(null) }

    val approvalsViewModel: ApprovalsViewModel = viewModel(
        factory = viewModelFactory {
            initializer { ApprovalsViewModel(approvalDecider) }
        },
    )
    val auditViewModel: AuditViewModel = viewModel(
        factory = viewModelFactory { initializer { AuditViewModel(auditPort) } },
    )
    val statusViewModel: StatusViewModel = viewModel(
        factory = viewModelFactory { initializer { StatusViewModel(serviceHealth, serviceControl) } },
    )
    val sessionViewModel: SessionFlowViewModel = viewModel(
        factory = viewModelFactory { initializer { SessionFlowViewModel(sessionFlowPort, Dispatchers.IO) } },
    )
    val setupViewModel: SetupViewModel = viewModel(
        factory = viewModelFactory { initializer { SetupViewModel(setupPort) } },
    )
    val taskSetupViewModel: TaskSetupViewModel = viewModel(
        factory = viewModelFactory {
            initializer { buildBranchGraph.buildTaskSetupViewModel(createSavedStateHandle()) }
        },
    )
    val taskPackageImportViewModel: TaskPackageImportViewModel = viewModel(
        factory = viewModelFactory {
            initializer { buildBranchGraph.buildTaskPackageImportViewModel() }
        },
    )
    val pending by approvalsViewModel.pendingApprovals.collectAsStateWithLifecycle()
    var destination by rememberSaveable { mutableStateOf(BridgeDestination.STATUS) }
    var setupDraftId by rememberSaveable { mutableStateOf<String?>(null) }
    var setupEditTaskId by rememberSaveable { mutableStateOf<String?>(null) }
    var activeTaskId by rememberSaveable { mutableStateOf<String?>(null) }
    var taskReloadNonce by rememberSaveable { mutableStateOf(0) }
    var handledTaskReloadNonce by remember { mutableStateOf(0) }
    var operatorTaskId by rememberSaveable { mutableStateOf<String?>(null) }
    var operatorRepoOwner by rememberSaveable { mutableStateOf<String?>(null) }
    var operatorRepoName by rememberSaveable { mutableStateOf<String?>(null) }
    var operatorCreateMode by rememberSaveable { mutableStateOf(false) }
    var ledgerReturnToOperator by rememberSaveable { mutableStateOf(false) }

    // Shared text is routed only to a currently open task, or after explicit task selection.
    var pendingSharedText by remember { mutableStateOf<String?>(null) }
    var sharedTargetTaskId by remember { mutableStateOf<String?>(null) }
    var sharedPickerVisible by remember { mutableStateOf(false) }
    var availableProvisionedTasks by remember { mutableStateOf<List<ProvisionedTaskRecord>>(emptyList()) }

    LaunchedEffect(sharedDeliveryText) {
        val text = sharedDeliveryText ?: return@LaunchedEffect
        val openTaskId = activeTaskId?.takeIf {
            destination == BridgeDestination.BBRANCH_TASK && it.isNotBlank()
        }
        pendingSharedText = text
        if (openTaskId != null) {
            sharedTargetTaskId = openTaskId
            sharedPickerVisible = false
        } else {
            sharedTargetTaskId = null
            availableProvisionedTasks = runCatching {
                buildBranchGraph.provisionedTaskRepository.listAll()
            }.getOrDefault(emptyList())
            sharedPickerVisible = true
        }
        onSharedDeliveryTextConsumed()
    }

    BackHandler(enabled = destination != BridgeDestination.STATUS) {
        when (destination) {
            BridgeDestination.BBRANCH_TASK -> {
                activeTaskId = null
                destination = BridgeDestination.BBRANCH
            }
            BridgeDestination.BBRANCH_IMPORT -> {
                taskPackageImportViewModel.reset()
                destination = BridgeDestination.BBRANCH
            }
            BridgeDestination.BBRANCH_SETUP -> {
                taskSetupViewModel.closeAndKeepDraft {
                    setupDraftId = null
                    setupEditTaskId = null
                    destination = BridgeDestination.BBRANCH
                }
            }
            BridgeDestination.BBRANCH_TASK_LEDGER -> {
                destination = if (ledgerReturnToOperator) {
                    ledgerReturnToOperator = false
                    BridgeDestination.BBRANCH_OPERATOR
                } else {
                    BridgeDestination.BBRANCH_TASK
                }
            }
            BridgeDestination.BBRANCH_OPERATOR -> {
                operatorCreateMode = false
                destination = BridgeDestination.BBRANCH
            }
            BridgeDestination.RORG_VAULT,
            BridgeDestination.RORG_INSTALL -> {
                destination = BridgeDestination.SETUP
            }
            else -> {
                destination = BridgeDestination.STATUS
            }
        }
    }

    Scaffold(
        contentWindowInsets = WindowInsets.safeDrawing,
        bottomBar = {
            NavigationBar {
                NavigationBarItem(
                    selected = destination == BridgeDestination.STATUS,
                    onClick = { destination = BridgeDestination.STATUS },
                    icon = {
                        Icon(
                            painter = painterResource(R.drawable.ic_approval_notification),
                            contentDescription = stringResource(R.string.nav_status),
                        )
                    },
                    label = { Text(stringResource(R.string.nav_status)) },
                    modifier = Modifier.testTag("nav_status_tab"),
                )
                NavigationBarItem(
                    selected = destination == BridgeDestination.SESSION,
                    onClick = { destination = BridgeDestination.SESSION },
                    icon = {
                        Icon(
                            painter = painterResource(R.drawable.ic_approval_notification),
                            contentDescription = stringResource(R.string.nav_session),
                        )
                    },
                    label = { Text(stringResource(R.string.nav_session)) },
                    modifier = Modifier.testTag("nav_session_tab"),
                )
                NavigationBarItem(
                    selected = destination == BridgeDestination.APPROVALS,
                    onClick = { destination = BridgeDestination.APPROVALS },
                    icon = {
                        BadgedBox(
                            badge = {
                                if (pending.isNotEmpty()) {
                                    Badge { Text(pending.size.toString()) }
                                }
                            },
                        ) {
                            Icon(
                                painter = painterResource(R.drawable.ic_approval_notification),
                                contentDescription = stringResource(R.string.nav_approvals),
                            )
                        }
                    },
                    label = { Text(stringResource(R.string.nav_approvals)) },
                    modifier = Modifier.testTag("nav_approvals_tab"),
                )
                NavigationBarItem(
                    selected = destination == BridgeDestination.AUDIT,
                    onClick = { destination = BridgeDestination.AUDIT },
                    icon = {
                        Icon(
                            painter = painterResource(R.drawable.ic_approval_notification),
                            contentDescription = stringResource(R.string.nav_audit),
                        )
                    },
                    label = { Text(stringResource(R.string.nav_audit)) },
                    modifier = Modifier.testTag("nav_audit_tab"),
                )
                NavigationBarItem(
                    selected = destination == BridgeDestination.SETUP ||
                        destination == BridgeDestination.RORG_VAULT ||
                        destination == BridgeDestination.RORG_INSTALL,
                    onClick = { destination = BridgeDestination.SETUP },
                    icon = {
                        Icon(
                            painter = painterResource(R.drawable.ic_approval_notification),
                            contentDescription = stringResource(R.string.nav_setup),
                        )
                    },
                    label = { Text(stringResource(R.string.nav_setup)) },
                    modifier = Modifier.testTag("nav_setup_tab"),
                )
                NavigationBarItem(
                    selected = destination == BridgeDestination.BBRANCH ||
                        destination == BridgeDestination.BBRANCH_IMPORT ||
                        destination == BridgeDestination.BBRANCH_SETUP ||
                        destination == BridgeDestination.BBRANCH_TASK ||
                        destination == BridgeDestination.BBRANCH_TASK_LEDGER ||
                        destination == BridgeDestination.BBRANCH_OPERATOR,
                    onClick = {
                        when (destination) {
                            BridgeDestination.BBRANCH_SETUP -> {
                                taskSetupViewModel.closeAndKeepDraft {
                                    setupDraftId = null
                                    setupEditTaskId = null
                                    activeTaskId = null
                                    destination = BridgeDestination.BBRANCH
                                }
                            }
                            BridgeDestination.BBRANCH_IMPORT -> {
                                taskPackageImportViewModel.reset()
                                activeTaskId = null
                                destination = BridgeDestination.BBRANCH
                            }
                            else -> {
                                activeTaskId = null
                                destination = BridgeDestination.BBRANCH
                            }
                        }
                    },
                    icon = {
                        Icon(
                            painter = painterResource(R.drawable.ic_approval_notification),
                            contentDescription = stringResource(R.string.nav_bbranch),
                        )
                    },
                    label = { Text(stringResource(R.string.nav_bbranch)) },
                    modifier = Modifier.testTag("nav_bbranch_tab"),
                )
            }
        },
    ) { innerPadding ->
        Box(modifier = Modifier.padding(innerPadding)) {
            when (destination) {
                BridgeDestination.STATUS -> StatusScreen(viewModel = statusViewModel)
                BridgeDestination.APPROVALS -> ApprovalsScreen(
                    viewModel = approvalsViewModel,
                )
                BridgeDestination.SESSION -> Column {
                    val session = sessionViewModel.uiState.collectAsStateWithLifecycle().value.session
                    if (rorgAccess != null && session != null && !session.terminal && session.repository.isNotBlank()) {
                        OutlinedButton(
                            onClick = {
                                accessTarget = AccessTarget(
                                    taskKey = RorgTaskAccess.SESSION_PREFIX + session.sessionId,
                                    repository = session.repository,
                                    branch = "main",
                                    defaultPaths = emptyList(),
                                    bridgeSession = true,
                                )
                            },
                        ) { Text("Repository access") }
                    }
                    SessionFlowScreen(
                        viewModel = sessionViewModel,
                        clipboardCopier = clipboardCopier,
                    )
                }
                BridgeDestination.AUDIT -> AuditScreen(viewModel = auditViewModel)
                BridgeDestination.SETUP -> Column {
                    OutlinedButton(
                        onClick = { destination = BridgeDestination.RORG_VAULT },
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 8.dp)
                            .heightIn(min = 48.dp)
                            .testTag("open_rorg_vault_button"),
                    ) {
                        Text(stringResource(R.string.setup_open_rorg_vault))
                    }
                    OutlinedButton(
                        onClick = { destination = BridgeDestination.RORG_INSTALL },
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp)
                            .padding(bottom = 8.dp)
                            .heightIn(min = 48.dp)
                            .testTag("open_rorg_install_button"),
                    ) {
                        Text(stringResource(R.string.setup_open_rorg_install))
                    }
                    Box(modifier = Modifier.weight(1f)) {
                        SetupScreen(
                            viewModel = setupViewModel,
                            clipboardCopier = clipboardCopier,
                        )
                    }
                }
                // The app Scaffold has already applied these insets.
                BridgeDestination.RORG_VAULT -> Box(Modifier.consumeWindowInsets(innerPadding)) {
                    RorgVaultEntry()
                }
                BridgeDestination.RORG_INSTALL -> Box(Modifier.consumeWindowInsets(innerPadding)) {
                    RorgInstallEntry(
                        onOpenVault = { destination = BridgeDestination.RORG_VAULT },
                    )
                }
                BridgeDestination.BBRANCH -> {
                    val buildBranchViewModel: BuildBranchViewModel = viewModel(
                        factory = viewModelFactory {
                            initializer { buildBranchGraph.buildViewModel(createSavedStateHandle()) }
                        },
                    )
                    BuildBranchScreen(
                        viewModel = buildBranchViewModel,
                        taskExtras = { task ->
                            if (rorgAccess != null) {
                                OutlinedButton(
                                    onClick = {
                                        accessTarget = AccessTarget(
                                            taskKey = task.taskId,
                                            repository = task.repository.fullName,
                                            branch = task.branch,
                                            defaultPaths = listOf(task.taskDirectory),
                                        )
                                    },
                                ) { Text("Repository access") }
                            }
                        },
                        onStartSetup = {
                            setupDraftId = null
                            setupEditTaskId = null
                            destination = BridgeDestination.BBRANCH_SETUP
                        },
                        onStartImport = {
                            taskPackageImportViewModel.reset()
                            destination = BridgeDestination.BBRANCH_IMPORT
                        },
                        onStartDossier = {
                            operatorTaskId = null
                            operatorRepoOwner = ""
                            operatorRepoName = ""
                            operatorCreateMode = true
                            destination = BridgeDestination.BBRANCH_OPERATOR
                        },
                        onOpenDraft = { draftId ->
                            setupDraftId = draftId
                            setupEditTaskId = null
                            destination = BridgeDestination.BBRANCH_SETUP
                        },
                        onOpenTask = { taskId ->
                            activeTaskId = taskId
                            destination = BridgeDestination.BBRANCH_TASK
                        },
                        onOpenOperator = { taskId, owner, name ->
                            operatorTaskId = taskId
                            operatorRepoOwner = owner
                            operatorRepoName = name
                            operatorCreateMode = false
                            destination = BridgeDestination.BBRANCH_OPERATOR
                        },
                    )
                }
                BridgeDestination.BBRANCH_IMPORT -> TaskPackageImportScreen(
                    viewModel = taskPackageImportViewModel,
                    onClose = {
                        destination = BridgeDestination.BBRANCH
                    },
                    onImportedSingle = { draftId ->
                        setupEditTaskId = null
                        setupDraftId = draftId
                        destination = BridgeDestination.BBRANCH_SETUP
                    },
                    onImportedMultiple = {
                        setupDraftId = null
                        setupEditTaskId = null
                        destination = BridgeDestination.BBRANCH
                    },
                )
                BridgeDestination.BBRANCH_SETUP -> TaskSetupScreen(
                    viewModel = taskSetupViewModel,
                    draftId = setupDraftId,
                    editTaskId = setupEditTaskId,
                    onClose = {
                        val editedTaskId = setupEditTaskId
                        setupDraftId = null
                        setupEditTaskId = null
                        if (!editedTaskId.isNullOrBlank()) {
                            activeTaskId = editedTaskId
                            destination = BridgeDestination.BBRANCH_TASK
                        } else {
                            destination = BridgeDestination.BBRANCH
                        }
                    },
                    onProvisioned = { taskId ->
                        setupDraftId = null
                        setupEditTaskId = null
                        activeTaskId = taskId
                        taskReloadNonce += 1
                        destination = BridgeDestination.BBRANCH_TASK
                    },
                )
                BridgeDestination.BBRANCH_TASK -> {
                    val taskId = activeTaskId
                    if (taskId.isNullOrBlank()) {
                        destination = BridgeDestination.BBRANCH
                    } else {
                        val taskViewModel: TaskViewModel = viewModel(
                            key = "bbranch-task-$taskId",
                            factory = viewModelFactory {
                                initializer { buildBranchGraph.buildTaskViewModel(taskId, createSavedStateHandle()) }
                            },
                        )
                        LaunchedEffect(taskId, taskReloadNonce) {
                            if (taskReloadNonce > handledTaskReloadNonce) {
                                handledTaskReloadNonce = taskReloadNonce
                                taskViewModel.reload()
                            }
                        }
                        val taskState by taskViewModel.uiState.collectAsStateWithLifecycle()
                        LaunchedEffect(
                            pendingSharedText,
                            sharedTargetTaskId,
                            taskState.loaded,
                            taskState.taskId,
                            taskState.notFound,
                        ) {
                            val text = pendingSharedText ?: return@LaunchedEffect
                            if (sharedTargetTaskId == taskId && taskState.loaded && taskState.taskId == taskId) {
                                if (!taskState.notFound) {
                                    taskViewModel.onSharedDeliveryText(text)
                                }
                                pendingSharedText = null
                                sharedTargetTaskId = null
                            }
                        }
                        Column {
                            val scope = rememberCoroutineScope()
                            if (rorgAccess != null) {
                                OutlinedButton(
                                    onClick = { scope.launch { accessTarget = rorgAccess.bbranchTarget(taskId) } },
                                ) { Text("Repository access") }
                            }
                            val copyContext = LocalContext.current
                            TaskScreen(
                                viewModel = taskViewModel,
                                onClose = {
                                    activeTaskId = null
                                    destination = BridgeDestination.BBRANCH
                                },
                                onCopyTask = { id ->
                                    taskSetupViewModel.copyProvisionedTask(
                                        taskId = id,
                                        onRefused = { message ->
                                            Toast.makeText(copyContext, message, Toast.LENGTH_LONG).show()
                                        },
                                    ) { draftId ->
                                        setupEditTaskId = null
                                        setupDraftId = draftId
                                        destination = BridgeDestination.BBRANCH_SETUP
                                    }
                                },
                                onEditTask = { id ->
                                    setupDraftId = null
                                    setupEditTaskId = id
                                    destination = BridgeDestination.BBRANCH_SETUP
                                },
                                onOpenLedger = { destination = BridgeDestination.BBRANCH_TASK_LEDGER },
                            )
                        }
                    }
                }
                BridgeDestination.BBRANCH_TASK_LEDGER -> {
                    val taskId = activeTaskId
                    if (taskId.isNullOrBlank()) {
                        destination = BridgeDestination.BBRANCH
                    } else {
                        val ledgerViewModel: LedgerViewModel = viewModel(
                            key = "bbranch-ledger-$taskId",
                            factory = viewModelFactory {
                                initializer { buildBranchGraph.buildLedgerViewModel(taskId) }
                            },
                        )
                        // The ViewModel outlives one visit, so it reads the ledger again on every visit.
                        LaunchedEffect(taskId) { ledgerViewModel.reload() }
                        LedgerScreen(
                            viewModel = ledgerViewModel,
                            onClose = {
                                destination = if (ledgerReturnToOperator) {
                                    ledgerReturnToOperator = false
                                    BridgeDestination.BBRANCH_OPERATOR
                                } else {
                                    BridgeDestination.BBRANCH_TASK
                                }
                            },
                        )
                    }
                }
                BridgeDestination.BBRANCH_OPERATOR -> {
                    val taskId = operatorTaskId.orEmpty()
                    val owner = operatorRepoOwner.orEmpty()
                    val name = operatorRepoName.orEmpty()
                    val hasExistingTask = taskId.isNotBlank() && owner.isNotBlank() && name.isNotBlank()
                    if (!hasExistingTask && !operatorCreateMode) {
                        destination = BridgeDestination.BBRANCH
                    } else {
                        val vmKey = if (hasExistingTask) "v31-operator-$taskId" else "v31-operator-new"
                        val operatorViewModel: V31ViewModel = viewModel(
                            key = vmKey,
                            factory = viewModelFactory {
                                initializer {
                                    V31ViewModel(
                                        workflow = buildBranchGraph.v31.workflow,
                                        repository = RepositoryRef(owner, name),
                                        taskId = taskId,
                                        transitionBoundary = buildBranchGraph.transitionBoundary,
                                        credentialRecovery = buildBranchGraph.credentialAwareRecoveryCoordinator,
                                    )
                                }
                            },
                        )
                        V31OperatorScreen(
                            viewModel = operatorViewModel,
                            onBack = {
                                operatorCreateMode = false
                                destination = BridgeDestination.BBRANCH
                            },
                            onDuplicateTask = { id, repoSlug, contractText ->
                                taskSetupViewModel.copyDossierTask(id, repoSlug, contractText) { draftId ->
                                    operatorCreateMode = false
                                    setupEditTaskId = null
                                    setupDraftId = draftId
                                    destination = BridgeDestination.BBRANCH_SETUP
                                }
                            },
                            onOpenLedger = { id ->
                                activeTaskId = id
                                ledgerReturnToOperator = true
                                destination = BridgeDestination.BBRANCH_TASK_LEDGER
                            },
                            onTaskFrozen = { frozenId, repoSlug ->
                                val frozenOwner = repoSlug.substringBefore('/', owner)
                                val frozenName = repoSlug.substringAfter('/', name)
                                operatorTaskId = frozenId
                                operatorRepoOwner = frozenOwner
                                operatorRepoName = frozenName
                                operatorCreateMode = false
                            },
                        )
                    }
                }
            }
        }
    }

    if (sharedPickerVisible && pendingSharedText != null) {
        AlertDialog(
            onDismissRequest = {
                sharedPickerVisible = false
                pendingSharedText = null
                sharedTargetTaskId = null
            },
            modifier = Modifier.testTag("bbranch_shared_picker_dialog"),
            title = { Text(stringResource(BBranchR.string.bbranch_shared_picker_title)) },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (availableProvisionedTasks.isEmpty()) {
                        Text(
                            text = stringResource(BBranchR.string.bbranch_shared_picker_empty),
                            modifier = Modifier.testTag("bbranch_shared_picker_empty"),
                        )
                    } else {
                        Text(stringResource(BBranchR.string.bbranch_shared_picker_body))
                        availableProvisionedTasks.forEach { record ->
                            val title = record.provisioned.title.ifBlank { record.taskId }
                            OutlinedButton(
                                onClick = {
                                    sharedPickerVisible = false
                                    sharedTargetTaskId = record.taskId
                                    activeTaskId = record.taskId
                                    destination = BridgeDestination.BBRANCH_TASK
                                },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 48.dp)
                                    .testTag("bbranch_shared_picker_task_${record.taskId}"),
                            ) {
                                Text("$title · ${record.provisioned.repository} (${record.statusLabel().displayName})")
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        sharedPickerVisible = false
                        pendingSharedText = null
                        sharedTargetTaskId = null
                    },
                    modifier = Modifier.testTag("bbranch_shared_picker_dismiss"),
                ) {
                    Text(stringResource(BBranchR.string.bbranch_cancel))
                }
            },
        )
    }

    if (rorgAccess != null) {
        // Ends, pauses and restores grants as tasks and sessions change.
        val session = sessionViewModel.uiState.collectAsStateWithLifecycle().value.session
        LaunchedEffect(destination, session?.sessionId, session?.state) {
            rorgAccess.reconcile { sessionId ->
                when (val result = sessionFlowPort.sessionState(sessionId)) {
                    is FlowResult.Ok -> when {
                        result.value.terminal -> TaskAccessState.ENDED
                        result.value.state.contains("PAUS", ignoreCase = true) -> TaskAccessState.PAUSED
                        else -> TaskAccessState.ACTIVE
                    }
                    is FlowResult.Failed -> TaskAccessState.UNKNOWN
                }
            }
        }
        accessTarget?.let { target ->
            RorgAccessDialog(
                access = rorgAccess,
                target = target,
                clipboardCopier = clipboardCopier,
                onDismiss = { accessTarget = null },
            )
        }
    }
}
