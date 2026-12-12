package dev.eikichi.mactrackpad.net

import dev.eikichi.mactrackpad.protocol.Message

/** One per WS session. All calls including move() run on the connection dispatcher.
 * Snapshots use dp relative to the preceding button, independent of the active tier. */
internal class PointerSender(
    private val ordered: Boolean,
    private val sendWs: (Message) -> Unit,
) {
    private var epoch = 0L
    private var seq = 0L
    private var x = 0.0
    private var y = 0.0

    fun move(dx: Float, dy: Float, fast: MoveTransport?, ms: Long? = null): Message.Motion? {
        if (!ordered) {
            if (fast == null) sendWs(Message.Mv(dx, dy)) else fast.sendMv(dx, dy)
            return null
        }
        x += dx; y += dy
        val sample = Message.Motion(epoch, ++seq, x, y, ms = ms)
        if (fast == null) sendWs(sample) else fast.sendMotion(sample)
        return sample
    }

    fun button(event: Message, pending: Pair<Float, Float>?, ms: Long? = null) {
        if (!ordered) {
            // Older peers get at least the pending delta and the button on the same WS.
            pending?.let { sendWs(Message.Mv(it.first, it.second)) }
            sendWs(event)
            return
        }
        pending?.let { x += it.first; y += it.second }
        val end = Message.Motion(epoch, ++seq, x, y, ms = ms)
        sendWs(when (event) {
            is Message.Btn -> end.copy(b = event.b, s = event.s)
            is Message.Click -> end.copy(b = event.b, n = event.n)
            else -> error("Expected a mouse button")
        })
        epoch++; seq = 0L; x = 0.0; y = 0.0
    }
}
