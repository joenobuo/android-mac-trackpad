package dev.eikichi.mactrackpad.net

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MoveCoalescerTest {
    @Test
    fun sumsAndDrains() {
        val c = MoveCoalescer()
        assertNull(c.drain())
        c.add(1f, 2f); c.add(0.5f, -1f)
        assertEquals(1.5f to 1f, c.drain())
        assertNull(c.drain())
    }
}
