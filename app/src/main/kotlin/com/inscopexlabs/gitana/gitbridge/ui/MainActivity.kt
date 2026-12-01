package com.inscopexlabs.gitana.gitbridge.ui

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import com.inscopexlabs.gitana.gitbridge.BridgeApplication
import com.inscopexlabs.gitana.gitbridge.approval.ApprovalCoordinator
import com.inscopexlabs.gitana.gitbridge.ui.navigation.BridgeNavHost
import com.inscopexlabs.gitana.gitbridge.ui.theme.BridgeTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val coordinator = (application as? BridgeApplication)?.bridgeGraph?.approvalCoordinator
            ?: ApprovalCoordinator()
        setContent {
            BridgeTheme {
                BridgeNavHost(approvalCoordinator = coordinator)
            }
        }
    }
}
