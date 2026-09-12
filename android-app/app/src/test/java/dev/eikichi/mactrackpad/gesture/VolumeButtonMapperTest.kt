package dev.eikichi.mactrackpad.gesture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VolumeButtonMapperTest {
    private val UP = 24    // KeyEvent.KEYCODE_VOLUME_UP
    private val DOWN = 25  // KeyEvent.KEYCODE_VOLUME_DOWN

    @Test
    fun volumeUpDownMapsToLeftButtonDownUp() {
        val m = VolumeButtonMapper()
        val (c1, a1) = m.onKeyDown(UP, 0)
        assertTrue(c1)
        assertEquals(listOf(VolumeAction.Button("l", true)), a1)
        assertTrue(m.isAnyDown)
        val (c2, a2) = m.onKeyUp(UP)
        assertTrue(c2)
        assertEquals(listOf(VolumeAction.Button("l", false)), a2)
        assertFalse(m.isAnyDown)
    }

    @Test
    fun repeatEventsAreConsumedButEmitNothing() {
        val m = VolumeButtonMapper()
        m.onKeyDown(DOWN, 0)
        val (c, a) = m.onKeyDown(DOWN, 1)
        assertTrue(c)
        assertEquals(emptyList<VolumeAction>(), a)
    }

    @Test
    fun downMapsToRightByDefault() {
        val m = VolumeButtonMapper()
        val (_, a) = m.onKeyDown(DOWN, 0)
        assertEquals(listOf(VolumeAction.Button("r", true)), a)
    }

    @Test
    fun nonVolumeKeysAreNotConsumed() {
        val m = VolumeButtonMapper()
        val (c, a) = m.onKeyDown(66 /* ENTER */, 0)
        assertFalse(c)
        assertEquals(emptyList<VolumeAction>(), a)
    }

    @Test
    fun focusLostReleasesHeldButtons() {
        val m = VolumeButtonMapper()
        m.onKeyDown(UP, 0)
        val a = m.onFocusLost()
        assertEquals(listOf(VolumeAction.Button("l", false)), a)
        assertFalse(m.isAnyDown)
    }

    @Test
    fun swappedAssignment() {
        val m = VolumeButtonMapper(upButton = "r", downButton = "l")
        assertEquals(listOf(VolumeAction.Button("r", true)), m.onKeyDown(UP, 0).second)
    }
}
