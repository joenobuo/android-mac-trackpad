package dev.eikichi.mactrackpad.net

import android.util.Log
import androidx.annotation.VisibleForTesting
import dev.eikichi.mactrackpad.BuildConfig
import dev.eikichi.mactrackpad.protocol.Message
import dev.eikichi.mactrackpad.protocol.Wire
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExecutorCoroutineDispatcher
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.net.InetAddress
import java.net.Socket
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.net.SocketFactory

sealed interface ConnectionState {
    data class Disconnected(val reason: String? = null) : ConnectionState
    data class Connecting(val host: String) : ConnectionState
    data class Pairing(val host: String) : ConnectionState
    data class Connected(val hostName: String) : ConnectionState
}

/** Accumulates deltas during bursts and transport back-pressure. */
class MoveCoalescer {
    private var dx = 0f
    private var dy = 0f
    private var dirty = false

    val pending: Boolean get() = dirty

    @Synchronized fun add(x: Float, y: Float) { dx += x; dy += y; dirty = true }

    @Synchronized fun drain(): Pair<Float, Float>? {
        if (!dirty) return null
        val r = dx to dy
        dx = 0f; dy = 0f; dirty = false
        return r
    }
}

/**
 * Tunes sockets for low-latency control frames: disables Nagle and shrinks the send buffer.
 * Nagle is off because `mv` frames are tiny. The send buffer is set to 4 KB (kernel may double it)
 * so that a stalled link shows up in OkHttp's `queueSize()` within a few frames instead of after
 * tens of KB, allowing `MoveFlusher`'s back-pressure to engage promptly. All frames on this socket
 * are small JSON messages, so the tiny buffer costs nothing on a healthy LAN.
 */
private class TunedSocketFactory : SocketFactory() {
    private val delegate = SocketFactory.getDefault()
    private fun tune(s: Socket) = s.apply {
        tcpNoDelay = true
        sendBufferSize = 4096
    }
    override fun createSocket() = tune(delegate.createSocket())
    override fun createSocket(host: String, port: Int) = tune(delegate.createSocket(host, port))
    override fun createSocket(host: String, port: Int, localHost: InetAddress, localPort: Int) =
        tune(delegate.createSocket(host, port, localHost, localPort))
    override fun createSocket(host: InetAddress, port: Int) = tune(delegate.createSocket(host, port))
    override fun createSocket(address: InetAddress, port: Int, localAddress: InetAddress, localPort: Int) =
        tune(delegate.createSocket(address, port, localAddress, localPort))
}

/**
 * Owns the WebSocket to the Mac. Every piece of mutable state below is confined to [conn], a
 * single-threaded dispatcher: OkHttp callbacks, public entry points and the flush and ping timers all
 * hop onto it before touching anything. In particular, move and button events share
 * the same FIFO, so a flush cannot pull a later move ahead of a button.
 */
