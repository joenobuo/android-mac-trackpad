package dev.eikichi.mactrackpad.net

import java.io.Closeable

/**
 * One tier's wire for the latency-bound traffic (`mv`, `scr`) plus the ping that keeps its
 * [TransportHealth] fed. Implementations answer pongs through a callback they take at
 * construction; [close] ends the tier for good. Lifecycle is owned by ConnectionManager per tier;
 * [onActiveChanged] lets a tier tune itself (BLE raises its connection priority).
 */
interface MoveTransport : Closeable {
    fun sendMv(dx: Float, dy: Float)
    fun sendScr(dx: Float, dy: Float)
    fun sendPing()
    /** The ladder made this tier active (true) or moved traffic off it (false). Default: no-op. */
    fun onActiveChanged(active: Boolean) {}
}
