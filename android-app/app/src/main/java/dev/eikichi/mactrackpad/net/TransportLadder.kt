package dev.eikichi.mactrackpad.net

/** Transport tiers for `mv`/`scr`, best first. Declaration order is priority order. */
enum class Tier(val label: String) { UDP("UDP"), BLE("BT"), WS("WS") }

/**
 * Picks which tier carries cursor and scroll traffic. [Tier.WS] is the always-present floor;
 * reports for it are ignored since it has no health to track. Any other tier is adopted as soon
 * as it first reports
 * [HealthState.HEALTHY]; once it has been demoted (a [HealthState.DOWN] or
 * [HealthState.DEGRADED] report while active) it must report healthy [promoteAfter] times in a
 * row and wait [holdDownMs] after the demotion before it is trusted again, so a flapping link
 * cannot bounce the cursor between paths. Pure: callers pass the clock in and confine access to
 * one thread.
 *
 * [forget] is for tier teardown; [reset] is for session end.
 */
class TransportLadder(
    private val promoteAfter: Int = 5,
    private val holdDownMs: Long = 10_000,
) {
    var active: Tier = Tier.WS
        private set
    private val known = HashMap<Tier, HealthState>()
    private val healthyStreak = HashMap<Tier, Int>()
    private val demotedAt = HashMap<Tier, Long>()

    fun report(tier: Tier, state: HealthState, nowMs: Long): Tier {
        if (tier == Tier.WS) return active
        known[tier] = state
        if (state == HealthState.HEALTHY) {
            healthyStreak[tier] = (healthyStreak[tier] ?: 0) + 1
        } else {
            // Degraded is a quality signal, not a liveness one. If the only rung below is the
            // TCP floor, moving there would make latency worse, so ride it out until the tier
            // actually goes Down. (Once a BLE rung reports Healthy, Degraded demotes onto it.)
            if (state == HealthState.DEGRADED && tier == active && bestHealthyBelow(tier) == Tier.WS) {
                healthyStreak[tier] = 0
                return active
            }
            healthyStreak[tier] = 0
            // A tier that is failing while inactive but has already been demoted once keeps
            // pushing its hold-down window forward; otherwise a flapping link could re-promote
            // moments after its latest failure. A tier that has never been active stays
            // unrecorded so its first adoption is still instant.
            if (tier == active || demotedAt.containsKey(tier)) demotedAt[tier] = nowMs
            if (tier == active) active = bestHealthyBelow(tier)
            return active
        }
        if (tier.ordinal < active.ordinal && trusted(tier, nowMs)) active = tier
        return active
    }

    private fun trusted(tier: Tier, nowMs: Long): Boolean {
        val since = demotedAt[tier] ?: return true          // never demoted: adopt on first healthy
        return (healthyStreak[tier] ?: 0) >= promoteAfter && nowMs - since >= holdDownMs
    }

    private fun bestHealthyBelow(tier: Tier): Tier =
        Tier.entries.firstOrNull { it.ordinal > tier.ordinal && it != Tier.WS && known[it] == HealthState.HEALTHY }
            ?: Tier.WS

    /**
     * A tier has been torn down (channel closed, setting turned off, session ended for that
     * tier only). Its health history is gone with it, so it neither stays active nor counts as
     * a fallback target, and when it comes back it is adopted like a brand-new tier.
     */
    fun forget(tier: Tier): Tier {
        if (tier == Tier.WS) return active
        known.remove(tier); healthyStreak.remove(tier); demotedAt.remove(tier)
        if (tier == active) active = bestHealthyBelow(tier)
        return active
    }

    fun reset() { active = Tier.WS; known.clear(); healthyStreak.clear(); demotedAt.clear() }
}
