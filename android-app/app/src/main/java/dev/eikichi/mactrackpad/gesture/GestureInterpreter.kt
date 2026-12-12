package dev.eikichi.mactrackpad.gesture

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max

sealed interface TrackpadAction {
    data class Move(val dx: Float, val dy: Float) : TrackpadAction
    data class Click(val button: String, val count: Int = 1) : TrackpadAction
    data class Scroll(val dx: Float, val dy: Float) : TrackpadAction
    data class ButtonDown(val button: String) : TrackpadAction
    data class ButtonUp(val button: String) : TrackpadAction
    data class Fling(val vx: Float, val vy: Float) : TrackpadAction
    data class Zoom(val scale: Float) : TrackpadAction
}

/**
 * Pure touch → trackpad action state machine. Coordinates are pixels; the caller converts
 * emitted deltas to dp/sensitivity before sending.
 *
 * Modes:
 *  - Idle: no pointers down.
 *  - OneFinger: exactly one pointer; drag → Move, quick still lift → left Click.
 *  - TwoFinger: two pointers; centroid move → Scroll, quick still lift of both → right Click.
 *  - Once a gesture escalates (2nd finger, or a drag lock in Task 2) it does not fall back
 *    to one-finger Move until all fingers lift.
 */
class GestureInterpreter(
    val tapTimeoutMs: Long = 200,
    val tapSlopPx: Float,
    val doubleTapWindowMs: Long = 300,
    val pinchThresholdPx: Float = 40f,
) {
    private data class P(var x: Float, var y: Float, val downTime: Long, val downX: Float, val downY: Float, var maxExcursion: Float)

    private val pointers = LinkedHashMap<Int, P>()

    /** When true, quick-still taps do NOT emit a left/right Click (used while a volume button is
     * held so a finger tap can start a drag/select instead of clicking). Move/Scroll/Drag/Fling
     * are unaffected. */
    var suppressTaps: Boolean = false

    /** Setting (Magic Trackpad "Tap to click"). When false, quick taps emit no Click (left or right).
     * Drag lock keeps working. */
    var tapToClick: Boolean = true

    private var mode = Mode.IDLE
    private var lastCentroidX = 0f
    private var lastCentroidY = 0f
    // once true, no more one-finger Move for the rest of this touch sequence
    private var escalated = false

    // Two-finger-tap (right click) bookkeeping. A tap is only recognized when the two
    // lifts happen back-to-back with nothing else (no move, no new down) in between.
    private var twoFingerTapPending = false
    private var twoFingerTapQualifies = true
    private var twoFingerFirstLiftJustHappened = false

    // Double-tap-and-drag (hold left button) bookkeeping.
    private var lastTapUpTime = Long.MIN_VALUE
    private var dragCandidate = false
    private var dragging = false

    // Fling velocity bookkeeping. Two-finger onMove events for both pointers usually arrive
    // batched under the SAME timestamp (one MotionEvent with two pointers), so velocity must
    // be sampled from the FULL centroid once per distinct timestamp, not from whichever
    // pointer happens to report first (that would see only half the true displacement).
    // `prev*` is the last finalized full-centroid sample; `pending*` accumulates the current
    // timestamp's centroid and gets finalized into `prev` once a new timestamp begins (or on
    // release).
    private var lastScrollVx = 0f
    private var lastScrollVy = 0f
    private var prevCentroidX = 0f
    private var prevCentroidY = 0f
    private var prevSampleTime = 0L
    private var pendingCentroidX = 0f
    private var pendingCentroidY = 0f
    private var pendingSampleTime = 0L
    private var havePending = false

    // Pinch bookkeeping (two fingers). Engages once the inter-finger distance departs from its
    // value at second-finger-down by pinchThresholdPx; from then on only Zoom is emitted.
    private var pinching = false
    private var pinchStartDist = 0f
    private var pinchLastDist = 0f
    // Centroid at second-finger-down, used to tell "fingers moving together" (scroll) from
    // "fingers moving apart/toward" (pinch). Once the centroid has travelled pinchThresholdPx
    // before a pinch engaged, the gesture is locked as a scroll for the rest of the sequence.
    private var twoStartCx = 0f
    private var twoStartCy = 0f
    private var scrollLocked = false

    private fun fingerDistance(): Float {
        if (pointers.size < 2) return 0f
        val it = pointers.values.iterator()
        val a = it.next(); val b = it.next()
        return hypot(a.x - b.x, a.y - b.y)
    }

    private enum class Mode { IDLE, ONE, TWO, ENDED }

    companion object {
        const val MIN_FLING_PX_PER_S = 50f
    }

    fun onDown(pointerId: Int, x: Float, y: Float, timeMs: Long): List<TrackpadAction> {
        if (twoFingerFirstLiftJustHappened) {
            twoFingerFirstLiftJustHappened = false
            twoFingerTapPending = false
        }
        pointers[pointerId] = P(x, y, timeMs, x, y, 0f)
        return when (pointers.size) {
            1 -> {
                mode = Mode.ONE
                dragCandidate = lastTapUpTime != Long.MIN_VALUE && timeMs - lastTapUpTime <= doubleTapWindowMs
                lastTapUpTime = Long.MIN_VALUE
                emptyList()
            }
            2 -> {
                // If a double-tap-drag is in progress, release the held left button before
                // escalating to two-finger mode; otherwise the Mac's left button stays down forever.
                val releaseDrag = if (dragging) {
                    dragging = false
                    listOf(TrackpadAction.ButtonUp("l"))
                } else emptyList()
                mode = Mode.TWO
                escalated = true
                dragCandidate = false
                twoFingerTapPending = true
                twoFingerTapQualifies = true
                pinching = false
                scrollLocked = false
                pinchStartDist = fingerDistance()
                pinchLastDist = pinchStartDist
                centroid().let { (cx, cy) -> twoStartCx = cx; twoStartCy = cy }
                recomputeCentroid()
                resetVelocitySampling(timeMs)
                releaseDrag
            }
            else -> { // 3+ fingers: stop interpreting until reset
                mode = Mode.ENDED
                twoFingerTapPending = false
                twoFingerTapQualifies = true
                emptyList()
            }
        }
    }

    fun onMove(pointerId: Int, x: Float, y: Float, timeMs: Long): List<TrackpadAction> {
        if (twoFingerFirstLiftJustHappened) {
            twoFingerFirstLiftJustHappened = false
            twoFingerTapPending = false
        }
        val p = pointers[pointerId] ?: return emptyList()
        val dxOne = x - p.x
        val dyOne = y - p.y
        p.x = x; p.y = y
        p.maxExcursion = max(p.maxExcursion, hypot(x - p.downX, y - p.downY))
        return when (mode) {
            Mode.ONE -> {
                if (dxOne == 0f && dyOne == 0f) emptyList()
                else if (dragging) listOf(TrackpadAction.Move(dxOne, dyOne))
                else if (dragCandidate) {
                    dragging = true
                    dragCandidate = false
                    listOf(TrackpadAction.ButtonDown("l"), TrackpadAction.Move(dxOne, dyOne))
                } else if (escalated) emptyList()
                else listOf(TrackpadAction.Move(dxOne, dyOne))
            }
            Mode.TWO -> {
                val d = fingerDistance()
                val (ccx, ccy) = centroid()
                val travel = hypot(ccx - twoStartCx, ccy - twoStartCy)
                val spread = abs(d - pinchStartDist)
                // Decide once: whichever crosses the threshold first wins. A pinch also has to be
                // dominated by the spread (fingers moving apart/toward, not drifting together).
                if (!pinching && !scrollLocked && travel >= pinchThresholdPx && travel > spread) {
                    scrollLocked = true
                }
                if (!pinching && !scrollLocked && spread >= pinchThresholdPx && spread >= travel) {
                    pinching = true
                    pinchLastDist = d
                    twoFingerTapPending = false
                    recomputeCentroid()
                    return emptyList()
                }
                if (pinching) {
                    if (d == pinchLastDist || pinchLastDist == 0f) return emptyList()
                    val s = d / pinchLastDist
                    pinchLastDist = d
                    return listOf(TrackpadAction.Zoom(s))
                }
                val (cx, cy) = centroid()
                val sdx = cx - lastCentroidX
                val sdy = cy - lastCentroidY
                lastCentroidX = cx; lastCentroidY = cy
                sampleVelocity(cx, cy, timeMs)
                if (sdx == 0f && sdy == 0f) emptyList()
                else listOf(TrackpadAction.Scroll(sdx, sdy))
            }
            else -> emptyList()
        }
    }

    fun onUp(pointerId: Int, x: Float, y: Float, timeMs: Long): List<TrackpadAction> {
        val p = pointers[pointerId] ?: return emptyList()
        p.x = x; p.y = y
        p.maxExcursion = max(p.maxExcursion, hypot(x - p.downX, y - p.downY))
        val wasMode = mode
        val liftedCount = pointers.size

        val out = mutableListOf<TrackpadAction>()
        if (wasMode == Mode.ONE && liftedCount == 1 && dragging) {
            out += TrackpadAction.ButtonUp("l")
            dragging = false
        } else if (wasMode == Mode.ONE && liftedCount == 1 && !escalated) {
            val q = pointers.values.first()
            if (timeMs - q.downTime < tapTimeoutMs && q.maxExcursion <= tapSlopPx) {
                if (!suppressTaps && tapToClick) out += TrackpadAction.Click("l", 1)
                lastTapUpTime = timeMs
            }
        } else if (twoFingerTapPending && (wasMode == Mode.TWO || twoFingerFirstLiftJustHappened)) {
            // Accumulate quick+still eligibility across both lifts; only decide once the
            // second (last) of the two fingers comes up, with nothing else in between.
            val quick = timeMs - p.downTime < tapTimeoutMs && p.maxExcursion <= tapSlopPx
            twoFingerTapQualifies = twoFingerTapQualifies && quick
            if (liftedCount == 1) {
                if (twoFingerTapQualifies && !suppressTaps && tapToClick) out += TrackpadAction.Click("r", 1)
                twoFingerTapPending = false
            }
        }

        if ((wasMode == Mode.TWO || twoFingerFirstLiftJustHappened) && liftedCount == 1) {
            finalizePendingVelocitySample()
            val emittedRightClick = out.any { it is TrackpadAction.Click && it.button == "r" }
            if (!emittedRightClick && !pinching && hypot(lastScrollVx, lastScrollVy) >= MIN_FLING_PX_PER_S) {
                out += TrackpadAction.Fling(lastScrollVx, lastScrollVy)
            }
        }

        pointers.remove(pointerId)
        when (pointers.size) {
            0 -> reset()
            1 -> { mode = Mode.ENDED; twoFingerFirstLiftJustHappened = true } // dropped from two to one: do not resume Move
            else -> {
                recomputeCentroid()
                resetVelocitySampling(timeMs)
            }
        }
        return out
    }

    fun onCancel(): List<TrackpadAction> {
        lastTapUpTime = Long.MIN_VALUE
        val out = if (dragging) listOf(TrackpadAction.ButtonUp("l")) else emptyList()
        reset()
        return out
    }

    private fun reset() {
        pointers.clear()
        mode = Mode.IDLE
        escalated = false
        twoFingerTapPending = false
        twoFingerTapQualifies = true
        twoFingerFirstLiftJustHappened = false
        dragCandidate = false
        dragging = false
        lastCentroidX = 0f; lastCentroidY = 0f
        lastScrollVx = 0f; lastScrollVy = 0f
        prevCentroidX = 0f; prevCentroidY = 0f; prevSampleTime = 0L
        pendingCentroidX = 0f; pendingCentroidY = 0f; pendingSampleTime = 0L
        havePending = false
        pinching = false
        pinchStartDist = 0f
        pinchLastDist = 0f
        scrollLocked = false
    }

    /** (Re)anchors full-centroid velocity sampling at the current centroid/time, e.g. when
     * two-finger tracking (re)starts. Clears any in-flight pending sample. */
    private fun resetVelocitySampling(timeMs: Long) {
        val (cx, cy) = centroid()
        prevCentroidX = cx; prevCentroidY = cy; prevSampleTime = timeMs
        pendingCentroidX = cx; pendingCentroidY = cy; pendingSampleTime = timeMs
        havePending = false
        lastScrollVx = 0f; lastScrollVy = 0f
    }

    /**
     * Feeds one pointer's post-move full centroid into the batching sampler. Two-finger
     * onMove events for both pointers commonly share one timestamp (one MotionEvent batch);
     * only the LAST call for a given timestamp reflects the true (full) centroid, so we keep
     * refreshing `pending` for as long as the timestamp doesn't change, and only turn it into
     * a finalized `prev` sample (and therefore a velocity) once a new timestamp begins.
     */
    private fun sampleVelocity(cx: Float, cy: Float, timeMs: Long) {
        if (!havePending) {
            pendingCentroidX = cx; pendingCentroidY = cy; pendingSampleTime = timeMs
            havePending = true
        } else if (timeMs != pendingSampleTime) {
            finalizePendingVelocitySample()
            pendingCentroidX = cx; pendingCentroidY = cy; pendingSampleTime = timeMs
            havePending = true
        } else {
            pendingCentroidX = cx; pendingCentroidY = cy
        }
    }

    /** Turns the current pending sample into the new `prev` sample, updating the fling
     * velocity from the full-centroid delta between the two. No-op if there's no pending
     * sample yet, or if the elapsed time isn't positive (avoids dividing by <= 0). */
    private fun finalizePendingVelocitySample() {
        if (!havePending) return
        val dt = pendingSampleTime - prevSampleTime
        if (dt > 0L) {
            lastScrollVx = (pendingCentroidX - prevCentroidX) / dt * 1000f
            lastScrollVy = (pendingCentroidY - prevCentroidY) / dt * 1000f
        }
        prevCentroidX = pendingCentroidX; prevCentroidY = pendingCentroidY; prevSampleTime = pendingSampleTime
    }

    private fun centroid(): Pair<Float, Float> {
        var sx = 0f; var sy = 0f
        for (p in pointers.values) { sx += p.x; sy += p.y }
        val n = pointers.size.coerceAtLeast(1)
        return (sx / n) to (sy / n)
    }

    private fun recomputeCentroid() {
        val (cx, cy) = centroid()
        lastCentroidX = cx; lastCentroidY = cy
    }
}
