package com.inscopexlabs.gitana.gitbridge.messaging

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.app.RemoteInput
import com.inscopexlabs.gitana.gitbridge.BridgeApplication

/**
 * Receives decision-choice taps and question replies from agent-message notifications.
 * Not exported. Declared in AndroidManifest.xml. Follows ApprovalBroadcastReceiver pattern.
 *
 * Each action carries message id and a one-time token; both are checked before recording an answer.
 * Never logs message or reply text.
 */
class MessageReplyReceiver(
    private val serviceProvider: (Context) -> com.inscopexlabs.gitana.gitbridge.core.messaging.MessageService? = { ctx ->
        (ctx.applicationContext as? BridgeApplication)?.bridgeGraph?.messageService
    },
) : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        if (intent == null) return
        val messageId = intent.getStringExtra(EXTRA_MESSAGE_ID) ?: return
        val token = intent.getStringExtra(EXTRA_ACTION_TOKEN) ?: return
        val owner = intent.getStringExtra(EXTRA_OWNER) ?: return

        val service = serviceProvider(context) ?: return

        when (intent.action) {
            ACTION_CHOICE -> {
                val choice = intent.getStringExtra(EXTRA_CHOICE) ?: return
                service.answer(owner, messageId, choice, token)
            }
            ACTION_REPLY -> {
                val results = RemoteInput.getResultsFromIntent(intent)
                val reply = results?.getCharSequence(KEY_REPLY_TEXT)?.toString() ?: return
                if (reply.isBlank()) return
                service.answer(owner, messageId, reply, token)
            }
        }
    }

    companion object {
        const val ACTION_CHOICE = "com.inscopexlabs.gitana.gitbridge.messaging.CHOICE"
        const val ACTION_REPLY = "com.inscopexlabs.gitana.gitbridge.messaging.REPLY"
        const val EXTRA_MESSAGE_ID = "message_id"
        const val EXTRA_ACTION_TOKEN = "action_token"
        const val EXTRA_OWNER = "owner"
        const val EXTRA_CHOICE = "choice"
        const val KEY_REPLY_TEXT = "reply_text"
    }
}
