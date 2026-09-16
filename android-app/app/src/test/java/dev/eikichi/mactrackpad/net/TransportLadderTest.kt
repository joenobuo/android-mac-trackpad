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
    fun degradedWithOnlyWebSocketBelowStaysPut() {
        val l = TransportLadder(); l.report(Tier.UDP, H, 0)
        assertEquals(Tier.UDP, l.report(Tier.UDP, D, 1_000))
    }

    @Test
    fun degradedDemotesOntoAHealthyLowerTier() {
        val l = TransportLadder(); l.report(Tier.BLE, H, 0); l.report(Tier.UDP, H, 100)
        assertEquals(Tier.BLE, l.report(Tier.UDP, D, 1_000))
    }

    @Test
    fun downStillDemotesToWebSocketWhenNothingElseIsHealthy() {
        val l = TransportLadder(); l.report(Tier.UDP, H, 0)
        assertEquals(Tier.WS, l.report(Tier.UDP, X, 1_000))
    }

    @Test
    fun webSocketReportsAreIgnored() {
        val l = TransportLadder(); l.report(Tier.UDP, H, 0)
        assertEquals(Tier.UDP, l.report(Tier.WS, X, 1_000))
        assertEquals(Tier.UDP, l.active)
    }

    @Test
    fun demotionFallsToAPreviouslyDemotedLowerTierWithoutHysteresis() {
        val l = TransportLadder()
        l.report(Tier.BLE, H, 0); l.report(Tier.BLE, X, 100)      // BLE demoted once
        l.report(Tier.UDP, H, 200)                                // UDP takes over
        l.report(Tier.BLE, H, 300)                                // BLE healthy again but not trusted yet
        assertEquals(Tier.BLE, l.report(Tier.UDP, X, 1_000))      // falling onto it needs no hold-down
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

    @Test
    fun failingWhileInactiveRestartsTheHoldDown() {
        val l = TransportLadder(); l.report(Tier.UDP, H, 0); l.report(Tier.UDP, X, 1_000)   // demoted at 1 s
        l.report(Tier.UDP, X, 20_000)                                                     // fails again while inactive
        for (t in listOf(20_100L, 20_200L, 20_300L, 20_400L, 20_500L)) assertEquals(Tier.WS, l.report(Tier.UDP, H, t))
        assertEquals(Tier.WS, l.report(Tier.UDP, H, 29_000))    // < 10 s since the latest failure
        assertEquals(Tier.UDP, l.report(Tier.UDP, H, 30_000))   // hold-down measured from 20 s
    }

    @Test
    fun neverAdoptedTierFailingWhileInactiveStillAdoptsInstantly() {
        val l = TransportLadder()
        l.report(Tier.UDP, X, 0)                                  // probe failed before first adoption
        assertEquals(Tier.UDP, l.report(Tier.UDP, H, 500))        // no hold-down: it was never demoted
    }

    @Test
    fun forgetDropsAnActiveTierToTheNextHealthyOne() {
        val l = TransportLadder(); l.report(Tier.BLE, H, 0); l.report(Tier.UDP, H, 100)
        assertEquals(Tier.BLE, l.forget(Tier.UDP))
        assertEquals(Tier.BLE, l.active)
    }

    @Test
    fun forgetOfAnInactiveTierLeavesActiveAlone() {
        val l = TransportLadder(); l.report(Tier.BLE, H, 0); l.report(Tier.UDP, H, 100)
        assertEquals(Tier.UDP, l.forget(Tier.BLE))
    }

    @Test
    fun forgetClearsTheTiersHoldDownSoItAdoptsInstantlyAgain() {
        val l = TransportLadder(); l.report(Tier.UDP, H, 0); l.report(Tier.UDP, X, 1_000)   // demoted
        l.forget(Tier.UDP)
        assertEquals(Tier.UDP, l.report(Tier.UDP, H, 2_000))
    }

    @Test
    fun forgottenTierIsNotAFallbackTarget() {
        val l = TransportLadder(); l.report(Tier.BLE, H, 0); l.report(Tier.UDP, H, 100)
        l.forget(Tier.BLE)                                    // BLE torn down
        assertEquals(Tier.WS, l.report(Tier.UDP, X, 1_000))   // not BLE
    }

    @Test
    fun downFallsOntoADegradedLowerTierRatherThanWebSocket() {
        val l = TransportLadder(); l.report(Tier.BLE, H, 0); l.report(Tier.UDP, H, 100)
        l.report(Tier.BLE, D, 200)                                // standby BLE is merely slow
        assertEquals(Tier.BLE, l.report(Tier.UDP, X, 1_000))
    }

    @Test
    fun degradedLowerTierIsNotPromotedOverAHealthyActiveTier() {
        val l = TransportLadder(); l.report(Tier.UDP, H, 0)
        assertEquals(Tier.UDP, l.report(Tier.BLE, D, 100))
    }

    @Test
    fun healthyLowerTierIsPreferredOverDegradedOne() {
        // Only two non-WS tiers exist; check ordering by making BLE healthy and confirming UDP's Down lands there,
        // then the symmetric: BLE degraded → still BLE (covered above). Keep this test as the HEALTHY case.
        val l = TransportLadder(); l.report(Tier.BLE, H, 0); l.report(Tier.UDP, H, 100)
        assertEquals(Tier.BLE, l.report(Tier.UDP, X, 1_000))
    }

    @Test
    fun forgetWebSocketIsIgnored() {
        val l = TransportLadder(); l.report(Tier.UDP, H, 0)
        assertEquals(Tier.UDP, l.forget(Tier.WS))
    }
}
