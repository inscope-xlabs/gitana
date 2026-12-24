package com.inscopexlabs.gitana.gitbridge.core.messaging

import com.inscopexlabs.gitana.gitbridge.core.ports.ClockPort
import com.inscopexlabs.gitana.gitbridge.core.session.Session
import com.inscopexlabs.gitana.gitbridge.core.session.SessionEndListener
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * In-memory agent messaging service (Milestone 1, sections 2–3).
 *
 * - Messages live only in memory; session end removes them and cancels notifications.
 * - Only the posting session (owner) may read or answer a message.
 * - Limits: 3 pending per session, 6 creates per minute per session, 10-minute expiry.
 * - Notices become DELIVERED immediately after a successful notification post.
 * - An answer never approves a write; write approval is unchanged.
 *
 * Thread-safe: all public methods may be called from any thread.
 */
class MessageService(
    private val clock: ClockPort,
    private val notifier: MessageNotifier,
    private val idSource: () -> String = { defaultIdSource() },
    private val tokenSource: () -> String = { defaultTokenSource() },
) : SessionEndListener {

    private val messages = ConcurrentHashMap<String, AgentMessage>()
    private val pendingCountByOwner = ConcurrentHashMap<String, AtomicInteger>()
    private val createWindow = ConcurrentHashMap<String, RateWindow>()

    /**
     * Creates a message for [owner]. Validates kind/fields, rate and pending limits,
     * posts a notification, and stores the record.
     */
    fun create(
        owner: String,
        kind: MessageKind,
        text: String,
        severity: MessageSeverity? = null,
        choices: List<String> = emptyList(),
    ): CreateMessageResult {
        val validation = validate(kind, text, severity, choices)
        if (validation != null) {
            return CreateMessageResult.Rejected("VALIDATION_FAILED", validation)
        }

        val pending = pendingCountByOwner.getOrPut(owner) { AtomicInteger(0) }
        if (pending.get() >= MAX_PENDING_PER_SESSION) {
            return CreateMessageResult.Rejected(
                "RATE_LIMITED",
                "Session already has $MAX_PENDING_PER_SESSION pending messages.",
            )
        }

        val now = clock.nowMillis()
        if (!admitCreate(owner, now)) {
            return CreateMessageResult.Rejected(
                "RATE_LIMITED",
                "Session may send at most $MAX_CREATES_PER_MINUTE messages per minute.",
            )
        }

        val id = idSource()
        val token = tokenSource()
        val expiresAt = now + EXPIRY_MILLIS
        val initialStatus = if (kind == MessageKind.NOTICE) MessageStatus.DELIVERED else MessageStatus.PENDING

        val draft = AgentMessage(
            id = id,
            owner = owner,
            kind = kind,
            text = text.trim(),
            severity = if (kind == MessageKind.NOTICE) (severity ?: MessageSeverity.INFO) else null,
            choices = if (kind == MessageKind.DECISION) choices.map { it.trim() } else emptyList(),
            status = initialStatus,
            answer = null,
            createdAtMillis = now,
            expiresAtMillis = expiresAt,
            actionToken = token,
            notificationId = null,
        )

        val post = notifier.showMessageNotification(draft)
        when (post) {
            is NotificationPostOutcome.PermissionDenied ->
                return CreateMessageResult.Rejected(
                    "FORBIDDEN",
                    "Notifications are not permitted; message was not accepted.",
                )
            is NotificationPostOutcome.Failed ->
                return CreateMessageResult.Rejected(
                    "INTERNAL",
                    "Could not post notification; message was not accepted.",
                )
            is NotificationPostOutcome.Posted -> {
                val stored = draft.copy(notificationId = post.notificationId)
                messages[id] = stored
                if (stored.status == MessageStatus.PENDING) {
                    pending.incrementAndGet()
                }
                return CreateMessageResult.Ok(stored)
            }
        }
    }

    /**
     * Returns the message if [owner] is the creator and the id exists; otherwise NotFound.
     * Expired messages are marked EXPIRED on read.
     */
    fun get(owner: String, id: String): MessageLookupResult {
        val current = messages[id] ?: return MessageLookupResult.NotFound
        if (current.owner != owner) return MessageLookupResult.NotFound
        val now = clock.nowMillis()
        if (current.status == MessageStatus.PENDING && now >= current.expiresAtMillis) {
            val expired = current.copy(status = MessageStatus.EXPIRED)
            messages[id] = expired
            decrementPending(current.owner)
            notifier.cancelMessageNotification(id)
            return MessageLookupResult.Ok(expired)
        }
        return MessageLookupResult.Ok(current)
    }

    /**
     * Records an answer for a pending decision or question. [actionToken] must match.
     * Reply text is truncated to [MAX_REPLY_CHARS].
     */
    fun answer(
        owner: String,
        id: String,
        answer: String,
        actionToken: String,
    ): MessageLookupResult {
        val current = messages[id] ?: return MessageLookupResult.NotFound
        if (current.owner != owner) return MessageLookupResult.NotFound
        if (current.actionToken != actionToken) return MessageLookupResult.NotFound
        if (current.status != MessageStatus.PENDING) return MessageLookupResult.Ok(current)

        val now = clock.nowMillis()
        if (now >= current.expiresAtMillis) {
            val expired = current.copy(status = MessageStatus.EXPIRED)
            messages[id] = expired
            decrementPending(current.owner)
            notifier.cancelMessageNotification(id)
            return MessageLookupResult.Ok(expired)
        }

        if (current.kind == MessageKind.DECISION) {
            val trimmed = answer.trim()
            if (trimmed !in current.choices) {
                return MessageLookupResult.Ok(current)
            }
        }

        val clipped = answer.take(MAX_REPLY_CHARS)
        val answered = current.copy(status = MessageStatus.ANSWERED, answer = clipped)
        messages[id] = answered
        decrementPending(current.owner)
        notifier.cancelMessageNotification(id)
        return MessageLookupResult.Ok(answered)
    }

    /**
     * Marks a pending message dismissed (e.g. user cleared the notification without answering).
     */
    fun dismiss(owner: String, id: String, actionToken: String): MessageLookupResult {
        val current = messages[id] ?: return MessageLookupResult.NotFound
        if (current.owner != owner) return MessageLookupResult.NotFound
        if (current.actionToken != actionToken) return MessageLookupResult.NotFound
        if (current.status != MessageStatus.PENDING) return MessageLookupResult.Ok(current)

        val dismissed = current.copy(status = MessageStatus.DISMISSED)
        messages[id] = dismissed
        decrementPending(current.owner)
        notifier.cancelMessageNotification(id)
        return MessageLookupResult.Ok(dismissed)
    }

    /**
     * Marks all pending messages past their expiry as EXPIRED and cancels their notifications.
     * Intended to be called from the existing expiry tick.
     */
    fun expireDue() {
        val now = clock.nowMillis()
        for ((id, msg) in messages) {
            if (msg.status == MessageStatus.PENDING && now >= msg.expiresAtMillis) {
                messages[id] = msg.copy(status = MessageStatus.EXPIRED)
                decrementPending(msg.owner)
                notifier.cancelMessageNotification(id)
            }
        }
    }

    /** Session end: remove every message belonging to the ended session and cancel notifications. */
    override fun sessionEnded(session: Session) {
        val owner = session.id
        val toRemove = messages.values.filter { it.owner == owner }.map { it.id }
        for (id in toRemove) {
            messages.remove(id)?.let { notifier.cancelMessageNotification(it.id) }
        }
        pendingCountByOwner.remove(owner)
        createWindow.remove(owner)
    }

    // Also support direct end by owner string when the Session type is not required.
    fun endSession(owner: String) {
        val toRemove = messages.values.filter { it.owner == owner }.map { it.id }
        for (id in toRemove) {
            messages.remove(id)?.let { notifier.cancelMessageNotification(it.id) }
        }
        pendingCountByOwner.remove(owner)
        createWindow.remove(owner)
    }

    internal fun pendingCount(owner: String): Int =
        pendingCountByOwner[owner]?.get() ?: 0

    internal fun stored(id: String): AgentMessage? = messages[id]

    private fun validate(
        kind: MessageKind,
        text: String,
        severity: MessageSeverity?,
        choices: List<String>,
    ): String? {
        val trimmed = text.trim()
        if (trimmed.isEmpty() || trimmed.length > MAX_TEXT_CHARS) {
            return "text must be 1 to $MAX_TEXT_CHARS characters."
        }
        when (kind) {
            MessageKind.NOTICE -> {
                if (severity != null && MessageSeverity.fromWire(severity.toWire()) == null) {
                    return "severity must be info, warning or error."
                }
                if (choices.isNotEmpty()) {
                    return "notice must not include choices."
                }
            }
            MessageKind.DECISION -> {
                if (choices.size !in 2..3) {
                    return "decision must have 2 or 3 choices."
                }
                val distinct = choices.map { it.trim() }.toSet()
                if (distinct.size != choices.size) {
                    return "choices must be distinct."
                }
                for (c in choices) {
                    val t = c.trim()
                    if (t.isEmpty() || t.length > MAX_CHOICE_CHARS) {
                        return "each choice must be 1 to $MAX_CHOICE_CHARS characters."
                    }
                }
            }
            MessageKind.QUESTION -> {
                if (choices.isNotEmpty()) {
                    return "question must not include choices."
                }
            }
        }
        return null
    }

    private fun admitCreate(owner: String, now: Long): Boolean {
        val window = createWindow.getOrPut(owner) { RateWindow() }
        synchronized(window) {
            if (now - window.windowStartMillis >= 60_000L) {
                window.windowStartMillis = now
                window.count = 0
            }
            if (window.count >= MAX_CREATES_PER_MINUTE) return false
            window.count += 1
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
        const val MAX_TEXT_CHARS = 500
        const val MAX_CHOICE_CHARS = 20
        const val MAX_REPLY_CHARS = 1_000
        const val MAX_PENDING_PER_SESSION = 3
        const val MAX_CREATES_PER_MINUTE = 6
        const val EXPIRY_MILLIS = 10 * 60 * 1_000L

        private val idCounter = AtomicLong(0)
        private val secureRandom = SecureRandom()

        private fun defaultIdSource(): String {
            val n = idCounter.incrementAndGet()
            val suffix = java.lang.Long.toHexString(n)
            return "msg_$suffix"
        }

        private fun defaultTokenSource(): String {
            val bytes = ByteArray(16)
            secureRandom.nextBytes(bytes)
            return bytes.joinToString("") { "%02x".format(it) }
        }
    }
}
