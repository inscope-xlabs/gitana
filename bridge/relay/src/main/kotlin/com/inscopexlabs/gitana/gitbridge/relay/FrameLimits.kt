// bridge/relay/src/main/kotlin/com/inscopexlabs/gitana/gitbridge/relay/FrameLimits.kt
package com.inscopexlabs.gitana.gitbridge.relay

/**
 * Standard 1 – Stage 1: The frame ceiling, the relay message lifetime and the
 *                       sequence window are named constants, so the transport
 *                       and the frame mapper agree on one set of bounds.
 * Standard 1 – Stage 2: The bounds are injected into the client and into the
 *                       connection manager instead of being read from a global
 *                       or a static field of the transport.
 * Standard 1 – Stage 3: An oversized frame is refused before its payload is
 *                       parsed, the sequence window is enforced on every
 *                       inbound frame, and the heartbeat bounds are the ones
 *                       the relay specification requires.
 *
 * Relay spec 6.3, 8, 9.2, `DV-RTB-WS-FRAME-MAX-BYTES`, `DV-RTB-RELAY-EXPIRY-S`,
 * `DV-RTB-RELAY-SEQ-WINDOW`, `DV-RTB-RELAY-PING-S`, `DV-RTB-RELAY-TIMEOUT-S`.
 */
object FrameLimits {

    /**
     * Maximum size of one WebSocket text frame, in bytes
     * (`DV-RTB-WS-FRAME-MAX-BYTES`).
     *
     * The ceiling covers the whole frame as it arrives, including the
     * per-message MAC prefix.
     */
    const val MAX_FRAME_BYTES: Int = 1_048_576

    /**
     * Maximum lifetime of a relay message, in seconds
     * (`DV-RTB-RELAY-EXPIRY-S`).
     */
    const val RELAY_REQUEST_EXPIRY_SECONDS: Int = 300

    /**
     * Accepted relay sequence window, in sequence numbers
     * (`DV-RTB-RELAY-SEQ-WINDOW`).
     */
    const val RELAY_SEQ_WINDOW: Int = 64

    /**
     * Protocol heartbeat interval, in seconds (`DV-RTB-RELAY-PING-S`).
     *
     * The heartbeat is a WebSocket protocol ping, never an application frame,
     * so it carries no MAC (O6).
     */
    const val RELAY_PING_SECONDS: Int = 30

    /**
     * Dead-peer timeout, in seconds (`DV-RTB-RELAY-TIMEOUT-S`).
     *
     * A socket that has not produced a session hello within this bound is
     * treated as a dead peer and is closed.
     */
    const val RELAY_DEAD_PEER_TIMEOUT_SECONDS: Int = 90

    /** Size of one MAC tag in bytes (O6). */
    const val MAC_TAG_BYTES: Int = 32

    /** Length of the base64url MAC tag in the wire form (O6). */
    const val MAC_TAG_BASE64URL_LENGTH: Int = 43

    /** Separator between the MAC tag and the envelope in the wire form (O6). */
    const val MAC_SEPARATOR: Char = '.'

    /** True when [sizeBytes] is over the frame ceiling. */
    fun isOversized(sizeBytes: Int): Boolean = sizeBytes > MAX_FRAME_BYTES

    /**
     * True when [seq] breaks the accepted sequence window relative to
     * [highestSeq].
     *
     * [highestSeq] is the highest sequence number already accepted on this
     * connection, or `-1` when no frame has been accepted yet.
     */
    fun breaksSequenceWindow(seq: Long, highestSeq: Long): Boolean {
        if (highestSeq < 0L) return false
        if (seq <= highestSeq) return true
        return seq - highestSeq > RELAY_SEQ_WINDOW.toLong()
    }

    /** True when [expiresAtMillis] is at or before [nowMillis]. */
    fun isExpired(expiresAtMillis: Long, nowMillis: Long): Boolean = nowMillis >= expiresAtMillis
}
