package dev.eikichi.mactrackpad.net

import android.util.Log
import androidx.annotation.VisibleForTesting
import dev.eikichi.mactrackpad.BuildConfig
import dev.eikichi.mactrackpad.protocol.Message
import dev.eikichi.mactrackpad.protocol.Wire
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
 * single-threaded dispatcher: OkHttp callbacks, public entry points and the flush/ping loops all
 * hop onto it before touching anything, so there is exactly one mutation context. The only
 * exception is [coalescer], which is internally `@Synchronized` and fed straight from the UI by
 * [move]; [scrCoalescer] is only ever touched on [conn] (via [send]) and shares the type for
 * convenience.
 */
class ConnectionManager(
    private val scope: CoroutineScope,
    private val repo: PairingStore,
    private val deviceName: String,
    injectedConn: CoroutineDispatcher? = null,
    private val resolveHost: (suspend (hostName: String) -> String?)? = null,
    private val clock: () -> Long = { android.os.SystemClock.elapsedRealtime() },
    private val bleFactory: ((bleId: String, sid: String, onReady: () -> Unit, onPong: () -> Unit, onLost: () -> Unit) -> BleLink?)? = null,
) {
    /** Owned (and closed by [shutdown]) only when the caller did not inject a dispatcher. */
    private val ownsDispatcher = injectedConn == null
    private val conn: CoroutineDispatcher = injectedConn
        ?: Executors.newSingleThreadExecutor { r -> Thread(r, "mactrackpad-conn") }.asCoroutineDispatcher()

    companion object {
        private const val TAG = "Conn"
        const val FLUSH_MS = 8L
        /** Flush period while `mv` rides the WebSocket. Fewer, larger frames stall less on a lossy TCP link. */
        const val WS_FLUSH_MS = 16L
        const val PING_MS = 5000L
        /** Errors that mean retrying cannot help; never auto-reconnect after these. */
        private val FATAL_CODES = setOf("badToken", "badVersion", "protocol")
    }

    private val client = OkHttpClient.Builder()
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
    private var pingJob: Job? = null
    private var missedPongs = 0
    private val policy = ReconnectPolicy()
    private var userDisconnected = false
    @Volatile private var udp: UdpChannel? = null
    private var udpEnabled = true
    private var udpSid: String? = null
    @Volatile private var udpJob: Job? = null
    private val udpHealth = TransportHealth()
    private val bleHealth = TransportHealth()
    private val ladder = TransportLadder()
    /** BLE tier channel; null until a [BleLink] is adopted. */
    @Volatile private var ble: MoveTransport? = null
    @Volatile private var udpHeartbeat: Job? = null
    private var bleEnabled = false
    private var bleId: String? = null
    @Volatile private var bleJob: Job? = null
    @Volatile private var bleHeartbeat: Job? = null
    private var bleAttempt = 0
    // ---

    /**
     * Set by [shutdown] before it touches `udp`/`udpJob`/`udpHeartbeat` off-[conn] (see the
     * comment on [shutdown]). Volatile so the [conn]-confined `startUdp()` adoption check and the
     * heartbeat loop observe it promptly and refuse to resurrect UDP after teardown has begun.
     */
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

    /** Runs on [conn]: feeds one tier's health into the ladder and publishes the verdict. */
    private fun publish(tier: Tier, health: TransportHealth, nowMs: Long) =
        setTier(ladder.report(tier, health.state, nowMs))

    /**
     * Runs on [conn]: makes [tier] the published active tier. Tiers that gain or lose the
     * traffic are told, so BLE can raise/lower its connection interval.
     */
    private fun setTier(tier: Tier) {
        val before = _activeTier.value
        if (before == tier) return
        transportFor(before)?.onActiveChanged(false)
        _activeTier.value = tier
        transportFor(tier)?.onActiveChanged(true)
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
                repo.save(Pairing(host, port, msg.token, msg.macAddr, msg.hostName))
                target = Triple(host, port, msg.token)
                onReady(msg.hostName)
            }
            is Message.Ready -> { udpSid = msg.udpSid; bleId = msg.bleId; onReady(msg.hostName) }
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
            is Message.Pong -> missedPongs = 0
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
            this@ConnectionManager.udpSid = udpSid
            this@ConnectionManager.bleId = bleId
            onReady(hostName)
        }
    }

    private fun onReady(hostName: String) {
        policy.onSuccess()
        missedPongs = 0
        // Fresh session: anything left over from before the (re)connect would replay as one
        // stale jump on the first tick. Drained here, before the state flip below, because
        // move() only starts feeding the coalescer once state is Connected — draining after the
        // flip could race a just-arrived real delta and throw it away along with the stale one.
        coalescer.drain(); scrCoalescer.drain()
        _state.value = ConnectionState.Connected(hostName)
        flushJob?.cancel()
        flushJob = scope.launch(conn) {
            // WebSocket path: only hand OkHttp a frame when its send queue is empty, otherwise the
            // deltas keep summing in the coalescer (see MoveFlusher). Both mv and scr are
            // back-pressured this way so neither replays stale motion once the queue clears.
            val wsFlusher = MoveFlusher(
                coalescer,
                // Fail open: with no socket this loop is already being cancelled by closed() on
                // the same dispatcher, so treating "no socket" as "queue empty" drops at most one
                // stale delta rather than hoarding it for replay after reconnect.
                queuedBytes = { socket?.queueSize() ?: 0L },
            ) { dx, dy -> socket?.send(Wire.encode(Message.Mv(dx, dy))) }
            val wsScrFlusher = MoveFlusher(
                scrCoalescer,
                queuedBytes = { socket?.queueSize() ?: 0L },
            ) { dx, dy -> socket?.send(Wire.encode(Message.Scr(dx, dy))) }
            while (isActive) {
                delay(if (activeTransport() != null) FLUSH_MS else WS_FLUSH_MS)
                // Re-read after the delay: the tier may have been torn down while we slept, and
                // the delta must not be drained into a dead channel.
                val t = activeTransport()
                if (t != null) {
                    coalescer.drain()?.let { (dx, dy) -> t.sendMv(dx, dy) }
                    // A scroll delta may have been parked in scrCoalescer while we were on the
                    // WebSocket; don't strand it now that a fast tier is back.
                    scrCoalescer.drain()?.let { (dx, dy) -> t.sendScr(dx, dy) }
                } else {
                    wsFlusher.flush()
                    wsScrFlusher.flush()
                }
            }
        }
        pingJob?.cancel()
        pingJob = scope.launch(conn) {
            while (isActive) {
                delay(PING_MS)
                // Spec: 2 missed pongs close the connection. The counter is incremented before
                // each ping and reset by any `pong`, so it leads the misses by one: tick 1 sends
                // the first ping, tick 2 sends with 1 unanswered, tick 3 sees 3 with 2 unanswered.
                if (++missedPongs > 2) { socket?.cancel(); return@launch }
                socket?.send(Wire.encode(Message.Ping))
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
                if (health.onTick(now)) transport()?.sendPing()
                // onTick only ever moves the state toward DOWN; report that edge so the ladder
                // demotes without waiting for a pong that won't come.
                if (!wasDown && health.state == HealthState.DOWN) {
                    publish(tier, health, now)
                    // A BLE link that stops answering — a wedged GATT write, a peer that went
                    // silent without the stack noticing — never delivers onLost, so this Down
                    // edge is the only restart trigger there is. startBle() tears the channel
                    // down and reconnects with backoff.
                    if (tier == Tier.BLE) startBle()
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
        setTier(ladder.forget(Tier.UDP))
        val sid = udpSid
        val (host, port, _) = target ?: return
        if (udpEnabled && sid != null) {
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
                            UdpChannel(host, port, sid, scope) {
                                scope.launch(conn) {
                                    val me = holder[0]
                                    if (me != null && udp === me) {
                                        val now = clock()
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

    /**
     * Runs on [conn]: tears down any BLE link and, if the setting is on and the Mac advertised a
     * bleId, connects. Unlike UDP there is no probe: the link either comes up (onReady → first
     * ping → pong → Healthy) or is lost, in which case we retry with backoff while enabled.
     */
    private fun startBle() {
        bleHeartbeat?.cancel(); bleJob?.cancel()
        // Close before forget(): the channel's own teardown handles the GATT disconnect, so
        // onActiveChanged(false) being skipped here (ble is already null by the time setTier
        // below could fire it) doesn't matter — close() drops the connection outright.
        ble?.close(); ble = null
        bleHealth.reset()
        setTier(ladder.forget(Tier.BLE))
        val id = bleId ?: return
        val sid = udpSid ?: return
        val factory = bleFactory ?: return
        if (!bleEnabled) return
        bleJob = scope.launch(conn) {
            val holder = arrayOfNulls<BleLink>(1)
            val channel = factory(
                id, sid,
                /* onReady */ {
                    scope.launch(conn) {
                        val me = holder[0] ?: return@launch
                        // udpSid != sid: this channel belongs to a session that has since been
                        // replaced (or dropped) — its datagrams would carry a dead sid the Mac
                        // would drop, so refuse adoption rather than go quietly dark.
                        if (ble != null || shuttingDown || !bleEnabled || udpSid != sid || _state.value !is ConnectionState.Connected) { me.close(); return@launch }
                        ble = me
                        bleAttempt = 0
                        bleHeartbeat = startHeartbeat(Tier.BLE, bleHealth) { ble }
                        // No explicit probe here: startHeartbeat's first tick already pings on this
                        // same instant, since bleHealth was just reset() (DOWN, lastPingAt == -1) and
                        // TransportHealth.onTick returns true immediately.
                    }
                },
                /* onPong */ {
                    scope.launch(conn) {
                        val me = holder[0]
                        if (me != null && ble === me) {
                            val now = clock()
                            bleHealth.onPong(now)
                            // Standby BLE sits at LOW_POWER (100–125 ms interval), so this is the
                            // number that decides whether the tier reads Degraded while idle.
                            if (BuildConfig.DEBUG) Log.d(TAG, "ble pong rtt=${bleHealth.lastRttMs}ms state=${bleHealth.state}")
                            publish(Tier.BLE, bleHealth, now)
                        }
                    }
                },
                /* onLost */ {
                    scope.launch(conn) {
                        val me = holder[0] ?: return@launch
                        // Stale session: this channel's sid is no longer the live one (a newer
                        // startBle() has already run for the current session, or the session was
                        // torn down). Its own bleHealth/ladder state is not ours to touch or retry.
                        if (udpSid != sid) { me.close(); return@launch }
                        if (ble === me) { ble = null; bleHeartbeat?.cancel() }
                        bleHealth.reset()
                        setTier(ladder.forget(Tier.BLE))
                        if (bleEnabled && !shuttingDown && _state.value is ConnectionState.Connected && udpSid == sid) {
                            val delayMs = (1000L shl bleAttempt).coerceAtMost(10_000L)   // 1s,2s,4s,8s,10s,10s…
                            bleAttempt = (bleAttempt + 1).coerceAtMost(10)
                            delay(delayMs)
                            if (bleEnabled && !shuttingDown && ble == null && _state.value is ConnectionState.Connected) startBle()
                        }
                    }
                },
            ) ?: run {
                Log.i(TAG, "BLE tier unavailable (permission or adapter)")
                return@launch
            }
            holder[0] = channel
            channel.start(packed = false)
        }
    }

    /** Runs on [conn]; only ever reached for the socket that is still current. */
    private fun closed(reason: String?) {
        flushJob?.cancel(); pingJob?.cancel(); udpJob?.cancel(); udpHeartbeat?.cancel()
        socket = null
        udp?.close(); udp = null; udpSid = null; udpHealth.reset()
        bleHeartbeat?.cancel(); bleJob?.cancel()
        // ble is nulled here, before ladder.reset()/setTier() below, so the onActiveChanged(false)
        // that setTier() would otherwise fire on it never runs — moot anyway, since close() drops
        // the GATT link itself regardless of connection-priority state.
        ble?.close(); ble = null; bleId = null; bleHealth.reset(); bleAttempt = 0
        ladder.reset(); setTier(Tier.WS)
        if (_state.value !is ConnectionState.Disconnected) _state.value = ConnectionState.Disconnected(reason)
        if (!userDisconnected && target?.third != null) scheduleReconnect()
    }

    /** Toggles the UDP fast path at runtime; hops onto [conn]. */
    fun setUdpEnabled(enabled: Boolean) {
        scope.launch(conn) {
            udpEnabled = enabled
            if (!enabled) {
                udpHeartbeat?.cancel(); udpJob?.cancel(); udp?.close(); udp = null
                udpHealth.reset(); setTier(ladder.forget(Tier.UDP))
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
                bleHeartbeat?.cancel(); bleJob?.cancel()
                // See startBle(): close() disconnects the GATT itself, so skipping
                // onActiveChanged(false) here (ble is nulled first) is moot.
                ble?.close(); ble = null
                bleHealth.reset(); setTier(ladder.forget(Tier.BLE))
            } else if (_state.value is ConnectionState.Connected && ble == null) {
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
            if (_state.value is ConnectionState.Connected) { udp?.sendPing(); ble?.sendPing(); return@launch }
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

    fun move(dx: Float, dy: Float) { if (_state.value is ConnectionState.Connected) coalescer.add(dx, dy) }

    fun send(m: Message) {
        if (_state.value !is ConnectionState.Connected) return
        scope.launch(conn) {
            if (m is Message.Scr) {
                val t = activeTransport()
                if (t != null) t.sendScr(m.dx, m.dy) else scrCoalescer.add(m.dx, m.dy)
            } else {
                socket?.send(Wire.encode(m))
            }
        }
    }

    /** Tear down for good: disconnect and release the dispatcher thread we created. */
    fun shutdown() {
        // Off-`conn` on purpose: `disconnect()` below launches on `scope`, which callers typically
        // tie to a lifecycle that is already cancelled by the time `shutdown()` runs (e.g.
        // viewModelScope in onCleared()), so that launch would never execute and the UDP socket's
        // receive-loop thread would leak for the process lifetime. Safe because `shutdown()` is
        // the terminal call on this instance and `DatagramSocket.close()` is thread-safe.
        // `shuttingDown` is set first (and `udp`/`udpJob`/`udpHeartbeat`, plus their BLE
        // counterparts `ble`/`bleJob`/`bleHeartbeat`, are `@Volatile`) so an in-flight
        // `startUdp()`/`startBle()` adoption on [conn] — which races this off-thread teardown —
        // reliably observes it and refuses to adopt a channel after we've started closing.
        shuttingDown = true
        udpHeartbeat?.cancel(); udpJob?.cancel(); udp?.close(); udp = null
        // See startBle(): close() disconnects the GATT itself, independent of onActiveChanged.
        bleHeartbeat?.cancel(); bleJob?.cancel(); ble?.close(); ble = null
        disconnect()
        if (ownsDispatcher) (conn as? ExecutorCoroutineDispatcher)?.close()
    }

    fun disconnect() {
        scope.launch(conn) {
            userDisconnected = true
            reconnectJob?.cancel()
            socket?.close(1000, "bye")
            closed(null)
        }
    }
}
