package dev.eikichi.mactrackpad.wake

import android.content.Context
import android.net.ConnectivityManager
import android.util.Log
import dev.eikichi.mactrackpad.net.Discovery
import dev.eikichi.mactrackpad.net.Pairing
import dev.eikichi.mactrackpad.net.PairingRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress

/** Real network side of [WakeOps]: UDP magic packets, the WebSocket probe, Bonjour rediscovery. */
class AndroidWakeOps(
    private val context: Context,
    private val repo: PairingRepository,
    private val pairing: Pairing,
    deviceName: String,
) : WakeOps {
    companion object { private const val TAG = "Wake" }
    private val probe = WakeProbe(repo, deviceName)

    /** IPv4 directed-broadcast address of the active network, or null if it cannot be determined. */
    private fun subnetBroadcast(): String? {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val lp = cm.getLinkProperties(cm.activeNetwork ?: return null) ?: return null
        val la = lp.linkAddresses.firstOrNull { it.address is Inet4Address } ?: return null
        val host = la.address.hostAddress ?: return null
        return runCatching { MagicPacket.broadcastAddress(host, la.prefixLength) }.getOrNull()
    }

    override suspend fun sendMagicPackets(): Unit = withContext(Dispatchers.IO) {
        val payload = runCatching { MagicPacket.bytes(pairing.macAddr) }
            .getOrElse { Log.w(TAG, "no usable MAC '${pairing.macAddr}'"); return@withContext }
        runCatching {
            DatagramSocket().use { s ->
                s.broadcast = true
                for (t in MagicPacket.targets(pairing.host, subnetBroadcast())) {
                    runCatching { s.send(DatagramPacket(payload, payload.size, InetAddress.getByName(t), MagicPacket.PORT)) }
                        .onFailure { Log.w(TAG, "magic → $t failed: ${it.message}") }
                }
            }
        }.onFailure { Log.w(TAG, "magic send failed", it) }
    }

    override suspend fun probe(host: String, port: Int, timeoutMs: Long): ProbeResult =
        probe.probe(host, port, pairing.token, timeoutMs)

    override suspend fun discoverHost(timeoutMs: Long): String? {
        val d = Discovery(context)
        d.start()
        return try {
            withTimeoutOrNull(timeoutMs) {
                d.services.first { list -> list.any { it.name == pairing.hostName } }
                    .first { it.name == pairing.hostName }.host
            }?.let { ipv4LiteralOrNull(it) }
        } finally { d.stop() }
    }

    /** [host] as an IPv4 dotted-quad literal, or null (e.g. an IPv6 literal like NSD can return). */
    private fun ipv4LiteralOrNull(host: String): String? =
        runCatching { InetAddress.getByName(host) }.getOrNull()
            ?.takeIf { it is Inet4Address }
            ?.hostAddress

    override suspend fun hostUpdated(host: String) { repo.updateHost(host, pairing.port) }
}
