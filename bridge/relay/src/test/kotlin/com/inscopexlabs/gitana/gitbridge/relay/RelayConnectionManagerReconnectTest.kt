/**
 * E3 — Reconnect with fresh handshake material; backoff respects bounds.
 *
 * Uses `kotlinx.coroutines.test` virtual time for deterministic verification.
 */
package com.inscopexlabs.gitana.gitbridge.relay

import java.io.IOException
import java.util.Base64
import kotlinx.coroutines.ExperimentalCoroutinesApi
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
class RelayConnectionManagerReconnectTest {

    private fun newManagerUnderTest(
        harness: MockRelayHarness,
        scope: TestScope,
        clock: TestRelayClock = TestRelayClock(),
        random: RelayRandom = TestRelayRandom(doubleValues = listOf(1.0)),
        configProvider: () -> RelayConfig = { fakeRelayConfig() },
        maxAttempts: Int = 5,
        initialBackoffMillis: Long = 1_000L,
        backoffMultiplier: Double = 2.0,
        maxBackoffMillis: Long = 30_000L,
    ): RelayConnectionManager {
        val client = newClientUnderTest(
            harness = harness,
            configProvider = configProvider,
            clock = clock,
            random = random,
        )
        return RelayConnectionManager(
            client = client,
            scope = scope,
            clock = clock,
            random = random,
            maxAttempts = maxAttempts,
            initialBackoffMillis = initialBackoffMillis,
            backoffMultiplier = backoffMultiplier,
            maxBackoffMillis = maxBackoffMillis,
        )
    }

    @Test
    fun `reconnect after socket close generates fresh device nonce and fresh session id`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val managerScope = TestScope(dispatcher)
        val clock = TestRelayClock()
        val harness = MockRelayHarness(clock = clock)
        val manager = newManagerUnderTest(
            harness = harness,
            scope = managerScope,
            clock = clock,
            random = TestRelayRandom(doubleValues = listOf(1.0)),
            initialBackoffMillis = 500L,
        )

        manager.start()
        managerScope.runCurrent()
        assertEquals(RelayConnectionState.Connected("ses_test_1"), manager.state.value)
        val nonce1 = harness.upgrades[0].deviceNonceBytes!!

        // Drop socket 1; advance exactly backoff delay (500ms) -> reconnects with fresh nonce & session 2.
        harness.upgrades[0].socket.closeFromServer()
        managerScope.runCurrent()
        assertEquals(RelayConnectionState.Reconnecting(1, 500L), manager.state.value)

        managerScope.advanceTimeBy(500L)
        managerScope.runCurrent()
        assertEquals(RelayConnectionState.Connected("ses_test_2"), manager.state.value)
        assertEquals(2, harness.upgrades.size)

