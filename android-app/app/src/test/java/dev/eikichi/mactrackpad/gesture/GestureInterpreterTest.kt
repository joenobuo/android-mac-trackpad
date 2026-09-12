package dev.eikichi.mactrackpad.gesture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GestureInterpreterTest {
    private fun gi() = GestureInterpreter(tapTimeoutMs = 200, tapSlopPx = 10f)

    @Test
    fun pinchOutEmitsZoomGreaterThanOne() {
        val g = gi()   // pinchThresholdPx = 40
        g.onDown(0, 100f, 100f, 0)
        g.onDown(1, 200f, 100f, 5)                 // d0 = 100
        assertEquals(emptyList<TrackpadAction>(), g.onMove(1, 250f, 100f, 20))   // d = 150: crosses threshold, nothing yet
        val a = g.onMove(1, 300f, 100f, 30)         // d = 200 → scale 200/150
        assertEquals(1, a.size)
        val z = a[0] as TrackpadAction.Zoom
        assertEquals(200f / 150f, z.scale, 0.001f)
        assertTrue(g.onMove(0, 100f, 100f, 40).isEmpty())   // no distance change → nothing
    }

    @Test
    fun pinchSuppressesScrollAndRightClickAndFling() {
        val g = gi()
        g.onDown(0, 100f, 100f, 0)
        g.onDown(1, 200f, 100f, 5)
        g.onMove(1, 260f, 100f, 20)                 // pinch engaged
        val a = g.onMove(0, 90f, 100f, 25)          // both fingers moved → only Zoom, never Scroll
        assertTrue(a.all { it is TrackpadAction.Zoom })
        val up1 = g.onUp(0, 90f, 100f, 60)
        val up2 = g.onUp(1, 260f, 100f, 70)
        assertTrue((up1 + up2).none { it is TrackpadAction.Click || it is TrackpadAction.Fling || it is TrackpadAction.Scroll })
    }

    @Test
    fun smallDistanceChangeStaysScroll() {
        val g = gi()
        g.onDown(0, 100f, 100f, 0)
        g.onDown(1, 200f, 100f, 5)
        val a = g.onMove(1, 220f, 110f, 20)         // d = ~122, below 40px change → still scrolling
        assertTrue(a.any { it is TrackpadAction.Scroll })
        assertTrue(a.none { it is TrackpadAction.Zoom })
    }

    @Test
    fun dragEmitsRelativeMoves() {
        val g = gi()
        assertEquals(emptyList<TrackpadAction>(), g.onDown(0, 100f, 100f, 0))
        assertEquals(listOf(TrackpadAction.Move(5f, -3f)), g.onMove(0, 105f, 97f, 16))
        assertEquals(listOf(TrackpadAction.Move(10f, 0f)), g.onMove(0, 115f, 97f, 32))
        assertEquals(emptyList<TrackpadAction>(), g.onUp(0, 115f, 97f, 300))
    }

    @Test
    fun quickStillTapIsLeftClick() {
        val g = gi()
        g.onDown(0, 100f, 100f, 0)
        g.onMove(0, 103f, 101f, 50)
        assertEquals(listOf(TrackpadAction.Click("l", 1)), g.onUp(0, 103f, 101f, 120))
    }

    @Test
    fun slowTouchIsNotClick() {
        val g = gi()
        g.onDown(0, 100f, 100f, 0)
        assertEquals(emptyList<TrackpadAction>(), g.onUp(0, 100f, 100f, 250))
    }

    @Test
    fun movedTouchIsNotClickEvenIfQuick() {
        val g = gi()
        g.onDown(0, 100f, 100f, 0)
        g.onMove(0, 120f, 100f, 50)
        g.onMove(0, 100f, 100f, 80) // back to start; slop is measured as max excursion
        assertEquals(emptyList<TrackpadAction>(), g.onUp(0, 100f, 100f, 100))
    }

    @Test
    fun smallJitterWithinSlopStillEmitsMovesButClicksOnUp() {
        val g = gi()
        g.onDown(0, 0f, 0f, 0)
        assertEquals(listOf(TrackpadAction.Move(2f, 2f)), g.onMove(0, 2f, 2f, 10))
        assertEquals(listOf(TrackpadAction.Click("l", 1)), g.onUp(0, 2f, 2f, 50))
    }

    @Test
    fun secondPointerEscalatesToTwoFingerScroll() {
        // Phase 1 ignored a second pointer entirely; Phase 2 escalates to two-finger mode
        // and reports its centroid movement as a Scroll instead of a one-finger Move.
        val g = gi()
        g.onDown(0, 0f, 0f, 0)
        assertEquals(emptyList<TrackpadAction>(), g.onDown(1, 50f, 50f, 5))
        assertEquals(listOf(TrackpadAction.Scroll(5f, 0f)), g.onMove(1, 60f, 50f, 10))
        assertEquals(emptyList<TrackpadAction>(), g.onMove(0, 1f, 0f, 12).filterIsInstance<TrackpadAction.Move>())
    }

    @Test
    fun cancelResetsWithoutClick() {
        val g = gi()
        g.onDown(0, 0f, 0f, 0)
        assertEquals(emptyList<TrackpadAction>(), g.onCancel())
        assertEquals(emptyList<TrackpadAction>(), g.onUp(0, 0f, 0f, 10))
    }

    @Test
    fun twoFingerTapIsRightClick() {
        val g = gi()
        g.onDown(0, 100f, 100f, 0)
        g.onDown(1, 140f, 100f, 10)
        // both lift quickly, little movement
        assertEquals(emptyList<TrackpadAction>(), g.onUp(0, 101f, 100f, 120))
        assertEquals(listOf(TrackpadAction.Click("r", 1)), g.onUp(1, 141f, 100f, 130))
    }

    @Test
    fun twoFingerDragScrollsByCentroidDelta() {
        val g = gi()
        g.onDown(0, 100f, 100f, 0)
        g.onDown(1, 200f, 100f, 5)          // centroid (150,100)
        // move both down by 10 → centroid (150,110)
        val a1 = g.onMove(0, 100f, 110f, 20)
        val a2 = g.onMove(1, 200f, 110f, 21) // after both moved, centroid delta accumulates to +10 in y
        val scrolls = (a1 + a2).filterIsInstance<TrackpadAction.Scroll>()
        assertEquals(10f, scrolls.sumOf { it.dy.toDouble() }.toFloat(), 0.001f)
        assertEquals(0f, scrolls.sumOf { it.dx.toDouble() }.toFloat(), 0.001f)
    }

    @Test
    fun secondFingerStopsEmittingMove() {
        val g = gi()
        g.onDown(0, 0f, 0f, 0)
        g.onMove(0, 10f, 0f, 5)             // one-finger move allowed
        g.onDown(1, 100f, 0f, 10)           // now two-finger
        val a = g.onMove(0, 20f, 0f, 15)    // must not be a Move anymore
        assertEquals(emptyList<TrackpadAction>(), a.filterIsInstance<TrackpadAction.Move>())
    }

    @Test
    fun twoFingerMovedIsNotRightClick() {
        val g = gi()
        g.onDown(0, 100f, 100f, 0)
        g.onDown(1, 200f, 100f, 5)
        g.onMove(0, 100f, 140f, 20)
        g.onMove(1, 200f, 140f, 21)
        g.onUp(0, 100f, 140f, 40)
        val a = g.onUp(1, 200f, 140f, 45)
        assertEquals(emptyList<TrackpadAction>(), a.filterIsInstance<TrackpadAction.Click>())
    }

    @Test
    fun threeFingerTapEmitsNothing() {
        val g = gi()
        g.onDown(0, 100f, 100f, 0)
        g.onDown(1, 140f, 100f, 5)
        g.onDown(2, 180f, 100f, 10)
        g.onUp(2, 180f, 100f, 40)
        g.onUp(1, 140f, 100f, 45)
        assertEquals(emptyList<TrackpadAction>(), g.onUp(0, 100f, 100f, 50))
    }

    @Test
    fun droppingToOneFingerDoesNotResumeMove() {
        val g = gi()
        g.onDown(0, 0f, 0f, 0)
        g.onDown(1, 100f, 0f, 5)
        g.onUp(1, 100f, 0f, 20)
        val a = g.onMove(0, 40f, 0f, 30)
        assertEquals(emptyList<TrackpadAction>(), a)
    }

    private fun giDrag() = GestureInterpreter(tapSlopPx = 10f) // doubleTapWindowMs default 300

    @Test
    fun doubleTapThenDragHoldsLeftButton() {
        val g = giDrag()
        // first tap
        g.onDown(0, 50f, 50f, 0)
        assertEquals(listOf(TrackpadAction.Click("l", 1)), g.onUp(0, 50f, 50f, 80))
        // re-press within window, then move → button down + moves
        g.onDown(0, 50f, 50f, 150)
        val m1 = g.onMove(0, 60f, 50f, 170)
        assertEquals(
            listOf(TrackpadAction.ButtonDown("l"), TrackpadAction.Move(10f, 0f)),
            m1
        )
        val m2 = g.onMove(0, 70f, 50f, 190)
        assertEquals(listOf(TrackpadAction.Move(10f, 0f)), m2)
        assertEquals(listOf(TrackpadAction.ButtonUp("l")), g.onUp(0, 70f, 50f, 300))
    }

    @Test
    fun tapThenTapWithoutMoveDoesNotStartDrag() {
        val g = giDrag()
        g.onDown(0, 50f, 50f, 0)
        g.onUp(0, 50f, 50f, 80)
        g.onDown(0, 50f, 50f, 150)
        // quick still lift again → a normal left click, no ButtonDown/Up
        val a = g.onUp(0, 50f, 50f, 210)
        assertEquals(listOf(TrackpadAction.Click("l", 1)), a)
    }

    @Test
    fun dragCandidateExpiresAfterWindow() {
        val g = giDrag()
        g.onDown(0, 50f, 50f, 0)
        g.onUp(0, 50f, 50f, 80)
        // re-press well after the 300ms window → plain one-finger move, no ButtonDown
        g.onDown(0, 50f, 50f, 500)
        val a = g.onMove(0, 60f, 50f, 520)
        assertEquals(listOf(TrackpadAction.Move(10f, 0f)), a)
    }

    @Test
    fun twoFingerFlingEmitsFlingOnRelease() {
        val g = gi()
        g.onDown(0, 100f, 100f, 0)
        g.onDown(1, 200f, 100f, 0)
        g.onMove(0, 100f, 150f, 16)
        g.onMove(1, 200f, 150f, 16)     // centroid moved +50 in y over 16ms → ~3125 px/s
        g.onUp(0, 100f, 150f, 24)
        val a = g.onUp(1, 200f, 150f, 24)
        val fling = a.filterIsInstance<TrackpadAction.Fling>()
        assertTrue(fling.isNotEmpty())
        assertTrue(fling.first().vy > 0f)
    }

    @Test
    fun slowTwoFingerReleaseHasNoFling() {
        val g = gi()
        g.onDown(0, 100f, 100f, 0)
        g.onDown(1, 200f, 100f, 0)
        // move very slowly then rest before lifting
        g.onMove(0, 100f, 101f, 200)
        g.onMove(1, 200f, 101f, 200)
        g.onUp(0, 100f, 101f, 600)
        val a = g.onUp(1, 200f, 101f, 600)
        assertEquals(emptyList<TrackpadAction>(), a.filterIsInstance<TrackpadAction.Fling>())
    }

    @Test
    fun suppressTapsSilencesLeftClickButKeepsMove() {
        val g = gi()
        g.suppressTaps = true
        g.onDown(0, 100f, 100f, 0)
        assertEquals(listOf(TrackpadAction.Move(3f, 1f)), g.onMove(0, 103f, 101f, 50))
        // quick still lift would normally be a left Click; suppressed here.
        assertEquals(emptyList<TrackpadAction>(), g.onUp(0, 103f, 101f, 120))
    }

    @Test
    fun suppressTapsSilencesRightClickButKeepsScroll() {
        val g = gi()
        g.suppressTaps = true
        g.onDown(0, 100f, 100f, 0)
        g.onDown(1, 200f, 100f, 5)                 // centroid (150,100)
        val a1 = g.onMove(0, 100f, 110f, 20)
        val a2 = g.onMove(1, 200f, 110f, 21)
        val scrolls = (a1 + a2).filterIsInstance<TrackpadAction.Scroll>()
        assertEquals(10f, scrolls.sumOf { it.dy.toDouble() }.toFloat(), 0.001f)
        // Reset to a fresh quick two-finger tap: right Click must be suppressed.
        val g2 = gi()
        g2.suppressTaps = true
        g2.onDown(0, 100f, 100f, 0)
        g2.onDown(1, 140f, 100f, 10)
        g2.onUp(0, 101f, 100f, 120)
        assertEquals(emptyList<TrackpadAction>(), g2.onUp(1, 141f, 100f, 130))
    }

    @Test
    fun batchedSameTimestampFastFlickStillEmitsFling() {
        // Real two-finger onMove events for both pointers usually arrive under one shared
        // MotionEvent timestamp. Velocity must be sampled from the FULL centroid once per
        // distinct timestamp, not from whichever pointer's onMove call happens first (which
        // would see only half the true displacement and could wrongly suppress the Fling).
        val g = gi()
        g.onDown(0, 100f, 100f, 0)
        g.onDown(1, 200f, 100f, 0)
        g.onMove(0, 100f, 130f, 16) // both pointers move +30y, batched at t=16
        g.onMove(1, 200f, 130f, 16)
        g.onMove(0, 100f, 160f, 32) // both pointers move +30y again, batched at t=32
        g.onMove(1, 200f, 160f, 32)
        g.onUp(0, 100f, 160f, 40)
        val a = g.onUp(1, 200f, 160f, 40)
        val fling = a.filterIsInstance<TrackpadAction.Fling>()
        assertTrue(fling.isNotEmpty())
        assertTrue(fling.first().vy > 0f)
        assertTrue(fling.first().vy >= GestureInterpreter.MIN_FLING_PX_PER_S)
    }

    @Test
    fun secondFingerDuringDragReleasesLeftButton() {
        val g = giDrag() // GestureInterpreter(tapSlopPx = 10f)
        g.onDown(0, 50f, 50f, 0)
        g.onUp(0, 50f, 50f, 80)          // tap → Click("l")
        g.onDown(0, 50f, 50f, 150)       // re-press within window
        g.onMove(0, 70f, 50f, 170)       // → ButtonDown("l"), Move
        val a = g.onDown(1, 200f, 50f, 190) // second finger escalates
        assertEquals(listOf(TrackpadAction.ButtonUp("l")), a)
        // and a later one-finger move must NOT be a drag/Move resume (escalation latch)
    }

    @Test
    fun onCancelReleasesHeldDrag() {
        val g = giDrag()
        g.onDown(0, 50f, 50f, 0)
        g.onUp(0, 50f, 50f, 80)
        g.onDown(0, 50f, 50f, 150)
        g.onMove(0, 70f, 50f, 170)       // dragging
        assertEquals(listOf(TrackpadAction.ButtonUp("l")), g.onCancel())
    }

    @Test
    fun tapToClickOffSuppressesLeftClick() {
        val g = gi().apply { tapToClick = false }
        g.onDown(0, 100f, 100f, 0)
        assertEquals(emptyList<TrackpadAction>(), g.onUp(0, 101f, 100f, 50))
    }

    @Test
    fun tapToClickOffSuppressesRightClickButKeepsDragLock() {
        val g = giDrag().apply { tapToClick = false }
        g.onDown(0, 100f, 100f, 0)
        g.onDown(1, 140f, 100f, 10)
        g.onUp(0, 100f, 100f, 60)
        assertEquals(emptyList<TrackpadAction>(), g.onUp(1, 140f, 100f, 70).filterIsInstance<TrackpadAction.Click>())
        // double tap + drag still starts a drag
        g.onDown(0, 100f, 100f, 200)
        g.onUp(0, 100f, 100f, 250)
        g.onDown(0, 100f, 100f, 300)
        val a = g.onMove(0, 130f, 100f, 350)
        assertTrue(a.any { it is TrackpadAction.ButtonDown })
    }

    @Test
    fun parallelDriftWhileScrollingNeverBecomesPinch() {
        // Two fingers scroll 200px to the right; the gap drifts open by 60px along the way.
        val g = gi()
        g.onDown(0, 100f, 100f, 0)
        g.onDown(1, 200f, 100f, 5)                 // d0 = 100
        var zooms = 0; var scrolls = 0
        for (i in 1..10) {
            val a = g.onMove(0, 100f + i * 20f, 100f, 10L + i * 10) + g.onMove(1, 200f + i * 26f, 100f, 11L + i * 10)
            zooms += a.count { it is TrackpadAction.Zoom }
            scrolls += a.count { it is TrackpadAction.Scroll }
        }
        assertEquals(0, zooms)
        assertTrue(scrolls > 0)
    }

    @Test
    fun onceScrollIsLockedARealPinchStaysScroll() {
        val g = gi()
        g.onDown(0, 100f, 100f, 0)
        g.onDown(1, 200f, 100f, 5)
        g.onMove(0, 100f, 160f, 20); g.onMove(1, 200f, 160f, 21)   // centroid travels 60px → scroll locked
        val a = g.onMove(0, 40f, 160f, 40) + g.onMove(1, 260f, 160f, 41)   // now spread by 120px
        assertTrue(a.none { it is TrackpadAction.Zoom })
    }

    @Test
    fun pinchThatStartsCleanStillZooms() {
        val g = gi()
        g.onDown(0, 100f, 100f, 0)
        g.onDown(1, 200f, 100f, 5)
        g.onMove(0, 70f, 100f, 20); g.onMove(1, 230f, 100f, 21)    // symmetric spread: centroid still, d=160
        val a = g.onMove(0, 50f, 100f, 30) + g.onMove(1, 250f, 100f, 31)
        assertTrue(a.any { it is TrackpadAction.Zoom })
        assertTrue(a.none { it is TrackpadAction.Scroll })
    }
}
