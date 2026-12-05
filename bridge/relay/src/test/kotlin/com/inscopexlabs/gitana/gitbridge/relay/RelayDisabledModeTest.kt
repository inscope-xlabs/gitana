/**
 * E3 — Disabled and unprovisioned relay performs no network operations and
 * issues no relay session credentials.
 */
package com.inscopexlabs.gitana.gitbridge.relay

import com.inscopexlabs.gitana.gitbridge.core.ports.CredentialIssue
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class RelayDisabledModeTest {

    private fun disabledConfig(): RelayConfig = fakeRelayConfig(enabled = false)

    private fun unprovisionedMissingUrlConfig(): RelayConfig =
        fakeRelayConfig(enabled = true, connectUrl = "")

    @Test
    fun `disabled config prevents any socket open`() = runTest {
        val harness = MockRelayHarness()
        val credentialSource = TestCredentialSource()
        val client = newClientUnderTest(
            harness = harness,
            configProvider = { disabledConfig() },
            credentialSource = credentialSource,
        )

        val connectResult = client.connect()
        assertTrue(connectResult is RelayConnectResult.Failed)
        assertTrue((connectResult as RelayConnectResult.Failed).failure is RelayFailure.ConfigurationInvalid)
        assertEquals(0, harness.openerCalls.get())

        val dispatcher = StandardTestDispatcher(testScheduler)
        val managerScope = TestScope(dispatcher)
        val manager = RelayConnectionManager(
            client = client,
            scope = managerScope,
            clock = TestRelayClock(),
            random = TestRelayRandom(),
        )
        manager.start()
        managerScope.runCurrent()

        assertEquals(RelayConnectionState.Stopped, manager.state.value)
        assertEquals(0, harness.openerCalls.get())
    }

    @Test
    fun `disabled config prevents DNS lookup and socket factory calls`() = runTest {
        val spyNet = SpyNetworkEnvironment()
        val clock = TestRelayClock()
        val client = RelayClient(
            httpClient = spyNet.newOkHttpClient(),
            config = RelayConfig(
                enabled = false,
                connectUrl = "wss://should-never-resolve.invalid/connect",
                deviceId = MockRelayHarness.DEFAULT_DEVICE_ID,
            ),
            credentialSource = TestCredentialSource(),
            clock = clock,
            random = TestRelayRandom(),
        )

        val result = client.connect()
        assertTrue(result is RelayConnectResult.Failed)
        assertEquals(0, spyNet.dnsQueries.size)
        assertEquals(0, spyNet.socketAttempts.get())
    }

    @Test
    fun `disabled config reads zero device credentials and issues zero session credentials`() = runTest {
        val clock = TestRelayClock()
        val credentialSource = TestCredentialSource()
        val harness = MockRelayHarness(clock = clock)
        val client = newClientUnderTest(
            harness = harness,
            configProvider = { disabledConfig() },
            credentialSource = credentialSource,
            clock = clock,
        )

        assertTrue(client.connect() is RelayConnectResult.Failed)
        assertEquals(0, credentialSource.readCount.get())

        var registerCalls = 0
        val issuer = RelaySessionCredentialIssuer(
            config = disabledConfig(),
            clock = clock,
            register = {
                registerCalls++
                client.registerCapability(it)
            },
        )
        val issued = issuer.issue(clock.nowMillis() + 60_000L)
        assertTrue(issued is CredentialIssue.Failed)
        assertEquals(0, registerCalls)
        assertEquals(0, credentialSource.readCount.get())
    }

    @Test
    fun `unprovisioned config with missing URL prevents any network operation`() = runTest {
        val spyNet = SpyNetworkEnvironment()
        val harness = MockRelayHarness()
        val credentialSource = TestCredentialSource()
        val client = newClientUnderTest(
            harness = harness,
            configProvider = { unprovisionedMissingUrlConfig() },
            credentialSource = credentialSource,
            httpClient = spyNet.newOkHttpClient(),
        )

        val dispatcher = StandardTestDispatcher(testScheduler)
        val managerScope = TestScope(dispatcher)
        val manager = RelayConnectionManager(
            client = client,
            scope = managerScope,
            clock = TestRelayClock(),
            random = TestRelayRandom(),
        )
        manager.start()
        managerScope.runCurrent()

        val state = manager.state.value
        assertTrue("Expected Failed(ConfigurationInvalid), got $state", state is RelayConnectionState.Failed)
        assertTrue((state as RelayConnectionState.Failed).failure is RelayFailure.ConfigurationInvalid)
        assertEquals(0, harness.openerCalls.get())
        assertEquals(0, spyNet.dnsQueries.size)
        assertEquals(0, spyNet.socketAttempts.get())
        assertEquals(0, credentialSource.readCount.get())
    }

    @Test
    fun `unprovisioned config with missing credential prevents any network operation`() = runTest {
        val spyNet = SpyNetworkEnvironment()
        val harness = MockRelayHarness()
        val client = newClientUnderTest(
            harness = harness,
            configProvider = { fakeRelayConfig() },
            credentialSource = TestCredentialSource(credentialText = null),
            httpClient = spyNet.newOkHttpClient(),
        )

        val dispatcher = StandardTestDispatcher(testScheduler)
        val managerScope = TestScope(dispatcher)
        val manager = RelayConnectionManager(
            client = client,
            scope = managerScope,
            clock = TestRelayClock(),
            random = TestRelayRandom(),
        )
        manager.start()
        managerScope.runCurrent()

        val state = manager.state.value
        assertEquals(RelayConnectionState.Failed(RelayFailure.CredentialMissing), state)
        assertEquals(0, harness.openerCalls.get())
        assertEquals(0, spyNet.dnsQueries.size)
        assertEquals(0, spyNet.socketAttempts.get())
    }

    @Test
    fun `runtime disable stops an in-progress connect attempt and closes socket`() = runTest {
        val clock = TestRelayClock()
        var currentConfig = fakeRelayConfig()
        val opened = CompletableDeferred<FakeRelayWebSocket>()
        val harness = MockRelayHarness(
            clock = clock,
            onUpgrade = { upgrade, _ ->
                upgrade.socket.openFromServer()
                opened.complete(upgrade.socket)
            },
        )
        val client = newClientUnderTest(
            harness = harness,
            configProvider = { currentConfig },
            clock = clock,
        )
        val dispatcher = StandardTestDispatcher(testScheduler)
        val managerScope = TestScope(dispatcher)
        val manager = RelayConnectionManager(
            client = client,
            scope = managerScope,
            clock = clock,
            random = TestRelayRandom(),
        )

        manager.start()
        managerScope.runCurrent()
        val socket = opened.await()
        assertTrue(manager.state.value is RelayConnectionState.Connecting)

        // Disable at runtime and stop manager -> socket closed, state Stopped, no retries.
        currentConfig = disabledConfig()
        manager.stop()
        managerScope.advanceTimeBy(120_000L)
        managerScope.runCurrent()

        assertEquals(RelayConnectionState.Stopped, manager.state.value)
        assertTrue(socket.closed)
        assertEquals(1, harness.openerCalls.get())
    }

    @Test
    fun `runtime disable stops backoff retries`() = runTest {
        val clock = TestRelayClock()
        var currentConfig = fakeRelayConfig()
        val harness = MockRelayHarness(
            clock = clock,
            onUpgrade = { upgrade, _ ->
                upgrade.socket.failFromServer(IOException("transient error"))
            },
        )
        val client = newClientUnderTest(
            harness = harness,
            configProvider = { currentConfig },
            clock = clock,
        )
        val dispatcher = StandardTestDispatcher(testScheduler)
        val managerScope = TestScope(dispatcher)
        val manager = RelayConnectionManager(
            client = client,
            scope = managerScope,
            clock = clock,
            random = TestRelayRandom(doubleValues = listOf(1.0)),
            initialBackoffMillis = 1_000L,
        )

        manager.start()
        managerScope.runCurrent()
        assertEquals(1, harness.openerCalls.get())
        assertTrue(manager.state.value is RelayConnectionState.Reconnecting)

        // Disable while waiting in backoff -> advance well past backoff -> no 2nd attempt.
        currentConfig = disabledConfig()
        managerScope.advanceTimeBy(120_000L)
        managerScope.runCurrent()

        assertEquals(1, harness.openerCalls.get())
        assertEquals(RelayConnectionState.Stopped, manager.state.value)
    }

    @Test
    fun `privacy - disabled-mode state and failure details contain no credential, URL, or token`() = runTest {
        val secretUrl = "wss://secret-host.example.invalid/gitana/device/v1/connect"
        val secretCredential = TestCredentialSource.defaultCredentialBase64()
        val harness = MockRelayHarness()
        val client = newClientUnderTest(
            harness = harness,
            configProvider = { fakeRelayConfig(enabled = false, connectUrl = secretUrl) },
            credentialSource = TestCredentialSource(credentialText = secretCredential),
        )

        val failed = client.connect() as RelayConnectResult.Failed
        assertNoSecretLeaks(
            failed.failure.toString() + "|" + failed.failure.error.message,
            listOf(secretCredential, "secret-host.example.invalid"),
        )
    }
}
