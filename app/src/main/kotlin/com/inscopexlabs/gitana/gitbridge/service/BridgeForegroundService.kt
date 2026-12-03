package com.inscopexlabs.gitana.gitbridge.service

import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.ServiceCompat
import com.inscopexlabs.gitana.gitbridge.BridgeApplication
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * User-started foreground service (`specialUse`) keeping the loopback listener and optional
 * outbound relay connection alive while a session is active (spec 9.1, P10, RTB-51/RTB-52).
 *
 * Uses [START_NOT_STICKY]: never restarts automatically after an Android force-stop or system
 * kill, matching the operator expectation of explicit start/stop control.
 */
class BridgeForegroundService : Service() {

    private var notificationJob: Job? = null
    private val serviceUiScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val graph = (application as? BridgeApplication)?.bridgeGraph
        if (graph == null) {
            stopSelf()
            return START_NOT_STICKY
        }

        if (intent?.action == ACTION_STOP) {
            notificationJob?.cancel()
            notificationJob = null
            graph.bridgeServiceController.stopAsync(graph.serviceScope)
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            stopSelfResult(startId)
            return START_NOT_STICKY
        }

        val notifier = ServiceNotification(this)
        val initialNotification = notifier.build(graph.bridgeServiceController.health.value)
        val foregroundType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
        } else {
            0
        }
        ServiceCompat.startForeground(
            this,
            ServiceNotification.NOTIFICATION_ID,
            initialNotification,
            foregroundType,
        )

        graph.serviceScope.launch {
            runCatching { graph.loadPolicyConfig() }
            runCatching { graph.loadRelayConfig() }
            graph.bridgeServiceController.start(graph.serviceScope)
        }

        notificationJob?.cancel()
        notificationJob = serviceUiScope.launch {
            val manager = getSystemService(NotificationManager::class.java)
            graph.bridgeServiceController.health.collect { health ->
                runCatching {
                    manager?.notify(ServiceNotification.NOTIFICATION_ID, notifier.build(health))
                }
            }
        }

        return START_NOT_STICKY
    }

    override fun onDestroy() {
        notificationJob?.cancel()
        notificationJob = null
        serviceUiScope.cancel()
        val graph = (application as? BridgeApplication)?.bridgeGraph
        if (graph != null) {
            graph.bridgeServiceController.stopAsync(graph.serviceScope)
        }
        super.onDestroy()
    }

    companion object {
        const val ACTION_START = "com.inscopexlabs.gitana.gitbridge.service.ACTION_START"
        const val ACTION_STOP = "com.inscopexlabs.gitana.gitbridge.service.ACTION_STOP"

        fun startIntent(context: Context): Intent =
            Intent(context, BridgeForegroundService::class.java).apply { action = ACTION_START }

        fun stopIntent(context: Context): Intent =
            Intent(context, BridgeForegroundService::class.java).apply { action = ACTION_STOP }
    }
}
