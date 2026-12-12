package dev.eikichi.mactrackpad.net

import dev.eikichi.mactrackpad.protocol.Message
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Race a subset of UDP snapshots over BLE. Only cumulative, sequenced movement
 * can be duplicated safely. All calls and timers run on the connection dispatcher. */
internal class MotionMirror(
    private val scope: CoroutineScope,
    private val conn: CoroutineDispatcher,
    private val clock: () -> Long,
) {
    private var link: MoveTransport? = null
    private var pending: Message.Motion? = null
    private var pump: Job? = null
    private var idle: Job? = null
    private var lastInput = 0L

    fun offer(ble: MoveTransport, sample: Message.Motion) {
        lastInput = clock()
        if (link !== ble) {
            stop()
            link = ble
            ble.onActiveChanged(true)
            idle = scope.launch(conn) {
                while (true) {
                    val wait = 4000 - (clock() - lastInput)
                    if (wait <= 0) break
                    delay(wait)
                }
                stop()
            }
        }
        pending = sample
        if (pump != null) return
        pump = scope.launch(conn) {
            while (true) {
                val latest = pending ?: break
                pending = null
                ble.sendMotion(latest)
                delay(12)
            }
            pump = null
        }
    }

    fun stop() {
        pump?.cancel()
        idle?.cancel()
        pump = null
        idle = null
        pending = null
        link?.onActiveChanged(false)
        link = null
    }
}
