package com.inscopexlabs.gitana.gitbridge

import android.app.Application
import com.inscopexlabs.gitana.bbranch.di.BuildBranchGraph
import com.inscopexlabs.gitana.gitbridge.boot.BootGuard
import com.inscopexlabs.gitana.gitbridge.boot.StartupCrashRecorder
import com.inscopexlabs.gitana.gitbridge.di.BridgeGraph
import com.inscopexlabs.gitana.gitbridge.rorg.RorgTaskAccess
import com.inscopexlabs.gitana.gitbridge.rorg.createRorgRepositoryAccessPort
import com.inscopexlabs.gitana.gitbridge.rorg.createRorgTaskAccess
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class BridgeApplication : Application() {
    val bridgeGraph: BridgeGraph by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        BridgeGraph(applicationContext)
    }

    /**
     * The Build Branch graph. It shares nothing with [bridgeGraph]: the module has its own
     * GitHub client and holds its own token in memory (Build Branch POC plan, section 2).
     */
    val buildBranchGraph: BuildBranchGraph by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        BuildBranchGraph(
            context = applicationContext,
            repositoryAccess = createRorgRepositoryAccessPort(applicationContext),
        )
    }

    val rorgTaskAccess: RorgTaskAccess by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        createRorgTaskAccess(applicationContext, buildBranchGraph)
    }

    override fun onCreate() {
        super.onCreate()
        // A crash before startup has finished is recorded, so the next launch shows the recovery screen.
        StartupCrashRecorder.install(this)
        // A failure here must not kill the process: it is recorded, and MainActivity routes to recovery.
        BootGuard.guard(this, "application.graph") {
            bridgeGraph.serviceScope.launch(Dispatchers.IO) {
                runCatching { bridgeGraph.loadPolicyConfig() }
                runCatching { bridgeGraph.loadRelayConfig() }
                bridgeGraph.bridgeServiceController.syncRelayState()
            }
        }
    }
}
