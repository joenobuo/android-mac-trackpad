package dev.eikichi.mactrackpad.net

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network

/** Reports default-network availability so the connection can reconnect without waiting for backoff. */
class NetworkMonitor(context: Context, private val onChange: (available: Boolean) -> Unit) {
    private val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    private var callback: ConnectivityManager.NetworkCallback? = null

    fun start() {
        if (callback != null) return
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) { onChange(true) }
            override fun onLost(network: Network) { onChange(false) }
        }
        callback = cb
        runCatching { cm.registerDefaultNetworkCallback(cb) }.onFailure { callback = null }
    }

    fun stop() {
        callback?.let { runCatching { cm.unregisterNetworkCallback(it) } }
        callback = null
    }
}
