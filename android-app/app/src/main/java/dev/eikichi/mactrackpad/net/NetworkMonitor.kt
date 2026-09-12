package dev.eikichi.mactrackpad.net

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network

/**
 * Reports default-network availability so the connection can reconnect without waiting for backoff.
 *
 * [onChange] is invoked on a binder thread; callers must hop to their own dispatcher.
 */
class NetworkMonitor(context: Context, private val onChange: (available: Boolean) -> Unit) {
    private val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    private var callback: ConnectivityManager.NetworkCallback? = null
    private var current: Network? = null

    fun start() {
        if (callback != null) return
        val cb = object : ConnectivityManager.NetworkCallback() {
            // A default-network handover delivers onAvailable(new) before onLost(old); track the
            // current network so the stale onLost doesn't cancel the freshly kicked socket.
            override fun onAvailable(network: Network) { current = network; onChange(true) }
            override fun onLost(network: Network) { if (network == current) { current = null; onChange(false) } }
        }
        callback = cb
        runCatching { cm.registerDefaultNetworkCallback(cb) }.onFailure { callback = null }
    }

    fun stop() {
        callback?.let { runCatching { cm.unregisterNetworkCallback(it) } }
        callback = null
        current = null
    }
}
