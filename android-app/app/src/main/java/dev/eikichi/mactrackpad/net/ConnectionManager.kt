package dev.eikichi.mactrackpad.net

import android.util.Log
import dev.eikichi.mactrackpad.protocol.Message
import dev.eikichi.mactrackpad.protocol.Wire
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.util.concurrent.TimeUnit
import kotlin.math.min

sealed interface ConnectionState {
    data class Disconnected(val reason: String? = null) : ConnectionState
    data class Connecting(val host: String) : ConnectionState
    data class Pairing(val host: String) : ConnectionState
    data class Connected(val hostName: String) : ConnectionState
}

/** Accumulates cursor deltas between flushes so the wire sees at most one `mv` per tick. */
class MoveCoalescer {
    private var dx = 0f
    private var dy = 0f
    private var dirty = false

    @Synchronized fun add(x: Float, y: Float) { dx += x; dy += y; dirty = true }

    @Synchronized fun drain(): Pair<Float, Float>? {
        if (!dirty) return null
        val r = dx to dy
        dx = 0f; dy = 0f; dirty = false
        return r
    }
}

class ConnectionManager(
    private val scope: CoroutineScope,
    private val repo: PairingRepository,
    private val deviceName: String,
) {
    companion object { private const val TAG = "Conn"; const val FLUSH_MS = 8L; const val PING_MS = 5000L }

    private val client = OkHttpClient.Builder()
        .connectTimeout(3, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .build()

    private val _state = MutableStateFlow<ConnectionState>(ConnectionState.Disconnected())
    val state: StateFlow<ConnectionState> = _state

    private var socket: WebSocket? = null
    private var target: Triple<String, Int, String?>? = null   // host, port, token
    private var reconnectJob: Job? = null
    private var flushJob: Job? = null
    private var pingJob: Job? = null
    private var missedPongs = 0
    private var backoffMs = 1000L
    private var userDisconnected = false
    private val coalescer = MoveCoalescer()

    fun connect(host: String, port: Int, token: String?) {
        userDisconnected = false
        target = Triple(host, port, token)
        reconnectJob?.cancel()
        open()
    }

    private fun open() {
        val (host, port, token) = target ?: return
        socket?.cancel()
        _state.value = ConnectionState.Connecting(host)
        val req = Request.Builder().url("ws://$host:$port/").build()
        socket = client.newWebSocket(req, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                scope.launch {
                    val id = repo.deviceId()
                    webSocket.send(Wire.encode(Message.Hello(deviceId = id, name = deviceName, token = token)))
                }
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                val msg = runCatching { Wire.decode(text) }.getOrElse { Log.w(TAG, "bad msg $text"); return }
                scope.launch { handle(msg, host, port) }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                Log.w(TAG, "failure", t)
                onClosed("接続失敗: ${t.message}")
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) { webSocket.close(1000, null) }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) { onClosed(reason.ifEmpty { null }) }
        })
    }

    private suspend fun handle(msg: Message, host: String, port: Int) {
        when (msg) {
            is Message.PairPin -> _state.value = ConnectionState.Pairing(host)
            is Message.Paired -> {
                repo.save(Pairing(host, port, msg.token, msg.macAddr, msg.hostName))
                target = Triple(host, port, msg.token)
                onReady(msg.hostName)
            }
            is Message.Ready -> onReady(msg.hostName)
            is Message.Err -> {
                if (msg.code == "badToken") { repo.clear(); target = null }
                _state.value = ConnectionState.Disconnected("${msg.code}: ${msg.msg}")
                if (msg.code != "badPin") { userDisconnected = msg.code == "badToken"; socket?.close(1000, null) }
                else _state.value = ConnectionState.Pairing(host)
            }
            is Message.Ping -> socket?.send(Wire.encode(Message.Pong))
            is Message.Pong -> missedPongs = 0
            else -> {}
        }
    }

    private fun onReady(hostName: String) {
        backoffMs = 1000
        missedPongs = 0
        _state.value = ConnectionState.Connected(hostName)
        flushJob?.cancel()
        flushJob = scope.launch {
            while (isActive) {
                delay(FLUSH_MS)
                coalescer.drain()?.let { (dx, dy) -> socket?.send(Wire.encode(Message.Mv(dx, dy))) }
            }
        }
        pingJob?.cancel()
        pingJob = scope.launch {
            while (isActive) {
                delay(PING_MS)
                if (++missedPongs > 2) { socket?.cancel(); return@launch }
                socket?.send(Wire.encode(Message.Ping))
            }
        }
    }

    private fun onClosed(reason: String?) {
        flushJob?.cancel(); pingJob?.cancel()
        socket = null
        if (_state.value !is ConnectionState.Disconnected) _state.value = ConnectionState.Disconnected(reason)
        if (!userDisconnected && target?.third != null) scheduleReconnect()
    }

    private fun scheduleReconnect() {
        reconnectJob?.cancel()
        reconnectJob = scope.launch {
            delay(backoffMs)
            backoffMs = min(backoffMs * 2, 10_000)
            if (!userDisconnected) open()
        }
    }

    fun submitPin(pin: String) { socket?.send(Wire.encode(Message.Pair(pin))) }

    fun move(dx: Float, dy: Float) { if (_state.value is ConnectionState.Connected) coalescer.add(dx, dy) }

    fun send(m: Message) { if (_state.value is ConnectionState.Connected) socket?.send(Wire.encode(m)) }

    fun disconnect() {
        userDisconnected = true
        reconnectJob?.cancel()
        socket?.close(1000, "bye")
        onClosed(null)
    }
}
