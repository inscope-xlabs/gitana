// bridge/core/src/main/kotlin/com/inscopexlabs/gitana/gitbridge/core/session/CapabilityRegistry.kt
package com.inscopexlabs.gitana.gitbridge.core.session

import com.inscopexlabs.gitana.gitbridge.core.ports.ClockPort
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap

/**
 * Lifecycle state of a issued capability (XGN-29).
 */
enum class CapabilityState {
    /** Issued and not yet used. */
    ISSUED,

    /** Consumed by an accepted or refused command; may still serve exact retries. */
    CONSUMED,

    /** Lifetime elapsed. */
    EXPIRED,

    /** Explicitly revoked with the session. */
    REVOKED,
}

/**
 * One capability binding held only on the phone (XGN-29 §3).
 *
 * The value is opaque; the binding is not recoverable from it.
 */
data class CapabilityEntry(
    val value: String,
    val sessionId: String,
    val grantDigest: String,
    val node: String,
    val expectedNextSeq: Int,
    val permittedCommands: Set<String>,
    val issuedAtMillis: Long,
    val expiresAtMillis: Long,
    val bindingDigest: String,
    var state: CapabilityState = CapabilityState.ISSUED,
    /** Wall time when the capability was first consumed; used for the 90s window. */
    var consumedAtMillis: Long? = null,
    /** Exact request fingerprint (method+path+query) that first consumed it. */
    var requestFingerprint: String? = null,
    /** Cached reply body for exact byte-identical retries inside the window. */
    var cachedReply: ByteArray? = null,
    var cachedStatus: Int? = null,
)

/**
 * Why a capability presentation was refused or treated as reuse.
 */
enum class CapabilityDecisionKind {
    /** Fresh capability, binding matches, not expired. */
    ACCEPT,

    /** Exact byte-identical retry inside the 90-second window; return cached reply. */
    EXACT_RETRY,

    /** Bare current link (no cmd); does not consume the capability. */
    BARE_READ,

    /** Format invalid. */
    VALIDATION_FAILED,

    /** Unknown or wrong-session capability. */
    LINK_UNKNOWN,

    /** Lifetime elapsed. */
    LINK_EXPIRED,

    /** Already consumed and not an exact retry inside the window. */
    LINK_CONSUMED,

    /** Binding mismatch (seq, node, command, digest). */
    BINDING_MISMATCH,

    /** Reuse outside the window or non-identical request → suspend session. */
    LINK_REUSE,
}

/**
 * Outcome of presenting a capability to the registry.
 */
sealed class CapabilityDecision {
    data class Accept(
        val entry: CapabilityEntry,
        val kind: CapabilityDecisionKind = CapabilityDecisionKind.ACCEPT,
    ) : CapabilityDecision()

    /**
     * Return the cached reply without re-executing the command.
     * The reply is held on the phone, never on the relay (E8).
     */
    data class ExactRetry(
        val status: Int,
        val body: ByteArray,
        val entry: CapabilityEntry,
    ) : CapabilityDecision()

    /** Bare open of the current link; capability stays ISSUED. */
    data class BareRead(val entry: CapabilityEntry) : CapabilityDecision()

    data class Refuse(
        val kind: CapabilityDecisionKind,
        val reason: String,
        /** When true the session must be suspended and the operator alerted. */
        val suspendSession: Boolean = false,
    ) : CapabilityDecision()
}

/**
 * Phone-side registry of single-use rolling navigation capabilities (E8, XGN-29).
 *
 * Rules:
 * - Format: `cap_` + 22 base64url characters (128-bit entropy).
 * - Lifetime: 10 minutes from issue.
 * - Single-use: first presentation consumes the capability.
 * - Exact byte-identical retry within 90 seconds returns the reply cached on
 *   the phone (never on the relay).
 * - Any other reuse suspends the session and alerts the operator.
 * - Opening the bare current link (no `cmd`) consumes nothing.
 *
 * Standard 1 – Stage 1: issue a capability; accept a fresh presentation;
 *                       serve an exact retry from the phone cache.
 * Standard 1 – Stage 2: binding tuple (session, grant, node, seq, commands)
 *                       is stored and checked; clock and TTLs are injected.
 * Standard 1 – Stage 3: expired, unknown, non-identical reuse, and binding
 *                       mismatches all fail closed; reuse suspends the session.
 *
 * The registry is process-local (RTB-07). A restart ends every capability.
 */
