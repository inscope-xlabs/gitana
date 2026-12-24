package com.inscopexlabs.gitana.gitbridge.core.messaging

import com.inscopexlabs.gitana.gitbridge.core.ports.ClockPort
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

    @Test
    fun noticeIsDeliveredImmediately() {
        val s = service()
        val r = s.create("sess-1", MessageKind.NOTICE, "Done", MessageSeverity.INFO)
        assertTrue(r is CreateMessageResult.Ok)
        val msg = (r as CreateMessageResult.Ok).message
        assertEquals(MessageStatus.DELIVERED, msg.status)
        assertEquals(1, posts.size)
    }

    @Test
    fun decisionRequiresTwoOrThreeChoices() {
        val s = service()
        val bad = s.create("sess-1", MessageKind.DECISION, "Merge?", choices = listOf("Yes"))
        assertTrue(bad is CreateMessageResult.Rejected)
        val ok = s.create("sess-1", MessageKind.DECISION, "Merge?", choices = listOf("Yes", "No"))
        assertTrue(ok is CreateMessageResult.Ok)
        assertEquals(MessageStatus.PENDING, (ok as CreateMessageResult.Ok).message.status)
    }

    @Test
    fun ownerIsolationReturnsNotFound() {
        val s = service()
        val created = (s.create("sess-1", MessageKind.QUESTION, "Title?") as CreateMessageResult.Ok).message
        assertTrue(s.get("sess-2", created.id) is MessageLookupResult.NotFound)
        assertTrue(s.get("sess-1", created.id) is MessageLookupResult.Ok)
    }

    @Test
    fun answerRecordsReplyAndCancelsNotification() {
        val s = service()
        val created = (s.create("sess-1", MessageKind.QUESTION, "Title?") as CreateMessageResult.Ok).message
        val answered = s.answer("sess-1", created.id, "Ship it", "tok")
        assertTrue(answered is MessageLookupResult.Ok)
        val msg = (answered as MessageLookupResult.Ok).message
        assertEquals(MessageStatus.ANSWERED, msg.status)
        assertEquals("Ship it", msg.answer)
        assertTrue(created.id in cancels)
    }

    @Test
    fun wrongTokenDoesNotAnswer() {
        val s = service()
        val created = (s.create("sess-1", MessageKind.DECISION, "OK?", choices = listOf("Yes", "No")) as CreateMessageResult.Ok).message
        val r = s.answer("sess-1", created.id, "Yes", "wrong")
        assertTrue(r is MessageLookupResult.NotFound)
    }

    @Test
    fun pendingLimitIsEnforced() {
        val s = service()
        repeat(3) { i ->
            val r = s.create("sess-1", MessageKind.QUESTION, "Q$i")
            assertTrue(r is CreateMessageResult.Ok)
        }
        val fourth = s.create("sess-1", MessageKind.QUESTION, "Q4")
        assertTrue(fourth is CreateMessageResult.Rejected)
        assertEquals("RATE_LIMITED", (fourth as CreateMessageResult.Rejected).code)
    }

    @Test
    fun expiryMarksPendingMessages() {
        val s = service()
        val created = (s.create("sess-1", MessageKind.QUESTION, "Later?") as CreateMessageResult.Ok).message
        clock.now = created.expiresAtMillis + 1
        s.expireDue()
        val got = s.get("sess-1", created.id)
        assertTrue(got is MessageLookupResult.Ok)
        assertEquals(MessageStatus.EXPIRED, (got as MessageLookupResult.Ok).message.status)
    }

    @Test
    fun endSessionRemovesMessages() {
        val s = service()
        val created = (s.create("sess-1", MessageKind.NOTICE, "Bye") as CreateMessageResult.Ok).message
        s.endSession("sess-1")
        assertNull(s.stored(created.id))
        assertTrue(created.id in cancels)
    }

    @Test
    fun textLengthIsValidated() {
        val s = service()
        val empty = s.create("sess-1", MessageKind.NOTICE, "  ")
        assertTrue(empty is CreateMessageResult.Rejected)
        val tooLong = s.create("sess-1", MessageKind.NOTICE, "x".repeat(501))
        assertTrue(tooLong is CreateMessageResult.Rejected)
    }

    @Test
    fun permissionDeniedRejectsCreate() {
        val denied = object : MessageNotifier {
            override fun showMessageNotification(message: AgentMessage) =
                NotificationPostOutcome.PermissionDenied
            override fun cancelMessageNotification(messageId: String) {}
        }
        val s = MessageService(clock, denied)
        val r = s.create("sess-1", MessageKind.NOTICE, "Hi")
        assertTrue(r is CreateMessageResult.Rejected)
        assertEquals("FORBIDDEN", (r as CreateMessageResult.Rejected).code)
    }
}
