package dev.eikichi.mactrackpad.net

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ConnectionManagerBleTest {
    private class Harness(scope: TestScope) {
        val links = mutableListOf<FakeBleLink>()
        val dispatcher = StandardTestDispatcher(scope.testScheduler)
        val cm = ConnectionManager(
            scope = scope, repo = FakePairingStore(), deviceName = "phone",
            injectedConn = dispatcher,
            clock = { scope.testScheduler.currentTime },
            bleFactory = { bleId, sid, onReady, onPong, onLost -> FakeBleLink(bleId, sid, onReady, onPong, onLost).also { links += it } },
        )
    }

    @Test
    fun linkIsStartedAfterReadyAndAdoptedOnFirstPong() = runTest {
        val h = Harness(this)
        h.cm.setBleEnabled(true); runCurrent()
        h.cm.debugReady("Mac", udpSid = "sid1", bleId = "abcd1234"); runCurrent()
        assertEquals(1, h.links.size); assertEquals(1, h.links[0].started)
        assertEquals(Tier.WS, h.cm.activeTier.value)
        h.links[0].ready(); runCurrent()
        // One probe, not a separate adoption ping: the heartbeat started on the same hop runs its
        // first tick immediately — bleHealth was just reset(), so it is DOWN with no lastPingAt and
        // TransportHealth.onTick returns true at once (startHeartbeat delays *after* the tick).
        assertEquals(1, h.links[0].pings)
        assertEquals(Tier.WS, h.cm.activeTier.value)      // not until a pong
        h.links[0].pong(); runCurrent()
        assertEquals(Tier.BLE, h.cm.activeTier.value)
        assertEquals(listOf(true), h.links[0].activeChanges)
        h.cm.shutdown()
    }

    @Test
    fun lostLinkDemotesAndReconnectsWithBackoff() = runTest {
        val h = Harness(this)
        h.cm.setBleEnabled(true); runCurrent()
        h.cm.debugReady("Mac", "sid1", "abcd1234"); runCurrent()
        h.links[0].ready(); h.links[0].pong(); runCurrent()
        assertEquals(Tier.BLE, h.cm.activeTier.value)
        h.links[0].lost(); runCurrent()
        assertEquals(Tier.WS, h.cm.activeTier.value)
        assertEquals(1, h.links.size)                     // not yet: 1 s backoff
        advanceTimeBy(1_001); runCurrent()
        assertEquals(2, h.links.size); assertEquals(1, h.links[1].started)
        h.links[1].lost(); runCurrent()
        advanceTimeBy(1_001); runCurrent()
        assertEquals(2, h.links.size)                     // second backoff is 2 s
        advanceTimeBy(1_000); runCurrent()
        assertEquals(3, h.links.size)
        h.cm.shutdown()
    }

    @Test
    fun staleLinkFromAPreviousSessionIsClosedNotAdopted() = runTest {
        val h = Harness(this)
        h.cm.setBleEnabled(true); runCurrent()
        h.cm.debugReady("Mac", "sid1", "abcd1234"); runCurrent()
        val old = h.links[0]
        h.cm.debugReady("Mac", "sid2", "abcd1234"); runCurrent()     // session replaced before old link came up
        assertEquals(2, h.links.size)
        old.ready(); runCurrent()
        assertEquals(1, old.closed)
        assertEquals(Tier.WS, h.cm.activeTier.value)
        h.links[1].ready(); h.links[1].pong(); runCurrent()
        assertEquals(Tier.BLE, h.cm.activeTier.value)
        h.cm.shutdown()
    }

    @Test
    fun threeMissedPongsDemoteAndRestartTheLink() = runTest {
        val h = Harness(this)
        h.cm.setBleEnabled(true); runCurrent()
        h.cm.debugReady("Mac", "sid1", "abcd1234"); runCurrent()
        h.links[0].ready(); h.links[0].pong(); runCurrent()
        assertEquals(Tier.BLE, h.cm.activeTier.value)
        advanceTimeBy(9_000); runCurrent()                 // 2 s heartbeat x 3 misses + edge tick
        assertEquals(Tier.WS, h.cm.activeTier.value)
        assertEquals(1, h.links[0].closed)
        assertEquals(2, h.links.size)                     // restarted immediately (no backoff: not a lost())
        h.cm.shutdown()
    }

    @Test
    fun disablingTheSettingClosesTheLink() = runTest {
        val h = Harness(this)
        h.cm.setBleEnabled(true); runCurrent()
        h.cm.debugReady("Mac", "sid1", "abcd1234"); runCurrent()
        h.links[0].ready(); h.links[0].pong(); runCurrent()
        h.cm.setBleEnabled(false); runCurrent()
        assertEquals(1, h.links[0].closed)
        assertEquals(Tier.WS, h.cm.activeTier.value)
        h.cm.shutdown()
    }

    @Test
    fun noLinkWithoutBleIdOrWhenDisabled() = runTest {
        val h = Harness(this)
        h.cm.debugReady("Mac", "sid1", bleId = null); runCurrent()
        assertEquals(0, h.links.size)
        h.cm.setBleEnabled(true); runCurrent()
        assertEquals(0, h.links.size)                     // bleId unknown for this session
        h.cm.shutdown()
    }

    @Test
    fun disconnectClosesTheLinkAndForgetsTheSession() = runTest {
        val h = Harness(this)
        h.cm.setBleEnabled(true); runCurrent()
        h.cm.debugReady("Mac", "sid1", "abcd1234"); runCurrent()
        h.links[0].ready(); h.links[0].pong(); runCurrent()
        h.cm.disconnect(); runCurrent()
        assertEquals(1, h.links[0].closed)
        assertEquals(Tier.WS, h.cm.activeTier.value)
        h.cm.shutdown()
    }

    @Test
    fun enablingTheSettingWhileConnectedStartsALink() = runTest {
        val h = Harness(this)
        h.cm.debugReady("Mac", "sid1", "abcd1234"); runCurrent()
        assertEquals(0, h.links.size)
        h.cm.setBleEnabled(true); runCurrent()
        assertEquals(1, h.links.size); assertEquals(1, h.links[0].started)
        h.cm.shutdown()
    }

    @Test
    fun kickIsANoOpWithoutAPairingTokenEvenWithBleUp() = runTest {
        val h = Harness(this)
        h.cm.setBleEnabled(true); runCurrent()
        h.cm.debugReady("Mac", "sid1", "abcd1234"); runCurrent()
        h.links[0].ready(); h.links[0].pong(); runCurrent()
        val before = h.links[0].pings
        h.cm.kick(); runCurrent()
        // debugReady() never sets `target` (see its KDoc), so kick()'s
        // `target?.third == null` guard (ConnectionManager.kick) fires before the ping path
        // (`ble?.sendPing()`) is ever reached — this harness cannot drive that path without a
        // real socket, so this pins the reachable behavior instead: kick() is a no-op here.
        assertEquals(before, h.links[0].pings)
        h.cm.shutdown()
    }

    @Test
    fun disconnectForgetsTheSessionSoReenablingStartsNothing() = runTest {
        val h = Harness(this)
        h.cm.setBleEnabled(true); runCurrent()
        h.cm.debugReady("Mac", "sid1", "abcd1234"); runCurrent()
        h.links[0].ready(); h.links[0].pong(); runCurrent()
        h.cm.disconnect(); runCurrent()
        h.cm.setBleEnabled(false); runCurrent()
        h.cm.setBleEnabled(true); runCurrent()
        assertEquals(1, h.links.size)                     // bleId/udpSid were cleared by closed()
        h.cm.shutdown()
    }
}
