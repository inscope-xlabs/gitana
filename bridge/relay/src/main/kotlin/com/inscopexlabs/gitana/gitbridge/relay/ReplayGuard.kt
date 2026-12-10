// bridge/relay/src/main/kotlin/com/inscopexlabs/gitana/gitbridge/relay/ReplayGuard.kt
package com.inscopexlabs.gitana.gitbridge.relay

import com.inscopexlabs.gitana.gitbridge.core.ports.ClockPort
import java.util.concurrent.atomic.AtomicLong

/**
 * Why a frame was dropped rather than refused.
 *
 * A drop is not a protocol violation: the relay may re-send a frame it has
 * already delivered, and it may deliver a frame that has expired on the way.
 * Neither is acted on, and neither ends the session.
 */
enum class ReplayDropKind {

    /** The frame repeats a sequence number that was already accepted. */
    DUPLICATE,

    /** The frame had expired when it arrived. */
    EXPIRED,
}

/**
 * The outcome of the replay check.
 */
sealed class ReplayDecision {

    /**
     * The frame is fresh and inside the window.
     *
     * @property frame The frame, unchanged.
     */
    data class Accept(val frame: RelayFrame) : ReplayDecision()

    /**
     * The frame is dropped and the session continues.
     *
     * A duplicate and an expired frame are dropped: neither is a protocol
     * violation, and neither must reach the adapter.
     *
     * @property kind Why the frame was dropped.
     * @property reason A sanitized explanation.
     */
    data class Drop(val kind: ReplayDropKind, val reason: String) : ReplayDecision()

    /**
     * The frame breaks the protocol and the socket must be closed.
     *
     * @property reason A sanitized explanation.
     */
    data class Reject(val reason: String) : ReplayDecision()
}

/**
 * The sequence, expiry and duplicate checks for relay frames.
 *
 * The guard is the single place that decides whether a frame may be acted on.
 * It holds the highest sequence number it has accepted, so a frame that was
 * already seen is dropped instead of being executed twice, and a frame that
 * arrives out of the window is refused.
 *
 * The sequence rules are the ones the relay envelope contract states: the
 * sequence number is monotonic per device session, a frame that repeats the
 * last accepted number is a duplicate, a frame that names an older number is
 * a replay, and a frame more than 64 sequence numbers ahead of the last
 * accepted one is outside the window.
 *
 * Standard 1 – Stage 1: A fresh frame inside the window is accepted.
 * Standard 1 – Stage 2: The window, the maximum lifetime and the clock are
 *                       injected, so the bounds are one set of values and the
 *                       guard holds no hidden state.
 * Standard 1 – Stage 3: A duplicate is dropped, an expired frame is dropped,
 *                       a frame from outside the window is refused and a
 *                       frame that claims more than the maximum lifetime is
 *                       refused, so nothing outside the contract is acted on.
 *
 * Relay spec 6.3, 8, v2 spec 5.2, `RTB-27`, `RTB-47`, `RTB-D17`,
 * `DV-RTB-RELAY-SEQ-WINDOW`, `DV-RTB-RELAY-EXPIRY-S`, and the O6 draft.
 */
class ReplayGuard private constructor(
    private val window: Int,
    private val maxLifetimeMillisProvider: () -> Long,
    private val clock: ClockPort,
    @Suppress("UNUSED_PARAMETER") marker: Unit,
) {
    constructor(
        window: Int = FrameLimits.RELAY_SEQ_WINDOW,
        maxLifetimeMillis: Long = MAX_LIFETIME_MILLIS,
        clock: ClockPort,
    ) : this(
        window = window,
        maxLifetimeMillisProvider = { maxLifetimeMillis },
        clock = clock,
        marker = Unit,
    )

    constructor(
        clock: ClockPort,
        maxLifetimeMillisProvider: () -> Long,
        window: Int = FrameLimits.RELAY_SEQ_WINDOW,
    ) : this(
        window = window,
        maxLifetimeMillisProvider = maxLifetimeMillisProvider,
        clock = clock,
        marker = Unit,
    )

    /** The highest sequence number this guard has accepted. */
    private val highestAcceptedSeq = AtomicLong(NO_SEQUENCE)

    /**
     * Decides what to do with [frame].
     *
     * The checks run in the order that fails closed fastest: a frame that
     * claims an impossible lifetime is refused before anything else is
     * believed about it.
     *
     * @return [ReplayDecision.Accept], [ReplayDecision.Drop] or
     *   [ReplayDecision.Reject]. Never throws.
     */
    fun evaluate(frame: RelayFrame): ReplayDecision {
        if (frame.seq < 0L) {
            return ReplayDecision.Reject("The frame has a negative sequence number")
        }
        val lifetime = frame.expiresAtMillis - frame.issuedAtMillis
        if (lifetime <= 0L) {
            return ReplayDecision.Reject("The frame has a non-positive lifetime")
        }
        if (lifetime > maxLifetimeMillisProvider()) {
            return ReplayDecision.Reject(
                "The frame claims a lifetime beyond the maximum the relay allows",
            )
        }
        val nowMillis = clock.nowMillis()
        if (frame.issuedAtMillis > nowMillis) {
            return ReplayDecision.Reject("The frame claims an issue time in the future")
        }

        val highest = highestAcceptedSeq.get()
        if (highest >= 0L) {
            if (frame.seq == highest) {
                // The relay may re-send the frame it already delivered. The
                // duplicate is dropped and never acted on twice.
                return ReplayDecision.Drop(
                    kind = ReplayDropKind.DUPLICATE,
                    reason = "The frame duplicates the last accepted sequence number",
                )
            }
            if (frame.seq < highest) {
                // A frame older than the last accepted one is a replay.
                return ReplayDecision.Reject("The frame replays an older sequence number")
            }
            if (frame.seq - highest > window) {
                return ReplayDecision.Reject("The frame is outside the accepted sequence window")
            }
        }

        if (frame.expiresAtMillis <= nowMillis) {
            // An expired frame is dropped. The relay must not deliver an
            // expired request, so this is expected rather than a violation.
            return ReplayDecision.Drop(
                kind = ReplayDropKind.EXPIRED,
                reason = "The frame had expired when it arrived",
            )
        }

        highestAcceptedSeq.set(frame.seq)
        return ReplayDecision.Accept(frame)
    }

    /**
     * Forgets the accepted sequence numbers.
     *
     * A new session starts a new sequence space, so the guard is reset when a
     * session is established.
     */
    fun reset() {
        highestAcceptedSeq.set(NO_SEQUENCE)
    }

    /** The highest sequence number this guard has accepted, or -1. */
    fun highestAcceptedSeq(): Long = highestAcceptedSeq.get()

    companion object {
        /** The value used when no frame has been accepted yet. */
        const val NO_SEQUENCE: Long = -1L

        /** The maximum lifetime of a relay message (`DV-RTB-RELAY-EXPIRY-S`). */
        const val MAX_LIFETIME_MILLIS: Long = FrameLimits.RELAY_REQUEST_EXPIRY_SECONDS * 1_000L
    }
}
