package com.inscopexlabs.gitana.gitbridge.service

import com.inscopexlabs.gitana.gitbridge.local.LocalServer
import com.inscopexlabs.gitana.gitbridge.local.LocalServerState
import com.inscopexlabs.gitana.gitbridge.local.LoopbackBinding
import com.inscopexlabs.gitana.gitbridge.relay.RelayConfig
import com.inscopexlabs.gitana.gitbridge.relay.RelayConfigValidation
import com.inscopexlabs.gitana.gitbridge.relay.RelayConnectionManager
import com.inscopexlabs.gitana.gitbridge.relay.RelayConnectionState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Coordinates the runtime lifecycle of the loopback listener, optional relay connection,
 * connectivity monitoring, and periodic session expiry cleanup (`sessionService.expireDue`).
 *
 * Standard 2 – Stage 4: Runs inside the injected service coroutine scope; cancels all observer
 *                       and ticker jobs cleanly on [stop].
 * Standard 2 – Stage 5: Constructor-injected collaborators keep local HTTP health independent
 *                       of relay health (`RTB-53`) and allow pure JVM lifecycle tests.
 */
class BridgeServiceController(
    private val localServer: LocalServer,
    private val relayConnectionManager: RelayConnectionManager,
    private val relayConfigProvider: () -> RelayConfig,
    private val isRelayCredentialProvisioned: () -> Boolean,
    private val networkMonitor: NetworkMonitor?,
    private val expireSessionsDue: () -> Int,
    private val pruneExpiredAudit: suspend () -> Int = { 0 },
    private val expiryTickMillis: Long = DEFAULT_EXPIRY_TICK_MILLIS,
) {
    private val running = AtomicBoolean(false)
    private val _health = MutableStateFlow(ServiceHealth())
    val health: StateFlow<ServiceHealth> = _health.asStateFlow()

    @Volatile
    private var activeScope: CoroutineScope? = null

    @Volatile
    private var observerJobs: List<Job> = emptyList()

    /**
     * Starts local HTTP and, if enabled/valid/provisioned, the relay connection, plus the
     * periodic session-expiry timer (`expireDue()`). Idempotent while running.
     */
    fun start(scope: CoroutineScope) {
        if (!running.compareAndSet(false, true)) return
        activeScope = scope
        networkMonitor?.start()

        _health.update {
            it.copy(
                serviceRunning = true,
                localHttp = HealthState.STARTING,
                lastError = null,
            )
        }

        val jobs = mutableListOf<Job>()
        jobs += scope.launch {
            localServer.state.collect { state -> updateLocalState(state) }
        }
        jobs += scope.launch {
            relayConnectionManager.state.collect { state -> updateRelayState(state) }
        }
        networkMonitor?.let { monitor ->
            jobs += scope.launch {
                monitor.status.collect { net ->
                    _health.update {
                        it.copy(
                            networkAvailable = net.available,
                            networkValidated = net.validated,
                            networkTransport = net.transportLabel,
                        )
                    }
                }
            }
        }
        jobs += scope.launch {
            localServer.start()
        }
        jobs += scope.launch {
            while (isActive) {
                delay(expiryTickMillis)
                try {
                    expireSessionsDue()
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                }
                try {
                    pruneExpiredAudit()
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                }
            }
        }
        observerJobs = jobs
        syncRelayState()
    }

    /**
     * Re-evaluates whether the optional relay path should run based on current [RelayConfig]
     * and vault credential provisioning, without disturbing the local loopback listener (`RTB-53`).
     */
    fun syncRelayState() {
        val cfg = relayConfigProvider()
        val validation = cfg.validate()
        val provisioned = runCatching { isRelayCredentialProvisioned() }.getOrDefault(false)

        if (!running.get()) {
            val detail = when (validation) {
                RelayConfigValidation.Disabled -> "Disabled"
                is RelayConfigValidation.Invalid -> validation.reason
                is RelayConfigValidation.Valid ->
                    if (provisioned) "Ready (service stopped)" else "Device credential missing"
            }
            _health.update { it.copy(relay = HealthState.STOPPED, relayDetail = detail) }
            return
        }

        when {
            validation is RelayConfigValidation.Disabled -> {
                relayConnectionManager.stop()
                _health.update { it.copy(relay = HealthState.STOPPED, relayDetail = "Disabled") }
            }

            validation is RelayConfigValidation.Invalid -> {
                relayConnectionManager.stop()
                _health.update {
                    it.copy(
                        relay = HealthState.FAILED,
                        relayDetail = validation.reason,
                    )
                }
            }

            !provisioned -> {
                relayConnectionManager.stop()
                _health.update {
                    it.copy(
                        relay = HealthState.FAILED,
                        relayDetail = "Relay device credential is not provisioned",
                    )
                }
            }

            else -> {
                relayConnectionManager.start()
            }
        }
    }

    /** Stops the relay, local HTTP server, network monitor, and periodic timers cleanly. */
    suspend fun stop() {
        running.set(false)
        observerJobs.forEach { it.cancel() }
        observerJobs = emptyList()
        activeScope = null

        withContext(NonCancellable) {
            runCatching { relayConnectionManager.stop() }
            runCatching { localServer.stop() }
            runCatching { networkMonitor?.stop() }
        }
        _health.value = ServiceHealth(
            localHttp = HealthState.STOPPED,
            relay = HealthState.STOPPED,
            serviceRunning = false,
            relayDetail = if (relayConfigProvider().enabled) "Stopped" else "Disabled",
        )
    }

    /** Non-suspending stop entry point for lifecycle tear-down. */
    fun stopAsync(scope: CoroutineScope) {
        scope.launch { stop() }
    }

    private fun updateLocalState(state: LocalServerState) {
        _health.update { current ->
            when (state) {
                LocalServerState.Stopped -> current.copy(
                    localHttp = HealthState.STOPPED,
                    localAddresses = emptyList(),
                )
                LocalServerState.Starting -> current.copy(
                    localHttp = HealthState.STARTING,
                )
                is LocalServerState.Running -> current.copy(
                    localHttp = if (LoopbackBinding.IPV6 in state.addresses || state.addresses.isNotEmpty()) {
                        HealthState.HEALTHY
                    } else {
                        HealthState.DEGRADED
                    },
                    localAddresses = state.addresses,
                    localPort = state.port,
                    lastError = null,
                )
                is LocalServerState.Failed -> current.copy(
                    localHttp = HealthState.FAILED,
                    localAddresses = emptyList(),
                    lastError = "Local listener error: ${state.reason.name}",
                )
            }
        }
    }

    private fun updateRelayState(state: RelayConnectionState) {
        val cfg = relayConfigProvider()
        if (!cfg.enabled && state is RelayConnectionState.Idle) return
        _health.update { current ->
            when (state) {
                RelayConnectionState.Idle -> current.copy(
                    relay = HealthState.STOPPED,
                    relayDetail = if (cfg.enabled) "Idle" else "Disabled",
                )
                is RelayConnectionState.Connecting -> current.copy(
                    relay = HealthState.STARTING,
                    relayDetail = "Connecting (attempt ${state.attempt})",
                )
                is RelayConnectionState.Connected -> current.copy(
                    relay = HealthState.HEALTHY,
                    relayDetail = "Connected (${state.sessionId})",
                )
                is RelayConnectionState.Reconnecting -> current.copy(
                    relay = HealthState.DEGRADED,
                    relayDetail = "Reconnecting in ${state.delayMillis / 1000}s (attempt ${state.attempt})",
                )
                is RelayConnectionState.Disconnected -> current.copy(
                    relay = HealthState.DEGRADED,
                    relayDetail = state.failure.error.message,
                )
                is RelayConnectionState.Failed -> current.copy(
                    relay = HealthState.FAILED,
                    relayDetail = state.failure.error.message,
                )
                RelayConnectionState.Stopped -> current.copy(
                    relay = HealthState.STOPPED,
                    relayDetail = if (cfg.enabled) "Stopped" else "Disabled",
                )
            }
        }
    }

    companion object {
        const val DEFAULT_EXPIRY_TICK_MILLIS: Long = 15_000L
    }
}
