package com.v2ray.ang.service

import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import com.v2ray.ang.AppConfig
import com.v2ray.ang.extension.delay
import com.v2ray.ang.util.LogUtil
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Watches the network that carries the tunnel and reports topology changes.
 *
 * Cellular -> Wi-Fi is a make-before-break handover: the new network is announced while the old one
 * is still connected, so the socket to the server is never reset and the core keeps using a dead
 * connection. Deciding that a handover happened is what this class is for, acting on it is not.
 *
 * Only used from Android P and above, see CoreServiceManager.startNetworkMonitor().
 * [onHandover] is invoked on a background thread after the debounce window and may block.
 */
class NetworkMonitor(
    private val connectivity: ConnectivityManager,
    private val onUnderlyingNetworksChanged: (Array<Network>?) -> Unit,
    private val mode: String,
    private val onHandover: (NetworkMonitor, Long) -> Unit,
) {
    private companion object {
        const val HANDOVER_DEBOUNCE_MS = 1000L
    }

    // Each run owns its callback, delayed job and generation. Never reuse a stopped monitor.
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val state = UpstreamState<Network>()
    private var handoverJob: Job? = null
    private var registered = false

    /**
     * Unfortunately registerDefaultNetworkCallback is going to return our VPN interface:
     * https://android.googlesource.com/platform/frameworks/base/+/dda156ab0c5d66ad82bdcf76cda07cbc0a9c8a2e
     *
     * This makes doing a requestNetwork with REQUEST necessary so that we don't get ALL possible networks that
     * satisfies default network capabilities but only THE default network. Unfortunately we need to have
     * android.permission.CHANGE_NETWORK_STATE to be able to call requestNetwork.
     *
     * Source: https://android.googlesource.com/platform/frameworks/base/+/2df4c7d/services/core/java/com/android/server/ConnectivityService.java#887
     */
    private val request by lazy {
        NetworkRequest.Builder()
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_RESTRICTED)
            .build()
    }

    private val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            synchronized(this@NetworkMonitor) {
                if (!registered || !state.available(network)) return
                handoverJob?.cancel()
                reportUnderlying(arrayOf(network))
                val ticket = state.pending ?: return
                handoverJob = scope.launch {
                    try {
                        delay(HANDOVER_DEBOUNCE_MS)
                        onHandover(this@NetworkMonitor, ticket)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        LogUtil.e(AppConfig.TAG, "$mode handover: upstream reload failed", e)
                    }
                }
            }
        }

        override fun onLost(network: Network) {
            synchronized(this@NetworkMonitor) {
                if (!registered || !state.lost(network)) return
                handoverJob?.cancel()
                handoverJob = null
                reportUnderlying(null)
            }
        }
    }

    private fun reportUnderlying(networks: Array<Network>?) {
        try {
            onUnderlyingNetworksChanged(networks)
        } catch (error: RuntimeException) {
            LogUtil.w(AppConfig.TAG, "$mode handover: setting underlying networks failed", error)
        }
    }

    // Called with the core's reload lock held, never while dispatching a network callback.
    @Synchronized
    internal fun claim(ticket: Long): Boolean = registered && state.claim(ticket)

    @Synchronized
    fun register(): Boolean {
        if (registered) return true
        registered = true
        return try {
            connectivity.requestNetwork(request, callback)
            true
        } catch (e: RuntimeException) {
            registered = false
            scope.cancel()
            LogUtil.e(AppConfig.TAG, "$mode setup: request upstream network failed", e)
            false
        }
    }

    fun unregister() {
        synchronized(this) {
            if (!registered) return
            registered = false
            state.clear()
            scope.cancel()
            handoverJob = null
        }
        try {
            connectivity.unregisterNetworkCallback(callback)
        } catch (e: RuntimeException) {
            LogUtil.w(AppConfig.TAG, "$mode teardown: unregister upstream callback failed", e)
        }
    }
}

// Android may announce B before reporting the loss of A. Track the network used by
// the core separately from the latest callback so A -> B -> A needs no restart.
internal class UpstreamState<T : Any> {
    private var active: T? = null
    private var applied: T? = null
    private var revision = 0L
    var pending: Long? = null
        private set

    fun available(network: T): Boolean {
        if (network == active) return false
        if (revision == 0L) applied = network
        active = network
        revision++
        pending = revision.takeIf { network != applied }
        return true
    }

    fun lost(network: T): Boolean {
        if (network != active) return false
        clear()
        return true
    }

    fun clear() {
        active = null
        applied = null
        pending = null
        revision++
    }

    fun claim(ticket: Long): Boolean {
        if (ticket != pending || active == null) return false
        applied = active
        pending = null
        return true
    }
}
