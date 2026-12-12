package dev.eikichi.mactrackpad.net

import dev.eikichi.mactrackpad.protocol.Message
import java.nio.ByteBuffer

/** MT v1. ByteBuffer is big endian. Each GATT write owns its array until completion. */
internal class FastCodec private constructor(private val session: ByteArray) {
    companion object {
        fun create(sid: String, packed: Boolean): FastCodec? {
            if (!packed || sid.length != 32 || sid.any { it !in "0123456789abcdef" }) return null
            return FastCodec(ByteArray(16) { sid.substring(it * 2, it * 2 + 2).toInt(16).toByte() })
        }
    }

    private fun packet(size: Int, kind: Int) = ByteBuffer.allocate(size)
        .putInt(0x4D540100 or kind).put(session)

    fun motion(m: Message.Motion): ByteArray {
        require(m.b == null && m.s == null && m.n == null)
        return packet(60, 1).putLong(m.epoch).putLong(m.seq).putLong(m.ms ?: 0L)
            .putDouble(m.x).putDouble(m.y).array()
    }

    fun scroll(dx: Float, dy: Float): ByteArray = packet(28, 2).putFloat(dx).putFloat(dy).array()
}
