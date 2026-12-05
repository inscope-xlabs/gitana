/**
 * E4 — Wrong correlation / device / session ID cannot resolve a pending
 * command.
 *
 * Plan reference: §9 "Deficiencies" item 6.
 * Primary sources: bridge/relay/.../RelayEnvelopeMapper.kt
 *                  bridge/relay/.../RelayClient.kt
 *
 * Proves that a nav_reply whose correlation ID does not match an outstanding
 * nav_command does not resolve the pending command, and does not spoof a
 * resolution into a different session/device.
 */
package com.inscope.gitana.bridge.relay

import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.Ignore
import kotlin.test.fail

class RelayEnvelopeCorrelationTest {

    // TODO: helper — simulate one outstanding nav_command with correlation C,
    // device D, session S. Return a handle that a nav_reply can be delivered
    // to.
    private fun withPendingCommand(
        _correlationId: String,
        _deviceId: String,
        _sessionId: String,
    ): Unit = fail("TODO: withPendingCommand helper not implemented")

    @Test @Ignore("E4: scaffold")
    fun `reply with matching correlation/device/session resolves the pending`() {
        TODO("positive control — assert pending command resolves once")
    }

    @Test @Ignore("E4: scaffold")
    fun `reply with wrong correlation does not resolve the pending`() {
        TODO("deliver reply with different correlation; assert pending still open")
    }

    @Test @Ignore("E4: scaffold")
    fun `reply with wrong device id does not resolve the pending`() {
        TODO("deliver reply whose envelope deviceId mismatches; assert pending still open")
    }

    @Test @Ignore("E4: scaffold")
    fun `reply with wrong session id does not resolve the pending`() {
        TODO("deliver reply whose envelope sessionId mismatches; assert pending still open")
    }

    @Test @Ignore("E4: scaffold")
    fun `reply with matching correlation but mismatched session is refused`() {
        TODO("correlation matches, session does not — assert refused, pending still open")
    }

    @Test @Ignore("E4: scaffold")
    fun `privacy: correlation mismatch error does not echo correlation ids`() {
        TODO("assert error text does not reveal pending or received correlation id")
    }
}