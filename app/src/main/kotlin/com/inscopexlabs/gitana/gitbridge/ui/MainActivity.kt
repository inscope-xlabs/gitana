package com.inscopexlabs.gitana.gitbridge.ui

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import com.inscopexlabs.gitana.gitbridge.BridgeApplication
import com.inscopexlabs.gitana.gitbridge.di.GraphAuditPort
import com.inscopexlabs.gitana.gitbridge.di.GraphSessionFlowPort
import com.inscopexlabs.gitana.gitbridge.di.GraphSetupPort
import com.inscopexlabs.gitana.gitbridge.service.AndroidServiceControl
import com.inscopexlabs.gitana.gitbridge.ui.common.AndroidSensitiveClipboardCopier
import com.inscopexlabs.gitana.gitbridge.ui.navigation.BridgeNavHost
import com.inscopexlabs.gitana.gitbridge.ui.theme.BridgeTheme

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
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // The manifest declares BridgeApplication, so the graph is present. When
        // it is not, the screen stays empty rather than showing an approvals
        // list that no coordinator would ever resolve.
        val host = application as? BridgeApplication
        val graph = host?.bridgeGraph
        val copier = AndroidSensitiveClipboardCopier(this)
        setContent {
            BridgeTheme {
                if (host != null && graph != null) {
                    BridgeNavHost(
                        approvalDecider = graph.approvalCoordinator,
                        auditPort = GraphAuditPort(graph),
                        setupPort = GraphSetupPort(graph),
                        sessionFlowPort = GraphSessionFlowPort(graph),
                        serviceHealth = graph.bridgeServiceController.health,
                        serviceControl = AndroidServiceControl(this),
                        clipboardCopier = copier,
                        buildBranchGraph = host.buildBranchGraph,
                    )
                }
            }
        }
    }
}
