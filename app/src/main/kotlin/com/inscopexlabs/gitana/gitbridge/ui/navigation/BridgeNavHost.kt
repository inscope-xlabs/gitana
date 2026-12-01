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
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import com.inscopexlabs.gitana.gitbridge.R
import com.inscopexlabs.gitana.gitbridge.approval.ApprovalCoordinator
import com.inscopexlabs.gitana.gitbridge.ui.approvals.ApprovalsScreen
import com.inscopexlabs.gitana.gitbridge.ui.approvals.ApprovalsViewModel
import com.inscopexlabs.gitana.gitbridge.ui.status.StatusScreen

private enum class BridgeDestination {
    STATUS,
    APPROVALS,
}

@Composable
fun BridgeNavHost(
    approvalCoordinator: ApprovalCoordinator = remember { ApprovalCoordinator() },
) {
    val approvalsViewModel = remember(approvalCoordinator) {
        ApprovalsViewModel(approvalCoordinator)
    }
    val pending by approvalsViewModel.pendingApprovals.collectAsState()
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
