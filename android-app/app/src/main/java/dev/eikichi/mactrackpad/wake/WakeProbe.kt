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

    suspend fun probe(host: String, port: Int, token: String, timeoutMs: Long): ProbeResult {
        val id = repo.deviceId()
        return runCatching {
            withTimeoutOrNull(timeoutMs) {
                suspendCancellableCoroutine<ProbeResult> { cont ->
                    var done = false
                    fun finish(ws: WebSocket, result: ProbeResult) {
                        if (done) return
                        done = true
                        ws.close(1000, null)
                        if (cont.isActive) cont.resume(result)
                    }
                    val ws = client.newWebSocket(Request.Builder().url("ws://$host:$port/").build(), object : WebSocketListener() {
                        override fun onOpen(webSocket: WebSocket, response: Response) {
                            webSocket.send(Wire.encode(Message.Hello(deviceId = id, name = deviceName, token = token, probe = true)))
                        }
                        override fun onMessage(webSocket: WebSocket, text: String) {
                            when (val msg = runCatching { Wire.decode(text) }.getOrNull()) {
                                is Message.Ready -> {
                                    webSocket.send(Wire.encode(Message.WakeDisplay))
                                    finish(webSocket, ProbeResult.Ready)
                                }
                                is Message.Err -> finish(webSocket, errToResult(msg))
                                else -> {}
                            }
                        }
                        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                            finish(webSocket, ProbeResult.Failed)
                        }
                        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                            finish(webSocket, ProbeResult.Failed)
                        }
                    })
                    cont.invokeOnCancellation { ws.cancel() }
                }
            } ?: ProbeResult.Failed
        }.getOrElse { ProbeResult.Failed }
    }

    private fun errToResult(err: Message.Err): ProbeResult = when (err.code) {
        "badToken", "badVersion" -> ProbeResult.Fatal("ペアリングが無効です。ペアリングし直してください")
        else -> ProbeResult.Failed
    }
}
