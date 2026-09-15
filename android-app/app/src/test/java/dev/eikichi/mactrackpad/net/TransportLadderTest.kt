package dev.eikichi.mactrackpad.net

import org.junit.Assert.assertEquals
import org.junit.Test

class TransportLadderTest {
    private val H = HealthState.HEALTHY
    private val D = HealthState.DEGRADED
    private val X = HealthState.DOWN

    @Test
    fun startsOnWebSocket() {
        assertEquals(Tier.WS, TransportLadder().active)
    }

    @Test
    fun firstHealthyReportPromotesImmediately() {
        val l = TransportLadder()
        assertEquals(Tier.UDP, l.report(Tier.UDP, H, 0))
    }

    @Test
    fun downDemotesToWebSocket() {
        val l = TransportLadder(); l.report(Tier.UDP, H, 0)
        assertEquals(Tier.WS, l.report(Tier.UDP, X, 1_000))
    }

    @Test
    fun degradedDemotesToo() {
        val l = TransportLadder(); l.report(Tier.UDP, H, 0)
        assertEquals(Tier.WS, l.report(Tier.UDP, D, 1_000))
    }

    @Test
    fun afterDemotionNeedsFiveHealthyReportsAndTenSeconds() {
        val l = TransportLadder(); l.report(Tier.UDP, H, 0); l.report(Tier.UDP, X, 1_000)
        // 5 healthy reports but only 8 s since demotion → still WS
        for (t in listOf(2_000L, 4_000L, 6_000L, 8_000L, 9_000L)) assertEquals(Tier.WS, l.report(Tier.UDP, H, t))
        // 10 s reached on the 6th → promote
        assertEquals(Tier.UDP, l.report(Tier.UDP, H, 11_000))
    }

    @Test
    fun healthyStreakResetsOnAnyBadReport() {
        val l = TransportLadder(); l.report(Tier.UDP, H, 0); l.report(Tier.UDP, X, 1_000)
        for (t in listOf(20_000L, 22_000L, 24_000L, 26_000L)) l.report(Tier.UDP, H, t)   // 4 healthy
        l.report(Tier.UDP, D, 28_000)                                                     // streak broken
        for (t in listOf(30_000L, 32_000L, 34_000L, 36_000L)) assertEquals(Tier.WS, l.report(Tier.UDP, H, t))
        assertEquals(Tier.UDP, l.report(Tier.UDP, H, 38_000))                              // 5th in a row
    }

    @Test
    fun timeAloneIsNotEnough() {
        val l = TransportLadder(); l.report(Tier.UDP, H, 0); l.report(Tier.UDP, X, 1_000)
        assertEquals(Tier.WS, l.report(Tier.UDP, H, 60_000))   // 1 healthy report, long after
    }

    @Test
    fun higherTierWinsWhenBothHealthy() {
        val l = TransportLadder()
        assertEquals(Tier.BLE, l.report(Tier.BLE, H, 0))
        assertEquals(Tier.UDP, l.report(Tier.UDP, H, 100))
    }

    @Test
    fun demotionFallsToNextHealthyTierNotStraightToWebSocket() {
        val l = TransportLadder(); l.report(Tier.BLE, H, 0); l.report(Tier.UDP, H, 100)
        assertEquals(Tier.BLE, l.report(Tier.UDP, X, 1_000))
    }

    @Test
    fun lowerTierReportsDoNotDisturbActiveHigherTier() {
        val l = TransportLadder(); l.report(Tier.UDP, H, 0)
        assertEquals(Tier.UDP, l.report(Tier.BLE, H, 100))
        assertEquals(Tier.UDP, l.report(Tier.BLE, X, 200))
    }

    @Test
    fun resetForgetsDemotionsAndReturnsToWebSocket() {
        val l = TransportLadder(); l.report(Tier.UDP, H, 0); l.report(Tier.UDP, X, 1_000)
        l.reset()
        assertEquals(Tier.WS, l.active)
        assertEquals(Tier.UDP, l.report(Tier.UDP, H, 2_000))   // instant again: never demoted since reset
    }
}
