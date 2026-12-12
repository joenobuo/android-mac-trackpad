package dev.eikichi.mactrackpad.net

import dev.eikichi.mactrackpad.protocol.Message

/**
 * The three outgoing slots of a one-write-at-a-time link: a summed cursor delta, a summed scroll
 * delta and a ping flag. [take] hands out at most one datagram while none is in flight; ping first,
 * then mv/scr alternating so a busy cursor cannot starve scrolling; [complete] releases the link;
 * [restore] puts a datagram back after a failed write so the motion is not lost. Not thread-safe:
 * the caller serialises access.
 */
class OutgoingSlots {
    enum class Kind { PING, MV, SCR }
    data class Datagram(val kind: Kind, val dx: Float, val dy: Float, val motion: Message.Motion? = null)

    private var motion: Message.Motion? = null
    private var mvDx = 0f; private var mvDy = 0f; private var mvPending = false
    private var scrDx = 0f; private var scrDy = 0f; private var scrPending = false
    private var pingPending = false
    private var inFlight = false
    private var scrNext = false

    // A newer cumulative sample subsumes any unsent sample. One encoding per session.
    fun offerMotion(sample: Message.Motion) { motion = sample; mvPending = true }
    fun offerMv(dx: Float, dy: Float) { mvDx += dx; mvDy += dy; mvPending = true }
    fun offerScr(dx: Float, dy: Float) { scrDx += dx; scrDy += dy; scrPending = true }
    fun offerPing() { pingPending = true }
    val busy: Boolean get() = inFlight

    fun take(): Datagram? {
        if (inFlight) return null
        val d = when {
            pingPending -> { pingPending = false; Datagram(Kind.PING, 0f, 0f) }
            mvPending && (!scrNext || !scrPending) -> { mvPending = false; scrNext = true; Datagram(Kind.MV, mvDx, mvDy, motion).also { motion = null; mvDx = 0f; mvDy = 0f } }
            scrPending -> { scrPending = false; scrNext = false; Datagram(Kind.SCR, scrDx, scrDy).also { scrDx = 0f; scrDy = 0f } }
            else -> return null
        }
        inFlight = true
        return d
    }

    fun complete() { inFlight = false }

    fun restore(d: Datagram) {
        inFlight = false
        when (d.kind) {
            Kind.PING -> pingPending = true
            Kind.MV -> {
                if (motion == null) motion = d.motion
                mvDx += d.dx; mvDy += d.dy; mvPending = true
            }
            Kind.SCR -> { scrDx += d.dx; scrDy += d.dy; scrPending = true }
        }
    }
}
