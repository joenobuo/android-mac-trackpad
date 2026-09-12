package dev.eikichi.mactrackpad.net

import android.content.Context
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import java.net.Inet4Address
import java.net.InetAddress

/** Re-resolves the paired Mac's current IPv4 via Bonjour (service name == hostName). */
class HostResolver(private val context: Context) {
    suspend fun resolve(hostName: String, timeoutMs: Long): String? {
        val d = Discovery(context)
        d.start()
        return try {
            withTimeoutOrNull(timeoutMs) {
                d.services.first { list -> list.any { it.name == hostName } }
                    .first { it.name == hostName }.host
            }?.let { ipv4LiteralOrNull(it) }
        } finally { d.stop() }
    }

    companion object {
        /** [host] as an IPv4 dotted-quad literal, or null (e.g. an IPv6 literal like NSD can return). */
        fun ipv4LiteralOrNull(host: String): String? =
            runCatching { InetAddress.getByName(host) }.getOrNull()
                ?.takeIf { it is Inet4Address }
                ?.hostAddress
    }
}
