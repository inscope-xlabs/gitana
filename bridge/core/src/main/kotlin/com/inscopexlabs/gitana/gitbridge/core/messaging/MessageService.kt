package com.inscopexlabs.gitana.gitbridge.core.messaging

import com.inscopexlabs.gitana.gitbridge.core.ports.ClockPort
import com.inscopexlabs.gitana.gitbridge.core.session.Session
import com.inscopexlabs.gitana.gitbridge.core.session.SessionEndListener
import com.inscopexlabs.gitana.task.contract.messaging.IncomingMessage
import com.inscopexlabs.gitana.task.contract.messaging.MessageBatchReply
import com.inscopexlabs.gitana.task.contract.messaging.MessageBatchRequest
import com.inscopexlabs.gitana.task.contract.messaging.MessageCode
import com.inscopexlabs.gitana.task.contract.messaging.MessageError
import com.inscopexlabs.gitana.task.contract.messaging.MessageFormat
import com.inscopexlabs.gitana.task.contract.messaging.MessageReply
import com.inscopexlabs.gitana.task.contract.messaging.MessageStatus
import com.inscopexlabs.gitana.task.contract.messaging.ValidationResult
import com.inscopexlabs.gitana.task.contract.messaging.MessageValidator
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * In-memory agent messaging service (plan revision 2, Milestone 1).
 *
 * Keyed by [owner] + agent [ref]. Internal notification ids stay private.
 * Batch create is all-or-nothing. Same ref + same content is idempotent.
 */
