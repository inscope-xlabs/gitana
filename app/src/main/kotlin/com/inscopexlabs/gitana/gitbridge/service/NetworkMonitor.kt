package com.inscopexlabs.gitana.gitbridge.service

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class NetworkStatus(
    val available: Boolean = false,
    val validated: Boolean = false,
    val transportLabel: String = "None",
    val note: String = "No active network",
)

/**
 * Observes default network availability and validates capability (`NET_CAPABILITY_VALIDATED`);
 * receiving a network callback alone is not proof of internet reachability (spec 9.2).
 */
class NetworkMonitor(context: Context) {
    private val appContext: Context = context.applicationContext
    private val connectivityManager: ConnectivityManager? =
        appContext.getSystemService(ConnectivityManager::class.java)

    private val _status = MutableStateFlow(NetworkStatus())
    val status: StateFlow<NetworkStatus> = _status.asStateFlow()

    @Volatile
    private var registered = false

    private val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            refreshCurrent()
        }

        override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
            _status.value = evaluate(networkCapabilities)
        }

        override fun onLost(network: Network) {
            refreshCurrent()
        }
    }

    fun start() {
        val cm = connectivityManager ?: return
        refreshCurrent()
        if (registered) return
        runCatching {
            cm.registerDefaultNetworkCallback(callback)
            registered = true
        }.onFailure {
            _status.value = NetworkStatus(
                available = false,
                validated = false,
                transportLabel = "Unavailable",
                note = "Network callback unavailable",
            )
        }
    }

    fun stop() {
        val cm = connectivityManager ?: return
        if (!registered) return
        runCatching {
            cm.unregisterNetworkCallback(callback)
        }
        registered = false
    }

    fun refreshCurrent() {
        val cm = connectivityManager
        if (cm == null) {
            _status.value = NetworkStatus(note = "Connectivity service unavailable")
            return
        }
        val caps = runCatching {
            val active = cm.activeNetwork
            if (active != null) cm.getNetworkCapabilities(active) else null
        }.getOrNull()
        _status.value = if (caps == null) {
            NetworkStatus(available = false, validated = false, transportLabel = "None", note = "Offline")
        } else {
            evaluate(caps)
        }
    }

    private fun evaluate(caps: NetworkCapabilities): NetworkStatus {
        val hasInternet = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        val isValidated = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        val transport = when {
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "Wi-Fi"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "Cellular"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "Ethernet"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) -> "VPN"
            else -> "Other"
        }
        val note = when {
            hasInternet && isValidated -> "$transport validated"
            hasInternet -> "$transport connected (reachability unvalidated)"
            else -> "$transport without internet capability"
        }
        return NetworkStatus(
            available = hasInternet,
            validated = hasInternet && isValidated,
            transportLabel = transport,
            note = note,
        )
    }
}
