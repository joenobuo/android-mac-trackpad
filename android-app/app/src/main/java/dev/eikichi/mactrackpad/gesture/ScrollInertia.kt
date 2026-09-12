package dev.eikichi.mactrackpad.gesture

import kotlin.math.exp
import kotlin.math.hypot

/**
 * Pure exponential-decay velocity model for inertia scrolling. The UI drives this with a
 * frame ticker: call [tick] once per frame; when it returns null the fling has ended.
 */
class ScrollInertia(
    val decayPerSecond: Float = 4f,      // e^{-decay*t}; larger = stops sooner
    val minVelocityPx: Float = 30f,      // below this (px/s) the fling stops
    val frameMs: Long = 16L,
) {
    private var vx = 0f
    private var vy = 0f
    private var active = false

    val isActive: Boolean get() = active

    /** Initial velocity in px/s. */
    fun start(vx: Float, vy: Float) {
        this.vx = vx
        this.vy = vy
        active = hypot(vx, vy) >= minVelocityPx
    }

    /** One frame's scroll amount in px, or null once the fling has stopped. */
    fun tick(): Pair<Float, Float>? {
        if (!active) return null
        val dt = frameMs / 1000f
        val dx = vx * dt
        val dy = vy * dt
        val factor = exp(-decayPerSecond * dt)
        vx *= factor
        vy *= factor
        if (hypot(vx, vy) < minVelocityPx) active = false
        return dx to dy
    }

    fun stop() {
        active = false
        vx = 0f
        vy = 0f
    }
}
