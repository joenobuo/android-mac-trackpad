package dev.eikichi.mactrackpad.net

import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.Closeable
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.SocketTimeoutException

/** One UDP socket to the Mac for the `mv` fast path. `probe` must succeed before `sendMv` is used. */
class UdpChannel(host: String, private val port: Int, private val sid: String) : Closeable {
    companion object { private const val TAG = "Udp" }
    private val addr: InetAddress = InetAddress.getByName(host)
    private val socket = DatagramSocket()

    suspend fun probe(timeoutMs: Long): Boolean = withContext(Dispatchers.IO) {
        runCatching {
            val ping = UdpCodec.ping(sid)
            socket.soTimeout = timeoutMs.toInt()
            socket.send(DatagramPacket(ping, ping.size, addr, port))
            val buf = ByteArray(256)
            val pkt = DatagramPacket(buf, buf.size)
            socket.receive(pkt)
            UdpCodec.isPong(buf, pkt.length)
        }.getOrElse { e ->
            if (e !is SocketTimeoutException) Log.w(TAG, "probe failed: ${e.message}")
            false
        }
    }

    fun sendMv(dx: Float, dy: Float) {
        runCatching {
            val b = UdpCodec.mv(sid, dx, dy)
            socket.send(DatagramPacket(b, b.size, addr, port))
        }.onFailure { Log.w(TAG, "send failed: ${it.message}") }
    }

    override fun close() { runCatching { socket.close() } }
}
