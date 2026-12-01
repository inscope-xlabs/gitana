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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.inscopexlabs.gitana.gitbridge.R
import com.inscopexlabs.gitana.gitbridge.approval.ApprovalDecider
import com.inscopexlabs.gitana.gitbridge.ui.approvals.ApprovalsScreen
import com.inscopexlabs.gitana.gitbridge.ui.approvals.ApprovalsViewModel
import com.inscopexlabs.gitana.gitbridge.ui.status.StatusScreen

private enum class BridgeDestination {
    STATUS,
    APPROVALS,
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
) {
    val approvalsViewModel: ApprovalsViewModel = viewModel(
        factory = viewModelFactory {
            initializer { ApprovalsViewModel(approvalDecider) }
        },
    )
    val pending by approvalsViewModel.pendingApprovals.collectAsStateWithLifecycle()
    var destination by remember { mutableStateOf(BridgeDestination.STATUS) }

    BackHandler(enabled = destination != BridgeDestination.STATUS) {
        destination = BridgeDestination.STATUS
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
            }
        },
    ) { innerPadding ->
        Box(modifier = Modifier.padding(innerPadding)) {
            when (destination) {
                BridgeDestination.STATUS -> StatusScreen()
                BridgeDestination.APPROVALS -> ApprovalsScreen(
                    viewModel = approvalsViewModel,
                )
            }
        }
    }
}
