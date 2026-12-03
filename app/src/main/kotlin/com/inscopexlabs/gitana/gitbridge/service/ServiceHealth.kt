package com.inscopexlabs.gitana.gitbridge.service

import com.inscopexlabs.gitana.gitbridge.local.LoopbackBinding

enum class HealthState { STOPPED, STARTING, HEALTHY, DEGRADED, FAILED }

/**
 * Local HTTP and relay connectivity are kept as strictly separate health states (spec 9.1, RTB-53).
 * Relay failures never mark the local loopback listener unhealthy or unavailable.
 */
data class ServiceHealth(
    val localHttp: HealthState = HealthState.STOPPED,
    val relay: HealthState = HealthState.STOPPED,
    val serviceRunning: Boolean = false,
    val localAddresses: List<String> = emptyList(),
    val localPort: Int = LoopbackBinding.DEFAULT_PORT,
    val relayDetail: String = "Disabled",
    val networkAvailable: Boolean = false,
    val networkValidated: Boolean = false,
    val networkTransport: String = "None",
    val lastError: String? = null,
)
