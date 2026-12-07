package com.inscopexlabs.gitana.gitbridge.approval

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.inscopexlabs.gitana.gitbridge.R
import com.inscopexlabs.gitana.gitbridge.core.ports.ClockPort
import com.inscopexlabs.gitana.gitbridge.ui.MainActivity

/**
 * Android notification delivery adapter for pending operator approvals.
 *
 * Notification payloads contain only safe operation/target metadata from [ApprovalSummary]
 * and never carry credentials, PATs, session tokens, or file contents.
 *
 * Standard 2 – Stage 4: The adapter holds the application context, never an Activity or
 *                       a View, so a pending notification cannot leak a screen. It
 *                       performs no work of its own: it is called from the coordinator
 *                       in the caller's scope and returns on the same thread.
 * Standard 2 – Stage 5: The context and the clock are constructor-injected, and every
 *                       decision is returned as a [NotificationPostResult] rather than
 *                       thrown, so the adapter can be driven by a fake in tests.
 */
class AndroidApprovalNotifier(
    context: Context,
    private val clock: ClockPort,
) : ApprovalNotifier {

    private val appContext: Context = context.applicationContext
    private val notificationManager: NotificationManagerCompat = NotificationManagerCompat.from(appContext)

    override fun showApprovalNotification(summary: ApprovalSummary): NotificationPostResult {
        if (!hasNotificationPermission()) {
            return NotificationPostResult.PermissionUnavailable
        }

        return try {
            ensureChannel()
            val remainingMillis = maxOf(1_000L, summary.deadlineMillis - clock.nowMillis())
            val targetDetail = buildList {
                add(summary.repo)
                summary.targetBranch?.let { add("branch $it") }
                summary.targetPath?.let { add(it) }
            }.joinToString(" • ")

            val openAppIntent = Intent(appContext, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
            val openAppPendingIntent = PendingIntent.getActivity(
                appContext,
                requestCodeFor(summary.requestId, "open"),
                openAppIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )

            val approvePendingIntent = actionPendingIntent(
                action = ApprovalNotificationReceiver.ACTION_APPROVE,
                summary = summary,
            )
            val declinePendingIntent = actionPendingIntent(
                action = ApprovalNotificationReceiver.ACTION_DECLINE,
                summary = summary,
            )

            val notification = NotificationCompat.Builder(appContext, APPROVALS_CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_approval_notification)
                .setContentTitle("Approve ${summary.operation.wireName}")
                .setContentText(targetDetail)
                .setStyle(
                    NotificationCompat.BigTextStyle()
                        .bigText("$targetDetail\n${summary.reason} (${summary.principalId})"),
                )
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setCategory(NotificationCompat.CATEGORY_MESSAGE)
                .setContentIntent(openAppPendingIntent)
                .setAutoCancel(false)
                .setOnlyAlertOnce(true)
                .setTimeoutAfter(remainingMillis)
                .addAction(
                    0,
                    appContext.getString(R.string.approval_action_approve),
                    approvePendingIntent,
                )
                .addAction(
                    0,
                    appContext.getString(R.string.approval_action_decline),
                    declinePendingIntent,
                )
                .build()

            notificationManager.notify(notificationIdFor(summary.requestId), notification)
            NotificationPostResult.Posted
        } catch (_: SecurityException) {
            NotificationPostResult.PermissionUnavailable
        } catch (e: Exception) {
            NotificationPostResult.Failed(e.message ?: e::class.simpleName ?: "Notification failed")
        }
    }

    override fun cancelNotification(requestId: String) {
        if (requestId.isBlank()) return
        runCatching {
            notificationManager.cancel(notificationIdFor(requestId))
        }
    }

    fun showSecurityAlert(alertId: String, title: String, message: String): NotificationPostResult {
        if (!hasNotificationPermission()) {
            return NotificationPostResult.PermissionUnavailable
        }
        return try {
            ensureAlertChannel()
            val openAppIntent = Intent(appContext, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
            val openAppPendingIntent = PendingIntent.getActivity(
                appContext,
                requestCodeFor(alertId, "security_alert"),
                openAppIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            val notification = NotificationCompat.Builder(appContext, ALERTS_CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_approval_notification)
                .setContentTitle(title)
                .setContentText(message)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setCategory(NotificationCompat.CATEGORY_ERROR)
                .setContentIntent(openAppPendingIntent)
                .setAutoCancel(true)
                .build()
            notificationManager.notify(notificationIdFor(alertId), notification)
            NotificationPostResult.Posted
        } catch (_: SecurityException) {
            NotificationPostResult.PermissionUnavailable
        } catch (e: Exception) {
            NotificationPostResult.Failed(e.message ?: e::class.simpleName ?: "Alert notification failed")
        }
    }

    private fun hasNotificationPermission(): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                appContext,
                Manifest.permission.POST_NOTIFICATIONS,
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) return false
        }
        return notificationManager.areNotificationsEnabled()
    }

    private fun ensureChannel() {
        val manager = appContext.getSystemService(NotificationManager::class.java) ?: return
        val existing = manager.getNotificationChannel(APPROVALS_CHANNEL_ID)
        if (existing != null) return
        val channel = NotificationChannel(
            APPROVALS_CHANNEL_ID,
            appContext.getString(R.string.approval_channel_name),
            NotificationManager.IMPORTANCE_HIGH,
        ).apply {
            description = appContext.getString(R.string.approval_channel_description)
        }
        manager.createNotificationChannel(channel)
    }

    private fun ensureAlertChannel() {
        val manager = appContext.getSystemService(NotificationManager::class.java) ?: return
        val existing = manager.getNotificationChannel(ALERTS_CHANNEL_ID)
        if (existing != null) return
        val channel = NotificationChannel(
            ALERTS_CHANNEL_ID,
            "Security Alerts",
            NotificationManager.IMPORTANCE_HIGH,
        ).apply {
            description = "Alerts when a session is suspended due to capability reuse or security anomalies."
        }
        manager.createNotificationChannel(channel)
    }

    private fun actionPendingIntent(
        action: String,
        summary: ApprovalSummary,
    ): PendingIntent {
        val intent = Intent(appContext, ApprovalBroadcastReceiver::class.java).apply {
            this.action = action
            putExtra(ApprovalNotificationReceiver.EXTRA_REQUEST_ID, summary.requestId)
            putExtra(ApprovalNotificationReceiver.EXTRA_APPROVAL_TOKEN, summary.approvalToken)
        }
        return PendingIntent.getBroadcast(
            appContext,
            requestCodeFor(summary.requestId, action),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    companion object {
        const val APPROVALS_CHANNEL_ID = "gitbridge_approvals"
        const val ALERTS_CHANNEL_ID = "gitbridge_security_alerts"

        internal fun notificationIdFor(requestId: String): Int =
            0x4A00_0000 or (requestId.hashCode() and 0x00FF_FFFF)

        private fun requestCodeFor(requestId: String, action: String): Int =
            ("$requestId:$action").hashCode()
    }
}
