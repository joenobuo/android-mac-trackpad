package dev.eikichi.mactrackpad.net

import dev.eikichi.mactrackpad.protocol.Message
import dev.eikichi.mactrackpad.protocol.Wire
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import okhttp3.Request
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ConnectionSessionTest {
    private class Socket : WebSocket, WebSocket.Factory {
        lateinit var listener: WebSocketListener
        lateinit var req: Request
        var opens = 0
        var cancellations = 0
        var closes = 0
        var queued = 0L
        val sent = mutableListOf<Message>()
        override fun newWebSocket(request: Request, listener: WebSocketListener): WebSocket {
            this.listener = listener; req = request; opens++
            return this
        }
        override fun request() = req
        override fun queueSize() = queued
        override fun send(text: String): Boolean { sent += Wire.decode(text); return true }
        override fun send(bytes: ByteString) = error("unexpected binary frame")
        override fun close(code: Int, reason: String?): Boolean { closes++; return true }
        override fun cancel() { cancellations++ }
        fun receive(msg: Message) = listener.onMessage(this, Wire.encode(msg))
    }

    private class Harness(scope: TestScope) {
        val socket = Socket()
        val store = FakePairingStore()
        val links = mutableListOf<FakeBleLink>()
        val cm = ConnectionManager(
            scope, store, "phone", StandardTestDispatcher(scope.testScheduler),
            webSocketFactory = socket, clock = { scope.testScheduler.currentTime },
            bleFactory = { id, sid, ready, pong, lost ->
                FakeBleLink(id, sid, ready, pong, lost).also { links += it }
            },
        )
        init {
            cm.setUdpEnabled(false)
            cm.setBleEnabled(true)
            cm.connect("127.0.0.1", 47800, null)
            scope.testScheduler.runCurrent()
            socket.receive(Message.PairPin)
            scope.testScheduler.runCurrent()
            cm.submitPin("123456")
            scope.testScheduler.runCurrent()
            socket.receive(Message.Paired("tok", "aa:bb", "Mac", "abc", "12345678", true))
            scope.testScheduler.runCurrent()
            socket.sent.clear()
        }
    }

    @Test fun sameSessionStaleCallbacksCannotAffectNewAttempt() = runTest {
        val h = Harness(this)
        val old = h.links.single()
        h.cm.setBleEnabled(false); runCurrent()
        assertEquals(1, old.closed)
        h.cm.setBleEnabled(true); runCurrent()
        val current = h.links.last()
        current.ready(); runCurrent()
        current.pong(); runCurrent()
        old.ready(); old.pong(); old.lost(); runCurrent()
        advanceTimeBy(1100)
        assertEquals(2, h.links.size)
        assertEquals(Tier.BLE, h.cm.activeTier.value)
        assertEquals(1, old.closed)
        assertEquals(0, current.closed)
        h.cm.shutdown()
    }

    @Test fun bleSetupAndFirstPongBothHaveDeadlinesAndBackoffIsCancellable() = runTest {
        val h = Harness(this)
        advanceTimeBy(21_001)
        assertEquals(1, h.links.first().closed)
        assertEquals(2, h.links.size)
        val second = h.links.last()
        second.ready(); runCurrent()
        advanceTimeBy(6_001)
        assertEquals(1, second.closed)
        assertEquals(2, h.links.size)
        h.cm.setBleEnabled(false); runCurrent()
        advanceTimeBy(20_000)
        assertEquals(2, h.links.size)
        h.cm.shutdown()
    }

    @Test fun shutdownClosesSetupAndWebSocketAfterViewModelScopeCancellation() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val owner = CoroutineScope(dispatcher)
        val ws = Socket()
        lateinit var link: FakeBleLink
        val cm = ConnectionManager(owner, FakePairingStore(), "phone", dispatcher,
            webSocketFactory = ws, clock = { testScheduler.currentTime },
            bleFactory = { id, sid, ready, pong, lost ->
                FakeBleLink(id, sid, ready, pong, lost).also { link = it }
            })
        cm.setUdpEnabled(false)
        cm.setBleEnabled(true)
        cm.connect("127.0.0.1", 47800, "tok"); runCurrent()
        ws.receive(Message.Ready("Mac", "sid", "ble", true)); runCurrent()
        owner.cancel()
        cm.shutdown(); runCurrent()
        assertEquals(1, link.closed)
        assertEquals(1, ws.closes)
        assertEquals(ConnectionDiagnostics(), cm.diagnostics.value)
    }

    @Test fun rollingWindowCountsOnlyCompletedIntervalsAndForgetsOldMisses() {
        val window = PingWindow()
        window.ping(0); window.ping(2000); window.pong(2030)
        assertEquals(PingStats(null, 1, 2), window.snapshot())
        repeat(20) { window.ping(3000); window.pong(3012) }
        assertEquals(PingStats(12, 0, 20), window.snapshot())
    }
}
