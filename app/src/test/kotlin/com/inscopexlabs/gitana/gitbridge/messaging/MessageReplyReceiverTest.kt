package com.inscopexlabs.gitana.gitbridge.messaging

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.core.app.RemoteInput
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.inscopexlabs.gitana.gitbridge.core.messaging.AgentMessage
import com.inscopexlabs.gitana.gitbridge.core.messaging.CreateMessageResult
import com.inscopexlabs.gitana.gitbridge.core.messaging.MessageKind
import com.inscopexlabs.gitana.gitbridge.core.messaging.MessageLookupResult
import com.inscopexlabs.gitana.gitbridge.core.messaging.MessageNotifier
import com.inscopexlabs.gitana.gitbridge.core.messaging.MessageService
import com.inscopexlabs.gitana.gitbridge.core.messaging.MessageStatus
import com.inscopexlabs.gitana.gitbridge.core.messaging.NotificationPostOutcome
import com.inscopexlabs.gitana.gitbridge.core.ports.ClockPort
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * Robolectric: notification reply actions, wrong token, and permission denial (Milestone 1).
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class MessageReplyReceiverTest {

    private lateinit var context: Context
    private lateinit var service: MessageService
    private val clock = object : ClockPort {
        override fun nowMillis(): Long = 1_700_000_000_000L
    }

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        service = MessageService(
            clock = clock,
            notifier = object : MessageNotifier {
                override fun showMessageNotification(message: AgentMessage) =
                    NotificationPostOutcome.Posted(99)
                override fun cancelMessageNotification(messageId: String) {}
            },
            idSource = { "msg_robo" },
            tokenSource = { "tok_good" },
        )
    }

    @Test
    fun choiceActionRecordsAnswerWhenTokenMatches() {
        val created = (service.create(
            owner = "sess-1",
            kind = MessageKind.DECISION,
            text = "Merge?",
            choices = listOf("Yes", "No"),
        ) as CreateMessageResult.Ok).message

        val intent = Intent(MessageReplyReceiver.ACTION_CHOICE).apply {
            putExtra(MessageReplyReceiver.EXTRA_MESSAGE_ID, created.id)
            putExtra(MessageReplyReceiver.EXTRA_ACTION_TOKEN, "tok_good")
            putExtra(MessageReplyReceiver.EXTRA_OWNER, "sess-1")
            putExtra(MessageReplyReceiver.EXTRA_CHOICE, "Yes")
        }
        MessageReplyReceiver { service }.onReceive(context, intent)

        val got = service.get("sess-1", created.id) as MessageLookupResult.Ok
        assertEquals(MessageStatus.ANSWERED, got.message.status)
        assertEquals("Yes", got.message.answer)
    }

    @Test
    fun wrongTokenDoesNotAnswer() {
        val created = (service.create(
            owner = "sess-1",
            kind = MessageKind.DECISION,
            text = "Merge?",
            choices = listOf("Yes", "No"),
        ) as CreateMessageResult.Ok).message

        val intent = Intent(MessageReplyReceiver.ACTION_CHOICE).apply {
            putExtra(MessageReplyReceiver.EXTRA_MESSAGE_ID, created.id)
            putExtra(MessageReplyReceiver.EXTRA_ACTION_TOKEN, "tok_wrong")
            putExtra(MessageReplyReceiver.EXTRA_OWNER, "sess-1")
            putExtra(MessageReplyReceiver.EXTRA_CHOICE, "Yes")
        }
        MessageReplyReceiver { service }.onReceive(context, intent)

        val got = service.get("sess-1", created.id) as MessageLookupResult.Ok
        assertEquals(MessageStatus.PENDING, got.message.status)
    }

    @Test
    fun remoteInputReplyRecordsAnswer() {
        val created = (service.create(
            owner = "sess-1",
            kind = MessageKind.QUESTION,
            text = "Title?",
        ) as CreateMessageResult.Ok).message

        val intent = Intent(MessageReplyReceiver.ACTION_REPLY).apply {
            putExtra(MessageReplyReceiver.EXTRA_MESSAGE_ID, created.id)
            putExtra(MessageReplyReceiver.EXTRA_ACTION_TOKEN, "tok_good")
            putExtra(MessageReplyReceiver.EXTRA_OWNER, "sess-1")
        }
        val results = Bundle().apply {
            putCharSequence(MessageReplyReceiver.KEY_REPLY_TEXT, "Ship it")
        }
        RemoteInput.addResultsToIntent(
            arrayOf(RemoteInput.Builder(MessageReplyReceiver.KEY_REPLY_TEXT).build()),
            intent,
            results,
        )
        MessageReplyReceiver { service }.onReceive(context, intent)

        val got = service.get("sess-1", created.id) as MessageLookupResult.Ok
        assertEquals(MessageStatus.ANSWERED, got.message.status)
        assertEquals("Ship it", got.message.answer)
    }

    @Test
    fun permissionDeniedRejectsCreate() {
        val denied = MessageService(
            clock = clock,
            notifier = object : MessageNotifier {
                override fun showMessageNotification(message: AgentMessage) =
                    NotificationPostOutcome.PermissionDenied
                override fun cancelMessageNotification(messageId: String) {}
            },
        )
        val result = denied.create("sess-1", MessageKind.NOTICE, "Hello")
        assertTrue(result is CreateMessageResult.Rejected)
        assertEquals("FORBIDDEN", (result as CreateMessageResult.Rejected).code)
    }
}