class ConnectionManager(
    private val scope: CoroutineScope,
    private val repo: PairingStore,
    private val deviceName: String,
    injectedConn: CoroutineDispatcher? = null,
    webSocketFactory: WebSocket.Factory? = null,
    private val resolveHost: (suspend (hostName: String) -> String?)? = null,
    private val clock: () -> Long = { android.os.SystemClock.elapsedRealtime() },
    private val bleFactory: ((bleId: String, sid: String, onReady: () -> Unit, onPong: () -> Unit, onLost: () -> Unit) -> BleLink?)? = null,
) {
    /** Owned (and closed by [shutdown]) only when the caller did not inject a dispatcher. */
    private val ownsDispatcher = injectedConn == null
    private val conn: CoroutineDispatcher = injectedConn
        ?: Executors.newSingleThreadExecutor { r -> Thread({
            android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_FOREGROUND)
            r.run()
        }, "mactrackpad-conn") }.asCoroutineDispatcher()

    companion object {
        private const val TAG = "Conn"
        // Minimum spacing during a burst. The first event after idle never waits.
        const val FAST_GAP_MS = 4L
        const val WS_GAP_MS = 8L
        const val PING_MS = 5000L
        /** Errors that mean retrying cannot help; never auto-reconnect after these. */
        private val FATAL_CODES = setOf("badToken", "badVersion", "protocol")
    }

    private val client = webSocketFactory ?: OkHttpClient.Builder()
        .connectTimeout(3, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .socketFactory(TunedSocketFactory())
        .build()

    private val _state = MutableStateFlow<ConnectionState>(ConnectionState.Disconnected())
    val state: StateFlow<ConnectionState> = _state

    // --- all of the following are @conn-confined ---
    private var socket: WebSocket? = null
    private var target: Triple<String, Int, String?>? = null   // host, port, token
    private var reconnectJob: Job? = null
    private var flushJob: Job? = null
    private var lastFlushMs = -100L
    private var sampleTime: Long? = null
    private var packed = false
    private val mirror = MotionMirror(scope, conn, clock)
    private var pingJob: Job? = null
    private var missedPongs = 0
    // The Mac answers WS pings in FIFO order. A wake check follows wakeDisplay, so
    // a reply to an older, outstanding heartbeat cannot acknowledge the wake.
    private val wsPings = ArrayDeque<CompletableDeferred<Boolean>?>()
    private var pointer = PointerSender(false, ::sendWs)
    private val _diagnostics = MutableStateFlow(ConnectionDiagnostics())
    val diagnostics: StateFlow<ConnectionDiagnostics> = _diagnostics
    private var windows = Tier.entries.associateWith { PingWindow() }
    private var bleStatus: String? = null

    private fun refreshDiagnostics() {
        if (_state.value !is ConnectionState.Connected) return
        _diagnostics.value = _diagnostics.value.copy(
            active = _activeTier.value,
            stats = windows.mapValues { it.value.snapshot() },
            bleStatus = bleStatus,
            parallelMotion = backupLink() != null,
        )
    }

    private fun sendWs(message: Message) {
        socket?.send(Wire.encode(message))
    }

    private val policy = ReconnectPolicy()
    private var userDisconnected = false
    private var udp: UdpChannel? = null
    private var udpEnabled = true
    private var udpSid: String? = null
    private var udpJob: Job? = null
    private val udpHealth = TransportHealth()
    private val bleHealth = TransportHealth()
    private val ladder = TransportLadder()
    /** Retain even a scanning link so disabling BLE cancels the current attempt. */
    private var ble: MoveTransport? = null
    private var udpHeartbeat: Job? = null
    private var bleEnabled = false
    private var bleId: String? = null
    private var bleJob: Job? = null
    private var bleHeartbeat: Job? = null
    private var bleAttempt = 0
    // ---

    /** Set before queuing final cleanup so pending attempts cannot be adopted. */
    @Volatile private var shuttingDown = false

    private val coalescer = MoveCoalescer()
    private val scrCoalescer = MoveCoalescer()

    private val _activeTier = MutableStateFlow(Tier.WS)
    /** Which tier currently carries `mv`/`scr`; drives the header label. */
    val activeTier: StateFlow<Tier> = _activeTier

    /**
     * The transport that should carry `mv`/`scr` right now, or null for the WebSocket floor.
     * The single place that maps the ladder's verdict onto a live channel; read it fresh before
     * every send so a tier torn down a moment ago is never written to.
     */
    private fun activeTransport(): MoveTransport? = transportFor(ladder.active)

    private fun backupLink(): MoveTransport? =
        if (packed && ladder.active == Tier.UDP && bleHealth.state != HealthState.DOWN) ble else null

    /** Runs on [conn]: feeds one tier's health into the ladder and publishes the verdict. */
    private fun publish(tier: Tier, health: TransportHealth, nowMs: Long) =
        setTier(ladder.report(tier, health.state, nowMs), tier.label + when (health.state) {
            HealthState.DOWN -> " の応答が停止"
            HealthState.DEGRADED -> " の遅延が増加"
            HealthState.HEALTHY -> " の疎通を確認"
        })

    /**
     * Runs on [conn]: makes [tier] the published active tier. Tiers that gain or lose the
     * traffic are told, so BLE can raise/lower its connection interval.
     */
    private fun setTier(tier: Tier, reason: String) {
        val before = _activeTier.value
        if (before == tier) { refreshDiagnostics(); return }
        mirror.stop()
        transportFor(before)?.onActiveChanged(false)
        _activeTier.value = tier
        transportFor(tier)?.onActiveChanged(true)
        if (_state.value is ConnectionState.Connected) {
            val old = _diagnostics.value
            _diagnostics.value = old.copy(active = tier, switches = old.switches + 1, lastReason = reason)
        }
        refreshDiagnostics()
    }

    private fun transportFor(tier: Tier): MoveTransport? = when (tier) {
        Tier.UDP -> udp
        Tier.BLE -> ble
        Tier.WS -> null
    }

    fun connect(host: String, port: Int, token: String?) {
        scope.launch(conn) {
            userDisconnected = false
            target = Triple(host, port, token)
            reconnectJob?.cancel()
            open()
        }
    }

    /** Must run on [conn] so the `socket` field is assigned before any callback is processed. */
    private fun open() {
        if (shuttingDown) return
        val (host, port, token) = target ?: return
        socket?.cancel()
        _state.value = ConnectionState.Connecting(host)
        val req = Request.Builder().url("ws://$host:$port/").build()
        socket = client.newWebSocket(req, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                scope.launch(conn) {
                    if (webSocket !== socket) return@launch
                    val id = repo.deviceId()
                    if (webSocket !== socket) return@launch
                    webSocket.send(Wire.encode(Message.Hello(deviceId = id, name = deviceName, token = token)))
                }
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                scope.launch(conn) {
                    if (webSocket !== socket) return@launch
                    val msg = runCatching { Wire.decode(text) }
                        .getOrElse { Log.w(TAG, "bad msg $text"); return@launch }
                    handle(msg, host, port)
                }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                Log.w(TAG, "failure", t)
                scope.launch(conn) {
                    if (webSocket !== socket) return@launch
                    closed("接続失敗: ${t.message}")
                }
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                webSocket.close(1000, null)
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                scope.launch(conn) {
                    if (webSocket !== socket) return@launch
                    closed(reason.ifEmpty { null })
                }
            }
        })
    }

    private suspend fun handle(msg: Message, host: String, port: Int) {
        when (msg) {
            is Message.PairPin -> _state.value = ConnectionState.Pairing(host)
            is Message.Paired -> {
                val current = socket
                repo.save(Pairing(host, port, msg.token, msg.macAddr, msg.hostName))
                if (current !== socket) return
                target = Triple(host, port, msg.token)
                onReady(msg.hostName, msg.udpSid, msg.bleId, msg.ordered == true, msg.packed == true)
            }
            is Message.Ready -> onReady(msg.hostName, msg.udpSid, msg.bleId, msg.ordered == true, msg.packed == true)
            is Message.Err -> {
                // badToken: the stored pairing is worthless, drop it. badVersion / protocol: retrying
                // cannot help, so stop reconnecting but keep the pairing for a later app version.
                if (msg.code == "badToken") { repo.clear(); target = null }
                if (msg.code in FATAL_CODES) userDisconnected = true
                if (msg.code == "badPin") {
                    // Stay in pairing so the user can retype the PIN on the same socket.
                    _state.value = ConnectionState.Pairing(host)
                } else {
                    _state.value = ConnectionState.Disconnected("${msg.code}: ${msg.msg}")
                    socket?.close(1000, null)
                }
            }
            is Message.Ping -> socket?.send(Wire.encode(Message.Pong))
            is Message.Pong -> {
                if (wsPings.isEmpty()) return
                val wake = wsPings.removeFirst()
                if (wake == null) {
                    missedPongs = 0
                    windows.getValue(Tier.WS).pong(clock())
                    refreshDiagnostics()
                } else wake.complete(true)
            }
            else -> {}
        }
    }

    /**
     * Test seam: puts the manager into the state a `ready` message would, without a socket.
     * Runs on [conn] like the real path. Never call from production code.
     *
     * `target` は設定しないので、`startUdp()` は何もしない(UDP 段はこのシームでは存在しない)。
     */
    @VisibleForTesting
    internal fun debugReady(hostName: String, udpSid: String?, bleId: String?) {
        scope.launch(conn) {
            onReady(hostName, udpSid, bleId, false)
        }
    }

    private fun onReady(hostName: String, sid: String?, bluetoothId: String?, ordered: Boolean, packed: Boolean = false) {
        if (shuttingDown) return
        udpSid = sid
        bleId = bluetoothId
        pointer = PointerSender(ordered, ::sendWs)
        this.packed = packed && ordered
        policy.onSuccess()
        missedPongs = 0
        windows = Tier.entries.associateWith { PingWindow() }
        _diagnostics.value = ConnectionDiagnostics(active = Tier.WS)
        // Do not replay previous gestures into a new session.
        coalescer.drain(); scrCoalescer.drain()
        _state.value = ConnectionState.Connected(hostName)
        flushJob?.cancel()
        flushJob = null
        sampleTime = null
        lastFlushMs = -100L
        pingJob?.cancel()
        pingJob = scope.launch(conn) {
            while (isActive) {
                delay(PING_MS)
                // Spec: 2 missed pongs close the connection. The counter is incremented before
                // each ping and reset by any `pong`, so it leads the misses by one: tick 1 sends
                // the first ping, tick 2 sends with 1 unanswered, tick 3 sees 3 with 2 unanswered.
                if (++missedPongs > 2) { socket?.cancel(); return@launch }
                wsPings.addLast(null)
                windows.getValue(Tier.WS).ping(clock())
                sendWs(Message.Ping)
                refreshDiagnostics()
            }
        }
        startUdp()
        startBle()
    }

    /**
     * Runs on [conn]. Drives one tier's [TransportHealth]: pings on its schedule and reports the
     * not-DOWN→DOWN edge to the ladder (pongs are reported where they arrive). [transport] is
     * re-read every tick so a torn-down channel is never pinged.
     */
    private fun startHeartbeat(tier: Tier, health: TransportHealth, transport: () -> MoveTransport?): Job =
        scope.launch(conn) {
            while (isActive && !shuttingDown) {
                val now = clock()
                val wasDown = health.state == HealthState.DOWN
                if (health.onTick(now)) {
                    windows.getValue(tier).ping(now)
                    transport()?.sendPing()
                    refreshDiagnostics()
                }
                // onTick only ever moves the state toward DOWN; report that edge so the ladder
                // demotes without waiting for a pong that won't come.
                if (!wasDown && health.state == HealthState.DOWN) {
                    publish(tier, health, now)
                    // A BLE link that stops answering — a wedged GATT write, a peer that went
                    // silent without the stack noticing — never delivers onLost, so this Down
                    // edge is the only restart trigger there is. startBle() tears the channel
                    // down and starts a new attempt.
                    if (tier == Tier.BLE) startBle(reason = "Bluetooth の応答が停止")
                }
                delay(500)
            }
        }

    /** Runs on [conn]: tears down any existing UDP channel/heartbeat and, if enabled, starts fresh. */
    private fun startUdp() {
        udpHeartbeat?.cancel()
        udpJob?.cancel()
        udp?.close(); udp = null
        udpHealth.reset()
        windows.getValue(Tier.UDP).stop()
        setTier(ladder.forget(Tier.UDP), "UDP を再設定")
        val sid = udpSid
        val (host, port, _) = target ?: return
        if (udpEnabled && sid != null) {
            val usePacked = packed
            udpJob = scope.launch(conn) {
                var ch: UdpChannel? = null
                // Identity anchor for the stale-pong guard below: unlike [ch] (nulled once adopted,
                // so `finally` won't close a channel we're keeping), this is never cleared, so a
                // pong arriving after this channel is replaced/closed still compares correctly.
                // A plain array (not `lateinit`) so the `onPong` hop can never see it unset: a
                // datagram could in theory arrive before construction finishes.
                val holder = arrayOfNulls<UdpChannel>(1)
                try {
                    withContext(Dispatchers.IO + NonCancellable) {
                        ch = runCatching {
                            UdpChannel(host, port, sid, scope, usePacked) {
                                scope.launch(conn) {
                                    val me = holder[0]
                                    if (me != null && udp === me) {
                                        val now = clock()
                                        windows.getValue(Tier.UDP).pong(now)
                                        udpHealth.onPong(now)
                                        publish(Tier.UDP, udpHealth, now)
                                    }
                                }
                            }.also { holder[0] = it }
                        }.getOrNull()
                    }
                    val channel = ch ?: return@launch
                    // Construction runs under NonCancellable, so a job cancelled in the meantime
                    // (e.g. setUdpEnabled(false) then quickly back to true) still resumes here:
                    // `udp == null` and re-checking this coroutine's own cancellation state stop
                    // it from adopting a second channel alongside (or instead of) a newer one.
                    if (currentCoroutineContext().isActive && udp == null && !shuttingDown &&
                        _state.value is ConnectionState.Connected && udpSid == sid && udpEnabled
                    ) {
                        udp = channel
                        ch = null            // adopted: don't close in finally
                        udpHeartbeat = startHeartbeat(Tier.UDP, udpHealth) { udp }
                    }
                } finally {
                    ch?.close()              // not adopted (state changed, or cancelled at any point)
                }
            }
        }
    }

    private fun stopBle(reason: String) {
        mirror.stop()
        bleJob?.cancel(); bleJob = null
        bleHeartbeat?.cancel(); bleHeartbeat = null
        val previous = ble
        ble = null
        previous?.close()
        bleHealth.reset()
        windows.getValue(Tier.BLE).stop()
        bleStatus = null
        setTier(ladder.forget(Tier.BLE), reason)
    }

    private fun retryBle(reason: String) {
        val waitMs = (1000L shl bleAttempt).coerceAtMost(10_000L)
        bleAttempt = (bleAttempt + 1).coerceAtMost(4)
        startBle(waitMs, reason)
    }

    /** bleJob owns the backoff and connection deadline until the first pong. Every
     * callback checks link identity, even for multiple attempts with the same sid. */
    private fun startBle(waitMs: Long = 0L, reason: String = "Bluetooth を再設定") {
        stopBle(reason)
        val id = bleId ?: return
        val sid = udpSid ?: return
        val factory = bleFactory ?: return
        if (!bleEnabled || shuttingDown || _state.value !is ConnectionState.Connected) return
        bleStatus = if (waitMs > 0) "$reason・再試行待ち" else "接続中"
        refreshDiagnostics()
        bleJob = scope.launch(conn) {
            delay(waitMs)
            if (shuttingDown || !bleEnabled || sid != udpSid || !isActive) return@launch
            bleStatus = "接続中"
            refreshDiagnostics()
            lateinit var link: BleLink
            fun current() = !shuttingDown && bleEnabled && ble === link && udpSid == sid &&
                _state.value is ConnectionState.Connected
            link = factory(
                id, sid,
                /* onReady */ {
                    scope.launch(conn) ready@{
                        if (!current() || bleHeartbeat != null) return@ready
                        bleStatus = "応答待ち"
                        bleHeartbeat = startHeartbeat(Tier.BLE, bleHealth) { ble }
                        bleJob?.cancel()
                        bleJob = scope.launch(conn) {
                            delay(6_000)
                            if (current()) retryBle("Bluetooth の初回応答なし")
                        }
                    }
                },
                /* onPong */ {
                    scope.launch(conn) pong@{
                        if (!current() || bleHeartbeat == null) return@pong
                        bleJob?.cancel(); bleJob = null
                        bleAttempt = 0
                        bleStatus = null
                        val now = clock()
                        windows.getValue(Tier.BLE).pong(now)
                        bleHealth.onPong(now)
                        if (BuildConfig.DEBUG) Log.d(TAG, "ble pong rtt=${bleHealth.lastRttMs}ms state=${bleHealth.state}")
                        publish(Tier.BLE, bleHealth, now)
                    }
                },
                /* onLost */ {
                    scope.launch(conn) { if (current()) retryBle("Bluetooth 切断") }
                },
            ) ?: run {
                bleStatus = "利用不可"
                refreshDiagnostics()
                return@launch
            }
            ble = link
            if (!current()) { ble = null; link.close(); return@launch }
            try {
                link.start(packed)
            } catch (_: SecurityException) {
                stopBle("Bluetooth の権限なし")
                bleStatus = "権限なし"
                refreshDiagnostics()
                return@launch
            }
            delay(20_000) // scan + GATT negotiation, even when an OS callback never arrives
            if (current()) retryBle("Bluetooth 接続タイムアウト")
        }
    }

    /** Runs on [conn]; only ever reached for the socket that is still current. */
    private fun closed(reason: String?) {
        flushJob?.cancel(); flushJob = null; pingJob?.cancel(); udpJob?.cancel(); udpHeartbeat?.cancel()
        socket = null
        udp?.close(); udp = null; udpSid = null; udpHealth.reset()
        stopBle("切断")
        bleId = null; bleAttempt = 0
        ladder.reset(); setTier(Tier.WS, "切断")
        wsPings.forEach { it?.complete(false) }
        wsPings.clear()
        _diagnostics.value = ConnectionDiagnostics()
        if (_state.value !is ConnectionState.Disconnected) _state.value = ConnectionState.Disconnected(reason)
        if (!userDisconnected && target?.third != null) scheduleReconnect()
    }

    /** Toggles the UDP fast path at runtime; hops onto [conn]. */
    fun setUdpEnabled(enabled: Boolean) {
        scope.launch(conn) {
            udpEnabled = enabled
            if (!enabled) {
                udpHeartbeat?.cancel(); udpJob?.cancel(); udp?.close(); udp = null
                udpHealth.reset(); windows.getValue(Tier.UDP).stop()
                setTier(ladder.forget(Tier.UDP), "UDP をオフに変更")
            } else if (_state.value is ConnectionState.Connected && udp == null) {
                startUdp()
            }
        }
    }

    /** Toggles the BLE tier at runtime; hops onto [conn]. */
    fun setBleEnabled(enabled: Boolean) {
        scope.launch(conn) {
            bleEnabled = enabled
            bleAttempt = 0
            if (!enabled) {
                stopBle("Bluetooth をオフに変更")
            } else if (_state.value is ConnectionState.Connected && ble == null && bleJob?.isActive != true) {
                startBle()
            }
        }
    }

    private fun scheduleReconnect() {
        reconnectJob?.cancel()
        reconnectJob = scope.launch(conn) {
            val d = policy.onFailure()
            var delayMs = d.delayMs
            if (d.rediscover && resolveHost != null) {
                val (host, port, token) = target ?: return@launch
                val hostName = repo.pairing.first()?.hostName
                val found = hostName?.let { runCatching { resolveHost.invoke(it) }.getOrNull() }
                if (found != null && found != host) {
                    Log.i(TAG, "rediscovered $hostName at $found (was $host)")
                    target = Triple(found, port, token)
                    repo.updateHost(found, port)
                    policy.resetBackoff()
                    delayMs = 1000
                }
            }
            delay(delayMs)
            if (!userDisconnected) open()
        }
    }

    /** Network came back or the app returned to the foreground: skip the backoff and reconnect now. */
    fun kick() {
        scope.launch(conn) {
            if (userDisconnected || target?.third == null) return@launch
            if (_state.value is ConnectionState.Connected) {
                udp?.sendPing()
                if (bleHeartbeat != null) ble?.sendPing()
                return@launch
            }
            reconnectJob?.cancel()
            policy.resetBackoff()
            open()
        }
    }

    /** Default network lost: drop the socket so the normal failure → reconnect path runs. */
    fun onNetworkLost() {
        scope.launch(conn) { socket?.cancel() }
    }

    fun submitPin(pin: String) {
        scope.launch(conn) { socket?.send(Wire.encode(Message.Pair(pin))) }
    }

    fun move(dx: Float, dy: Float, eventTimeMs: Long? = null) = enqueueInput {
        coalescer.add(dx, dy)
        sampleTime = eventTimeMs
        flushInput()
    }

    private val wsMoves = MoveFlusher(coalescer, { socket?.queueSize() ?: 0L }) { dx, dy ->
        pointer.move(dx, dy, null, sampleTime)
    }
    private val wsScroll = MoveFlusher(scrCoalescer, { socket?.queueSize() ?: 0L }) { dx, dy ->
        sendWs(Message.Scr(dx, dy))
    }

    /** Send immediately when possible. Only a burst or a backed-up WS needs a timer.
     * Retry on the current tier so a switch never leaves a pending delta behind. */
    private fun flushInput() {
        if (!coalescer.pending && !scrCoalescer.pending) return
        val fast = activeTransport()
        val gap = if (fast != null) FAST_GAP_MS else WS_GAP_MS
        val now = clock()
        val remaining = gap - (now - lastFlushMs)
        if (remaining <= 0) {
            if (fast != null) {
                coalescer.drain()?.let { (x, y) ->
                    val sample = pointer.move(x, y, fast, sampleTime)
                    if (sample != null) backupLink()?.let { mirror.offer(it, sample) }
                }
                scrCoalescer.drain()?.let { (x, y) -> fast.sendScr(x, y) }
            } else {
                wsMoves.flush()
                wsScroll.flush()
            }
            lastFlushMs = now
            if (!coalescer.pending && !scrCoalescer.pending) return
        }
        if (flushJob != null) return
        val session = _state.value
        flushJob = scope.launch(conn) {
            delay(if (remaining > 0) remaining else gap)
            flushJob = null
            if (!shuttingDown && _state.value === session) flushInput()
        }
    }

    private fun enqueueInput(action: () -> Unit) {
        val session = _state.value as? ConnectionState.Connected ?: return
        scope.launch(conn) {
            if (_state.value === session && !shuttingDown) action()
        }
    }

    fun send(m: Message) = enqueueInput {
        when (m) {
            is Message.Scr -> {
                scrCoalescer.add(m.dx, m.dy)
                flushInput()
            }
            is Message.Btn, is Message.Click -> {
                pointer.button(m, coalescer.drain(), sampleTime)
                sampleTime = null
                lastFlushMs = -100L
            }
            else -> sendWs(m)
        }
    }

    /** Reuse the authenticated socket, falling back to WoL if it has gone silent. */
    suspend fun wakeIfConnected(): Boolean = withContext(conn) {
        val ws = socket ?: return@withContext false
        if (_state.value !is ConnectionState.Connected || shuttingDown) return@withContext false
        val reply = CompletableDeferred<Boolean>()
        if (!ws.send(Wire.encode(Message.WakeDisplay)) || !ws.send(Wire.encode(Message.Ping))) {
            return@withContext false
        }
        wsPings.addLast(reply)
        withTimeoutOrNull(1500) { reply.await() } ?: false
    }

    /** A successful probe may race the regular reconnect or a live session. */
    fun reconnectAfterWake(pairing: Pairing) {
        scope.launch(conn) {
            if (shuttingDown || userDisconnected || _state.value !is ConnectionState.Disconnected) return@launch
            reconnectJob?.cancel()
            target = Triple(pairing.host, pairing.port, pairing.token)
            open()
        }
    }

    /** viewModelScope has already been cancelled in onCleared. Queue a final,
     * non-suspending cleanup directly on the owner dispatcher, so pending BLE
     * attempts, wake waiters, and the WS carrying held input are all closed. */
    fun shutdown() {
        if (shuttingDown) return
        shuttingDown = true
        conn.dispatch(kotlin.coroutines.EmptyCoroutineContext) {
            disconnectNow()
            if (ownsDispatcher) (conn as ExecutorCoroutineDispatcher).close()
        }
    }

    private fun disconnectNow() {
        userDisconnected = true
        reconnectJob?.cancel()
        socket?.close(1000, "bye")
        closed(null)
    }

    fun disconnect() {
        scope.launch(conn) { disconnectNow() }
    }
}
