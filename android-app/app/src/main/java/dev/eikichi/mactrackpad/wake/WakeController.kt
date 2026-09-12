package dev.eikichi.mactrackpad.wake

import kotlinx.coroutines.delay

interface WakeOps {
    suspend fun sendMagicPackets()
    suspend fun probe(host: String, port: Int, timeoutMs: Long): ProbeResult
    suspend fun discoverHost(timeoutMs: Long): String?
    suspend fun hostUpdated(host: String)
}

sealed interface WakeResult {
    data object Success : WakeResult
    data class Failed(val message: String) : WakeResult
}

/** Outcome of one authenticated probe attempt. */
sealed interface ProbeResult {
    /** The Mac answered ready; the wake succeeded. */
    data object Ready : ProbeResult
    /** No answer, timeout, or connection failure — retryable. */
    data object Failed : ProbeResult
    /** An unrecoverable auth error (e.g. badToken/badVersion) — retrying will not help. */
    data class Fatal(val message: String) : ProbeResult
}

/**
 * The wake procedure (spec §5.2): magic packets ×3, then authenticated probes every [intervalMs]
 * for up to [totalMs]; every [discoverAfterFailures] consecutive failures re-resolve the Mac's IP
 * via Bonjour and resend one magic burst. Pure apart from [ops]; time comes from [clock].
 */
class WakeController(
    private val ops: WakeOps,
    private val clock: () -> Long,
    private val totalMs: Long = 30_000,
    private val intervalMs: Long = 1_000,
    private val probeTimeoutMs: Long = 1_000,
    private val discoverAfterFailures: Int = 5,
    private val discoverTimeoutMs: Long = 3_000,
    private val burstGapMs: Long = 200,
) {
    companion object { const val FAIL_MESSAGE = "起こせませんでした。有線接続と省電力設定を確認してください" }

    suspend fun wake(host: String, port: Int, onProgress: (Long) -> Unit = {}): WakeResult {
        repeat(3) { i ->
            if (i > 0) delay(burstGapMs)
            ops.sendMagicPackets()
        }
        var current = host
        var failures = 0
        val start = clock()
        while (clock() - start < totalMs) {
            onProgress(clock() - start)
            when (val r = ops.probe(current, port, probeTimeoutMs)) {
                is ProbeResult.Ready -> return WakeResult.Success
                is ProbeResult.Fatal -> return WakeResult.Failed(r.message)
                is ProbeResult.Failed -> {}
            }
            failures++
            if (failures % discoverAfterFailures == 0) {
                ops.discoverHost(discoverTimeoutMs)?.let { found ->
                    if (found != current) { current = found; ops.hostUpdated(found) }
                }
                ops.sendMagicPackets()
            }
            delay(intervalMs)
        }
        return WakeResult.Failed(FAIL_MESSAGE)
    }
}
