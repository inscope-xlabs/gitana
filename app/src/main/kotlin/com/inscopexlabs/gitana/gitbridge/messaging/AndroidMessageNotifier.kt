package com.inscopexlabs.gitana.gitbridge.messaging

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
import androidx.core.app.RemoteInput
import androidx.core.content.ContextCompat
import com.inscopexlabs.gitana.gitbridge.R
import com.inscopexlabs.gitana.gitbridge.core.messaging.AgentMessage
import com.inscopexlabs.gitana.gitbridge.core.messaging.MessageKind
import com.inscopexlabs.gitana.gitbridge.core.messaging.MessageNotifier
import com.inscopexlabs.gitana.gitbridge.core.messaging.MessageSeverity
import com.inscopexlabs.gitana.gitbridge.core.messaging.NotificationPostOutcome
import com.inscopexlabs.gitana.gitbridge.core.ports.ClockPort
import com.inscopexlabs.gitana.gitbridge.ui.MainActivity

/**
 * Android notification adapter for agent messages (Milestone 1).
 *
 * Channel: gitana_agent_messages, high importance.
 * Titles include the principal so they cannot pass as a Gitana prompt.
 * Decision: one action button per choice.
 * Question: one RemoteInput reply action (FLAG_MUTABLE + explicit intent).
 * Notice: no action.
 * Private lock-screen visibility; authentication required for actions on Android 12+.
 * Never logs message or reply text.
 *
 * Notification id range is separate from approvals (offset 2_000_000).
 */
class AndroidMessageNotifier(
    context: Context,
    private val clock: ClockPort,
) : MessageNotifier {

    private val appContext: Context = context.applicationContext
    private val notificationManager: NotificationManagerCompat =
        NotificationManagerCompat.from(appContext)

    override fun showMessageNotification(message: AgentMessage): NotificationPostOutcome {
        if (!hasNotificationPermission()) {
            return NotificationPostOutcome.PermissionDenied
        }
        return try {
            ensureChannel()
            val title = titleFor(message)
            val openAppIntent = Intent(appContext, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
            val openAppPending = PendingIntent.getActivity(
                appContext,
                notificationIdFor(message.id),
                openAppIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )

            val builder = NotificationCompat.Builder(appContext, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(title)
                .setContentText(message.text)
                .setStyle(NotificationCompat.BigTextStyle().bigText(message.text))
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setCategory(NotificationCompat.CATEGORY_MESSAGE)
                .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
                .setContentIntent(openAppPending)
                .setAutoCancel(true)
                .setOnlyAlertOnce(true)

            when (message.kind) {
                MessageKind.DECISION -> {
                    message.choices.forEachIndexed { index, choice ->
                        val pi = choicePendingIntent(message, choice, index)
                        builder.addAction(
                            0,
                            choice,
                            pi,
                        )
                    }
                }
                MessageKind.QUESTION -> {
                    val replyLabel = "Reply"
                    val remoteInput = RemoteInput.Builder(MessageReplyReceiver.KEY_REPLY_TEXT)
                        .setLabel(replyLabel)
                        .build()
                    val replyIntent = Intent(appContext, MessageReplyReceiver::class.java).apply {
                        action = MessageReplyReceiver.ACTION_REPLY
                        putExtra(MessageReplyReceiver.EXTRA_MESSAGE_ID, message.id)
                        putExtra(MessageReplyReceiver.EXTRA_ACTION_TOKEN, message.actionToken)
                        putExtra(MessageReplyReceiver.EXTRA_OWNER, message.owner)
                    }
                    // Reply action needs FLAG_MUTABLE with an explicit intent.
                    val replyPending = PendingIntent.getBroadcast(
                        appContext,
                        notificationIdFor(message.id) + 100,
                        replyIntent,
                        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
                    )
                    val action = NotificationCompat.Action.Builder(
                        0,
                        replyLabel,
                        replyPending,
                    )
                        .addRemoteInput(remoteInput)
                        .setAllowGeneratedReplies(false)
                        .build()
                    builder.addAction(action)
                }
                MessageKind.NOTICE -> {
                    // No action buttons.
                }
            }

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                // Require authentication for actions on Android 12+.
                builder.setAuthenticationRequired(true)
            }

            val id = notificationIdFor(message.id)
            notificationManager.notify(id, builder.build())
            NotificationPostOutcome.Posted(id)
        } catch (_: SecurityException) {
            NotificationPostOutcome.PermissionDenied
        } catch (_: Exception) {
            NotificationPostOutcome.Failed
        }
    }

    override fun cancelMessageNotification(messageId: String) {
        try {
            notificationManager.cancel(notificationIdFor(messageId))
        } catch (_: Exception) {
            // Best-effort cancel.
        }
    }

    private fun titleFor(message: AgentMessage): String {
        val kindLabel = when (message.kind) {
            MessageKind.NOTICE -> "Agent notice"
            MessageKind.DECISION -> "Agent decision"
            MessageKind.QUESTION -> "Agent question"
        }
        val severitySuffix = when (message.severity) {
            MessageSeverity.WARNING -> " (warning)"
            MessageSeverity.ERROR -> " (error)"
            else -> ""
        }
        return "$kindLabel · ${message.owner}$severitySuffix"
    }

    private fun choicePendingIntent(
        message: AgentMessage,
        choice: String,
        index: Int,
    ): PendingIntent {
        val intent = Intent(appContext, MessageReplyReceiver::class.java).apply {
            action = MessageReplyReceiver.ACTION_CHOICE
            putExtra(MessageReplyReceiver.EXTRA_MESSAGE_ID, message.id)
            putExtra(MessageReplyReceiver.EXTRA_ACTION_TOKEN, message.actionToken)
            putExtra(MessageReplyReceiver.EXTRA_OWNER, message.owner)
            putExtra(MessageReplyReceiver.EXTRA_CHOICE, choice)
        }
        return PendingIntent.getBroadcast(
            appContext,
            notificationIdFor(message.id) + 10 + index,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = appContext.getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(CHANNEL_ID) != null) return
        val channel = NotificationChannel(
            CHANNEL_ID,
            "Agent messages",
            NotificationManager.IMPORTANCE_HIGH,
        ).apply {
            description = "Notices, decisions and questions from a connected agent"
            setShowBadge(true)
        }
        manager.createNotificationChannel(channel)
    }

    private fun hasNotificationPermission(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return true
        return ContextCompat.checkSelfPermission(
            appContext,
            Manifest.permission.POST_NOTIFICATIONS,
        ) == PackageManager.PERMISSION_GRANTED
    }

    companion object {
        const val CHANNEL_ID = "gitana_agent_messages"
        private const val ID_OFFSET = 2_000_000

        internal fun notificationIdFor(messageId: String): Int {
            // Stable positive id in a range distinct from approvals.
            val hash = messageId.hashCode() and 0x7FFF_FFFF
            return ID_OFFSET + (hash % 100_000)
        }
    }
}
