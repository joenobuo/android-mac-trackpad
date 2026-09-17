package dev.eikichi.mactrackpad.net

enum class HealthState { HEALTHY, DEGRADED, DOWN }

/**
 * Liveness and quality of one transport tier, driven by a ping/pong heartbeat. While up, a ping
 * goes out every [heartbeatMs]; after [missThreshold] consecutive unanswered pings the tier is
 * [HealthState.DOWN] and probes every [reprobeMs] until a pong brings it back. A pong whose
 * round trip exceeds [degradedRttMs] [degradedCount] times in a row marks the tier
 * [HealthState.DEGRADED]; one fast pong clears it. Pure: callers pass the clock in.
 */
class TransportHealth(
    private val heartbeatMs: Long = 2_000,
    private val missThreshold: Int = 3,
    private val reprobeMs: Long = 5_000,
    private val degradedRttMs: Long = 150,
    private val degradedCount: Int = 3,
) {
    var state: HealthState = HealthState.DOWN
        private set
    /** Round trip of the most recent pong that answered exactly one outstanding ping; -1 if none yet. */
    var lastRttMs: Long = -1
        private set
    private var unanswered = 0
    private var slowStreak = 0
    private var lastPingAt = -1L

    /** @return true when the caller should send a ping now. */
    fun onTick(nowMs: Long): Boolean {
        if (state != HealthState.DOWN) {
            if (nowMs - lastPingAt < heartbeatMs) return false
            if (unanswered >= missThreshold) { state = HealthState.DOWN; unanswered = 0; slowStreak = 0 }
        } else if (lastPingAt >= 0 && nowMs - lastPingAt < reprobeMs) {
            return false
        }
        unanswered++
        lastPingAt = nowMs
        return true
    }

    fun onPong(nowMs: Long) {
        // Pongs carry no id. With more than one ping outstanding, whichever this answers, a ping
        // was at least a heartbeat late (or lost), so count it as slow. With none outstanding
        // (an out-of-band ping from kick(), or a duplicate pong) there is nothing to measure, so
        // it is neutral rather than judged against a stale heartbeat ping.
        if (unanswered == 1 && lastPingAt >= 0) lastRttMs = nowMs - lastPingAt
        val slow = unanswered > 1 ||
            (unanswered == 1 && lastPingAt >= 0 && nowMs - lastPingAt > degradedRttMs)
        unanswered = 0
        slowStreak = if (slow) slowStreak + 1 else 0
        state = if (slowStreak >= degradedCount) HealthState.DEGRADED else HealthState.HEALTHY
    }

    fun reset() { state = HealthState.DOWN; unanswered = 0; slowStreak = 0; lastPingAt = -1; lastRttMs = -1 }
}
