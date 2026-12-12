package dev.eikichi.mactrackpad.net

import dev.eikichi.mactrackpad.protocol.Message

/** A BleLink the test drives by hand: it records calls and lets the test fire the callbacks. */
class FakeBleLink(
    val bleId: String,
    val sid: String,
    private val onReady: () -> Unit,
    private val onPong: () -> Unit,
    private val onLost: () -> Unit,
) : BleLink {
    var started = 0; var closed = 0; var pings = 0; var mvs = 0
    val activeChanges = mutableListOf<Boolean>()
    override fun start(packed: Boolean) { started++ }
    val samples = mutableListOf<Message.Motion>()
    val firstSample = kotlinx.coroutines.CompletableDeferred<Message.Motion>()
    override fun sendMotion(sample: Message.Motion) { samples += sample; firstSample.complete(sample) }
    override fun sendMv(dx: Float, dy: Float) { mvs++ }
    override fun sendScr(dx: Float, dy: Float) {}
    val firstPing = kotlinx.coroutines.CompletableDeferred<Unit>()
    override fun sendPing() { pings++; firstPing.complete(Unit) }
    override fun onActiveChanged(active: Boolean) { activeChanges += active }
    override fun close() { closed++ }
    fun ready() = onReady()
    fun pong() = onPong()
    fun lost() = onLost()
}
