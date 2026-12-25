package com.inscopexlabs.gitana.gitbridge.core.messaging

import com.inscopexlabs.gitana.gitbridge.core.ports.ClockPort
import com.inscopexlabs.gitana.task.contract.messaging.IncomingMessage
import com.inscopexlabs.gitana.task.contract.messaging.MessageBatchRequest
import com.inscopexlabs.gitana.task.contract.messaging.MessageCode
import com.inscopexlabs.gitana.task.contract.messaging.MessageFormat
import com.inscopexlabs.gitana.task.contract.messaging.MessageSeverity
import com.inscopexlabs.gitana.task.contract.messaging.MessageStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MessageServiceTest {

    private val clock = object : ClockPort {
        var now = 1_000_000L
        override fun nowMillis(): Long = now
    }

    private val posts = mutableListOf<AgentMessage>()
    private val cancels = mutableListOf<String>()
    private val notifier = object : MessageNotifier {
        override fun showMessageNotification(message: AgentMessage): NotificationPostOutcome {
            posts.add(message)
            return NotificationPostOutcome.Posted(42)
        }
        override fun cancelMessageNotification(messageId: String) {
            cancels.add(messageId)
        }
    }

    private fun service() = MessageService(clock, notifier, idSource = { "msg_test" }, tokenSource = { "tok" })

    private fun note(ref: String = "n1") = IncomingMessage(ref, MessageCode.NOTE, "Done", MessageSeverity.INFO)
    private fun ask(ref: String = "q1") = IncomingMessage(ref, MessageCode.ASK, "Title?")
    private fun decide(ref: String = "d1") =
        IncomingMessage(ref, MessageCode.DECIDE, "Go?", choices = listOf("Yes", "No"))

    @Test
    fun noteIsDelivered() {
        val s = service()
        val r = s.createBatch("o1", MessageBatchRequest(1, listOf(note())))
        assertTrue(r is MessageService.BatchResult.Ok)
        val reply = (r as MessageService.BatchResult.Ok).reply.replies.single()
        assertEquals("n1", reply.ref)
        assertEquals(MessageStatus.DELIVERED, reply.status)
    }

    @Test
    fun askIsPendingUntilAnswered() {
        val s = service()
        val r = s.createBatch("o1", MessageBatchRequest(1, listOf(ask()))) as MessageService.BatchResult.Ok
        assertEquals(MessageStatus.PENDING, r.reply.replies.single().status)
        val stored = s.stored("o1", "q1")!!
        assertTrue(s.answer("o1", stored.internalId, "Ship it", "tok"))
        val got = s.getByRef("o1", "q1") as MessageService.BatchResult.Ok
        assertEquals(MessageStatus.ANSWERED, got.reply.replies.single().status)
        assertEquals("Ship it", got.reply.replies.single().answer)
    }

    @Test
    fun ownerIsolation() {
        val s = service()
        s.createBatch("o1", MessageBatchRequest(1, listOf(ask())))
        val other = s.getByRef("o2", "q1")
        assertTrue(other is MessageService.BatchResult.Rejected)
        assertEquals("NOT_FOUND", (other as MessageService.BatchResult.Rejected).error.code)
    }

    @Test
    fun sameRefSameContentIsIdempotent() {
        val s = service()
        val batch = MessageBatchRequest(1, listOf(ask("q1")))
        s.createBatch("o1", batch)
        posts.clear()
        val second = s.createBatch("o1", batch) as MessageService.BatchResult.Ok
        assertEquals(MessageStatus.PENDING, second.reply.replies.single().status)
        assertTrue(posts.isEmpty())
    }

    @Test
    fun sameRefDifferentContentRejected() {
        val s = service()
        s.createBatch("o1", MessageBatchRequest(1, listOf(ask("q1"))))
        val r = s.createBatch(
            "o1",
            MessageBatchRequest(1, listOf(IncomingMessage("q1", MessageCode.ASK, "Other?"))),
        )
        assertTrue(r is MessageService.BatchResult.Rejected)
    }

    @Test
    fun pendingLimit() {
        val s = service()
        s.createBatch(
            "o1",
            MessageBatchRequest(
                1,
                listOf(ask("a"), ask("b"), ask("c")),
            ),
        )
        val fourth = s.createBatch("o1", MessageBatchRequest(1, listOf(ask("d"))))
        assertTrue(fourth is MessageService.BatchResult.Rejected)
        assertEquals("RATE_LIMITED", (fourth as MessageService.BatchResult.Rejected).error.code)
    }

    @Test
    fun expiry() {
        val s = service()
        s.createBatch("o1", MessageBatchRequest(1, listOf(ask())))
        clock.now = 1_000_000L + MessageFormat.EXPIRY_MILLIS + 1
        s.expireDue()
        val got = s.getByRef("o1", "q1") as MessageService.BatchResult.Ok
        assertEquals(MessageStatus.EXPIRED, got.reply.replies.single().status)
    }

    @Test
    fun endOwnerClears() {
        val s = service()
        s.createBatch("o1", MessageBatchRequest(1, listOf(note())))
        s.endOwner("o1")
        assertNull(s.stored("o1", "n1"))
    }

    @Test
    fun acceptsWhenNotificationsDenied() {
        val denied = MessageService(
            clock,
            object : MessageNotifier {
                override fun showMessageNotification(message: AgentMessage) =
                    NotificationPostOutcome.PermissionDenied
                override fun cancelMessageNotification(messageId: String) {}
            },
        )
        val r = denied.createBatch("o1", MessageBatchRequest(1, listOf(note())))
        assertTrue(r is MessageService.BatchResult.Ok)
    }

    @Test
    fun persistentMessagesSurviveARestartAndCanBeAnswered() {
        var saved = emptyList<MessageService.StoredMessage>()
        val store = object : MessageStore {
            override fun load() = saved
            override fun save(messages: List<MessageService.StoredMessage>) {
                saved = messages
            }
        }
        val clock = object : ClockPort {
            override fun nowMillis() = 1_000L
        }
        val notifier = object : MessageNotifier {
            override fun showMessageNotification(message: AgentMessage) =
                NotificationPostOutcome.PermissionDenied
            override fun cancelMessageNotification(messageId: String) = Unit
        }
        val request = MessageBatchRequest(1, listOf(IncomingMessage("q1", MessageCode.ASK, "Title?")))
        MessageService(clock, notifier, store = store)
            .createBatch("task:t1", request, persistent = true, lifetimeMillis = 60_000L)

        val restarted = MessageService(clock, notifier, store = store)
        assertTrue(restarted.answerByRef("task:t1", "q1", "Messaging"))
        assertEquals("Messaging", restarted.messagesFor("task:t1").single().answer)
        assertEquals("Messaging", saved.single().answer)
    }
}
