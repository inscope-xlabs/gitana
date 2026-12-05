/**
 * E3 — Handshake failure matrix: fail-closed on every malformed/invalid path.
 *
 * Plan reference: §8 "Required tests" bullet 2; §8 "Deficiencies" items 1–2.
 * Primary source: bridge/relay/src/main/kotlin/.../RelayClient.kt
 *
 * Proves the client fails closed on:
 *   - wrong MAC on relay's session_hello_ack (or equivalent)
 *   - malformed handshake payload
 *   - wrong session ID from relay
 *   - wrong device ID echo from relay
 *   - expired frame during handshake
 *   - unexpected frame type received during handshake
 *
 * Each failure must:
 *   - close the socket cleanly (no zombie connection)
 *   - surface a typed error (not a raw exception)
 *   - NOT accept subsequent frames on the same socket after failure
 */
package com.inscope.gitana.bridge.relay

import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.Ignore
import kotlin.test.fail

class RelayClientHandshakeFailureTest {

    private fun withMockRelayThatSends(_frameBytes: ByteArray): Unit =
        fail("TODO: withMockRelayThatSends helper not implemented")

    @Test @Ignore("E3: scaffold")
    fun `wrong MAC on relay frame during handshake fails closed`() = runTest {
        TODO("send a frame with flipped MAC bit; assert handshake rejected, socket closed")
    }

    @Test @Ignore("E3: scaffold")
    fun `malformed handshake payload fails closed`() = runTest {
        TODO("send non-JSON; send JSON missing required fields; assert both rejected")
    }

    @Test @Ignore("E3: scaffold")
    fun `wrong session id from relay fails closed`() = runTest {
        TODO("send frame with mismatched session id; assert rejected")
    }

    @Test @Ignore("E3: scaffold")
    fun `wrong device id echo from relay fails closed`() = runTest {
        TODO("send frame echoing a different device id; assert rejected")
    }

    @Test @Ignore("E3: scaffold")
    fun `expired frame during handshake fails closed`() = runTest {
        TODO("send frame with issuedAt > maxLifetime ago; assert rejected")
    }

    @Test @Ignore("E3: scaffold")
    fun `unexpected frame type during handshake fails closed`() = runTest {
        TODO("send nav_reply before session_hello accepted; assert rejected")
    }

    @Test @Ignore("E3: scaffold")
    fun `after handshake failure, socket is closed cleanly`() = runTest {
        TODO("assert mock server observed socket close; assert no further reads")
    }

    @Test @Ignore("E3: scaffold")
    fun `typed error is surfaced, not a raw IOException`() = runTest {
        TODO("assert the client exposes RelayClientError.HandshakeRejected (or equivalent)")
    }

    @Test @Ignore("E3: scaffold")
    fun `privacy: every failure exception contains no credential, MAC key, or nonce`() = runTest {
        TODO("for each failure above, assert toString()+message contains no secret")
    }
}