package dev.eikichi.mactrackpad.net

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
    override fun start() { started++ }
    override fun sendMv(dx: Float, dy: Float) { mvs++ }
    override fun sendScr(dx: Float, dy: Float) {}
    override fun sendPing() { pings++ }
    override fun onActiveChanged(active: Boolean) { activeChanges += active }
    override fun close() { closed++ }
    fun ready() = onReady()
    fun pong() = onPong()
    fun lost() = onLost()
}
