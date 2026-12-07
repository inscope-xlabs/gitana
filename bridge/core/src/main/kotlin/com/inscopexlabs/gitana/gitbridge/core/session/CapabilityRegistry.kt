// bridge/core/src/main/kotlin/com/inscopexlabs/gitana/gitbridge/core/session/CapabilityRegistry.kt
package com.inscopexlabs.gitana.gitbridge.core.session

import com.inscopexlabs.gitana.gitbridge.core.ports.ClockPort
import kotlinx.coroutines.CompletableDeferred
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.Locale
import java.util.TreeMap
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch

/**
 * Lifecycle state of an issued capability (XGN-29).
 */
enum class CapabilityState {
    /** Issued and not yet used. */
    ISSUED,

    /** Consumed by an accepted or refused command; may still serve exact retries. */
    CONSUMED,

    /** Lifetime elapsed. */
    EXPIRED,

    /** Explicitly revoked with the session or superseded by grant invalidation. */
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

    /** Binding mismatch (seq, node, command, grant, or digest integrity). */
    BINDING_MISMATCH,

    /** Reuse outside the window or non-identical request -> suspend session & alert operator. */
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
 * Result produced by an atomic single-flight action executing under a fresh
 * [CapabilityDecision.Accept] lease.
 */
data class CapabilityActionOutcome<T>(
    val value: T,
    val consume: Boolean = false,
    val status: Int = 200,
    val replyBody: ByteArray = byteArrayOf(),
)

/**
 * Result of [CapabilityRegistry.presentAndExecute] or [CapabilityRegistry.presentAndExecuteSuspend].
 */
sealed class CapabilityExecuteResult<out T> {
    data class Executed<T>(val value: T, val consumed: Boolean) : CapabilityExecuteResult<T>()
    data class ExactRetry(val decision: CapabilityDecision.ExactRetry) : CapabilityExecuteResult<Nothing>()
    data class BareRead(val decision: CapabilityDecision.BareRead) : CapabilityExecuteResult<Nothing>()
    data class Refused(val decision: CapabilityDecision.Refuse) : CapabilityExecuteResult<Nothing>()
}

/**
 * Phone-side registry of single-use rolling navigation capabilities (E8, XGN-29).
 *
 * Rules:
 * - Format: `cap_` + 22 base64url characters (128-bit entropy via [SecureRandom]).
 * - Lifetime: 10 minutes from issue, enforced with inclusive expiry (`now >= expiresAtMillis`).
 * - Single-use: atomic per-entry single-flight serialization ensures at most one execution.
 * - Exact byte-identical retry within 90 seconds returns the reply cached on the phone
 *   (bounded in size and entry count; cleared on expiry, revocation, session end, or grant change).
 * - Any other reuse returns `LINK_REUSE` with `suspendSession = true` so callers suspend the
 *   session and alert the operator.
 * - Opening the bare current link (no `cmd`) consumes nothing while current & `ISSUED`.
 *
 * The registry is process-local (RTB-07). A restart ends every capability.
 */
class CapabilityRegistry(
    private val clock: ClockPort,
    private val lifetimeMillis: Long = DEFAULT_LIFETIME_MILLIS,
    private val idempotencyWindowMillis: Long = DEFAULT_IDEMPOTENCY_WINDOW_MILLIS,
    private val random: SecureRandom = SecureRandom(),
    private val maxEntries: Int = DEFAULT_MAX_ENTRIES,
    private val maxCachedReplyBytes: Int = DEFAULT_MAX_CACHED_REPLY_BYTES,
    private val logger: (String) -> Unit = {},
) {

    init {
        require(lifetimeMillis > 0L) { "Capability lifetimeMillis must be positive." }
        require(idempotencyWindowMillis >= 0L) { "idempotencyWindowMillis must be non-negative." }
        require(maxEntries > 0) { "maxEntries must be positive." }
        require(maxCachedReplyBytes >= 0) { "maxCachedReplyBytes must be non-negative." }
    }

    private class InFlightLease {
        val latch = CountDownLatch(1)
        val deferred = CompletableDeferred<Unit>()

        fun complete() {
            latch.countDown()
            deferred.complete(Unit)
        }
    }

    private class EntrySlot(
        var entry: CapabilityEntry,
    ) {
        val lock = Any()
        var inFlight: InFlightLease? = null
    }

    private val byValue = ConcurrentHashMap<String, EntrySlot>()

    /** Current (latest issued, still usable) capability per session for bare-link checks. */
    private val currentBySession = ConcurrentHashMap<String, String>()

    /** Tracks entry values in issuance order for bounded eviction. */
    private val insertionOrder = ArrayDeque<String>()
    private val orderLock = Any()

    /**
     * Issues a new rolling capability for [sessionId] and returns its value.
     */
    fun issue(
        sessionId: String,
        grantDigest: String,
        node: String,
        expectedNextSeq: Int,
        permittedCommands: Set<String>,
        customLifetimeMillis: Long = lifetimeMillis,
    ): String {
        require(sessionId.isNotBlank()) { "sessionId must not be blank." }
        require(grantDigest.isNotBlank()) { "grantDigest must not be blank." }
        require(node.isNotBlank()) { "node must not be blank." }
        require(permittedCommands.isNotEmpty()) { "permittedCommands must not be empty." }
        require(customLifetimeMillis > 0L) { "Capability lifetimeMillis must be positive." }

        val now = clock.nowMillis()
        val expires = now + customLifetimeMillis
        val value = newCapabilityValue()
        val permittedCopy = permittedCommands.toSet()
        val digest = bindingDigest(
            sessionId, grantDigest, node, expectedNextSeq, permittedCopy, now, expires,
        )
        val entry = CapabilityEntry(
            value = value,
            sessionId = sessionId,
            grantDigest = grantDigest,
            node = node,
            expectedNextSeq = expectedNextSeq,
            permittedCommands = permittedCopy,
            issuedAtMillis = now,
            expiresAtMillis = expires,
            bindingDigest = digest,
        )
        enforceCapacity(now)
        byValue[value] = EntrySlot(entry)
        synchronized(orderLock) {
            insertionOrder.addLast(value)
        }
        currentBySession[sessionId] = value
        return value
    }

    /**
     * Validates a presented capability atomically and decides accept / exact-retry / bare-read / refuse.
     */
    fun present(
        capabilityValue: String,
        sessionId: String,
        command: String?,
        seq: Int?,
        node: String,
        requestFingerprint: String,
        expectedGrantDigest: String? = null,
    ): CapabilityDecision {
        if (!isWellFormed(capabilityValue)) {
            return CapabilityDecision.Refuse(
                CapabilityDecisionKind.VALIDATION_FAILED,
                "Capability format invalid.",
            )
        }
        val slot = byValue[capabilityValue]
            ?: return CapabilityDecision.Refuse(
                CapabilityDecisionKind.LINK_UNKNOWN,
                "Capability not found.",
            )
        synchronized(slot.lock) {
            return evaluateLocked(
                slot = slot,
                capabilityValue = capabilityValue,
                sessionId = sessionId,
                command = command,
                seq = seq,
                node = node,
                requestFingerprint = requestFingerprint,
                expectedGrantDigest = expectedGrantDigest,
            )
        }
    }

    /**
     * Atomically presents [capabilityValue] with per-entry single-flight serialization.
     *
     * Concurrent identical presentations block/wait until the first execution finishes and receive
     * [CapabilityExecuteResult.ExactRetry] without re-invoking [action]; concurrent different-request
     * presentations receive [CapabilityExecuteResult.Refused] with `LINK_REUSE`.
     */
    fun <T> presentAndExecute(
        capabilityValue: String,
        sessionId: String,
        command: String?,
        seq: Int?,
        node: String,
        requestFingerprint: String,
        expectedGrantDigest: String? = null,
        action: (CapabilityDecision.Accept) -> CapabilityActionOutcome<T>,
    ): CapabilityExecuteResult<T> {
        if (!isWellFormed(capabilityValue)) {
            return CapabilityExecuteResult.Refused(
                CapabilityDecision.Refuse(
                    CapabilityDecisionKind.VALIDATION_FAILED,
                    "Capability format invalid.",
                ),
            )
        }
        val slot = byValue[capabilityValue]
            ?: return CapabilityExecuteResult.Refused(
                CapabilityDecision.Refuse(
                    CapabilityDecisionKind.LINK_UNKNOWN,
                    "Capability not found.",
                ),
            )

        while (true) {
            var waitFor: InFlightLease? = null
            var ownLease: InFlightLease? = null
            var decision: CapabilityDecision? = null

            synchronized(slot.lock) {
                val active = slot.inFlight
                if (active != null) {
                    waitFor = active
                } else {
                    val evaluated = evaluateLocked(
                        slot = slot,
                        capabilityValue = capabilityValue,
                        sessionId = sessionId,
                        command = command,
                        seq = seq,
                        node = node,
                        requestFingerprint = requestFingerprint,
                        expectedGrantDigest = expectedGrantDigest,
                    )
                    decision = evaluated
                    if (evaluated is CapabilityDecision.Accept) {
                        val lease = InFlightLease()
                        slot.inFlight = lease
                        ownLease = lease
                    }
                }
            }

            if (waitFor != null) {
                waitFor.latch.await()
                continue
            }

            return when (val decided = decision!!) {
                is CapabilityDecision.ExactRetry -> CapabilityExecuteResult.ExactRetry(decided)
                is CapabilityDecision.BareRead -> CapabilityExecuteResult.BareRead(decided)
                is CapabilityDecision.Refuse -> CapabilityExecuteResult.Refused(decided)
                is CapabilityDecision.Accept -> {
                    val lease = ownLease!!
                    try {
                        val outcome = action(decided)
                        if (outcome.consume) {
                            synchronized(slot.lock) {
                                markConsumedLocked(slot.entry, requestFingerprint, outcome.status, outcome.replyBody)
                            }
                        }
                        CapabilityExecuteResult.Executed(outcome.value, outcome.consume)
                    } finally {
                        synchronized(slot.lock) {
                            if (slot.inFlight === lease) {
                                slot.inFlight = null
                            }
                        }
                        lease.complete()
                    }
                }
            }
        }
    }

    /**
     * Suspending single-flight equivalent of [presentAndExecute]. Suspends concurrent waiters
     * without blocking dispatcher threads.
     */
    suspend fun <T> presentAndExecuteSuspend(
        capabilityValue: String,
        sessionId: String,
        command: String?,
        seq: Int?,
        node: String,
        requestFingerprint: String,
        expectedGrantDigest: String? = null,
        action: suspend (CapabilityDecision.Accept) -> CapabilityActionOutcome<T>,
    ): CapabilityExecuteResult<T> {
        if (!isWellFormed(capabilityValue)) {
            return CapabilityExecuteResult.Refused(
                CapabilityDecision.Refuse(
                    CapabilityDecisionKind.VALIDATION_FAILED,
                    "Capability format invalid.",
                ),
            )
        }
        val slot = byValue[capabilityValue]
            ?: return CapabilityExecuteResult.Refused(
                CapabilityDecision.Refuse(
                    CapabilityDecisionKind.LINK_UNKNOWN,
                    "Capability not found.",
                ),
            )

        while (true) {
            var waitFor: InFlightLease? = null
            var ownLease: InFlightLease? = null
            var decision: CapabilityDecision? = null

            synchronized(slot.lock) {
                val active = slot.inFlight
                if (active != null) {
                    waitFor = active
                } else {
                    val evaluated = evaluateLocked(
                        slot = slot,
                        capabilityValue = capabilityValue,
                        sessionId = sessionId,
                        command = command,
                        seq = seq,
                        node = node,
                        requestFingerprint = requestFingerprint,
                        expectedGrantDigest = expectedGrantDigest,
                    )
                    decision = evaluated
                    if (evaluated is CapabilityDecision.Accept) {
                        val lease = InFlightLease()
                        slot.inFlight = lease
                        ownLease = lease
                    }
                }
            }

            if (waitFor != null) {
                waitFor.deferred.await()
                continue
            }

            return when (val decided = decision!!) {
                is CapabilityDecision.ExactRetry -> CapabilityExecuteResult.ExactRetry(decided)
                is CapabilityDecision.BareRead -> CapabilityExecuteResult.BareRead(decided)
                is CapabilityDecision.Refuse -> CapabilityExecuteResult.Refused(decided)
                is CapabilityDecision.Accept -> {
                    val lease = ownLease!!
                    try {
                        val outcome = action(decided)
                        if (outcome.consume) {
                            synchronized(slot.lock) {
                                markConsumedLocked(slot.entry, requestFingerprint, outcome.status, outcome.replyBody)
                            }
                        }
                        CapabilityExecuteResult.Executed(outcome.value, outcome.consume)
                    } finally {
                        synchronized(slot.lock) {
                            if (slot.inFlight === lease) {
                                slot.inFlight = null
                            }
                        }
                        lease.complete()
                    }
                }
            }
        }
    }

    /**
     * Marks [value] as consumed and stores the reply for exact retries within bounds.
     * Returns true if this call transitioned the entry from [CapabilityState.ISSUED] to [CapabilityState.CONSUMED].
     */
    fun consume(value: String, requestFingerprint: String, status: Int, replyBody: ByteArray): Boolean {
        val slot = byValue[value] ?: return false
        synchronized(slot.lock) {
            return markConsumedLocked(slot.entry, requestFingerprint, status, replyBody)
        }
    }

    /** Revokes every capability for [sessionId] and purges all cached replies immediately. */
    fun revokeSession(sessionId: String) {
        currentBySession.remove(sessionId)
        var count = 0
        for (slot in byValue.values) {
            synchronized(slot.lock) {
                if (slot.entry.sessionId == sessionId) {
                    slot.entry.state = CapabilityState.REVOKED
                    clearRetryCacheLocked(slot.entry)
                    count++
                }
            }
        }
        if (count > 0) {
            logger("capability_session_revoked count=$count")
        }
    }

    /**
     * Immediately invalidates all capabilities bound to [grantDigest] and purges their cached replies.
     */
    fun invalidateGrant(grantDigest: String): Int {
        if (grantDigest.isBlank()) return 0
        var count = 0
        for (slot in byValue.values) {
            synchronized(slot.lock) {
                val entry = slot.entry
                if (entry.grantDigest == grantDigest && entry.state != CapabilityState.REVOKED) {
                    entry.state = CapabilityState.REVOKED
                    clearRetryCacheLocked(entry)
                    currentBySession.remove(entry.sessionId, entry.value)
                    count++
                }
            }
        }
        if (count > 0) {
            logger("capability_grant_invalidated count=$count")
        }
        return count
    }

    /** Purges expired capabilities and clears any cached replies for expired entries. */
    fun pruneExpired(): Int {
        val now = clock.nowMillis()
        var expiredCount = 0
        for (slot in byValue.values) {
            synchronized(slot.lock) {
                val entry = slot.entry
                if (entry.state != CapabilityState.REVOKED &&
                    (entry.state == CapabilityState.EXPIRED || isTimeExpired(entry, now))
                ) {
                    entry.state = CapabilityState.EXPIRED
                    clearRetryCacheLocked(entry)
                    currentBySession.remove(entry.sessionId, entry.value)
                    expiredCount++
                }
            }
        }
        return expiredCount
    }

    /**
     * Takes a link into the registry that was issued outside it (first link of a relay session).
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
        if (sessionId.isBlank() || grantDigest.isBlank() || node.isBlank() || permittedCommands.isEmpty()) {
            return null
        }
        val now = clock.nowMillis()
        if (now >= expiresAtMillis) return null
        val permittedCopy = permittedCommands.toSet()
        val entry = CapabilityEntry(
            value = value,
            sessionId = sessionId,
            grantDigest = grantDigest,
            node = node,
            expectedNextSeq = expectedNextSeq,
            permittedCommands = permittedCopy,
            issuedAtMillis = now,
            expiresAtMillis = expiresAtMillis,
            bindingDigest = bindingDigest(
                sessionId, grantDigest, node, expectedNextSeq, permittedCopy, now, expiresAtMillis,
            ),
        )
        enforceCapacity(now)
        val slot = EntrySlot(entry)
        if (byValue.putIfAbsent(value, slot) != null) return null
        synchronized(orderLock) {
            insertionOrder.addLast(value)
        }
        currentBySession[sessionId] = value
        return entry
    }

    /**
     * Updates what an unconsumed, current link permits, after a read showed a newer panel on it.
     */
    fun rebind(value: String, node: String, expectedNextSeq: Int, permittedCommands: Set<String>): CapabilityEntry? {
        if (node.isBlank() || permittedCommands.isEmpty()) return null
        val slot = byValue[value] ?: return null
        synchronized(slot.lock) {
            val held = slot.entry
            if (held.state != CapabilityState.ISSUED || currentBySession[held.sessionId] != value) return null
            val now = clock.nowMillis()
            if (isTimeExpired(held, now)) {
                held.state = CapabilityState.EXPIRED
                clearRetryCacheLocked(held)
                currentBySession.remove(held.sessionId, held.value)
                return null
            }
            val permittedCopy = permittedCommands.toSet()
            val updated = held.copy(
                node = node,
                expectedNextSeq = expectedNextSeq,
                permittedCommands = permittedCopy,
                bindingDigest = bindingDigest(
                    held.sessionId, held.grantDigest, node, expectedNextSeq, permittedCopy,
                    held.issuedAtMillis, held.expiresAtMillis,
                ),
            )
            slot.entry = updated
            return updated
        }
    }

    /** Discards a link that was issued but could not be handed out, and makes [previous] current again. */
    fun withdraw(value: String, previous: String) {
        val slot = byValue.remove(value) ?: return
        synchronized(slot.lock) {
            clearRetryCacheLocked(slot.entry)
            slot.entry.state = CapabilityState.REVOKED
            currentBySession.replace(slot.entry.sessionId, value, previous)
        }
    }

    fun currentCapability(sessionId: String): String? = currentBySession[sessionId]

    fun lookup(value: String): CapabilityEntry? {
        val slot = byValue[value] ?: return null
        synchronized(slot.lock) {
            return slot.entry
        }
    }

    internal fun entryCount(): Int = byValue.size

    private fun evaluateLocked(
        slot: EntrySlot,
        capabilityValue: String,
        sessionId: String,
        command: String?,
        seq: Int?,
        node: String,
        requestFingerprint: String,
        expectedGrantDigest: String?,
    ): CapabilityDecision {
        val entry = slot.entry
        if (entry.sessionId != sessionId) {
            return CapabilityDecision.Refuse(
                CapabilityDecisionKind.LINK_UNKNOWN,
                "Capability does not belong to this session.",
            )
        }

        // Verify immutable binding digest integrity before honoring state/cached replies.
        val recomputedDigest = bindingDigest(
            entry.sessionId,
            entry.grantDigest,
            entry.node,
            entry.expectedNextSeq,
            entry.permittedCommands,
            entry.issuedAtMillis,
            entry.expiresAtMillis,
        )
        if (!constantTimeHexEquals(entry.bindingDigest, recomputedDigest)) {
            clearRetryCacheLocked(entry)
            return CapabilityDecision.Refuse(
                CapabilityDecisionKind.BINDING_MISMATCH,
                "Capability binding integrity mismatch.",
            )
        }

        val now = clock.nowMillis()
        if (entry.state == CapabilityState.REVOKED) {
            clearRetryCacheLocked(entry)
            return CapabilityDecision.Refuse(
                CapabilityDecisionKind.LINK_UNKNOWN,
                "Capability has been revoked.",
            )
        }
        if (entry.state == CapabilityState.EXPIRED || isTimeExpired(entry, now)) {
            entry.state = CapabilityState.EXPIRED
            clearRetryCacheLocked(entry)
            currentBySession.remove(entry.sessionId, entry.value)
            return CapabilityDecision.Refuse(
                CapabilityDecisionKind.LINK_EXPIRED,
                "Capability has expired.",
            )
        }

        if (expectedGrantDigest != null && entry.grantDigest != expectedGrantDigest) {
            entry.state = CapabilityState.REVOKED
            clearRetryCacheLocked(entry)
            currentBySession.remove(entry.sessionId, entry.value)
            return CapabilityDecision.Refuse(
                CapabilityDecisionKind.BINDING_MISMATCH,
                "Grant binding does not match capability.",
            )
        }

        // Bare current link: no cmd -> does not consume (E8, XGN-DEC-017).
        if (command.isNullOrBlank()) {
            if (entry.state == CapabilityState.ISSUED && currentBySession[sessionId] == capabilityValue) {
                return CapabilityDecision.BareRead(entry)
            }
            return CapabilityDecision.Refuse(
                CapabilityDecisionKind.LINK_CONSUMED,
                "Capability already consumed or superseded.",
            )
        }

        // Exact retry path: already consumed, same fingerprint, inside 90s window.
        if (entry.state == CapabilityState.CONSUMED) {
            val consumedAt = entry.consumedAtMillis
            val elapsed = if (consumedAt != null) now - consumedAt else null
            val cached = entry.cachedReply
            val status = entry.cachedStatus
            if (elapsed != null && elapsed in 0L..idempotencyWindowMillis &&
                cached != null && status != null &&
                entry.requestFingerprint == requestFingerprint
            ) {
                return CapabilityDecision.ExactRetry(status, cached.copyOf(), entry)
            }
            // Outside window -> clear cached reply immediately.
            clearRetryCacheLocked(entry)
            logger("link_reuse_detected reason=consumed_capability_reused")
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

        // Full tuple binding checks for a fresh presentation.
        if (entry.sessionId.isBlank() || entry.grantDigest.isBlank() || entry.node.isBlank() || entry.permittedCommands.isEmpty()) {
            return CapabilityDecision.Refuse(
                CapabilityDecisionKind.BINDING_MISMATCH,
                "Capability binding tuple is incomplete.",
            )
        }
        if (command !in entry.permittedCommands) {
            return CapabilityDecision.Refuse(
                CapabilityDecisionKind.BINDING_MISMATCH,
                "Command is not permitted by this capability.",
            )
        }
        if (command != "status" && (seq == null || seq != entry.expectedNextSeq)) {
            return CapabilityDecision.Refuse(
                CapabilityDecisionKind.BINDING_MISMATCH,
                "seq does not match the capability binding.",
            )
        }
        if (command != "status" && (node.isBlank() || node != entry.node)) {
            return CapabilityDecision.Refuse(
                CapabilityDecisionKind.BINDING_MISMATCH,
                "Surface node does not match the capability binding.",
            )
        }

        return CapabilityDecision.Accept(entry)
    }

    private fun markConsumedLocked(
        entry: CapabilityEntry,
        requestFingerprint: String,
        status: Int,
        replyBody: ByteArray,
    ): Boolean {
        if (entry.state != CapabilityState.ISSUED) return false
        entry.state = CapabilityState.CONSUMED
        entry.consumedAtMillis = clock.nowMillis()
        entry.requestFingerprint = requestFingerprint
        if (replyBody.size <= maxCachedReplyBytes) {
            entry.cachedReply = replyBody.copyOf()
            entry.cachedStatus = status
        } else {
            // Refuse to cache replies exceeding the configured cache bound.
            entry.cachedReply = null
            entry.cachedStatus = null
        }
        return true
    }

    private fun clearRetryCacheLocked(entry: CapabilityEntry) {
        entry.cachedReply = null
        entry.cachedStatus = null
        entry.requestFingerprint = null
        entry.consumedAtMillis = null
    }

    private fun isTimeExpired(entry: CapabilityEntry, now: Long): Boolean =
        now >= entry.expiresAtMillis || now < entry.issuedAtMillis

    private fun enforceCapacity(now: Long) {
        if (byValue.size < maxEntries) return
        pruneExpired()
        if (byValue.size < maxEntries) return
        synchronized(orderLock) {
            // Pass 1: evict consumed/expired/revoked or non-current entries oldest-first.
            val iterator = insertionOrder.iterator()
            while (iterator.hasNext() && byValue.size >= maxEntries) {
                val candidate = iterator.next()
                val slot = byValue[candidate]
                if (slot == null) {
                    iterator.remove()
                    continue
                }
                val removable = synchronized(slot.lock) {
                    slot.inFlight == null && (
                        slot.entry.state != CapabilityState.ISSUED ||
                            isTimeExpired(slot.entry, now) ||
                            currentBySession[slot.entry.sessionId] != candidate
                        )
                }
                if (removable) {
                    byValue.remove(candidate)
                    iterator.remove()
                }
            }
            // Pass 2: if still over capacity, evict oldest unheld entries FIFO.
            val fallback = insertionOrder.iterator()
            while (fallback.hasNext() && byValue.size >= maxEntries) {
                val candidate = fallback.next()
                val slot = byValue[candidate]
                if (slot == null) {
                    fallback.remove()
                    continue
                }
                val canDrop = synchronized(slot.lock) {
                    if (slot.inFlight == null) {
                        currentBySession.remove(slot.entry.sessionId, candidate)
                        true
                    } else {
                        false
                    }
                }
                if (canDrop) {
                    byValue.remove(candidate)
                    fallback.remove()
                }
            }
        }
    }

    private fun newCapabilityValue(): String {
        val bytes = ByteArray(16) // 128 bits
        random.nextBytes(bytes)
        val suffix = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
        check(suffix.length == 22) { "Expected 22 base64url chars, got ${suffix.length}" }
        return "cap_$suffix"
    }

    private fun isWellFormed(value: String): Boolean {
        if (!value.startsWith("cap_") || value.length != 26) return false
        val suffix = value.substring(4)
        return suffix.all { it in BASE64URL }
    }

    private fun constantTimeHexEquals(a: String, b: String): Boolean =
        MessageDigest.isEqual(a.toByteArray(Charsets.UTF_8), b.toByteArray(Charsets.UTF_8))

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
        fun feed(s: String) {
            val bytes = s.toByteArray(Charsets.UTF_8)
            md.update(ByteBuffer.allocate(4).putInt(bytes.size).array())
            md.update(bytes)
        }
        feed(sessionId)
        feed(grantDigest)
        feed(node)
        feed(expectedNextSeq.toString())
        val sortedCmds = permittedCommands.sorted()
        feed(sortedCmds.size.toString())
        sortedCmds.forEach { feed(it) }
        feed(issuedAt.toString())
        feed(expiresAt.toString())
        return md.digest().joinToString("") { b -> "%02x".format(b) }
    }

    companion object {
        /** 10 minutes (XGN-29 / Navigation Transport §6). */
        const val DEFAULT_LIFETIME_MILLIS = 10 * 60 * 1_000L

        /** 90-second exact-retry window (XGN-29, XGN-DEC-007). */
        const val DEFAULT_IDEMPOTENCY_WINDOW_MILLIS = 90 * 1_000L

        /** Default maximum tracked capability slots per registry. */
        const val DEFAULT_MAX_ENTRIES = 512

        /** Default maximum cached reply body size in bytes (matches O5 8192-byte reply limit). */
        const val DEFAULT_MAX_CACHED_REPLY_BYTES = 8_192

        private const val BASE64URL = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_"

        /**
         * Computes a deterministic canonical SHA-256 request fingerprint from HTTP [method], [path],
         * and raw URL query string (`?a=1&b=2` or `a=1&b=2`).
         *
         * Canonicalization rules:
         * - [method] is uppercased.
         * - [path] is preserved.
         * - Query pairs are percent-decoded (`+` and `%XX` case-insensitive), sorted by parameter name,
         *   and preserve the relative order and multiplicity of duplicate-key values.
         */
        fun canonicalFingerprint(method: String, path: String, rawQuery: String?): String {
            val cleaned = rawQuery?.removePrefix("?")?.trim().orEmpty()
            val params = if (cleaned.isEmpty()) {
                emptyList()
            } else {
                cleaned.split('&').filter { it.isNotEmpty() }.map { segment ->
                    val eq = segment.indexOf('=')
                    if (eq >= 0) {
                        segment.substring(0, eq) to segment.substring(eq + 1)
                    } else {
                        segment to ""
                    }
                }
            }
            return canonicalFingerprint(method, path, params)
        }

        /**
         * Computes a deterministic canonical SHA-256 request fingerprint from HTTP [method], [path],
         * and query parameter pairs (whose values may still be percent-encoded).
         */
        fun canonicalFingerprint(
            method: String,
            path: String,
            queryParams: List<Pair<String, String>>,
        ): String {
            val grouped = TreeMap<String, MutableList<String>>()
            for ((rawName, rawValue) in queryParams) {
                val name = decodeQueryComponent(rawName)
                val value = decodeQueryComponent(rawValue)
                grouped.getOrPut(name) { mutableListOf() }.add(value)
            }
            val md = MessageDigest.getInstance("SHA-256")
            fun feed(tag: String, value: String) {
                val bytes = "$tag:$value".toByteArray(Charsets.UTF_8)
                md.update(ByteBuffer.allocate(4).putInt(bytes.size).array())
                md.update(bytes)
            }
            feed("M", method.trim().uppercase(Locale.ROOT))
            feed("P", path)
            feed("KC", grouped.size.toString())
            for ((key, values) in grouped) {
                feed("K", key)
                feed("VC", values.size.toString())
                for (value in values) {
                    feed("V", value)
                }
            }
            return md.digest().joinToString("") { "%02x".format(it) }
        }

        private fun decodeQueryComponent(raw: String): String {
            val bytes = ByteArrayOutputStream(raw.length)
            var i = 0
            while (i < raw.length) {
                val c = raw[i]
                when {
                    c == '+' -> {
                        bytes.write(' '.code)
                        i++
                    }
                    c == '%' && i + 2 < raw.length -> {
                        val hi = Character.digit(raw[i + 1], 16)
                        val lo = Character.digit(raw[i + 2], 16)
                        if (hi >= 0 && lo >= 0) {
                            bytes.write((hi shl 4) or lo)
                            i += 3
                        } else {
                            bytes.write(c.code)
                            i++
                        }
                    }
                    else -> {
                        val utf8 = c.toString().toByteArray(Charsets.UTF_8)
                        bytes.write(utf8)
                        i++
                    }
                }
            }
            return bytes.toByteArray().toString(Charsets.UTF_8)
        }
    }
}