class MessageService(
    private val clock: ClockPort,
    private val notifier: MessageNotifier,
    private val idSource: () -> String = { defaultIdSource() },
    private val tokenSource: () -> String = { defaultTokenSource() },
    private val store: MessageStore = MessageStore.None,
) : SessionEndListener {

    private val messages = ConcurrentHashMap<String, StoredMessage>()
    private val pendingCountByOwner = ConcurrentHashMap<String, AtomicInteger>()
    private val createWindow = ConcurrentHashMap<String, RateWindow>()
    private val revision = MutableStateFlow(0L)

    /** Changes whenever a message is created or its status changes. */
    val changes: StateFlow<Long> = revision.asStateFlow()

    data class StoredMessage(
        val internalId: String,
        val owner: String,
        val ref: String,
        val code: MessageCode,
        val text: String,
        val severity: com.inscopexlabs.gitana.task.contract.messaging.MessageSeverity?,
        val choices: List<String>,
        val status: MessageStatus,
        val answer: String?,
        val createdAtMillis: Long,
        val expiresAtMillis: Long,
        val actionToken: String,
        val contentFingerprint: String,
        val notificationId: Int?,
        /** True when the message must survive an app restart. */
        val persistent: Boolean = false,
    )

    sealed class BatchResult {
        data class Ok(val reply: MessageBatchReply) : BatchResult()
        data class Rejected(val error: MessageError, val httpStatus: Int) : BatchResult()
    }

    init {
        val now = clock.nowMillis()
        for (m in store.load()) {
            // Finished messages are kept for a day after expiry so the answer can still be copied.
            if (now - m.expiresAtMillis > KEEP_AFTER_EXPIRY_MILLIS) continue
            messages[key(m.owner, m.ref)] = m
            if (m.status == MessageStatus.PENDING) {
                pendingCountByOwner.getOrPut(m.owner) { AtomicInteger(0) }.incrementAndGet()
            }
        }
    }

    /**
     * Creates or reuses messages for [owner] from a validated [request].
     * All-or-nothing for limits and notification permission.
     */
    @Synchronized
    fun createBatch(
        owner: String,
        request: MessageBatchRequest,
        persistent: Boolean = false,
        lifetimeMillis: Long = MessageFormat.EXPIRY_MILLIS,
    ): BatchResult {
        val validated = MessageValidator.validate(request)
        if (validated is ValidationResult.Fail) {
            return BatchResult.Rejected(validated.error, 400)
        }

        // Idempotency / conflict check first
        for (m in request.messages) {
            val key = key(owner, m.ref)
            val existing = messages[key]
            if (existing != null) {
                val fp = fingerprint(m)
                if (existing.contentFingerprint != fp) {
                    return BatchResult.Rejected(
                        MessageError(
                            "VALIDATION_FAILED",
                            "ref is already used with different content.",
                            m.ref,
                        ),
                        400,
                    )
                }
            }
        }

        // Count how many are new pending (not notes already delivered, not existing)
        val newOnes = request.messages.filter { messages[key(owner, it.ref)] == null }
        val newPending = newOnes.count { it.code != MessageCode.NOTE }
        val pending = pendingCountByOwner.getOrPut(owner) { AtomicInteger(0) }
        if (pending.get() + newPending > MessageFormat.MAX_PENDING) {
            return BatchResult.Rejected(
                MessageError(
                    "RATE_LIMITED",
                    "Sender may have at most ${MessageFormat.MAX_PENDING} pending messages.",
                ),
                429,
            )
        }

        val now = clock.nowMillis()
        if (newOnes.isNotEmpty() && !admitCreates(owner, now, newOnes.size)) {
            return BatchResult.Rejected(
                MessageError(
                    "RATE_LIMITED",
                    "Sender may send at most ${MessageFormat.MAX_PER_MINUTE} messages per minute.",
                ),
                429,
            )
        }

        // Build stored records; post notifications for new ones only
        val created = ArrayList<StoredMessage>()
        for (m in newOnes) {
            val internalId = idSource()
            val token = tokenSource()
            val status = if (m.code == MessageCode.NOTE) MessageStatus.DELIVERED else MessageStatus.PENDING
            val draft = StoredMessage(
                internalId = internalId,
                owner = owner,
                ref = m.ref,
                code = m.code,
                text = m.text.trim(),
                severity = m.severity,
                choices = m.choices,
                status = status,
                answer = null,
                createdAtMillis = now,
                expiresAtMillis = now + lifetimeMillis,
                persistent = persistent,
                actionToken = token,
                contentFingerprint = fingerprint(m),
                notificationId = null,
            )
            val agentMsg = toAgentMessage(draft)
            val post = notifier.showMessageNotification(agentMsg)
            when (post) {
                is NotificationPostOutcome.PermissionDenied,
                is NotificationPostOutcome.Failed,
                -> {
                    // Plan rev2: do not refuse when notifications are not permitted —
                    // still accept the message (notification is best-effort).
                    // Keep stored without notificationId.
                }
                is NotificationPostOutcome.Posted -> {
                    created.add(draft.copy(notificationId = post.notificationId))
                    continue
                }
            }
            created.add(draft)
        }

        for (stored in created) {
            messages[key(owner, stored.ref)] = stored
            if (stored.status == MessageStatus.PENDING) {
                pending.incrementAndGet()
            }
        }

        if (created.isNotEmpty()) changed()

        val replies = request.messages.map { m ->
            val stored = messages[key(owner, m.ref)]!!
            toReply(stored)
        }
        return BatchResult.Ok(MessageBatchReply(replies = replies))
    }

    fun getByRef(owner: String, ref: String): BatchResult {
        val stored = messages[key(owner, ref)]
            ?: return BatchResult.Rejected(
                MessageError("NOT_FOUND", "Unknown ref."),
                404,
            )
        val now = clock.nowMillis()
        val current = expireIfNeeded(stored, now)
        return BatchResult.Ok(MessageBatchReply(replies = listOf(toReply(current))))
    }

    @Synchronized
    fun answer(
        owner: String,
        internalId: String,
        answer: String,
        actionToken: String,
    ): Boolean {
        val stored = messages.values.find {
            it.internalId == internalId && it.owner == owner
        } ?: return false
        if (stored.actionToken != actionToken) return false
        if (stored.status != MessageStatus.PENDING) return true

        val now = clock.nowMillis()
        if (now >= stored.expiresAtMillis) {
            expireIfNeeded(stored, now)
            return true
        }
        if (stored.code == MessageCode.DECIDE) {
            val trimmed = answer.trim()
            if (trimmed !in stored.choices) return false
        }
        val clipped = answer.take(MessageFormat.MAX_REPLY)
        val answered = stored.copy(status = MessageStatus.ANSWERED, answer = clipped)
        messages[key(owner, stored.ref)] = answered
        decrementPending(owner)
        notifier.cancelMessageNotification(stored.internalId)
        changed()
        return true
    }

    /** The messages of [owner], oldest first. */
    @Synchronized
    fun messagesFor(owner: String): List<StoredMessage> {
        expireDue()
        return messages.values.filter { it.owner == owner }
            .sortedWith(compareBy({ it.createdAtMillis }, { it.ref }))
    }

    /** An answer the operator typed inside the app. */
    @Synchronized
    fun answerByRef(owner: String, ref: String, answer: String): Boolean {
        val stored = messages[key(owner, ref)] ?: return false
        return answer(owner, stored.internalId, answer, stored.actionToken)
    }

    @Synchronized
    fun dismissByRef(owner: String, ref: String) {
        val stored = messages[key(owner, ref)] ?: return
        if (stored.status != MessageStatus.PENDING) return
        messages[key(owner, ref)] = stored.copy(status = MessageStatus.DISMISSED)
        decrementPending(owner)
        notifier.cancelMessageNotification(stored.internalId)
        changed()
    }

    @Synchronized
    fun expireDue() {
        val now = clock.nowMillis()
        for ((_, msg) in messages) {
            if (msg.status == MessageStatus.PENDING && now >= msg.expiresAtMillis) {
                expireIfNeeded(msg, now)
            }
        }
    }

    override fun sessionEnded(session: Session) {
        endOwner(session.id)
    }

    @Synchronized
    fun endOwner(owner: String) {
        val toRemove = messages.values.filter { it.owner == owner }
        for (m in toRemove) {
            messages.remove(key(owner, m.ref))
            notifier.cancelMessageNotification(m.internalId)
        }
        pendingCountByOwner.remove(owner)
        createWindow.remove(owner)
        if (toRemove.isNotEmpty()) changed()
    }

    private fun changed() {
        store.save(messages.values.filter { it.persistent })
        revision.value += 1
    }

    /** The stored record, for the app module (the public reply object omits internal fields). */
    fun stored(owner: String, ref: String): StoredMessage? = messages[key(owner, ref)]

    internal fun pendingCount(owner: String): Int = pendingCountByOwner[owner]?.get() ?: 0

    private fun expireIfNeeded(stored: StoredMessage, now: Long): StoredMessage {
        if (stored.status == MessageStatus.PENDING && now >= stored.expiresAtMillis) {
            val expired = stored.copy(status = MessageStatus.EXPIRED)
            messages[key(stored.owner, stored.ref)] = expired
            decrementPending(stored.owner)
            notifier.cancelMessageNotification(stored.internalId)
            changed()
            return expired
        }
        return stored
    }

    private fun toReply(m: StoredMessage) = MessageReply(
        ref = m.ref,
        status = m.status,
        answer = m.answer,
    )

    private fun toAgentMessage(m: StoredMessage) = AgentMessage(
        id = m.internalId,
        owner = m.owner,
        kind = when (m.code) {
            MessageCode.NOTE -> MessageKind.NOTICE
            MessageCode.ASK -> MessageKind.QUESTION
            MessageCode.DECIDE -> MessageKind.DECISION
        },
        text = m.text,
        severity = m.severity?.let {
            when (it) {
                com.inscopexlabs.gitana.task.contract.messaging.MessageSeverity.INFO ->
                    MessageSeverity.INFO
                com.inscopexlabs.gitana.task.contract.messaging.MessageSeverity.WARNING ->
                    MessageSeverity.WARNING
                com.inscopexlabs.gitana.task.contract.messaging.MessageSeverity.ERROR ->
                    MessageSeverity.ERROR
            }
        },
        choices = m.choices,
        status = when (m.status) {
            MessageStatus.PENDING -> com.inscopexlabs.gitana.gitbridge.core.messaging.MessageStatus.PENDING
            MessageStatus.ANSWERED -> com.inscopexlabs.gitana.gitbridge.core.messaging.MessageStatus.ANSWERED
            MessageStatus.DISMISSED -> com.inscopexlabs.gitana.gitbridge.core.messaging.MessageStatus.DISMISSED
            MessageStatus.EXPIRED -> com.inscopexlabs.gitana.gitbridge.core.messaging.MessageStatus.EXPIRED
            MessageStatus.DELIVERED -> com.inscopexlabs.gitana.gitbridge.core.messaging.MessageStatus.DELIVERED
        },
        answer = m.answer,
        createdAtMillis = m.createdAtMillis,
        expiresAtMillis = m.expiresAtMillis,
        actionToken = m.actionToken,
        notificationId = m.notificationId,
    )

    private fun fingerprint(m: IncomingMessage): String =
        listOf(
            m.code.toWire(),
            m.text.trim(),
            m.severity?.toWire().orEmpty(),
            m.choices.joinToString("|"),
        ).joinToString("\u0000")

    private fun key(owner: String, ref: String) = "$owner\u0000$ref"

    private fun admitCreates(owner: String, now: Long, count: Int): Boolean {
        val window = createWindow.getOrPut(owner) { RateWindow() }
        synchronized(window) {
            if (now - window.windowStartMillis >= 60_000L) {
                window.windowStartMillis = now
                window.count = 0
            }
            if (window.count + count > MessageFormat.MAX_PER_MINUTE) return false
            window.count += count
            return true
        }
    }

    private fun decrementPending(owner: String) {
        pendingCountByOwner[owner]?.let { counter ->
            var v: Int
            do {
                v = counter.get()
                if (v <= 0) return
            } while (!counter.compareAndSet(v, v - 1))
        }
    }

    private class RateWindow {
        var windowStartMillis: Long = 0L
        var count: Int = 0
    }

    companion object {
        private const val KEEP_AFTER_EXPIRY_MILLIS = 24L * 60 * 60 * 1000
        private val secureRandom = SecureRandom()

        // Random, so an id never repeats one that was restored from the store.
        private fun defaultIdSource(): String {
            val bytes = ByteArray(8)
            secureRandom.nextBytes(bytes)
            return "msg_" + bytes.joinToString("") { "%02x".format(it) }
        }

        private fun defaultTokenSource(): String {
            val bytes = ByteArray(16)
            secureRandom.nextBytes(bytes)
            return bytes.joinToString("") { "%02x".format(it) }
        }
    }
}
