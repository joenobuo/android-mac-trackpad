package dev.eikichi.mactrackpad.net

import java.io.Closeable

/**
 * One tier's wire for the latency-bound traffic (`mv`, `scr`) plus the ping that keeps its
 * [TransportHealth] fed. Implementations answer pongs through a callback they take at
 * construction; [close] ends the tier for good. `start()`/`stop()` lifecycle lands with the
 * second implementation (BLE) once there are two callers to design against.
 */
interface MoveTransport : Closeable {
    fun sendMv(dx: Float, dy: Float)
    fun sendScr(dx: Float, dy: Float)
    fun sendPing()
}
