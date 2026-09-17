package dev.eikichi.mactrackpad.net

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TransportHealthTest {
    private fun up(h: TransportHealth) = h.state != HealthState.DOWN

    @Test
    fun firstTickPingsAndPongMakesHealthy() {
        val h = TransportHealth()
        assertEquals(HealthState.DOWN, h.state)
        assertTrue(h.onTick(0))
        assertEquals(HealthState.DOWN, h.state)
        h.onPong(100)
        assertEquals(HealthState.HEALTHY, h.state)
    }

    @Test
    fun healthyPingsEveryHeartbeat() {
        val h = TransportHealth(); h.onTick(0); h.onPong(50)
        assertFalse(h.onTick(1_000))
        assertTrue(h.onTick(2_000))
        assertFalse(h.onTick(3_000))
        assertTrue(h.onTick(4_000))
    }

    @Test
    fun threeMissedPingsDropToDownThenReprobeEveryFiveSeconds() {
        val h = TransportHealth(); h.onTick(0); h.onPong(50)
        assertTrue(h.onTick(2_000)); assertTrue(up(h))    // miss 1 pending
        assertTrue(h.onTick(4_000)); assertTrue(up(h))    // miss 2
        assertTrue(h.onTick(6_000)); assertTrue(up(h))    // miss 3 sent
        assertTrue(h.onTick(8_000)); assertEquals(HealthState.DOWN, h.state)  // 3 unanswered → DOWN, reprobe sent
        assertFalse(h.onTick(10_000))                     // < reprobeMs since last ping
        assertTrue(h.onTick(13_000))                      // 5 s later
    }

    @Test
    fun pongWhileDownRecoversImmediately() {
        val h = TransportHealth(); h.onTick(0); h.onPong(50)
        h.onTick(2_000); h.onTick(4_000); h.onTick(6_000); h.onTick(8_000)
        assertEquals(HealthState.DOWN, h.state)
        h.onPong(8_100)
        assertEquals(HealthState.HEALTHY, h.state)
        assertTrue(h.onTick(10_100))   // back on the 2 s heartbeat
    }

    @Test
    fun latePongClearsAllMisses() {
        val h = TransportHealth(); h.onTick(0); h.onPong(50)
        h.onTick(2_000); h.onTick(4_000)   // 2 unanswered
        h.onPong(4_500)
        h.onTick(6_000); h.onTick(8_000)   // 2 unanswered again — still up
        assertTrue(up(h))
    }

    @Test
    fun resetForgetsState() {
        val h = TransportHealth(); h.onTick(0); h.onPong(50)
        h.reset()
        assertEquals(HealthState.DOWN, h.state)
        assertTrue(h.onTick(1))
    }

    @Test
    fun threeConsecutiveSlowPongsDegrade() {
        val h = TransportHealth(); h.onTick(0); h.onPong(50)
        h.onTick(2_000); h.onPong(2_200)   // rtt 200 > 150: slow 1
        assertEquals(HealthState.HEALTHY, h.state)
        h.onTick(4_000); h.onPong(4_200)   // slow 2
        assertEquals(HealthState.HEALTHY, h.state)
        h.onTick(6_000); h.onPong(6_200)   // slow 3 → DEGRADED
        assertEquals(HealthState.DEGRADED, h.state)
    }

    @Test
    fun oneFastPongClearsDegraded() {
        val h = TransportHealth(); h.onTick(0); h.onPong(50)
        h.onTick(2_000); h.onPong(2_200); h.onTick(4_000); h.onPong(4_200); h.onTick(6_000); h.onPong(6_200)
        assertEquals(HealthState.DEGRADED, h.state)
        h.onTick(8_000); h.onPong(8_050)   // rtt 50
        assertEquals(HealthState.HEALTHY, h.state)
    }

    @Test
    fun slowThenFastPongsNeverDegrade() {
        val h = TransportHealth(); h.onTick(0); h.onPong(50)
        h.onTick(2_000); h.onPong(2_200)   // slow
        h.onTick(4_000); h.onPong(4_050)   // fast resets the streak
        h.onTick(6_000); h.onPong(6_200)   // slow
        h.onTick(8_000); h.onPong(8_200)   // slow — only 2 in a row
        assertEquals(HealthState.HEALTHY, h.state)
    }

    @Test
    fun degradedStillPingsOnHeartbeatAndCanGoDown() {
        val h = TransportHealth(); h.onTick(0); h.onPong(50)
        h.onTick(2_000); h.onPong(2_200); h.onTick(4_000); h.onPong(4_200); h.onTick(6_000); h.onPong(6_200)
        assertEquals(HealthState.DEGRADED, h.state)
        assertTrue(h.onTick(8_000)); assertTrue(h.onTick(10_000)); assertTrue(h.onTick(12_000))
        assertTrue(h.onTick(14_000))
        assertEquals(HealthState.DOWN, h.state)
    }

    @Test
    fun pongWithTwoPingsOutstandingCountsAsSlow() {
        val h = TransportHealth(); h.onTick(0); h.onPong(50)
        // Three rounds of: ping unanswered through a whole heartbeat, second ping goes out, then the
        // pong arrives 50 ms after the newer ping. The apparent rtt is 50 ms but a ping was ≥2 s late.
        h.onTick(2_000); h.onTick(4_000); h.onPong(4_050)
        h.onTick(6_000); h.onTick(8_000); h.onPong(8_050)
        assertEquals(HealthState.HEALTHY, h.state)     // 2 slow in a row, not yet 3
        h.onTick(10_000); h.onTick(12_000); h.onPong(12_050)
        assertEquals(HealthState.DEGRADED, h.state)
    }

    @Test
    fun pongWithNoPingOutstandingIsNeutral() {
        val h = TransportHealth(); h.onTick(0); h.onPong(50)
        h.onTick(2_000); h.onPong(2_200)   // slow 1
        h.onTick(4_000); h.onPong(4_200)   // slow 2
        h.onPong(9_000)                    // out-of-band pong: 5 s after the last heartbeat ping, nothing outstanding
        assertEquals(HealthState.HEALTHY, h.state)
        h.onTick(10_000); h.onPong(10_200) // slow again — streak restarted by the neutral pong
        assertEquals(HealthState.HEALTHY, h.state)
    }

    @Test
    fun lastRttIsMeasuredOnlyWhenExactlyOnePingWasOutstanding() {
        val h = TransportHealth()
        assertEquals(-1L, h.lastRttMs)
        h.onTick(0); h.onPong(40)
        assertEquals(40L, h.lastRttMs)
        h.onTick(2_000); h.onTick(4_000); h.onPong(4_050)   // two outstanding: not measurable
        assertEquals(40L, h.lastRttMs)
        h.onPong(9_000)                                     // none outstanding: neutral, unchanged
        assertEquals(40L, h.lastRttMs)
        h.onTick(10_000); h.onPong(10_200)
        assertEquals(200L, h.lastRttMs)
        h.reset()
        assertEquals(-1L, h.lastRttMs)
    }
}
