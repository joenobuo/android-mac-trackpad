package dev.eikichi.mactrackpad.wake

import dev.eikichi.mactrackpad.net.PairingRepository
import dev.eikichi.mactrackpad.protocol.Message
import dev.eikichi.mactrackpad.protocol.Wire
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume

/** One-shot authenticated probe: open, hello(token), wait for ready, send wakeDisplay, close. */
class WakeProbe(private val repo: PairingRepository, private val deviceName: String) {
    private val client = OkHttpClient.Builder()
        .connectTimeout(1, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .build()

    suspend fun probe(host: String, port: Int, token: String, timeoutMs: Long): Boolean {
        val id = repo.deviceId()
        return withTimeoutOrNull(timeoutMs) {
            suspendCancellableCoroutine { cont ->
                var done = false
                fun finish(ws: WebSocket, ok: Boolean) {
                    if (done) return
                    done = true
                    ws.close(1000, null)
                    if (cont.isActive) cont.resume(ok)
                }
                val ws = client.newWebSocket(Request.Builder().url("ws://$host:$port/").build(), object : WebSocketListener() {
                    override fun onOpen(webSocket: WebSocket, response: Response) {
                        webSocket.send(Wire.encode(Message.Hello(deviceId = id, name = deviceName, token = token)))
                    }
                    override fun onMessage(webSocket: WebSocket, text: String) {
                        when (runCatching { Wire.decode(text) }.getOrNull()) {
                            is Message.Ready -> { webSocket.send(Wire.encode(Message.WakeDisplay)); finish(webSocket, true) }
                            is Message.Err -> finish(webSocket, false)
                            else -> {}
                        }
                    }
                    override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) { finish(webSocket, false) }
                    override fun onClosed(webSocket: WebSocket, code: Int, reason: String) { finish(webSocket, false) }
                })
                cont.invokeOnCancellation { ws.cancel() }
            }
        } ?: false
    }
}
