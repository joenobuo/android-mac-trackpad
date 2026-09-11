package dev.eikichi.mactrackpad.gesture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.assertFalse
import org.junit.Test
import kotlin.math.abs

class ScrollInertiaTest {
    @Test
    fun decaysAndStops() {
        val si = ScrollInertia(decayPerSecond = 4f, minVelocityPx = 30f, frameMs = 16L)
        si.start(0f, 600f)              // 600 px/s downward
        assertTrue(si.isActive)
        val first = si.tick()!!
        assertEquals(0f, first.first, 0.001f)
        assertEquals(600f * 16f / 1000f, first.second, 0.5f) // ~9.6 px first frame
        var frames = 1
        while (si.tick() != null) { frames++; if (frames > 1000) break }
        assertTrue("should stop in finite frames", frames in 2..1000)
        assertFalse(si.isActive)
        assertNull(si.tick())
    }

    @Test
    fun successiveFramesShrink() {
        val si = ScrollInertia()
        si.start(0f, 800f)
        val a = si.tick()!!.second
        val b = si.tick()!!.second
        assertTrue(abs(b) < abs(a))
    }

    @Test
    fun stopEndsImmediately() {
        val si = ScrollInertia()
        si.start(500f, 0f)
        si.stop()
        assertFalse(si.isActive)
        assertNull(si.tick())
    }
}
