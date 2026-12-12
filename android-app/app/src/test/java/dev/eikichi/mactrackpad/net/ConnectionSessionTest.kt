package dev.eikichi.mactrackpad.net

import dev.eikichi.mactrackpad.gesture.GestureInterpreter
import dev.eikichi.mactrackpad.gesture.TrackpadAction
import dev.eikichi.mactrackpad.protocol.Message
import dev.eikichi.mactrackpad.protocol.Wire
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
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
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress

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

    @Test fun firstPairingAdoptsUdpWithoutReconnecting() = checkUdp(packed = false)
    @Test fun negotiatedPackedUdpAndBluetoothShareIdenticalSequences() = checkUdp(packed = true)

    private fun checkUdp(packed: Boolean) = runBlocking {
        val sid = "0123456789abcdef0123456789abcdef"
        val ble = CompletableDeferred<FakeBleLink>()
        val ws = Socket()
        val cm = ConnectionManager(this, FakePairingStore(), "phone", webSocketFactory = ws,
            clock = { System.nanoTime() / 1_000_000L },
            bleFactory = { id, session, ready, pong, lost ->
                FakeBleLink(id, session, ready, pong, lost).also { ble.complete(it) }
            })
        cm.setBleEnabled(true)
        val loopback = InetAddress.getByName("127.0.0.1")
        try {
            DatagramSocket(0, loopback).use { server ->
                server.soTimeout = 4000
                cm.connect("127.0.0.1", server.localPort, null)
                // Wait for listener installation on the connection dispatcher.
                withTimeout(4000) { cm.state.first { it is ConnectionState.Connecting } }
                assertFalse(cm.wakeIfConnected())
                ws.receive(Message.Paired("tok", "aa:bb", "Mac", sid, "12345678", true, packed))
                val packet = DatagramPacket(ByteArray(256), 256)
                server.receive(packet)
                assertArrayEquals(UdpCodec.ping(sid), packet.data.copyOf(packet.length))
                val pong = Wire.encode(Message.Pong).toByteArray()
                server.send(DatagramPacket(pong, pong.size, packet.socketAddress))
                withTimeout(4000) { cm.diagnostics.first { it.active == Tier.UDP } }
                val link = withTimeout(4000) { ble.await() }
                link.ready()
                withTimeout(4000) { link.firstPing.await() }
                link.pong()
                withTimeout(4000) { cm.diagnostics.first { it.stats[Tier.BLE]?.rttMs != null } }
                assertEquals(packed, cm.diagnostics.value.parallelMotion)
                cm.move(2f, -1f)
                packet.length = packet.data.size
                server.receive(packet)
                val motion = Message.Motion(0, 1, 2.0, -1.0)
                if (packed) {
                    assertArrayEquals(FastCodec.create(sid, true)!!.motion(motion), packet.data.copyOf(packet.length))
                    assertEquals(motion, withTimeout(4000) { link.firstSample.await() })
                } else {
                    assertEquals(motion, Wire.decode(String(packet.data, 0, packet.length)))
                    assertFalse(link.firstSample.isCompleted)
                }
                assertEquals(1, ws.opens)
            }
        } finally {
            cm.shutdown()
        }
    }

    @Test fun cancelledDragFlushesMotionAndReleasesOnlyOnce() = runTest {
        val h = Harness(this)
        val pad = GestureInterpreter(tapSlopPx = 10f)
        fun dispatch(actions: List<TrackpadAction>) {
            for (action in actions) when (action) {
                is TrackpadAction.ButtonDown -> h.cm.send(Message.Btn(action.button, "d"))
                is TrackpadAction.ButtonUp -> h.cm.send(Message.Btn(action.button, "u"))
                is TrackpadAction.Move -> h.cm.move(action.dx, action.dy)
                else -> error("unexpected drag event")
            }
        }
        pad.onDown(0, 10f, 10f, 0)
        pad.onUp(0, 10f, 10f, 40)
        pad.onDown(0, 10f, 10f, 60)
        dispatch(pad.onMove(0, 17f, 10f, 80))
        dispatch(pad.onCancel())
        dispatch(pad.onCancel())
        runCurrent()
        assertEquals(listOf(
            Message.Motion(0, 1, 0.0, 0.0, "l", "d"),
            Message.Motion(1, 1, 7.0, 0.0),
            Message.Motion(1, 2, 7.0, 0.0, "l", "u"),
        ), h.socket.sent)
        h.cm.shutdown()
    }

    @Test fun pairedStartsBleAndClickClosesThePendingMoveEvenWhenWsBackedUp() = runTest {
        val h = Harness(this)
        assertEquals("tok", h.store.pairing.value?.token)
        val link = h.links.single()
        assertEquals("abc", link.sid)
        assertEquals("12345678", link.bleId)
        link.ready(); runCurrent()
        advanceTimeBy(24); link.pong(); runCurrent()
        assertEquals(Tier.BLE, h.cm.activeTier.value)
        assertEquals(24L, h.cm.diagnostics.value.stats[Tier.BLE]?.rttMs)
        h.cm.move(2f, 3f)
        advanceTimeBy(20)
        assertEquals(listOf(Message.Motion(0, 1, 2.0, 3.0)), link.samples)
        h.cm.setBleEnabled(false)
        h.socket.queued = 90
        h.cm.move(1f, 4f)
        h.cm.send(Message.Click("l", 1))
        h.cm.send(Message.Btn("l", "d"))
        h.cm.move(3f, 5f)
        h.cm.send(Message.Btn("l", "u"))
        h.cm.move(9f, 1f)
        advanceTimeBy(30)
        assertEquals(listOf(
            Message.Motion(0, 2, 3.0, 7.0, "l", n = 1),
            Message.Motion(1, 1, 0.0, 0.0, "l", "d"),
            Message.Motion(2, 1, 3.0, 5.0, "l", "u"),
        ), h.socket.sent)
        h.socket.queued = 0
        advanceTimeBy(20)
        assertEquals(Message.Motion(3, 1, 9.0, 1.0), h.socket.sent.last())
        assertEquals(2, h.cm.diagnostics.value.switches)
        assertTrue(h.cm.diagnostics.value.lastReason!!.contains("オフ"))
        h.cm.disconnect(); runCurrent()
        assertEquals(ConnectionDiagnostics(), h.cm.diagnostics.value)
        h.cm.shutdown()
    }

    @Test fun wakeWaitsForItsOwnPongAndDoesNotReplaceALiveSocket() = runTest {
        val h = Harness(this)
        advanceTimeBy(5001)
        val result = async { h.cm.wakeIfConnected() }
        runCurrent()
        assertEquals(listOf(Message.Ping, Message.WakeDisplay, Message.Ping), h.socket.sent)
        advanceTimeBy(30)
        h.socket.receive(Message.Pong); runCurrent()
        assertFalse(result.isCompleted)
        assertEquals(31L, h.cm.diagnostics.value.stats[Tier.WS]?.rttMs)
        h.socket.receive(Message.Pong); runCurrent()
        assertTrue(result.await())
        h.cm.reconnectAfterWake(h.store.pairing.value!!); runCurrent()
        assertEquals(1, h.socket.opens)
        assertEquals(0, h.socket.cancellations)
        h.cm.shutdown()
    }

    @Test fun silentWakeFallsBackAndDisconnectUnblocksWait() = runTest {
        val h = Harness(this)
        assertFalse(h.cm.wakeIfConnected())
        val second = async { h.cm.wakeIfConnected() }
        runCurrent()
        h.cm.disconnect(); runCurrent()
        assertTrue(second.isCompleted)
        assertFalse(second.await())
        assertFalse(h.cm.wakeIfConnected())
        h.cm.shutdown()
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

    @Test fun legacyMacGetsMoveBeforeClick() {
        val messages = mutableListOf<Message>()
        val sender = PointerSender(false) { messages += it }
        sender.button(Message.Click("r"), 3f to 2f)
        assertEquals(listOf(Message.Mv(3f, 2f), Message.Click("r")), messages)
    }

    @Test fun bleKeepsTheLatestSnapshotEvenIfAnEarlierWriteFails() {
        val s = OutgoingSlots()
        val a = Message.Motion(0, 1, 2.0, 3.0)
        val b = Message.Motion(1, 1, 7.0, 4.0)
        s.offerMotion(a)
        val first = s.take()!!
        s.offerMotion(b)
        s.restore(first)
        assertEquals(b, s.take()!!.motion)
        assertEquals(b, Wire.decode(UdpCodec.motion("abc", b).decodeToString()))
        assertThrows(IllegalArgumentException::class.java) { UdpCodec.motion("abc", b.copy(b = "l", s = "d")) }
    }

    @Test fun firstMoveIsImmediateAndOnlyTheBurstTailWaits() = runTest {
        val h = Harness(this)
        h.cm.move(1f, 2f, 100)
        h.cm.move(3f, 4f, 101)
        h.cm.move(1f, 2f, 102)
        runCurrent()
        assertEquals(listOf(Message.Motion(0, 1, 1.0, 2.0, ms = 100)), h.socket.sent)
        advanceTimeBy(8); runCurrent()
        assertEquals(Message.Motion(0, 2, 5.0, 8.0, ms = 102), h.socket.sent.last())
        val link = h.links.single()
        link.ready(); runCurrent()
        link.pong(); runCurrent()
        advanceTimeBy(50)
        h.cm.move(1f, 0f, 158)
        h.cm.move(2f, 0f, 159)
        runCurrent()
        assertEquals(listOf(Message.Motion(0, 3, 6.0, 8.0, ms = 158)), link.samples)
        advanceTimeBy(4); runCurrent()
        assertEquals(Message.Motion(0, 4, 8.0, 8.0, ms = 159), link.samples.last())
        h.cm.shutdown()
    }

    @Test fun pendingBurstIsIncludedInButtonAndNeverReplayedAfterDisconnect() = runTest {
        val h = Harness(this)
        h.cm.move(1f, 0f, 100)
        h.cm.move(2f, 0f, 101)
        h.cm.send(Message.Click("l"))
        h.cm.move(5f, 0f, 102)
        h.cm.move(9f, 0f, 103)
        h.cm.disconnect()
        advanceTimeBy(100)
        assertEquals(listOf(
            Message.Motion(0, 1, 1.0, 0.0, ms = 100),
            Message.Motion(0, 2, 3.0, 0.0, b = "l", n = 1, ms = 101),
            Message.Motion(1, 1, 5.0, 0.0, ms = 102),
        ), h.socket.sent)
        h.cm.shutdown()
    }

    @Test fun bluetoothMirrorForwardsLatestOnlyAndReleasesPriority() = runTest {
        val mirror = MotionMirror(this, StandardTestDispatcher(testScheduler)) { testScheduler.currentTime }
        val link = FakeBleLink("id", "sid", {}, {}, {})
        val first = Message.Motion(0, 1, 1.0, 0.0)
        mirror.offer(link, first)
        runCurrent()
        mirror.offer(link, first.copy(seq = 2))
        val latest = first.copy(seq = 3)
        mirror.offer(link, latest)
        assertEquals(listOf(first), link.samples)
        advanceTimeBy(12); runCurrent()
        assertEquals(listOf(first, latest), link.samples)
        advanceTimeBy(4000)
        assertEquals(listOf(true, false), link.activeChanges)
        mirror.offer(link, latest.copy(seq = 4))
        mirror.stop()
        advanceTimeBy(20)
        assertEquals(listOf(first, latest), link.samples)
    }
}
