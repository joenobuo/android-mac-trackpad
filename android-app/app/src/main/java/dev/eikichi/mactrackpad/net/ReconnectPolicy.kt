package dev.eikichi.mactrackpad.net

import kotlin.math.min

data class ReconnectDecision(val delayMs: Long, val rediscover: Boolean)

/**
 * Reconnect schedule: exponential backoff 1s→10s, and every [rediscoverEvery] consecutive
 * failures a hint to re-resolve the Mac's IP via Bonjour (DHCP may have moved it). Pure.
 */
class ReconnectPolicy(
    private val initialMs: Long = 1_000,
    private val maxMs: Long = 10_000,
    private val rediscoverEvery: Int = 5,
) {
    var failures: Int = 0
        private set
    private var nextMs: Long = initialMs

    fun onFailure(): ReconnectDecision {
        failures++
        val delay = nextMs
        nextMs = min(nextMs * 2, maxMs)
        return ReconnectDecision(delay, failures % rediscoverEvery == 0)
    }

    fun onSuccess() { failures = 0; nextMs = initialMs }

    fun resetBackoff() { nextMs = initialMs }
}
