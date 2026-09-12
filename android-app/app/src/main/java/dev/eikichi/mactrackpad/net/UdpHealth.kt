package dev.eikichi.mactrackpad.net

/**
 * Liveness of the UDP fast path. While active, a ping goes out every [heartbeatMs]; after
 * [missThreshold] consecutive unanswered pings the path is declared down and `mv`/`scr` fall
 * back to the WebSocket. While down, a ping goes out every [reprobeMs]; the first pong
 * re-activates the path. Pure: callers pass the clock in.
 */
class UdpHealth(
    private val heartbeatMs: Long = 2_000,
    private val missThreshold: Int = 3,
    private val reprobeMs: Long = 5_000,
) {
    var active: Boolean = false
        private set
    private var unanswered = 0
    private var lastPingAt = -1L

    fun onTick(nowMs: Long): Boolean {
        if (active) {
            if (nowMs - lastPingAt < heartbeatMs) return false
            if (unanswered >= missThreshold) { active = false; unanswered = 0 }
        } else if (lastPingAt >= 0 && nowMs - lastPingAt < reprobeMs) {
            return false
        }
        unanswered++
        lastPingAt = nowMs
        return true
    }

    fun onPong(nowMs: Long) { unanswered = 0; active = true }

    fun reset() { active = false; unanswered = 0; lastPingAt = -1 }
}
