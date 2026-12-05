/**
 * E4 — Drops are non-fatal and never reach the adapter; violations are
 * refused as specified.
 *
 * Plan reference: §9 "Deficiencies" item 7.
 * Primary sources: bridge/relay/src/main/kotlin/com/inscopexlabs/gitana/gitbridge/relay/RelayClient.kt
 *                  bridge/relay/src/main/kotlin/com/inscopexlabs/gitana/gitbridge/relay/ReplayGuard.kt
 *
 * Contract (`ReplayGuard.kt` & `RelayClient.kt`):
 *   - DROP path (duplicate seq, expired frame, unknown frame type):
 *     non-fatal; `FrameDropped` emitted, zero `EnvelopeReceived`, zero
 *     `Disconnected`, socket stays open and healthy for subsequent traffic.
 *   - REFUSE path (replay seq < highest, lifetime violation, seq gap > 64):
 *     fatal; `Disconnected(ReplayDetected)` emitted, socket closed with `4401`,
 *     zero `EnvelopeReceived`.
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
class RelayReplayAdapterBoundaryTest {

    private fun setupConnectedClient(
        clock: TestRelayClock = TestRelayClock(),
    ): Triple<RelayClient, MockRelayHarness, Pair<() -> RelayMac.Keys, CopyOnWriteArrayList<RelayClientEvent>>> {
        lateinit var keys: RelayMac.Keys
        val harness = MockRelayHarness(
            clock = clock,
            onUpgrade = { upgrade, h ->
                keys = h.completeValidHandshake(upgrade, sessionId = EnvelopeTestFixtures.DEFAULT_SESSION_ID)
            },
        )
        val client = newClientUnderTest(harness = harness, clock = clock)
        val events = CopyOnWriteArrayList<RelayClientEvent>()
        return Triple(client, harness, ({ keys } to events))
    }

    @Test
    fun `duplicate frame is dropped without emitting to downstream`() = runTest {
        val clock = TestRelayClock()
        val (client, harness, keyEvents) = setupConnectedClient(clock)
        val (getKeys, events) = keyEvents
        val collector = launch(UnconfinedTestDispatcher(testScheduler)) {
            client.events().toList(events)
        }

        val connected = client.connect() as RelayConnectResult.Connected
        val keys = getKeys()
        val frame2 = EnvelopeTestFixtures.validCommandJson(
            sessionId = EnvelopeTestFixtures.DEFAULT_SESSION_ID,
            seq = 2L,
            issuedAtMillis = clock.nowMillis(),
        )
        val signed2 = signWireFrame(keys.toPhone, frame2)
        val socket = harness.upgrades.single().socket

        socket.sendFromServer(signed2)
        socket.sendFromServer(signed2)
        runCurrent()

        val received = events.filterIsInstance<RelayClientEvent.EnvelopeReceived>()
        val dropped = events.filterIsInstance<RelayClientEvent.FrameDropped>()
        assertEquals(1, received.size)
        assertEquals(2L, received.single().envelope.seq)
        assertEquals(1, dropped.size)
        assertTrue(dropped.single().failure is RelayFailure.DuplicateFrame)
        assertFalse(connected.termination.isCompleted)

        client.close()
        collector.cancel()
    }

    @Test
    fun `expired frame is dropped without emitting to downstream`() = runTest {
        val clock = TestRelayClock()
        val (client, harness, keyEvents) = setupConnectedClient(clock)
        val (getKeys, events) = keyEvents
        val collector = launch(UnconfinedTestDispatcher(testScheduler)) {
            client.events().toList(events)
        }

        val connected = client.connect() as RelayConnectResult.Connected
        val keys = getKeys()
        val expiredFrame = EnvelopeTestFixtures.validCommandJson(
            sessionId = EnvelopeTestFixtures.DEFAULT_SESSION_ID,
            seq = 2L,
            issuedAtMillis = clock.nowMillis() - 10_000L,
            expiresAtMillis = clock.nowMillis() - 1L,
        )
        harness.upgrades.single().socket.sendFromServer(signWireFrame(keys.toPhone, expiredFrame))
        runCurrent()

        assertTrue(events.none { it is RelayClientEvent.EnvelopeReceived })
        val dropped = events.filterIsInstance<RelayClientEvent.FrameDropped>().single()
        assertEquals(RelayFailure.SessionExpired, dropped.failure)
        assertFalse(connected.termination.isCompleted)

        client.close()
        collector.cancel()
    }

    @Test
    fun `dropped frame does not surface fatal error and session stays healthy`() = runTest {
        val clock = TestRelayClock()
        val (client, harness, keyEvents) = setupConnectedClient(clock)
        val (getKeys, events) = keyEvents
        val collector = launch(UnconfinedTestDispatcher(testScheduler)) {
            client.events().toList(events)
        }

        val connected = client.connect() as RelayConnectResult.Connected
        val keys = getKeys()
        val socket = harness.upgrades.single().socket

        // Drop an expired frame (seq 2 not consumed)
        val expired2 = EnvelopeTestFixtures.validCommandJson(
            sessionId = EnvelopeTestFixtures.DEFAULT_SESSION_ID,
            seq = 2L,
            issuedAtMillis = clock.nowMillis() - 5_000L,
            expiresAtMillis = clock.nowMillis(),
        )
        socket.sendFromServer(signWireFrame(keys.toPhone, expired2))

        // Accept fresh seq 2, then duplicate seq 2
        val fresh2 = EnvelopeTestFixtures.validCommandJson(
            sessionId = EnvelopeTestFixtures.DEFAULT_SESSION_ID,
            seq = 2L,
            issuedAtMillis = clock.nowMillis(),
        )
        val signedFresh2 = signWireFrame(keys.toPhone, fresh2)
        socket.sendFromServer(signedFresh2)
        socket.sendFromServer(signedFresh2)
        runCurrent()

        // No Disconnected, socket not closed, termination not completed
        assertTrue(events.none { it is RelayClientEvent.Disconnected })
        assertFalse(connected.termination.isCompleted)
        assertFalse(socket.closed)
        assertTrue(socket.closeCodes.isEmpty())

        // Subsequent inbound seq 3 and outbound reply both succeed normally.
        val fresh3 = EnvelopeTestFixtures.validCommandJson(
            sessionId = EnvelopeTestFixtures.DEFAULT_SESSION_ID,
            seq = 3L,
            issuedAtMillis = clock.nowMillis(),
        )
        socket.sendFromServer(signWireFrame(keys.toPhone, fresh3))
        runCurrent()

        val receivedSeqs = events.filterIsInstance<RelayClientEvent.EnvelopeReceived>().map { it.envelope.seq }
        assertEquals(listOf(2L, 3L), receivedSeqs)

        val outReply = EnvelopeTestFixtures.validReplyJson(
            sessionId = EnvelopeTestFixtures.DEFAULT_SESSION_ID,
            seq = client.nextOutboundSeq(),
            issuedAtMillis = clock.nowMillis(),
        )
        assertTrue(client.send(outReply) is RelaySendResult.Sent)

        client.close()
        collector.cancel()
    }

    @Test
    fun `replay outside window is refused with typed error`() = runTest {
        val clock = TestRelayClock()
        val (client, harness, keyEvents) = setupConnectedClient(clock)
        val (getKeys, events) = keyEvents
        val collector = launch(UnconfinedTestDispatcher(testScheduler)) {
            client.events().toList(events)
        }

        val connected = client.connect() as RelayConnectResult.Connected
        val keys = getKeys()
        val socket = harness.upgrades.single().socket

        val frame2 = EnvelopeTestFixtures.validCommandJson(
            sessionId = EnvelopeTestFixtures.DEFAULT_SESSION_ID,
            seq = 2L,
            issuedAtMillis = clock.nowMillis(),
        )
        val frame3 = EnvelopeTestFixtures.validCommandJson(
            sessionId = EnvelopeTestFixtures.DEFAULT_SESSION_ID,
            seq = 3L,
            issuedAtMillis = clock.nowMillis(),
        )
        socket.sendFromServer(signWireFrame(keys.toPhone, frame2))
        socket.sendFromServer(signWireFrame(keys.toPhone, frame3))
        // Replaying seq 2 after seq 3 was accepted must be refused (fatal), never dropped.
        socket.sendFromServer(signWireFrame(keys.toPhone, frame2))
        runCurrent()

        val termination = connected.termination.await()
        assertTrue("Expected ReplayDetected, got $termination", termination is RelayFailure.ReplayDetected)
        assertEquals(listOf(RelayClient.CLOSE_UNAUTHORIZED), socket.closeCodes)
        assertEquals(listOf(2L, 3L), events.filterIsInstance<RelayClientEvent.EnvelopeReceived>().map { it.envelope.seq })
        assertTrue(events.none { it is RelayClientEvent.FrameDropped })
        assertTrue(events.any { it is RelayClientEvent.Disconnected && it.failure is RelayFailure.ReplayDetected })

        collector.cancel()
    }

    @Test
    fun `lifetime violation is refused with typed error`() = runTest {
        val clock = TestRelayClock()
        val (client, harness, keyEvents) = setupConnectedClient(clock)
        val (getKeys, events) = keyEvents
        val collector = launch(UnconfinedTestDispatcher(testScheduler)) {
            client.events().toList(events)
        }

        val connected = client.connect() as RelayConnectResult.Connected
        val keys = getKeys()
        val socket = harness.upgrades.single().socket

        // Lifetime = 300_001 ms (1 ms past 300_000 ms limit) -> ReplayGuard.evaluate returns Reject -> fatal ReplayDetected.
        val overLifetime = EnvelopeTestFixtures.validCommandJson(
            sessionId = EnvelopeTestFixtures.DEFAULT_SESSION_ID,
            seq = 2L,
            issuedAtMillis = clock.nowMillis(),
            expiresAtMillis = clock.nowMillis() + 300_001L,
        )
        socket.sendFromServer(signWireFrame(keys.toPhone, overLifetime))
        runCurrent()

        val termination = connected.termination.await()
        assertTrue("Expected ReplayDetected, got $termination", termination is RelayFailure.ReplayDetected)
        assertEquals(listOf(RelayClient.CLOSE_UNAUTHORIZED), socket.closeCodes)
        assertTrue(events.none { it is RelayClientEvent.EnvelopeReceived })
        assertTrue(events.none { it is RelayClientEvent.FrameDropped })

        collector.cancel()
    }

    @Test
    fun `sequence gap outside window is refused with typed error`() = runTest {
        val clock = TestRelayClock()
        val (client, harness, keyEvents) = setupConnectedClient(clock)
        val (getKeys, events) = keyEvents
        val collector = launch(UnconfinedTestDispatcher(testScheduler)) {
            client.events().toList(events)
        }

        val connected = client.connect() as RelayConnectResult.Connected
        val keys = getKeys()
        val socket = harness.upgrades.single().socket

        // Handshake consumed seq = 1. Max accepted step is +64 (seq = 65); seq = 66 is outside the window.
        val outsideWindow = EnvelopeTestFixtures.validCommandJson(
            sessionId = EnvelopeTestFixtures.DEFAULT_SESSION_ID,
            seq = 66L,
            issuedAtMillis = clock.nowMillis(),
        )
        socket.sendFromServer(signWireFrame(keys.toPhone, outsideWindow))
        runCurrent()

        val termination = connected.termination.await()
        assertTrue("Expected ReplayDetected, got $termination", termination is RelayFailure.ReplayDetected)
        assertEquals(listOf(RelayClient.CLOSE_UNAUTHORIZED), socket.closeCodes)
        assertTrue(events.none { it is RelayClientEvent.EnvelopeReceived })

        collector.cancel()
    }

    @Test
    fun `privacy - drop and refusal paths do not leak frame content`() = runTest {
        val clock = TestRelayClock()
        val secretCapability = "cap_AbCdEfGhIjKlMnOpQrStUv"
        val secretParam = "?token=ghp_PrivateQuerySecret999"
        val secretBody = "CONFIDENTIAL_PANEL_LINE_XYZ"

        val (client, harness, keyEvents) = setupConnectedClient(clock)
        val (getKeys, events) = keyEvents
        val collector = launch(UnconfinedTestDispatcher(testScheduler)) {
            client.events().toList(events)
        }

        val connected = client.connect() as RelayConnectResult.Connected
        val keys = getKeys()
        val socket = harness.upgrades.single().socket

        // 1) Trigger expired drop carrying secrets
        val expiredSecret = EnvelopeTestFixtures.validCommandJson(
            sessionId = EnvelopeTestFixtures.DEFAULT_SESSION_ID,
            seq = 2L,
            capability = secretCapability,
            paramsJson = """[{"name":"q","value":"$secretParam"},{"name":"body","value":"$secretBody"}]""",
            issuedAtMillis = clock.nowMillis() - 10_000L,
            expiresAtMillis = clock.nowMillis() - 1_000L,
        )
        socket.sendFromServer(signWireFrame(keys.toPhone, expiredSecret))

        // 2) Accept seq 2, then duplicate seq 2 carrying secrets
        val fresh2 = EnvelopeTestFixtures.validCommandJson(
            sessionId = EnvelopeTestFixtures.DEFAULT_SESSION_ID,
            seq = 2L,
            capability = secretCapability,
            paramsJson = """[{"name":"q","value":"$secretParam"},{"name":"body","value":"$secretBody"}]""",
            issuedAtMillis = clock.nowMillis(),
        )
        val signedFresh2 = signWireFrame(keys.toPhone, fresh2)
        socket.sendFromServer(signedFresh2)
        socket.sendFromServer(signedFresh2)

        // 3) Trigger fatal replay refusal carrying secrets
        val gapRefusal = EnvelopeTestFixtures.validCommandJson(
            sessionId = EnvelopeTestFixtures.DEFAULT_SESSION_ID,
            seq = 100L,
            capability = secretCapability,
            paramsJson = """[{"name":"q","value":"$secretParam"},{"name":"body","value":"$secretBody"}]""",
            issuedAtMillis = clock.nowMillis(),
        )
        socket.sendFromServer(signWireFrame(keys.toPhone, gapRefusal))
        runCurrent()

        val failure = connected.termination.await()
        val dropEvents = events.filterIsInstance<RelayClientEvent.FrameDropped>()
        val disconnectEvents = events.filterIsInstance<RelayClientEvent.Disconnected>()

        val sanitizedSurface = buildString {
            dropEvents.forEach {
                append(it.failure.toString())
                append('|')
                append(it.failure.error.message)
                append('|')
            }
            disconnectEvents.forEach {
                append(it.failure.toString())
                append('|')
                append(it.failure.error.message)
                append('|')
            }
            append(failure.toString())
            append('|')
            append(failure.error.message)
            append('|')
            append(socket.closeReasons.joinToString("|"))
        }

        assertEquals(2, dropEvents.size)
        assertEquals(1, disconnectEvents.size)
        assertNoSecretLeaks(
            sanitizedSurface,
            listOf(
                secretCapability,
                secretParam,
                secretBody,
                TestCredentialSource.defaultCredentialBase64(),
            ),
        )
        collector.cancel()
    }
}
