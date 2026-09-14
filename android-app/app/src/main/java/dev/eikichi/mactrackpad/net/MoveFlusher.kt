package dev.eikichi.mactrackpad.net

/**
 * Drains [coalescer] (cursor `mv` deltas, or `scr` scroll deltas) onto a byte-stream transport
 * only when that transport has nothing queued. While the socket is backed up (TCP retransmits on
 * a weak link) the deltas keep summing in the coalescer, so when the queue clears exactly one
 * frame carrying the whole accumulated movement goes out. Without this the queue grows without
 * bound and the cursor/scroll replays stale motion for seconds.
 */
class MoveFlusher(
    private val coalescer: MoveCoalescer,
    private val queuedBytes: () -> Long,
    private val send: (dx: Float, dy: Float) -> Unit,
) {
    fun flush() {
        if (queuedBytes() > 0L) return
        coalescer.drain()?.let { (dx, dy) -> send(dx, dy) }
    }
}
