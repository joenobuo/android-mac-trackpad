package dev.eikichi.mactrackpad.net

import dev.eikichi.mactrackpad.net.OutgoingSlots.Kind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OutgoingSlotsTest {
    @Test
    fun nothingPendingTakesNothing() {
        assertNull(OutgoingSlots().take())
    }

    @Test
    fun pingGoesOutBeforeAPendingMove() {
        val s = OutgoingSlots()
        s.offerMv(3f, 4f)
        s.offerPing()
        val d = s.take()!!
        assertEquals(Kind.PING, d.kind)
        assertEquals(0f, d.dx, 0f)
        assertEquals(0f, d.dy, 0f)
        s.complete()
        val mv = s.take()!!
        assertEquals(Kind.MV, mv.kind)
        assertEquals(3f, mv.dx, 0f)
        assertEquals(4f, mv.dy, 0f)
    }

    @Test
    fun onlyOneDatagramIsInFlightUntilComplete() {
        val s = OutgoingSlots()
        s.offerMv(1f, 0f)
        s.offerScr(0f, 2f)
        assertEquals(Kind.MV, s.take()!!.kind)
        assertTrue(s.busy)
        assertNull(s.take())              // scroll waits: the link is still writing
        s.complete()
        assertFalse(s.busy)
        val scr = s.take()!!
        assertEquals(Kind.SCR, scr.kind)
        assertEquals(0f, scr.dx, 0f)
        assertEquals(2f, scr.dy, 0f)
    }

    @Test
    fun restoreSumsTheFailedWriteWithWhatArrivedMeanwhile() {
        val s = OutgoingSlots()
        s.offerMv(1f, 2f)
        val d = s.take()!!
        assertEquals(1f, d.dx, 0f)
        s.offerMv(0.5f, 0.5f)             // new motion while the write was failing
        s.restore(d)
        assertFalse(s.busy)
        val again = s.take()!!
        assertEquals(Kind.MV, again.kind)
        assertEquals(1.5f, again.dx, 1e-6f)
        assertEquals(2.5f, again.dy, 1e-6f)
        s.complete()
        assertNull(s.take())              // nothing left over
    }

    @Test
    fun restoringAPingReArmsTheFlag() {
        val s = OutgoingSlots()
        s.offerPing()
        val d = s.take()!!
        assertEquals(Kind.PING, d.kind)
        s.restore(d)
        assertFalse(s.busy)
        assertEquals(Kind.PING, s.take()!!.kind)
        s.complete()
        assertNull(s.take())              // the flag is a flag: one restore, one ping
    }

    @Test
    fun moveAndScrollAlternateSoNeitherStarves() {
        val s = OutgoingSlots()
        s.offerMv(1f, 0f)
        s.offerScr(0f, 2f)
        assertEquals(Kind.MV, s.take()!!.kind)
        s.complete()
        s.offerMv(3f, 0f)                 // the cursor keeps moving during the write
        val scr = s.take()!!
        assertEquals(Kind.SCR, scr.kind)  // scroll gets its turn anyway
        assertEquals(2f, scr.dy, 0f)
        s.complete()
        val mv = s.take()!!
        assertEquals(Kind.MV, mv.kind)
        assertEquals(3f, mv.dx, 0f)
        s.complete()
        assertNull(s.take())
    }
}
