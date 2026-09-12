package dev.eikichi.mactrackpad.net

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReconnectPolicyTest {
    @Test
    fun backoffDoublesAndCaps() {
        val p = ReconnectPolicy()
        assertEquals(listOf(1000L, 2000L, 4000L, 8000L, 10000L, 10000L), List(6) { p.onFailure().delayMs })
    }

    @Test
    fun rediscoverEveryFifthFailure() {
        val p = ReconnectPolicy()
        val flags = List(10) { p.onFailure().rediscover }
        assertEquals(listOf(false, false, false, false, true, false, false, false, false, true), flags)
    }

    @Test
    fun successResetsEverything() {
        val p = ReconnectPolicy()
        repeat(4) { p.onFailure() }
        p.onSuccess()
        assertEquals(0, p.failures)
        val d = p.onFailure()
        assertEquals(1000L, d.delayMs)
        assertFalse(d.rediscover)
    }

    @Test
    fun resetBackoffKeepsFailureCount() {
        val p = ReconnectPolicy()
        repeat(4) { p.onFailure() }
        p.resetBackoff()
        val d = p.onFailure()
        assertEquals(1000L, d.delayMs)
        assertTrue(d.rediscover)          // 5th failure still triggers rediscovery
        assertEquals(5, p.failures)
    }
}
