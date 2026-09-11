package dev.eikichi.mactrackpad.net

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update

data class DiscoveredMac(val name: String, val host: String, val port: Int)

/** Browses `_mactrackpad._tcp` via NsdManager and resolves each service to host:port. */
class Discovery(context: Context) {
    companion object { const val SERVICE_TYPE = "_mactrackpad._tcp."; private const val TAG = "Discovery" }

    private val nsd = context.getSystemService(Context.NSD_SERVICE) as NsdManager
    private val _services = MutableStateFlow<List<DiscoveredMac>>(emptyList())
    val services: StateFlow<List<DiscoveredMac>> = _services
    private var listener: NsdManager.DiscoveryListener? = null

    fun start() {
        if (listener != null) return
        val l = object : NsdManager.DiscoveryListener {
            override fun onStartDiscoveryFailed(type: String, code: Int) { Log.w(TAG, "start failed $code"); listener = null }
            override fun onStopDiscoveryFailed(type: String, code: Int) {}
            override fun onDiscoveryStarted(type: String) {}
            override fun onDiscoveryStopped(type: String) {}
            override fun onServiceFound(info: NsdServiceInfo) {
                @Suppress("DEPRECATION")
                nsd.resolveService(info, object : NsdManager.ResolveListener {
                    override fun onResolveFailed(i: NsdServiceInfo, code: Int) { Log.w(TAG, "resolve failed $code") }
                    override fun onServiceResolved(i: NsdServiceInfo) {
                        @Suppress("DEPRECATION")
                        val host = i.host?.hostAddress ?: return
                        val entry = DiscoveredMac(i.serviceName, host, i.port)
                        _services.update { list -> (list.filter { it.name != entry.name } + entry).sortedBy { it.name } }
                    }
                })
            }
            override fun onServiceLost(info: NsdServiceInfo) {
                _services.update { list -> list.filter { it.name != info.serviceName } }
            }
        }
        listener = l
        nsd.discoverServices(SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, l)
    }

    fun stop() {
        listener?.let { runCatching { nsd.stopServiceDiscovery(it) } }
        listener = null
        _services.value = emptyList()
    }
}
