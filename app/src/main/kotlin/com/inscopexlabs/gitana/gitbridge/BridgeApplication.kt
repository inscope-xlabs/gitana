package com.inscopexlabs.gitana.gitbridge

import android.app.Application
import com.inscopexlabs.gitana.gitbridge.di.BridgeGraph

class BridgeApplication : Application() {
    val bridgeGraph: BridgeGraph by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        BridgeGraph(applicationContext)
    }
}