        val nonce2 = harness.upgrades[1].deviceNonceBytes!!
        assertFalse("Reconnect must generate a fresh device nonce", nonce1.contentEquals(nonce2))
        manager.stop()
    }

    @Test
    fun `reconnect does not replay pending frames from prior session`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val managerScope = TestScope(dispatcher)
        val clock = TestRelayClock()
        val harness = MockRelayHarness(clock = clock)
        val client = newClientUnderTest(
            harness = harness,
            clock = clock,
            random = TestRelayRandom(doubleValues = listOf(1.0)),
        )
        val manager = RelayConnectionManager(
            client = client,
            scope = managerScope,
            clock = clock,
            random = TestRelayRandom(doubleValues = listOf(1.0)),
            initialBackoffMillis = 500L,
        )

        manager.start()
        managerScope.runCurrent()
        val socket1 = harness.upgrades[0].socket
        socket1.sendResult = false
        val failedSend = client.send(buildNavReplyJson(sessionId = "ses_test_1", seq = 1L, issuedAtMillis = clock.nowMillis()))
        assertTrue(failedSend is RelaySendResult.Failed)

        socket1.closeFromServer()
        managerScope.advanceTimeBy(500L)
        managerScope.runCurrent()

        assertEquals(RelayConnectionState.Connected("ses_test_2"), manager.state.value)
        assertEquals(0, harness.upgrades[1].socket.sentTexts.size)
        manager.stop()
    }

    @Test
    fun `backoff delays respect configured boundary timing in virtual time`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val managerScope = TestScope(dispatcher)
        val harness = MockRelayHarness(
            onUpgrade = { upgrade, _ ->
                upgrade.socket.failFromServer(IOException("down"))
            },
        )
        val manager = newManagerUnderTest(
            harness = harness,
            scope = managerScope,
            random = TestRelayRandom(doubleValues = listOf(1.0)),
            initialBackoffMillis = 1_000L,
            backoffMultiplier = 2.0,
            maxBackoffMillis = 30_000L,
        )

        manager.start()
        managerScope.runCurrent()
        assertEquals(1, harness.openerCalls.get())
        assertEquals(RelayConnectionState.Reconnecting(1, 1_000L), manager.state.value)

        // At delay - 1 ms, no retry has fired yet.
        managerScope.advanceTimeBy(999L)
        managerScope.runCurrent()
        assertEquals(1, harness.openerCalls.get())

        // At exact 1_000ms boundary, attempt 2 runs.
        managerScope.advanceTimeBy(1L)
        managerScope.runCurrent()
        assertEquals(2, harness.openerCalls.get())
        assertEquals(RelayConnectionState.Reconnecting(2, 2_000L), manager.state.value)

        // At 1_999ms into second backoff, still 2 attempts.
        managerScope.advanceTimeBy(1_999L)
        managerScope.runCurrent()
        assertEquals(2, harness.openerCalls.get())

        managerScope.advanceTimeBy(1L)
        managerScope.runCurrent()
        assertEquals(3, harness.openerCalls.get())
        manager.stop()
    }

    @Test
    fun `backoff delays never exceed configured maximum`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val managerScope = TestScope(dispatcher)
        val harness = MockRelayHarness()
        val manager = newManagerUnderTest(
            harness = harness,
            scope = managerScope,
            random = TestRelayRandom(doubleValues = listOf(1.0)),
            maxAttempts = 10,
            initialBackoffMillis = 1_000L,
            backoffMultiplier = 4.0,
            maxBackoffMillis = 5_000L,
        )

        assertEquals(1_000L, manager.backoffDelayMillis(1))
        assertEquals(4_000L, manager.backoffDelayMillis(2))
        for (attempt in 3..10) {
            assertEquals(5_000L, manager.backoffDelayMillis(attempt))
        }
    }

    @Test
    fun `backoff jitter stays within full-jitter bounds`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val managerScope = TestScope(dispatcher)
        val harness = MockRelayHarness()
        val samples = listOf(0.0, 0.25, 0.5, 0.999)
        val manager = newManagerUnderTest(
            harness = harness,
            scope = managerScope,
            random = TestRelayRandom(doubleValues = samples),
            initialBackoffMillis = 1_000L,
            backoffMultiplier = 2.0,
            maxBackoffMillis = 8_000L,
        )

        val attempt1Delays = samples.map { manager.backoffDelayMillis(1) }
        assertTrue(attempt1Delays.all { it in 0L..1_000L })
        assertEquals(listOf(0L, 250L, 500L, 999L), attempt1Delays)
    }

    @Test
    fun `backoff stops on successful connection`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val managerScope = TestScope(dispatcher)
        val clock = TestRelayClock()
        val harness = MockRelayHarness(
            clock = clock,
            onUpgrade = { upgrade, h ->
                if (upgrade.attemptIndex == 1) {
                    upgrade.socket.failFromServer(IOException("first fails"))
                } else {
                    h.completeValidHandshake(upgrade, sessionId = "ses_recovered")
                }
            },
        )
        val manager = newManagerUnderTest(
            harness = harness,
            scope = managerScope,
            clock = clock,
            initialBackoffMillis = 500L,
        )

        manager.start()
        managerScope.runCurrent()
        assertEquals(1, harness.openerCalls.get())

        managerScope.advanceTimeBy(500L)
        managerScope.runCurrent()
        assertEquals(2, harness.openerCalls.get())
        assertEquals(RelayConnectionState.Connected("ses_recovered"), manager.state.value)

        // Advance time far forward; no additional attempts happen while connected.
        managerScope.advanceTimeBy(120_000L)
        managerScope.runCurrent()
        assertEquals(2, harness.openerCalls.get())
        manager.stop()
    }

    @Test
    fun `backoff stops on cancellation and runtime disable`() = runTest {
        // Case 1: stop() cancellation during backoff.
        val dispatcher1 = StandardTestDispatcher(testScheduler)
        val scope1 = TestScope(dispatcher1)
        val harness1 = MockRelayHarness(
            onUpgrade = { upgrade, _ -> upgrade.socket.failFromServer(IOException("down")) },
        )
        val manager1 = newManagerUnderTest(harness = harness1, scope = scope1, initialBackoffMillis = 1_000L)
        manager1.start()
        scope1.runCurrent()
        assertTrue(manager1.state.value is RelayConnectionState.Reconnecting)

        manager1.stop()
        scope1.advanceTimeBy(60_000L)
        scope1.runCurrent()
        assertEquals(1, harness1.openerCalls.get())
        assertEquals(RelayConnectionState.Stopped, manager1.state.value)

        // Case 2: runtime disable during backoff.
        val dispatcher2 = StandardTestDispatcher(testScheduler)
        val scope2 = TestScope(dispatcher2)
        var config = fakeRelayConfig(enabled = true)
        val harness2 = MockRelayHarness(
            onUpgrade = { upgrade, _ -> upgrade.socket.failFromServer(IOException("down")) },
        )
        val manager2 = newManagerUnderTest(
            harness = harness2,
            scope = scope2,
            configProvider = { config },
            initialBackoffMillis = 1_000L,
        )
        manager2.start()
        scope2.runCurrent()
        assertEquals(1, harness2.openerCalls.get())

        config = fakeRelayConfig(enabled = false)
        scope2.advanceTimeBy(60_000L)
        scope2.runCurrent()
        assertEquals(1, harness2.openerCalls.get())
        assertEquals(RelayConnectionState.Stopped, manager2.state.value)
    }

    @Test
    fun `backoff counter resets after successful connection and retry exhaustion stops at Failed`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = TestScope(dispatcher)
        val clock = TestRelayClock()
        val harness = MockRelayHarness(
            clock = clock,
            onUpgrade = { upgrade, h ->
                when (upgrade.attemptIndex) {
                    1, 2 -> upgrade.socket.failFromServer(IOException("initial outage"))
                    3 -> h.completeValidHandshake(upgrade, sessionId = "ses_up")
                    else -> upgrade.socket.failFromServer(IOException("second outage"))
                }
            },
        )
        val manager = newManagerUnderTest(
            harness = harness,
            scope = scope,
            clock = clock,
            random = TestRelayRandom(doubleValues = listOf(1.0)),
            maxAttempts = 3,
            initialBackoffMillis = 1_000L,
            backoffMultiplier = 2.0,
        )

        manager.start()
        scope.runCurrent()
        // Attempt 1 fails -> backoff 1000ms
        assertEquals(RelayConnectionState.Reconnecting(1, 1_000L), manager.state.value)
        scope.advanceTimeBy(1_000L)
        scope.runCurrent()
        // Attempt 2 fails -> backoff 2000ms
        assertEquals(RelayConnectionState.Reconnecting(2, 2_000L), manager.state.value)
        scope.advanceTimeBy(2_000L)
        scope.runCurrent()
        // Attempt 3 succeeds -> counter reset to 0!
        assertEquals(RelayConnectionState.Connected("ses_up"), manager.state.value)

        // Drop the active session -> next failure starts fresh at attempt 1 (1000ms, NOT 4000ms)!
        harness.upgrades[2].socket.closeFromServer()
        scope.runCurrent()
        assertEquals(RelayConnectionState.Reconnecting(1, 1_000L), manager.state.value)

        // Advance through fresh budget of 3 attempts until exhausted.
        scope.advanceTimeBy(1_000L) // attempt 4 (cycle attempt 2)
        scope.runCurrent()
        assertEquals(RelayConnectionState.Reconnecting(2, 2_000L), manager.state.value)
        scope.advanceTimeBy(2_000L) // attempt 5 (cycle attempt 3) -> reaches maxAttempts=3, stops at Failed!
        scope.runCurrent()

        assertEquals(5, harness.openerCalls.get())
        assertTrue(manager.state.value is RelayConnectionState.Failed)
    }

    @Test
    fun `privacy - reconnect states and failures contain no credential, MAC key, or nonce`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = TestScope(dispatcher)
        val credB64 = TestCredentialSource.defaultCredentialBase64()
        val nonce = ByteArray(32) { 0x2A }
        val nonceB64 = Base64.getUrlEncoder().withoutPadding().encodeToString(nonce)
        val harness = MockRelayHarness(
            onUpgrade = { upgrade, _ ->
                upgrade.socket.failFromServer(IOException("Fail containing $credB64 and $nonceB64"))
            },
        )
        val manager = newManagerUnderTest(
            harness = harness,
            scope = scope,
            random = TestRelayRandom(nonceBytesProvider = { nonce }, doubleValues = listOf(1.0)),
            maxAttempts = 2,
            initialBackoffMillis = 100L,
        )
        manager.start()
        scope.advanceTimeBy(200L)
        scope.runCurrent()

        val stateText = manager.state.value.toString()
        assertNoSecretLeaks(stateText, listOf(credB64, nonceB64))
    }
}
