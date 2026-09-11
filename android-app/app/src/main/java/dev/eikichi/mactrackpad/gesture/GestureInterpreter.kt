package dev.eikichi.mactrackpad.gesture

import kotlin.math.hypot
import kotlin.math.max

sealed interface TrackpadAction {
    data class Move(val dx: Float, val dy: Float) : TrackpadAction
    data class Click(val button: String, val count: Int = 1) : TrackpadAction
}

/**
 * Pure touch → trackpad action state machine. Coordinates are pixels; the caller converts
 * emitted deltas to dp/sensitivity before sending. Phase 1 handles one pointer only.
 */
class GestureInterpreter(
    val tapTimeoutMs: Long = 200,
    val tapSlopPx: Float,
) {
    private var activeId: Int? = null
    private var downTime = 0L
    private var downX = 0f
    private var downY = 0f
    private var lastX = 0f
    private var lastY = 0f
    private var maxExcursion = 0f

    fun onDown(pointerId: Int, x: Float, y: Float, timeMs: Long): List<TrackpadAction> {
        if (activeId != null) return emptyList()
        activeId = pointerId
        downTime = timeMs
        downX = x; downY = y
        lastX = x; lastY = y
        maxExcursion = 0f
        return emptyList()
    }

    fun onMove(pointerId: Int, x: Float, y: Float, timeMs: Long): List<TrackpadAction> {
        if (pointerId != activeId) return emptyList()
        val dx = x - lastX
        val dy = y - lastY
        lastX = x; lastY = y
        maxExcursion = max(maxExcursion, hypot(x - downX, y - downY))
        if (dx == 0f && dy == 0f) return emptyList()
        return listOf(TrackpadAction.Move(dx, dy))
    }

    fun onUp(pointerId: Int, x: Float, y: Float, timeMs: Long): List<TrackpadAction> {
        if (pointerId != activeId) return emptyList()
        activeId = null
        val isTap = timeMs - downTime < tapTimeoutMs && maxExcursion <= tapSlopPx
        return if (isTap) listOf(TrackpadAction.Click("l", 1)) else emptyList()
    }

    fun onCancel(): List<TrackpadAction> {
        activeId = null
        return emptyList()
    }
}
