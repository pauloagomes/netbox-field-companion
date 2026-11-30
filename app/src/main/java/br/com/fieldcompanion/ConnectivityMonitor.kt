package br.com.fieldcompanion

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import br.com.fieldcompanion.data.ReachabilityProbes
import br.com.fieldcompanion.data.fieldResult
import br.com.fieldcompanion.netbox.NetBoxClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** Tracks the default network for the signed-in session and polls NetBox only in the foreground. */
internal class ConnectivityMonitor(
    context: Context,
    private val client: NetBoxClient,
    foreground: StateFlow<Boolean>,
    scope: CoroutineScope,
) {
    private val manager = context.getSystemService(ConnectivityManager::class.java)
    /** Numbers every probe and drops results from an older attempt or another network. */
    private val probes = ReachabilityProbes<Network>(scope) { fieldResult { client.status() }.isSuccess }
    val simulatedOffline = MutableStateFlow(false)
    val online = combine(probes.reachable, simulatedOffline) { up, simulated -> up && !simulated }
        .stateIn(scope, SharingStarted.Eagerly, false)

    init {
        scope.launch {
            // A network change cancels the previous probe and restarts the foreground timer.
            defaultNetworks().collectLatest { network ->
                probes.networkChanged(network)
                if (network != null) {
                    probes.check()
                    foreground.collectLatest { active ->
                        if (active) {
                            while (true) {
                                delay(POLL_MILLIS)
                                probes.check()
                            }
                        }
                    }
                }
            }
        }
    }

    /**
     * One check now, for "Try to reconnect": the same `status/` request as the probe (session
     * client, pin and token), or the probe already running. Its result is published only if it is
     * still the latest attempt on the active network, so screens reload as when the network comes
     * back; the caller (ConnectionRetry) bounds the wait. No polling is added.
     */
    suspend fun checkNow(): Boolean = probes.check()

    private fun defaultNetworks() = callbackFlow<Network?> {
        val callback = object : ConnectivityManager.NetworkCallback() {
            private var current: Network? = null
            private var capabilities: Pair<Boolean, Boolean>? = null

            override fun onAvailable(network: Network) {
                current = network
                capabilities = null
                trySend(network)
            }

            override fun onCapabilitiesChanged(network: Network, updated: NetworkCapabilities) {
                if (network != current) return
                // A new network may become usable soon after onAvailable, including on a VPN
                // whose NetBox can be reached even without Android internet validation.
                val state = updated.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) to
                    updated.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
                if (state != capabilities) {
                    capabilities = state
                    trySend(network)
                }
            }

            override fun onLost(network: Network) {
                if (network == current) {
                    current = null
                    trySend(null)
                }
            }
        }
        manager.registerDefaultNetworkCallback(callback)
        awaitClose { manager.unregisterNetworkCallback(callback) }
    }.conflate()

    private companion object {
        const val POLL_MILLIS = 60_000L
    }
}
