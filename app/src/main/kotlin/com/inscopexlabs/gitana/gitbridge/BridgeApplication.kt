package com.inscopexlabs.gitana.gitbridge

import android.app.Application
import com.inscopexlabs.gitana.gitbridge.di.BridgeGraph
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class BridgeApplication : Application() {
    val bridgeGraph: BridgeGraph by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        BridgeGraph(applicationContext)
    }

    override fun onCreate() {
        super.onCreate()
        bridgeGraph.serviceScope.launch(Dispatchers.IO) {
            runCatching { bridgeGraph.loadPolicyConfig() }
            runCatching { bridgeGraph.loadRelayConfig() }
            bridgeGraph.bridgeServiceController.syncRelayState()
        }
    }
}
