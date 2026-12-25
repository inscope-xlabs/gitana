package com.inscopexlabs.gitana.gitbridge.messaging

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.core.app.RemoteInput
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.inscopexlabs.gitana.gitbridge.core.messaging.AgentMessage
import com.inscopexlabs.gitana.gitbridge.core.messaging.MessageNotifier
import com.inscopexlabs.gitana.gitbridge.core.messaging.MessageService
import com.inscopexlabs.gitana.gitbridge.core.messaging.NotificationPostOutcome
import com.inscopexlabs.gitana.gitbridge.core.ports.ClockPort
import com.inscopexlabs.gitana.task.contract.messaging.IncomingMessage
import com.inscopexlabs.gitana.task.contract.messaging.MessageBatchRequest
import com.inscopexlabs.gitana.task.contract.messaging.MessageCode
import com.inscopexlabs.gitana.task.contract.messaging.MessageStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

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
        service.createBatch(
            "sess-1",
            MessageBatchRequest(
                1,
                listOf(IncomingMessage("d1", MessageCode.DECIDE, "Merge?", choices = listOf("Yes", "No"))),
            ),
        )
        val stored = service.stored("sess-1", "d1")!!
        val intent = Intent(MessageReplyReceiver.ACTION_CHOICE).apply {
            putExtra(MessageReplyReceiver.EXTRA_MESSAGE_ID, stored.internalId)
            putExtra(MessageReplyReceiver.EXTRA_ACTION_TOKEN, "tok_good")
            putExtra(MessageReplyReceiver.EXTRA_OWNER, "sess-1")
            putExtra(MessageReplyReceiver.EXTRA_CHOICE, "Yes")
        }
        MessageReplyReceiver { service }.onReceive(context, intent)
        val got = service.getByRef("sess-1", "d1") as MessageService.BatchResult.Ok
        assertEquals(MessageStatus.ANSWERED, got.reply.replies.single().status)
        assertEquals("Yes", got.reply.replies.single().answer)
    }

    @Test
    fun wrongTokenDoesNotAnswer() {
        service.createBatch(
            "sess-1",
            MessageBatchRequest(
                1,
                listOf(IncomingMessage("d1", MessageCode.DECIDE, "Merge?", choices = listOf("Yes", "No"))),
            ),
        )
        val stored = service.stored("sess-1", "d1")!!
        val intent = Intent(MessageReplyReceiver.ACTION_CHOICE).apply {
            putExtra(MessageReplyReceiver.EXTRA_MESSAGE_ID, stored.internalId)
            putExtra(MessageReplyReceiver.EXTRA_ACTION_TOKEN, "tok_wrong")
            putExtra(MessageReplyReceiver.EXTRA_OWNER, "sess-1")
            putExtra(MessageReplyReceiver.EXTRA_CHOICE, "Yes")
        }
        MessageReplyReceiver { service }.onReceive(context, intent)
        val got = service.getByRef("sess-1", "d1") as MessageService.BatchResult.Ok
        assertEquals(MessageStatus.PENDING, got.reply.replies.single().status)
    }

    @Test
    fun remoteInputReplyRecordsAnswer() {
        service.createBatch(
            "sess-1",
            MessageBatchRequest(1, listOf(IncomingMessage("q1", MessageCode.ASK, "Title?"))),
        )
        val stored = service.stored("sess-1", "q1")!!
        val intent = Intent(MessageReplyReceiver.ACTION_REPLY).apply {
            putExtra(MessageReplyReceiver.EXTRA_MESSAGE_ID, stored.internalId)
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
        val got = service.getByRef("sess-1", "q1") as MessageService.BatchResult.Ok
        assertEquals(MessageStatus.ANSWERED, got.reply.replies.single().status)
        assertEquals("Ship it", got.reply.replies.single().answer)
    }

    @Test
    fun acceptsWhenPermissionDenied() {
        val denied = MessageService(
            clock = clock,
            notifier = object : MessageNotifier {
                override fun showMessageNotification(message: AgentMessage) =
                    NotificationPostOutcome.PermissionDenied
                override fun cancelMessageNotification(messageId: String) {}
            },
        )
        val r = denied.createBatch(
            "sess-1",
            MessageBatchRequest(
                1,
                listOf(
                    IncomingMessage(
                        "n1",
                        MessageCode.NOTE,
                        "Hello",
                        severity = com.inscopexlabs.gitana.task.contract.messaging.MessageSeverity.INFO,
                    ),
                ),
            ),
        )
        assertTrue(r is MessageService.BatchResult.Ok)
    }
}
