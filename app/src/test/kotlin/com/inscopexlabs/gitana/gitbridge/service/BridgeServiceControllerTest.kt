package com.inscopexlabs.gitana.gitbridge.service

import com.inscopexlabs.gitana.gitbridge.core.ports.ClockPort
import com.inscopexlabs.gitana.gitbridge.local.LocalDiagnostics
import com.inscopexlabs.gitana.gitbridge.local.LocalListener
import com.inscopexlabs.gitana.gitbridge.local.LocalListenerFactory
import com.inscopexlabs.gitana.gitbridge.local.LocalServer
import com.inscopexlabs.gitana.gitbridge.local.LoopbackBinding
import com.inscopexlabs.gitana.gitbridge.relay.RelayClient
import com.inscopexlabs.gitana.gitbridge.relay.RelayConfig
import com.inscopexlabs.gitana.gitbridge.relay.RelayConnectionManager
import com.inscopexlabs.gitana.gitbridge.relay.RelayCredentialSource
import com.inscopexlabs.gitana.gitbridge.relay.RelayRandom
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

@OptIn(ExperimentalCoroutinesApi::class)
class BridgeServiceControllerTest {

    private fun fakeLocalServer(): LocalServer {
        val factory = LocalListenerFactory { _, _, _ ->
            object : LocalListener {
                override suspend fun start() = Unit
                override suspend fun stop() = Unit
            }
        }
        return LocalServer(
            listenerFactory = factory,
            diagnostics = LocalDiagnostics { _ -> },
            port = LoopbackBinding.DEFAULT_PORT,
        )
    }

    private fun fakeRelayConnectionManager(
        scope: TestScope,
        configProvider: () -> RelayConfig,
    ): RelayConnectionManager {
        val clock = object : ClockPort {
            override fun nowMillis(): Long = scope.testScheduler.currentTime
        }
        val random = object : RelayRandom {
            override fun nextDouble(): Double = 0.5
            override fun nextBytes(size: Int): ByteArray = ByteArray(size) { 1 }
        }
        val client = RelayClient(
            httpClient = OkHttpClient(),
            configProvider = configProvider,
            credentialSource = object : RelayCredentialSource {
                override fun readDeviceCredential(): CharArray? = null
            },
            clock = clock,
            random = random,
        )
        return RelayConnectionManager(client = client, scope = scope, clock = clock, random = random)
    }

    @Test
    fun `start exposes healthy local listener, runs periodic session and audit timers, and stop cancels cleanly`() =
        runTest {
            var relayConfig = RelayConfig(enabled = false)
            val sessionTicks = AtomicInteger(0)
            val auditTicks = AtomicInteger(0)
            val serviceScope = TestScope(testScheduler)
            val controller = BridgeServiceController(
                localServer = fakeLocalServer(),
                relayConnectionManager = fakeRelayConnectionManager(serviceScope) { relayConfig },
                relayConfigProvider = { relayConfig },
                isRelayCredentialProvisioned = { false },
                networkMonitor = null,
                expireSessionsDue = { sessionTicks.incrementAndGet() },
                pruneExpiredAudit = { auditTicks.incrementAndGet() },
                expiryTickMillis = 1_000L,
            )

            controller.start(serviceScope)
            // Idempotent repeat start does not double-schedule ticks.
            controller.start(serviceScope)
            serviceScope.runCurrent()

            assertTrue(controller.health.value.serviceRunning)
            assertEquals(HealthState.HEALTHY, controller.health.value.localHttp)
            assertEquals(HealthState.STOPPED, controller.health.value.relay)

            serviceScope.advanceTimeBy(3_500L)
            serviceScope.runCurrent()
            assertEquals(3, sessionTicks.get())
            assertEquals(3, auditTicks.get())

            // Misconfigured or unprovisioned relay leaves local HTTP HEALTHY (RTB-53 isolation).
            relayConfig = RelayConfig(
                enabled = true,
                connectUrl = "wss://relay.example.com/device/connect",
                deviceId = "dev_12345678",
            )
            controller.syncRelayState()
            assertEquals(HealthState.FAILED, controller.health.value.relay)
            assertEquals(HealthState.HEALTHY, controller.health.value.localHttp)

            controller.stop()
            assertFalse(controller.health.value.serviceRunning)
            assertEquals(HealthState.STOPPED, controller.health.value.localHttp)
            assertEquals(HealthState.STOPPED, controller.health.value.relay)

            val ticksAtStop = sessionTicks.get()
            serviceScope.advanceTimeBy(5_000L)
            serviceScope.runCurrent()
            assertEquals("Periodic timer must stop on controller.stop()", ticksAtStop, sessionTicks.get())

            serviceScope.cancel()
        }
}
