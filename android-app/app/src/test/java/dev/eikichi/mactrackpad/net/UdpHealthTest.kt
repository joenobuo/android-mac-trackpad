package dev.eikichi.mactrackpad.net

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UdpHealthTest {
    @Test
    fun firstTickPingsAndPongActivates() {
        val h = UdpHealth()
        assertFalse(h.active)
        assertTrue(h.onTick(0))
        assertFalse(h.active)
        h.onPong(100)
        assertTrue(h.active)
    }

    @Test
    fun activePingsEveryHeartbeat() {
        val h = UdpHealth(); h.onTick(0); h.onPong(50)
        assertFalse(h.onTick(1_000))
        assertTrue(h.onTick(2_000))
        assertFalse(h.onTick(3_000))
        assertTrue(h.onTick(4_000))
    }

    @Test
    fun threeMissedPingsDropToDownThenReprobeEveryFiveSeconds() {
        val h = UdpHealth(); h.onTick(0); h.onPong(50)
        assertTrue(h.onTick(2_000)); assertTrue(h.active)   // miss 1 pending
        assertTrue(h.onTick(4_000)); assertTrue(h.active)   // miss 2
        assertTrue(h.onTick(6_000)); assertTrue(h.active)   // miss 3 sent
        assertTrue(h.onTick(8_000)); assertFalse(h.active)  // 3 unanswered → DOWN, reprobe sent
        assertFalse(h.onTick(10_000))                       // < reprobeMs since last ping
        assertTrue(h.onTick(13_000))                        // 5 s later
    }

    @Test
    fun pongWhileDownReactivatesImmediately() {
        val h = UdpHealth(); h.onTick(0); h.onPong(50)
        h.onTick(2_000); h.onTick(4_000); h.onTick(6_000); h.onTick(8_000)
        assertFalse(h.active)
        h.onPong(8_100)
        assertTrue(h.active)
        assertTrue(h.onTick(10_100))   // back on the 2 s heartbeat
    }

    @Test
    fun latePongClearsAllMisses() {
        val h = UdpHealth(); h.onTick(0); h.onPong(50)
        h.onTick(2_000); h.onTick(4_000)   // 2 unanswered
        h.onPong(4_500)
        h.onTick(6_000); h.onTick(8_000)   // 2 unanswered again — still active
        assertTrue(h.active)
    }

    @Test
    fun resetForgetsState() {
        val h = UdpHealth(); h.onTick(0); h.onPong(50)
        h.reset()
        assertFalse(h.active)
        assertTrue(h.onTick(1))
    }
}
