package dev.eikichi.mactrackpad.net

data class PingStats(val rttMs: Long? = null, val missed: Int = 0, val samples: Int = 0)

data class ConnectionDiagnostics(
    val active: Tier? = null,
    val stats: Map<Tier, PingStats> = emptyMap(),
    val switches: Int = 0,
    val lastReason: String? = null,
    val bleStatus: String? = null,
    val parallelMotion: Boolean = false,
)

/** Last 20 completed heartbeat intervals per tier. A miss means no response before
 * the following heartbeat. Out-of-band probes do not add samples. */
internal class PingWindow {
    private val results = ArrayDeque<Boolean>()
    private var sentAt: Long? = null
    private var ambiguous = false
    private var rtt: Long? = null

    fun ping(now: Long) {
        ambiguous = sentAt != null
        if (ambiguous) record(false)
        sentAt = now
    }

    fun pong(now: Long) {
        val start = sentAt ?: return
        if (!ambiguous) rtt = now - start
        sentAt = null
        record(true)
    }

    fun stop() {
        sentAt = null
        rtt = null
    }

    private fun record(ok: Boolean) {
        if (results.size == 20) results.removeFirst()
        results.addLast(ok)
        if (!ok) rtt = null
    }

    fun snapshot() = PingStats(rtt, results.count { !it }, results.size)
}
