package com.inscopexlabs.gitana.gitbridge.ui

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.inscopexlabs.gitana.bbranch.delivery.SharedDeliveryText
import com.inscopexlabs.gitana.gitbridge.messaging.ServiceAgentMessagePort
import com.inscopexlabs.gitana.gitbridge.BridgeApplication
import com.inscopexlabs.gitana.gitbridge.boot.BootGuard
import com.inscopexlabs.gitana.gitbridge.boot.BootRoute
import com.inscopexlabs.gitana.gitbridge.di.GraphAuditPort
import com.inscopexlabs.gitana.gitbridge.di.GraphSessionFlowPort
import com.inscopexlabs.gitana.gitbridge.di.GraphSetupPort
import com.inscopexlabs.gitana.gitbridge.service.AndroidServiceControl
import com.inscopexlabs.gitana.gitbridge.ui.common.AndroidSensitiveClipboardCopier
import com.inscopexlabs.gitana.gitbridge.ui.navigation.BridgeNavHost
import com.inscopexlabs.gitana.gitbridge.ui.theme.BridgeTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * The single activity of the application.
 *
 * Standard 2 – Stage 4: The activity owns no state of its own: the pending
 *                       approvals come from the process-wide graph, and the
 *                       approvals ViewModel is kept by the ViewModel store, so a
 *                       configuration change does not lose an approval decision.
 * Standard 2 – Stage 5: The activity holds no dependency of its own; it reads the
 *                       graph from the application and passes the decider down, so
 *                       nothing is constructed behind a screen's back.
 */
class MainActivity : ComponentActivity() {

    /**
     * A text that another app shared into Gitana, waiting for the Build Branch wizard.
     *
     * The text is data: the shell only puts it into the delivery intake, where it is
     * checked against the contract and never executed.
     */
    private var sharedDeliveryText by mutableStateOf<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // The last start failed: show the recovery screen and do nothing else.
        if (BootRoute.redirectIfNeeded(this)) return
        enableEdgeToEdge()
        // A recreated activity (rotation) still holds the intent that started it. Only a
        // fresh start reads it, so the same share is not delivered a second time.
        if (savedInstanceState == null) {
            sharedDeliveryText = SharedDeliveryText.readFrom(intent)
        }
        // The manifest declares BridgeApplication, so the graph is present. When
        // it is not, the screen stays empty rather than showing an approvals
        // list that no coordinator would ever resolve.
        val host = application as? BridgeApplication
        val copier = AndroidSensitiveClipboardCopier(this)
        setContent {
            BridgeTheme {
                // The window already shows the launch background and the icon (see Theme.Gitana.Launch).
                // The two graphs are built off the main thread while the loader is shown, then the real
                // screen replaces it. Both are lazy and thread-safe, so they are built once.
                var ready by remember { mutableStateOf(false) }
                LaunchedEffect(host) {
                    if (host == null) return@LaunchedEffect
                    val built = withContext(Dispatchers.Default) {
                        BootGuard.guard(applicationContext, "main.graphs") {
                            host.bridgeGraph
                            host.buildBranchGraph
                        }
                    }
                    if (built) {
                        BootGuard.markBootComplete()
                        ready = true
                    } else {
                        BootRoute.redirectIfNeeded(this@MainActivity)
                    }
                }
                if (host != null) {
                    if (ready) {
                        val graph = host.bridgeGraph
                        BridgeNavHost(
                            approvalDecider = graph.approvalCoordinator,
                            auditPort = GraphAuditPort(graph),
                            setupPort = GraphSetupPort(graph),
                            sessionFlowPort = GraphSessionFlowPort(graph),
                            serviceHealth = graph.bridgeServiceController.health,
                            serviceControl = AndroidServiceControl(this),
                            clipboardCopier = copier,
                            buildBranchGraph = host.buildBranchGraph,
                            sharedDeliveryText = sharedDeliveryText,
                            onSharedDeliveryTextConsumed = { sharedDeliveryText = null },
                            agentMessages = ServiceAgentMessagePort(graph.messageService),
                        )
                    } else {
                        LaunchLoader()
                    }
                }
            }
        }
    }

    /** A share that arrives while the app is already open. */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        SharedDeliveryText.readFrom(intent)?.let { text -> sharedDeliveryText = text }
    }
}
