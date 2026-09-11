package dev.eikichi.mactrackpad.gesture

import org.junit.Assert.assertEquals
import org.junit.Test

class GestureInterpreterTest {
    private fun gi() = GestureInterpreter(tapTimeoutMs = 200, tapSlopPx = 10f)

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
}
