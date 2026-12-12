package dev.eikichi.mactrackpad.net

import dev.eikichi.mactrackpad.protocol.Message

import java.io.Closeable

/**
 * One tier's wire for the latency-bound traffic (`mv`, `scr`) plus the ping that keeps its
 * [TransportHealth] fed. Implementations answer pongs through a callback they take at
 * construction; [close] ends the tier for good. Lifecycle is owned by ConnectionManager per tier;
 * [onActiveChanged] lets a tier tune itself (BLE raises its connection priority).
 */
interface MoveTransport : Closeable {
    fun sendMotion(sample: Message.Motion)
    fun sendMv(dx: Float, dy: Float)
    fun sendScr(dx: Float, dy: Float)
    fun sendPing()
    /** The ladder made this tier active (true) or moved traffic off it (false). Default: no-op. */
    fun onActiveChanged(active: Boolean) {}
}

/**
 * The BLE tier's wire. Unlike the other tiers, the link is not live when the object exists: the
 * owner constructs it, then calls [start] to scan and connect, and learns the outcome through the
 * callbacks the implementation took at construction. Kept as an interface so ConnectionManager's
 * BLE lifecycle can be exercised without a Bluetooth stack.
 */
interface BleLink : MoveTransport {
    /** Begins scanning and connecting. Returns immediately; the outcome arrives by callback. */
    fun start(packed: Boolean)
}