class CapabilityRegistry(
    private val clock: ClockPort,
    private val lifetimeMillis: Long = DEFAULT_LIFETIME_MILLIS,
    private val idempotencyWindowMillis: Long = DEFAULT_IDEMPOTENCY_WINDOW_MILLIS,
    private val random: SecureRandom = SecureRandom(),
) {

    private val byValue = ConcurrentHashMap<String, CapabilityEntry>()
    /** Current (latest issued, still usable) capability per session for bare-link checks. */
    private val currentBySession = ConcurrentHashMap<String, String>()

    /**
     * Issues a new rolling capability for [sessionId] and returns its value.
     * The previous current capability for the session, if any, remains valid
     * until it expires or is consumed; the new one becomes the "current" link.
     */
    fun issue(
        sessionId: String,
        grantDigest: String,
        node: String,
        expectedNextSeq: Int,
        permittedCommands: Set<String>,
    ): String {
        val now = clock.nowMillis()
        val value = newCapabilityValue()
        val expires = now + lifetimeMillis
        val bindingDigest = bindingDigest(
            sessionId, grantDigest, node, expectedNextSeq, permittedCommands, now, expires,
        )
        val entry = CapabilityEntry(
            value = value,
            sessionId = sessionId,
            grantDigest = grantDigest,
            node = node,
            expectedNextSeq = expectedNextSeq,
            permittedCommands = permittedCommands.toSet(),
            issuedAtMillis = now,
            expiresAtMillis = expires,
            bindingDigest = bindingDigest,
        )
        byValue[value] = entry
        currentBySession[sessionId] = value
        return value
    }

    /**
     * Validates a presented capability and decides accept / exact-retry / bare-read / refuse.
     *
     * @param capabilityValue The `t` query parameter value.
     * @param sessionId The session the request resolved to.
     * @param command The `cmd` parameter, or null for a bare open.
     * @param seq The presented `seq`, or null.
     * @param node The current surface node of the session.
     * @param requestFingerprint Canonical fingerprint of the full request
     *   (method + path + sorted query). Used for exact-retry matching.
     */
    fun present(
        capabilityValue: String,
        sessionId: String,
        command: String?,
        seq: Int?,
        node: String,
        requestFingerprint: String,
    ): CapabilityDecision {
        if (!isWellFormed(capabilityValue)) {
            return CapabilityDecision.Refuse(
                CapabilityDecisionKind.VALIDATION_FAILED,
                "Capability value does not match cap_ + 22 base64url.",
            )
        }
        val entry = byValue[capabilityValue]
            ?: return CapabilityDecision.Refuse(
                CapabilityDecisionKind.LINK_UNKNOWN,
                "Unknown capability.",
            )
        if (entry.sessionId != sessionId) {
            return CapabilityDecision.Refuse(
                CapabilityDecisionKind.LINK_UNKNOWN,
                "Capability does not belong to this session.",
            )
        }

        val now = clock.nowMillis()
        if (entry.state == CapabilityState.REVOKED) {
            return CapabilityDecision.Refuse(
                CapabilityDecisionKind.LINK_UNKNOWN,
                "Capability has been revoked.",
            )
        }
        if (entry.state == CapabilityState.EXPIRED || now > entry.expiresAtMillis) {
            entry.state = CapabilityState.EXPIRED
            return CapabilityDecision.Refuse(
                CapabilityDecisionKind.LINK_EXPIRED,
                "Capability has expired.",
            )
        }

        // Bare current link: no cmd → does not consume (E8, XGN-DEC-017).
        if (command.isNullOrBlank()) {
            if (currentBySession[sessionId] == capabilityValue || entry.state == CapabilityState.ISSUED) {
                return CapabilityDecision.BareRead(entry)
            }
            // Stale bare open of an already-consumed non-current link.
            return CapabilityDecision.Refuse(
                CapabilityDecisionKind.LINK_CONSUMED,
                "Capability already consumed.",
            )
        }

        // Exact retry path: already consumed, same fingerprint, inside window.
        if (entry.state == CapabilityState.CONSUMED) {
            val consumedAt = entry.consumedAtMillis
            val cached = entry.cachedReply
            val status = entry.cachedStatus
            if (consumedAt != null && cached != null && status != null &&
                entry.requestFingerprint == requestFingerprint &&
                now - consumedAt <= idempotencyWindowMillis
            ) {
                return CapabilityDecision.ExactRetry(status, cached.copyOf(), entry)
            }
            // Any other reuse → suspend and alert (E8).
            return CapabilityDecision.Refuse(
                CapabilityDecisionKind.LINK_REUSE,
                "Capability reuse outside the idempotency window or with a different request.",
                suspendSession = true,
            )
        }

        if (entry.state != CapabilityState.ISSUED) {
            return CapabilityDecision.Refuse(
                CapabilityDecisionKind.LINK_CONSUMED,
                "Capability is not available.",
            )
        }

        // Binding checks for a fresh presentation.
        if (command !in entry.permittedCommands) {
            return CapabilityDecision.Refuse(
                CapabilityDecisionKind.BINDING_MISMATCH,
                "Command is not permitted by this capability.",
            )
        }
        if (command != "status" && seq != null && seq != entry.expectedNextSeq) {
            return CapabilityDecision.Refuse(
                CapabilityDecisionKind.BINDING_MISMATCH,
                "seq does not match the capability binding.",
            )
        }
        if (node != entry.node && command != "status") {
            // status is allowed across nodes; other commands must match.
            return CapabilityDecision.Refuse(
                CapabilityDecisionKind.BINDING_MISMATCH,
                "Surface node does not match the capability binding.",
            )
        }

        return CapabilityDecision.Accept(entry)
    }

    /**
     * Marks [value] as consumed and stores the reply for exact retries.
     * Called only after the command has been handled (accept or refuse).
     */
    fun consume(value: String, requestFingerprint: String, status: Int, replyBody: ByteArray) {
        val entry = byValue[value] ?: return
        if (entry.state != CapabilityState.ISSUED) return
        entry.state = CapabilityState.CONSUMED
        entry.consumedAtMillis = clock.nowMillis()
        entry.requestFingerprint = requestFingerprint
        entry.cachedReply = replyBody.copyOf()
        entry.cachedStatus = status
    }

    /** Revokes every capability for [sessionId] (operator-plane). */
    fun revokeSession(sessionId: String) {
        byValue.values.filter { it.sessionId == sessionId }.forEach {
            it.state = CapabilityState.REVOKED
            it.cachedReply = null
        }
        currentBySession.remove(sessionId)
    }

    /** Current (latest) capability value for the session, if any. */
    /**
     * Takes a link into the registry that was issued outside it: the first link of a relay session,
     * which is registered with the relay when the session is created. The caller must already have
     * matched [value] to [sessionId]'s stored credential. Returns null if the value is malformed or
     * already known, so a consumed or revoked link can never be taken in again.
     */
    fun adopt(
        value: String,
        sessionId: String,
        grantDigest: String,
        node: String,
        expectedNextSeq: Int,
        permittedCommands: Set<String>,
        expiresAtMillis: Long,
    ): CapabilityEntry? {
        if (!isWellFormed(value)) return null
        val now = clock.nowMillis()
        val entry = CapabilityEntry(
            value = value,
            sessionId = sessionId,
            grantDigest = grantDigest,
            node = node,
            expectedNextSeq = expectedNextSeq,
            permittedCommands = permittedCommands.toSet(),
            issuedAtMillis = now,
            expiresAtMillis = expiresAtMillis,
            bindingDigest = bindingDigest(
                sessionId, grantDigest, node, expectedNextSeq, permittedCommands, now, expiresAtMillis,
            ),
        )
        if (byValue.putIfAbsent(value, entry) != null) return null
        currentBySession[sessionId] = value
        return entry
    }

    /**
     * Updates what an unconsumed, current link permits, after a read showed a newer panel on it.
     * The link's value and expiry do not change.
     */
    fun rebind(value: String, node: String, expectedNextSeq: Int, permittedCommands: Set<String>): CapabilityEntry? {
        val held = byValue[value] ?: return null
        if (held.state != CapabilityState.ISSUED || currentBySession[held.sessionId] != value) return null
        val entry = held.copy(
            node = node,
            expectedNextSeq = expectedNextSeq,
            permittedCommands = permittedCommands.toSet(),
            bindingDigest = bindingDigest(
                held.sessionId, held.grantDigest, node, expectedNextSeq, permittedCommands,
                held.issuedAtMillis, held.expiresAtMillis,
            ),
        )
        byValue[value] = entry
        return entry
    }

    /** Discards a link that was issued but could not be handed out, and makes [previous] current again. */
    fun withdraw(value: String, previous: String) {
        val held = byValue.remove(value) ?: return
        currentBySession.replace(held.sessionId, value, previous)
    }

    fun currentCapability(sessionId: String): String? = currentBySession[sessionId]

    fun lookup(value: String): CapabilityEntry? = byValue[value]

    private fun newCapabilityValue(): String {
        val bytes = ByteArray(16) // 128 bits
        random.nextBytes(bytes)
        val suffix = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
        // 16 bytes → 22 base64url chars without padding.
        check(suffix.length == 22) { "Expected 22 base64url chars, got ${suffix.length}" }
        return "cap_$suffix"
    }

    private fun isWellFormed(value: String): Boolean {
        if (!value.startsWith("cap_") || value.length != 26) return false
        val suffix = value.substring(4)
        return suffix.all { it in BASE64URL }
    }

    private fun bindingDigest(
        sessionId: String,
        grantDigest: String,
        node: String,
        expectedNextSeq: Int,
        permittedCommands: Set<String>,
        issuedAt: Long,
        expiresAt: Long,
    ): String {
        val md = MessageDigest.getInstance("SHA-256")
        md.update(sessionId.toByteArray(Charsets.UTF_8))
        md.update(grantDigest.toByteArray(Charsets.UTF_8))
        md.update(node.toByteArray(Charsets.UTF_8))
        md.update(expectedNextSeq.toString().toByteArray(Charsets.UTF_8))
        permittedCommands.sorted().forEach { md.update(it.toByteArray(Charsets.UTF_8)) }
        md.update(issuedAt.toString().toByteArray(Charsets.UTF_8))
        md.update(expiresAt.toString().toByteArray(Charsets.UTF_8))
        return md.digest().joinToString("") { b -> "%02x".format(b) }
    }

    companion object {
        /** 10 minutes (XGN-29 / Navigation Transport §6). */
        const val DEFAULT_LIFETIME_MILLIS = 10 * 60 * 1_000L

        /** 90-second exact-retry window (XGN-29, XGN-DEC-007). */
        const val DEFAULT_IDEMPOTENCY_WINDOW_MILLIS = 90 * 1_000L

        private const val BASE64URL = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_"
    }
}
