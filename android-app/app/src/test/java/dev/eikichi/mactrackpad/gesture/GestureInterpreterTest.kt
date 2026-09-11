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
    fun secondPointerIsIgnoredInPhase1() {
        val g = gi()
        g.onDown(0, 0f, 0f, 0)
        assertEquals(emptyList<TrackpadAction>(), g.onDown(1, 50f, 50f, 5))
        assertEquals(emptyList<TrackpadAction>(), g.onMove(1, 60f, 50f, 10))
        assertEquals(listOf(TrackpadAction.Move(1f, 0f)), g.onMove(0, 1f, 0f, 12))
    }

    @Test
    fun cancelResetsWithoutClick() {
        val g = gi()
        g.onDown(0, 0f, 0f, 0)
        assertEquals(emptyList<TrackpadAction>(), g.onCancel())
        assertEquals(emptyList<TrackpadAction>(), g.onUp(0, 0f, 0f, 10))
    }
}
