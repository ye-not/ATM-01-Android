package com.yenot.atm01.data.diagnostics

import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.distinctUntilChanged

internal data class NetworkDiagnostics(
    val connected: Boolean? = null,
    val transport: String? = null,
    val validated: Boolean? = null
)

internal fun observeDefaultNetwork(manager: ConnectivityManager): Flow<NetworkDiagnostics> = callbackFlow {
    val lock = Any()
    var tracked: Network? = null
    val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            synchronized(lock) {
                if (tracked != network) {
                    tracked = network
                    trySend(connected(null))
                }
            }
        }

        override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
            synchronized(lock) {
                if (tracked == network) trySend(connected(capabilities))
            }
        }

        override fun onLost(network: Network) {
            synchronized(lock) {
                if (tracked == network) {
                    tracked = null
                    trySend(NetworkDiagnostics(connected = false, validated = false))
                }
            }
        }
    }

    synchronized(lock) {
        manager.registerDefaultNetworkCallback(callback)
        tracked = manager.activeNetwork
        val initial = tracked?.let { connected(manager.getNetworkCapabilities(it)) }
            ?: NetworkDiagnostics(connected = false, validated = false)
        trySend(initial)
    }
    awaitClose { manager.unregisterNetworkCallback(callback) }
}.buffer(Channel.CONFLATED).distinctUntilChanged()

private fun connected(capabilities: NetworkCapabilities?): NetworkDiagnostics = NetworkDiagnostics(
    connected = true,
    transport = capabilities?.let {
        when {
            it.hasTransport(NetworkCapabilities.TRANSPORT_VPN) -> "VPN"
            it.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "WI-FI"
            it.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "CELLULAR"
            it.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "ETHERNET"
            it.hasTransport(NetworkCapabilities.TRANSPORT_BLUETOOTH) -> "BLUETOOTH"
            else -> null
        }
    },
    validated = capabilities?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
)
