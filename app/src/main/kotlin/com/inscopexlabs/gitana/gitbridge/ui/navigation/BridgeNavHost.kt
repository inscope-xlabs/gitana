package com.inscopexlabs.gitana.gitbridge.ui.navigation

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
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
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.inscopexlabs.gitana.bbranch.di.BuildBranchGraph
import com.inscopexlabs.gitana.bbranch.setup.TaskSetupScreen
import com.inscopexlabs.gitana.bbranch.setup.TaskSetupViewModel
import com.inscopexlabs.gitana.bbranch.ui.BuildBranchScreen
import com.inscopexlabs.gitana.bbranch.ui.BuildBranchViewModel
import com.inscopexlabs.gitana.bbranch.model.RepositoryRef
import com.inscopexlabs.gitana.bbranch.v31.ui.V31OperatorScreen
import com.inscopexlabs.gitana.bbranch.v31.workflow.V31ViewModel
import com.inscopexlabs.gitana.gitbridge.R
import com.inscopexlabs.gitana.gitbridge.approval.ApprovalDecider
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
import com.inscopexlabs.gitana.gitbridge.service.ServiceHealth
import com.inscopexlabs.gitana.gitbridge.ui.status.ServiceControl
import com.inscopexlabs.gitana.gitbridge.ui.status.StatusScreen
import com.inscopexlabs.gitana.gitbridge.ui.status.StatusViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.StateFlow

private enum class BridgeDestination {
    STATUS,
    SESSION,
    APPROVALS,
    AUDIT,
    SETUP,
    BBRANCH,
    BBRANCH_SETUP,
    BBRANCH_OPERATOR,
}

/**
 * The application navigation shell.
 *
 * Standard 2 – Stage 4: The approvals ViewModel is obtained through
 *                       [viewModel], so it is kept in the owner's ViewModel store
 *                       and survives a configuration change instead of being
 *                       rebuilt with the composition. The pending state is
 *                       collected with [collectAsStateWithLifecycle], so the shell
 *                       stops observing when it is not visible.
 * Standard 2 – Stage 5: The decider is a parameter, so the shell is driven in
 *                       tests by a fake and the whole approval flow is covered by
 *                       a Compose UI test ([ApprovalsScreenTest]).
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
) {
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
    // The guided setup is a screen of its own. Its ViewModel is created with the shell, not
    // on the first visit, because a text shared into the app has to reach it from anywhere.
    // Creating it reads nothing: the wizard loads its draft only when it opens.
    val taskSetupViewModel: TaskSetupViewModel = viewModel(
        factory = viewModelFactory {
            initializer { buildBranchGraph.buildTaskSetupViewModel(createSavedStateHandle()) }
        },
    )
    val setupState by taskSetupViewModel.uiState.collectAsStateWithLifecycle()
    val pending by approvalsViewModel.pendingApprovals.collectAsStateWithLifecycle()
    var destination by rememberSaveable { mutableStateOf(BridgeDestination.STATUS) }
    // The draft the wizard opens: null starts a new task, an id resumes that draft.
    var setupDraftId by rememberSaveable { mutableStateOf<String?>(null) }
    var operatorTaskId by rememberSaveable { mutableStateOf<String?>(null) }
    var operatorRepoOwner by rememberSaveable { mutableStateOf<String?>(null) }
    var operatorRepoName by rememberSaveable { mutableStateOf<String?>(null) }
    // A text shared into the app, waiting until the wizard is open to receive it.
    var pendingSharedText by remember { mutableStateOf<String?>(null) }

    // A shared text goes to the task that is open in the wizard. The shell takes the wizard
    // to that same draft, so the live task (branch, state, delivery) is kept.
    LaunchedEffect(sharedDeliveryText) {
        val text = sharedDeliveryText ?: return@LaunchedEffect
        pendingSharedText = text
        setupDraftId = taskSetupViewModel.uiState.value.draft.id.takeIf { it.isNotBlank() }
        destination = BridgeDestination.BBRANCH_SETUP
        onSharedDeliveryTextConsumed()
    }
    LaunchedEffect(pendingSharedText, setupState.loaded, destination) {
        val text = pendingSharedText ?: return@LaunchedEffect
        if (destination == BridgeDestination.BBRANCH_SETUP && setupState.loaded) {
            taskSetupViewModel.onSharedDeliveryText(text)
            pendingSharedText = null
        }
    }

    BackHandler(enabled = destination != BridgeDestination.STATUS) {
        // Back from the wizard returns to the Build Branch screen, not to the status tab.
        destination = when (destination) {
            BridgeDestination.BBRANCH_SETUP, BridgeDestination.BBRANCH_OPERATOR -> BridgeDestination.BBRANCH
            else -> BridgeDestination.STATUS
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
                    selected = destination == BridgeDestination.SETUP,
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
                        destination == BridgeDestination.BBRANCH_SETUP ||
                        destination == BridgeDestination.BBRANCH_OPERATOR,
                    onClick = { destination = BridgeDestination.BBRANCH },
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
                BridgeDestination.SESSION -> SessionFlowScreen(
                    viewModel = sessionViewModel,
                    clipboardCopier = clipboardCopier,
                )
                BridgeDestination.AUDIT -> AuditScreen(viewModel = auditViewModel)
                BridgeDestination.SETUP -> SetupScreen(
                    viewModel = setupViewModel,
                    clipboardCopier = clipboardCopier,
                )
                BridgeDestination.BBRANCH -> {
                    // Created on the first visit, so that starting the app reads no Build Branch
                    // task. The ViewModel store keeps it after that.
                    val buildBranchViewModel: BuildBranchViewModel = viewModel(
                        factory = viewModelFactory {
                            initializer { buildBranchGraph.buildViewModel(createSavedStateHandle()) }
                        },
                    )
                    BuildBranchScreen(
                        viewModel = buildBranchViewModel,
                        onStartSetup = {
                            setupDraftId = null
                            destination = BridgeDestination.BBRANCH_SETUP
                        },
                        onOpenDraft = { draftId ->
                            setupDraftId = draftId
                            destination = BridgeDestination.BBRANCH_SETUP
                        },
                        onOpenOperator = { taskId, owner, name ->
                            operatorTaskId = taskId
                            operatorRepoOwner = owner
                            operatorRepoName = name
                            destination = BridgeDestination.BBRANCH_OPERATOR
                        },
                    )
                }
                BridgeDestination.BBRANCH_SETUP -> TaskSetupScreen(
                    viewModel = taskSetupViewModel,
                    draftId = setupDraftId,
                    onFinished = { destination = BridgeDestination.BBRANCH },
                )
                BridgeDestination.BBRANCH_OPERATOR -> {
                    val taskId = operatorTaskId
                    val owner = operatorRepoOwner
                    val name = operatorRepoName
                    if (taskId.isNullOrBlank() || owner.isNullOrBlank() || name.isNullOrBlank()) {
                        destination = BridgeDestination.BBRANCH
                    } else {
                        val operatorViewModel: V31ViewModel = viewModel(
                            key = "v31-operator-$taskId",
                            factory = viewModelFactory {
                                initializer {
                                    V31ViewModel(
                                        workflow = buildBranchGraph.v31.workflow,
                                        repository = RepositoryRef(owner, name),
                                        taskId = taskId,
                                    )
                                }
                            },
                        )
                        V31OperatorScreen(
                            viewModel = operatorViewModel,
                            onBack = { destination = BridgeDestination.BBRANCH },
                        )
                    }
                }
            }
        }
    }
}
