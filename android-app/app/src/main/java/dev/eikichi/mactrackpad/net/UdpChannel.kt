package dev.eikichi.mactrackpad.net

import dev.eikichi.mactrackpad.protocol.Message

import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.SocketException

/**
 * One UDP socket to the Mac for the `mv`/`scr` fast path, for the lifetime of a single `ready`
 * connection. A single receive-loop coroutine reads pongs until [close] ends it (by closing the
 * socket, which unblocks the pending `receive` with a `SocketException`).
 */
class UdpChannel(
    host: String,
    private val port: Int,
    private val sid: String,
    scope: CoroutineScope,
    packed: Boolean = false,
    onPong: () -> Unit,
) : MoveTransport {
    companion object { private const val TAG = "Udp" }
    private val addr: InetAddress = InetAddress.getByName(host)
    private val codec = FastCodec.create(sid, packed)
    private val socket = DatagramSocket()

    init {
        scope.launch(Dispatchers.IO) {
            runCatching {
                val buf = ByteArray(256)
                val pkt = DatagramPacket(buf, buf.size)
                while (true) {
                    try {
                        socket.receive(pkt)
                    } catch (e: SocketException) {
                        break
                    } catch (e: IOException) {
                        Log.w(TAG, "receive failed: ${e.message}")
                        continue
                    }
                    if (UdpCodec.isPong(buf, pkt.length)) onPong()
                }
            }
        }
    }

    override fun sendPing() {
        runCatching {
            val b = UdpCodec.ping(sid)
            socket.send(DatagramPacket(b, b.size, addr, port))
        }.onFailure { Log.w(TAG, "send failed: ${it.message}") }
    }

    override fun sendMotion(sample: Message.Motion) {
        runCatching {
            val b = codec?.motion(sample) ?: UdpCodec.motion(sid, sample)
            socket.send(DatagramPacket(b, b.size, addr, port))
        }.onFailure { Log.w(TAG, "send failed: ${it.message}") }
    }

    override fun sendMv(dx: Float, dy: Float) {
        runCatching {
            val b = UdpCodec.mv(sid, dx, dy)
            socket.send(DatagramPacket(b, b.size, addr, port))
        }.onFailure { Log.w(TAG, "send failed: ${it.message}") }
    }

    override fun sendScr(dx: Float, dy: Float) {
        runCatching {
            val b = codec?.scroll(dx, dy) ?: UdpCodec.scr(sid, dx, dy)
            socket.send(DatagramPacket(b, b.size, addr, port))
        }.onFailure { Log.w(TAG, "send failed: ${it.message}") }
    }

    override fun close() { runCatching { socket.close() } }
}
