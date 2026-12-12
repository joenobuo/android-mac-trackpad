package dev.eikichi.mactrackpad.net

import dev.eikichi.mactrackpad.protocol.Message
import dev.eikichi.mactrackpad.protocol.Wire
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** Builds and recognises the UDP datagrams of the protocol's optional UDP channel. Pure. */
object UdpCodec {
    /**
     * Appends `"sid":"..."` to the JSON object [m] encodes to, without re-parsing it — this runs
     * on the input path for legacy peers. Safe because [Wire.encode] always emits an object ending in `}`
     * and `sid` is a hex device-session id with no characters that need JSON escaping.
     */
    private fun withSid(m: Message, sid: String): ByteArray {
        require(sid.all { it.isLetterOrDigit() }) { "sid must be alphanumeric: $sid" }
        val json = Wire.encode(m)
        return (json.dropLast(1) + ",\"sid\":\"" + sid + "\"}").toByteArray()
    }

    fun ping(sid: String): ByteArray = withSid(Message.Ping, sid)

    fun motion(sid: String, sample: Message.Motion): ByteArray {
        require(sample.b == null && sample.s == null && sample.n == null)
        return withSid(sample, sid)
    }

    fun mv(sid: String, dx: Float, dy: Float): ByteArray = withSid(Message.Mv(dx, dy), sid)

    fun scr(sid: String, dx: Float, dy: Float): ByteArray = withSid(Message.Scr(dx, dy), sid)

    fun isPong(data: ByteArray, len: Int): Boolean =
        runCatching {
            Wire.json.parseToJsonElement(String(data, 0, len)).jsonObject["t"]?.jsonPrimitive?.content == "pong"
        }.getOrDefault(false)
}
