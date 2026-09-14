package dev.eikichi.mactrackpad.net

import org.junit.Assert.assertEquals
import org.junit.Test

class MoveFlusherTest {
    private val sent = mutableListOf<Pair<Float, Float>>()

    @Test
    fun sendsCoalescedDeltaWhenQueueIsEmpty() {
        val c = MoveCoalescer()
        val f = MoveFlusher(c, queuedBytes = { 0L }) { dx, dy -> sent += dx to dy }
        c.add(1f, 2f); c.add(1f, 1f)
        f.flush()
        assertEquals(listOf(2f to 3f), sent)
    }

    @Test
    fun holdsWhileQueueIsBackedUpThenSendsOneSum() {
        val c = MoveCoalescer()
        var queued = 10L
        val f = MoveFlusher(c, queuedBytes = { queued }) { dx, dy -> sent += dx to dy }
        c.add(1f, 1f); f.flush()
        c.add(2f, 2f); f.flush()
        assertEquals(emptyList<Pair<Float, Float>>(), sent)
        queued = 0L
        f.flush()
        assertEquals(listOf(3f to 3f), sent)
        f.flush()
        assertEquals(listOf(3f to 3f), sent)
    }

    @Test
    fun nothingToSendIsNoop() {
        val c = MoveCoalescer()
        val f = MoveFlusher(c, queuedBytes = { 0L }) { dx, dy -> sent += dx to dy }
        f.flush()
        assertEquals(emptyList<Pair<Float, Float>>(), sent)
    }
}
