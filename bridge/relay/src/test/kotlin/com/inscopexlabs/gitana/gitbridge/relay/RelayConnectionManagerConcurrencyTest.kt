/**
 * E3 — Cancellation, stale socket closure, and prevention of duplicate active sessions.
 */
package com.inscopexlabs.gitana.gitbridge.relay

import java.io.IOException
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class RelayConnectionManagerConcurrencyTest {

    @Test
    fun `two concurrent connect calls create at most one active socket`() = runTest {
        val clock = TestRelayClock()
        val firstOpened = CompletableDeferred<RecordedUpgrade>()
        val harness = MockRelayHarness(
            clock = clock,
            onUpgrade = { upgrade, _ ->
                upgrade.socket.openFromServer()
                firstOpened.complete(upgrade)
            },
        )
        val client = newClientUnderTest(harness = harness, clock = clock)

        val first = async { client.connect() }
        runCurrent()
        val upgrade = firstOpened.await()

        // Second concurrent connect() while first handshake is still in progress must not open a second socket.
        val second = client.connect()
        assertEquals(RelayConnectResult.Failed(RelayFailure.AlreadyConnected), second)
        assertEquals(1, harness.openerCalls.get())

        harness.completeValidHandshake(upgrade, sessionId = "ses_single")
        val firstResult = first.await()
        assertTrue(firstResult is RelayConnectResult.Connected)
    }

    @Test
    fun `second connect and duplicate manager start do not open a second socket`() = runTest {
        val clock = TestRelayClock()
        val harness = MockRelayHarness(clock = clock)
        val client = newClientUnderTest(harness = harness, clock = clock)

        assertTrue(client.connect() is RelayConnectResult.Connected)
        val second = client.connect()
        assertEquals(RelayConnectResult.Failed(RelayFailure.AlreadyConnected), second)
        assertEquals(1, harness.openerCalls.get())

        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = TestScope(dispatcher)
        val managerHarness = MockRelayHarness(clock = clock)
        val manager = RelayConnectionManager(
            client = newClientUnderTest(harness = managerHarness, clock = clock),
            scope = scope,
            clock = clock,
            random = TestRelayRandom(),
        )
        manager.start()
        scope.runCurrent()
        manager.start()
        scope.runCurrent()

        assertEquals(1, managerHarness.openerCalls.get())
        manager.stop()
    }

    @Test
    fun `closing or failing a stale socket does not affect the current socket`() = runTest {
        val clock = TestRelayClock()
        val harness = MockRelayHarness(clock = clock)
        val client = newClientUnderTest(harness = harness, clock = clock)

        val s1 = client.connect() as RelayConnectResult.Connected
        assertEquals("ses_test_1", s1.sessionId)
        val oldSocket = harness.upgrades[0].socket
        oldSocket.closeFromServer()
        s1.termination.await()

        val s2 = client.connect() as RelayConnectResult.Connected
        assertEquals("ses_test_2", s2.sessionId)
        assertFalse(s2.termination.isCompleted)

        // Fire stale callbacks on socket 1: close, failure, late onOpen, binary frame.
        oldSocket.openFromServer()
        oldSocket.closeFromServer(RelayClient.CLOSE_UNAUTHORIZED, "stale auth")
        oldSocket.failFromServer(IOException("stale transport"))
        oldSocket.sendFromServer("corrupt_from_stale_socket")

        // Session 2 must remain open and able to send frames cleanly.
        assertFalse(s2.termination.isCompleted)
        val sent = client.send(buildNavReplyJson(sessionId = "ses_test_2", seq = 1L, issuedAtMillis = clock.nowMillis()))
        assertTrue(sent is RelaySendResult.Sent)
    }

    @Test
    fun `cancel during handshake closes socket cleanly and allows later reconnect`() = runTest {
        val clock = TestRelayClock()
        var pendingCount = 0
        val firstOpened = CompletableDeferred<FakeRelayWebSocket>()
        val harness = MockRelayHarness(
            clock = clock,
            onUpgrade = { upgrade, h ->
                pendingCount++
                if (pendingCount == 1) {
                    upgrade.socket.openFromServer()
                    firstOpened.complete(upgrade.socket)
                } else {
                    h.completeValidHandshake(upgrade, sessionId = "ses_after_cancel")
                }
            },
        )
        val client = newClientUnderTest(harness = harness, clock = clock)

        val job = launch { client.connect() }
        runCurrent()
        val socket1 = firstOpened.await()

        job.cancel()
        job.join()

        assertTrue(socket1.closed)
        assertEquals(listOf(RelayClient.CLOSE_NORMAL), socket1.closeCodes.toList())

        // Subsequent connect succeeds cleanly without stale connection state.
        val recovered = client.connect() as RelayConnectResult.Connected
        assertEquals("ses_after_cancel", recovered.sessionId)
    }

    @Test
    fun `failure or close while write is in-flight does not corrupt state on reconnect`() = runTest {
        val clock = TestRelayClock()
        val harness = MockRelayHarness(clock = clock)
        val client = newClientUnderTest(harness = harness, clock = clock)

        assertTrue(client.connect() is RelayConnectResult.Connected)
        val socket1 = harness.upgrades[0].socket
        socket1.sendResult = false

        val failedSend = client.send(buildNavReplyJson(sessionId = "ses_test_1", seq = 1L, issuedAtMillis = clock.nowMillis()))
        assertTrue(failedSend is RelaySendResult.Failed)
        assertTrue((failedSend as RelaySendResult.Failed).failure is RelayFailure.Transport)

        client.close()
        val reconnected = client.connect() as RelayConnectResult.Connected
        assertEquals("ses_test_2", reconnected.sessionId)
        // Because seq 1 failed to send on session 1, lastSentSeq remained untouched and seq 1 sends cleanly on session 2.
        val healthySend = client.send(buildNavReplyJson(sessionId = "ses_test_2", seq = 1L, issuedAtMillis = clock.nowMillis()))
        assertTrue(healthySend is RelaySendResult.Sent)
    }

    @Test
    fun `cancel does not leave pending backoff timers running`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = TestScope(dispatcher)
        val harness = MockRelayHarness(
            onUpgrade = { upgrade, _ -> upgrade.socket.failFromServer(IOException("offline")) },
        )
        val manager = RelayConnectionManager(
            client = newClientUnderTest(harness = harness),
            scope = scope,
            clock = TestRelayClock(),
            random = TestRelayRandom(doubleValues = listOf(1.0)),
            initialBackoffMillis = 500L,
        )

        manager.start()
        scope.runCurrent()
        assertEquals(1, harness.openerCalls.get())
        assertTrue(manager.state.value is RelayConnectionState.Reconnecting)

        manager.stop()
        scope.advanceTimeBy(300_000L)
        scope.runCurrent()

        assertEquals(1, harness.openerCalls.get())
        assertEquals(RelayConnectionState.Stopped, manager.state.value)
    }

    @Test
    fun `concurrent close and stop from multiple coroutines are idempotent`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = TestScope(dispatcher)
        val harness = MockRelayHarness()
        val client = newClientUnderTest(harness = harness)
        val manager = RelayConnectionManager(
            client = client,
            scope = scope,
            clock = TestRelayClock(),
            random = TestRelayRandom(),
        )

        manager.start()
        scope.runCurrent()
        val socket = harness.upgrades.single().socket

        val stopJobs = (1..8).map {
            async { manager.stop() }
        }
        stopJobs.awaitAll()

        assertEquals(RelayConnectionState.Stopped, manager.state.value)
        assertEquals(1, socket.closeCodes.size)
        assertEquals(RelayClient.CLOSE_NORMAL, socket.closeCodes.single())
    }

    @Test
    fun `privacy - concurrency-related failures contain no credential, MAC key, or nonce`() = runTest {
        val credB64 = TestCredentialSource.defaultCredentialBase64()
        val nonce = ByteArray(32) { 0x19 }
        val nonceB64 = Base64.getUrlEncoder().withoutPadding().encodeToString(nonce)
        val harness = MockRelayHarness(
            onUpgrade = { upgrade, _ -> upgrade.socket.openFromServer() },
        )
        val client = newClientUnderTest(
            harness = harness,
            random = TestRelayRandom(nonceBytesProvider = { nonce }),
        )
        val failures = CopyOnWriteArrayList<RelayFailure>()
        val job = launch {
            val res = client.connect()
            if (res is RelayConnectResult.Failed) failures += res.failure
        }
        runCurrent()
        val second = client.connect() as RelayConnectResult.Failed
        failures += second.failure
        job.cancel()
        job.join()

        failures.forEach { failure ->
            assertNoSecretLeaks(
                failure.toString() + "|" + failure.error.message,
                listOf(credB64, nonceB64),
            )
        }
    }
}
