package com.inscopexlabs.gitana.gitbridge.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import com.inscopexlabs.gitana.gitbridge.R
import com.inscopexlabs.gitana.gitbridge.ui.MainActivity
import java.util.Locale

/**
 * Persistent foreground-service notification with metadata-only status and explicit Stop control
 * (spec 9.1, RTB-07). Never displays credentials, session URLs, or repository content.
 */
class ServiceNotification(context: Context) {
    private val appContext: Context = context.applicationContext

    fun ensureChannel() {
        val manager = appContext.getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(SERVICE_CHANNEL_ID) != null) return
        val channel = NotificationChannel(
            SERVICE_CHANNEL_ID,
            appContext.getString(R.string.service_channel_name),
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = appContext.getString(R.string.service_channel_description)
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)
    }

    fun build(health: ServiceHealth): Notification {
        ensureChannel()
        val openIntent = Intent(appContext, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val openPendingIntent = PendingIntent.getActivity(
            appContext,
            REQ_OPEN_APP,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val stopPendingIntent = PendingIntent.getService(
            appContext,
            REQ_STOP_SERVICE,
            BridgeForegroundService.stopIntent(appContext),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val localLabel = health.localHttp.name.lowercase(Locale.ROOT)
        val relayLabel = health.relay.name.lowercase(Locale.ROOT)
        val summary = appContext.getString(
            R.string.service_notification_summary,
            localLabel,
            relayLabel,
        )
        return NotificationCompat.Builder(appContext, SERVICE_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_approval_notification)
            .setContentTitle(appContext.getString(R.string.service_notification_title))
            .setContentText(summary)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setContentIntent(openPendingIntent)
            .addAction(
                0,
                appContext.getString(R.string.service_action_stop),
                stopPendingIntent,
            )
            .build()
    }

    companion object {
        const val SERVICE_CHANNEL_ID = "gitbridge_foreground_service"
        const val NOTIFICATION_ID = 0x4A00_0001
        private const val REQ_OPEN_APP = 1001
        private const val REQ_STOP_SERVICE = 1002
    }
}
