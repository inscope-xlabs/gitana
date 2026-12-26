package com.inscopexlabs.gitana.rorg.install.network

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.emptyFlow

/**
 * Lightweight connectivity signal used to retry `REVOCATION_PENDING_SYNC` entries
 * automatically when the device reconnects (`Issue 11`).
 *
 * Uses `ACCESS_NETWORK_STATE`, which is already declared by the host application manifest.
 */
interface NetworkConnectivityMonitor {
    fun networkAvailableEvents(): Flow<Unit>
}

object NoOpNetworkConnectivityMonitor : NetworkConnectivityMonitor {
    override fun networkAvailableEvents(): Flow<Unit> = emptyFlow()
}

class AndroidNetworkConnectivityMonitor(
    context: Context,
) : NetworkConnectivityMonitor {
    private val appContext = context.applicationContext

    override fun networkAvailableEvents(): Flow<Unit> = callbackFlow {
        val cm = appContext.getSystemService(ConnectivityManager::class.java)
        if (cm == null) {
            close()
            return@callbackFlow
        }
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                trySend(Unit)
            }
        }
        val request = NetworkRequest.Builder()
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .build()
        val registered = runCatching {
            cm.registerNetworkCallback(request, callback)
            true
        }.getOrDefault(false)
        if (!registered) {
            close()
            return@callbackFlow
        }
        awaitClose {
            runCatching { cm.unregisterNetworkCallback(callback) }
        }
    }
}
