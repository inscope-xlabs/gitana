/**
 * E4 — Wrong correlation / device / session ID cannot resolve a pending
 * command.
 *
 * Plan reference: §9 "Deficiencies" item 6.
 * Primary sources: bridge/relay/src/main/kotlin/com/inscopexlabs/gitana/gitbridge/relay/RelayEnvelopeMapper.kt
 *                  bridge/relay/src/main/kotlin/com/inscopexlabs/gitana/gitbridge/relay/RelayClient.kt
 */
package com.inscopexlabs.gitana.gitbridge.relay

import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class RelayEnvelopeCorrelationTest {

    private sealed class CorrelationOutcome {
        data class Resolved(val reply: RelayNavReply) : CorrelationOutcome()
        data class Refused(val reason: String) : CorrelationOutcome()
    }

    private class PendingCommandHandle(
        private val expectedCorrelationId: String,
        private val expectedDeviceId: String,
        private val expectedSessionId: String,
    ) {
        var resolvedCount: Int = 0
            private set

        val isOpen: Boolean
            get() = resolvedCount == 0

        fun tryResolve(frame: RelayFrame): CorrelationOutcome {
            if (!isOpen) {
                return CorrelationOutcome.Refused("The pending command has already been resolved")
            }
            if (frame.type != RelayFrameType.NAV_REPLY || frame.navReply == null) {
                return CorrelationOutcome.Refused("The frame is not a valid navigation reply")
            }
            if (frame.deviceId != expectedDeviceId) {
                return CorrelationOutcome.Refused("The frame belongs to another device")
            }
            if (frame.sessionId != expectedSessionId) {
                return CorrelationOutcome.Refused("The frame belongs to another session")
            }
            if (frame.correlationId != expectedCorrelationId) {
                return CorrelationOutcome.Refused("The frame does not match any open command")
            }
            resolvedCount++
            return CorrelationOutcome.Resolved(frame.navReply)
        }
    }

    private fun withPendingCommand(
        correlationId: String = EnvelopeTestFixtures.DEFAULT_CORRELATION_ID,
        deviceId: String = EnvelopeTestFixtures.DEFAULT_DEVICE_ID,
        sessionId: String = EnvelopeTestFixtures.DEFAULT_SESSION_ID,
    ): PendingCommandHandle = PendingCommandHandle(
        expectedCorrelationId = correlationId,
        expectedDeviceId = deviceId,
        expectedSessionId = sessionId,
    )

    @Test
    fun `reply with matching correlation device and session resolves pending once`() = runTest {
        val clock = TestRelayClock()
        lateinit var receiveKey: ByteArray
        val harness = MockRelayHarness(
            clock = clock,
            onUpgrade = { upgrade, h ->
                receiveKey = h.completeValidHandshake(upgrade, sessionId = EnvelopeTestFixtures.DEFAULT_SESSION_ID).toPhone
            },
        )
        val client = newClientUnderTest(harness = harness, clock = clock)
        val mapper = RelayEnvelopeMapper(clock = clock, expectedDeviceId = EnvelopeTestFixtures.DEFAULT_DEVICE_ID)
        val pending = withPendingCommand()

        val events = CopyOnWriteArrayList<RelayClientEvent>()
        val collector = launch(UnconfinedTestDispatcher(testScheduler)) {
            client.events().toList(events)
        }

        client.connect() as RelayConnectResult.Connected
        val replyJson = EnvelopeTestFixtures.validReplyJson(
            deviceId = EnvelopeTestFixtures.DEFAULT_DEVICE_ID,
            sessionId = EnvelopeTestFixtures.DEFAULT_SESSION_ID,
            seq = 2L,
            correlationId = EnvelopeTestFixtures.DEFAULT_CORRELATION_ID,
            issuedAtMillis = clock.nowMillis(),
        )
        harness.upgrades.single().socket.sendFromServer(signWireFrame(receiveKey, replyJson))
        runCurrent()

        val delivered = events.filterIsInstance<RelayClientEvent.EnvelopeReceived>().single()
        val parsed = mapper.parse(delivered.envelope.envelopeJson) as RelayFrameResult.Parsed
        val outcome = pending.tryResolve(parsed.frame)

        assertTrue(outcome is CorrelationOutcome.Resolved)
        assertEquals(200, (outcome as CorrelationOutcome.Resolved).reply.httpStatus)
        assertEquals(1, pending.resolvedCount)
        assertFalse(pending.isOpen)

        // Second delivery cannot resolve twice.
        val secondAttempt = pending.tryResolve(parsed.frame)
        assertTrue(secondAttempt is CorrelationOutcome.Refused)
        assertEquals(1, pending.resolvedCount)

        client.close()
        collector.cancel()
    }

    @Test
    fun `reply with wrong correlation does not resolve pending`() = runTest {
        val clock = TestRelayClock()
        lateinit var receiveKey: ByteArray
        val harness = MockRelayHarness(
            clock = clock,
            onUpgrade = { upgrade, h ->
                receiveKey = h.completeValidHandshake(upgrade, sessionId = EnvelopeTestFixtures.DEFAULT_SESSION_ID).toPhone
            },
        )
        val client = newClientUnderTest(harness = harness, clock = clock)
        val mapper = RelayEnvelopeMapper(clock = clock, expectedDeviceId = EnvelopeTestFixtures.DEFAULT_DEVICE_ID)
        val pending = withPendingCommand(correlationId = "corr_expected_123")

        val events = CopyOnWriteArrayList<RelayClientEvent>()
        val collector = launch(UnconfinedTestDispatcher(testScheduler)) {
            client.events().toList(events)
        }

        client.connect() as RelayConnectResult.Connected
        val wrongCorrReply = EnvelopeTestFixtures.validReplyJson(
            sessionId = EnvelopeTestFixtures.DEFAULT_SESSION_ID,
            seq = 2L,
            correlationId = "corr_wrong_999",
            issuedAtMillis = clock.nowMillis(),
        )
        harness.upgrades.single().socket.sendFromServer(signWireFrame(receiveKey, wrongCorrReply))
        runCurrent()

        val delivered = events.filterIsInstance<RelayClientEvent.EnvelopeReceived>().single()
        val parsed = mapper.parse(delivered.envelope.envelopeJson) as RelayFrameResult.Parsed
        val outcome = pending.tryResolve(parsed.frame)

        assertTrue(outcome is CorrelationOutcome.Refused)
        assertTrue(pending.isOpen)
        assertEquals(0, pending.resolvedCount)

        client.close()
        collector.cancel()
    }

    @Test
    fun `reply with wrong device id does not resolve pending`() = runTest {
        val clock = TestRelayClock()
        lateinit var receiveKey: ByteArray
        val harness = MockRelayHarness(
            clock = clock,
            onUpgrade = { upgrade, h ->
                receiveKey = h.completeValidHandshake(upgrade, sessionId = EnvelopeTestFixtures.DEFAULT_SESSION_ID).toPhone
            },
        )
        val client = newClientUnderTest(harness = harness, clock = clock)
        val pending = withPendingCommand()

        val events = CopyOnWriteArrayList<RelayClientEvent>()
        val collector = launch(UnconfinedTestDispatcher(testScheduler)) {
            client.events().toList(events)
        }

        val connected = client.connect() as RelayConnectResult.Connected
        val spoofedDeviceReply = EnvelopeTestFixtures.validReplyJson(
            deviceId = "dev_other_99",
            sessionId = EnvelopeTestFixtures.DEFAULT_SESSION_ID,
            seq = 2L,
            correlationId = EnvelopeTestFixtures.DEFAULT_CORRELATION_ID,
            issuedAtMillis = clock.nowMillis(),
        )
        harness.upgrades.single().socket.sendFromServer(signWireFrame(receiveKey, spoofedDeviceReply))
        runCurrent()

        // RelayEnvelopeMapper / RelayClient refuse device mismatch at transport boundary.
        assertTrue(connected.termination.await() is RelayFailure.DeviceMismatch)
        assertTrue(events.none { it is RelayClientEvent.EnvelopeReceived })

        // Even directly at the correlator, a mismatched deviceId is refused.
        val unguardedMapper = RelayEnvelopeMapper(clock = clock, expectedDeviceId = "")
        val parsedSpoof = (unguardedMapper.parse(spoofedDeviceReply) as RelayFrameResult.Parsed).frame
        assertTrue(pending.tryResolve(parsedSpoof) is CorrelationOutcome.Refused)
        assertTrue(pending.isOpen)

        collector.cancel()
    }

    @Test
    fun `reply with wrong session id does not resolve pending`() = runTest {
        val clock = TestRelayClock()
        lateinit var receiveKey: ByteArray
        val harness = MockRelayHarness(
            clock = clock,
            onUpgrade = { upgrade, h ->
                receiveKey = h.completeValidHandshake(upgrade, sessionId = EnvelopeTestFixtures.DEFAULT_SESSION_ID).toPhone
            },
        )
        val client = newClientUnderTest(harness = harness, clock = clock)
        val pending = withPendingCommand()

        val events = CopyOnWriteArrayList<RelayClientEvent>()
        val collector = launch(UnconfinedTestDispatcher(testScheduler)) {
            client.events().toList(events)
        }

        val connected = client.connect() as RelayConnectResult.Connected
        val wrongSessionReply = EnvelopeTestFixtures.validReplyJson(
            sessionId = "ses_other_99",
            seq = 2L,
            correlationId = "corr_wrong_999",
            issuedAtMillis = clock.nowMillis(),
        )
        harness.upgrades.single().socket.sendFromServer(signWireFrame(receiveKey, wrongSessionReply))
        runCurrent()

        // RelayClient fails closed on session_id mismatch before ReplayGuard or adapter delivery.
        assertTrue(connected.termination.await() is RelayFailure.AuthenticationFailed)
        assertTrue(events.none { it is RelayClientEvent.EnvelopeReceived })
        assertTrue(pending.isOpen)

        collector.cancel()
    }

    @Test
    fun `reply with matching correlation but mismatched session is refused`() = runTest {
        val clock = TestRelayClock()
        lateinit var receiveKey: ByteArray
        val harness = MockRelayHarness(
            clock = clock,
            onUpgrade = { upgrade, h ->
                receiveKey = h.completeValidHandshake(upgrade, sessionId = EnvelopeTestFixtures.DEFAULT_SESSION_ID).toPhone
            },
        )
        val client = newClientUnderTest(harness = harness, clock = clock)
        val pending = withPendingCommand()

        val events = CopyOnWriteArrayList<RelayClientEvent>()
        val collector = launch(UnconfinedTestDispatcher(testScheduler)) {
            client.events().toList(events)
        }

        val connected = client.connect() as RelayConnectResult.Connected
        val hijackedSessionReply = EnvelopeTestFixtures.validReplyJson(
            deviceId = EnvelopeTestFixtures.DEFAULT_DEVICE_ID,
            sessionId = "ses_hijacked_session",
            seq = 2L,
            correlationId = EnvelopeTestFixtures.DEFAULT_CORRELATION_ID,
            issuedAtMillis = clock.nowMillis(),
        )
        harness.upgrades.single().socket.sendFromServer(signWireFrame(receiveKey, hijackedSessionReply))
        runCurrent()

        assertEquals(RelayFailure.AuthenticationFailed, connected.termination.await())
        assertEquals(listOf(RelayClient.CLOSE_UNAUTHORIZED), harness.upgrades.single().socket.closeCodes)
        assertTrue(events.none { it is RelayClientEvent.EnvelopeReceived })

        // Even if the frame were presented directly to the correlator, mismatched session is refused.
        val mapper = RelayEnvelopeMapper(clock = clock, expectedDeviceId = EnvelopeTestFixtures.DEFAULT_DEVICE_ID)
        val parsed = (mapper.parse(hijackedSessionReply) as RelayFrameResult.Parsed).frame
        assertTrue(pending.tryResolve(parsed) is CorrelationOutcome.Refused)
        assertTrue(pending.isOpen)

        collector.cancel()
    }

    @Test
    fun `privacy - correlation mismatch error does not echo correlation ids`() {
        val clock = TestRelayClock()
        val mapper = RelayEnvelopeMapper(clock = clock, expectedDeviceId = EnvelopeTestFixtures.DEFAULT_DEVICE_ID)
        val expectedCorr = "corr_secret_expected_ABC123"
        val receivedCorr = "corr_secret_received_XYZ789"
        val expectedSession = "ses_secret_expected_111"
        val receivedSession = "ses_secret_forged_222"

        val pending = withPendingCommand(
            correlationId = expectedCorr,
            deviceId = EnvelopeTestFixtures.DEFAULT_DEVICE_ID,
            sessionId = expectedSession,
        )

        val mismatchedCorrFrame = (
            mapper.parse(
                EnvelopeTestFixtures.validReplyJson(
                    sessionId = expectedSession,
                    seq = 2L,
                    correlationId = receivedCorr,
                ),
            ) as RelayFrameResult.Parsed
            ).frame
        val corrRefusal = pending.tryResolve(mismatchedCorrFrame) as CorrelationOutcome.Refused

        val mismatchedSessionFrame = (
            mapper.parse(
                EnvelopeTestFixtures.validReplyJson(
                    sessionId = receivedSession,
                    seq = 3L,
                    correlationId = expectedCorr,
                ),
            ) as RelayFrameResult.Parsed
            ).frame
        val sessionRefusal = pending.tryResolve(mismatchedSessionFrame) as CorrelationOutcome.Refused

        val surface = listOf(
            corrRefusal.reason,
            corrRefusal.toString(),
            sessionRefusal.reason,
            sessionRefusal.toString(),
            RelayFailure.AuthenticationFailed.error.message,
            RelayFailure.DeviceMismatch.error.message,
        ).joinToString("|")

        assertNoSecretLeaks(
            surface,
            listOf(expectedCorr, receivedCorr, expectedSession, receivedSession),
        )
    }
}
