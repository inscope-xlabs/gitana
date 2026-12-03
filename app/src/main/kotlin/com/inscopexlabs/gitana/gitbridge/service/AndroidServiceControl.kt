package com.inscopexlabs.gitana.gitbridge.service

import android.content.Context
import androidx.core.content.ContextCompat
import com.inscopexlabs.gitana.gitbridge.ui.status.ServiceControl

/** Starts and stops [BridgeForegroundService] from the operator's tap (plan task F5, P10). */
class AndroidServiceControl(context: Context) : ServiceControl {
    private val appContext: Context = context.applicationContext

    override fun start() {
        ContextCompat.startForegroundService(appContext, BridgeForegroundService.startIntent(appContext))
    }

    override fun stop() {
        appContext.startService(BridgeForegroundService.stopIntent(appContext))
    }
}
