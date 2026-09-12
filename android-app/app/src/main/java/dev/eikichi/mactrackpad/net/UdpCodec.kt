package dev.eikichi.mactrackpad.net

import dev.eikichi.mactrackpad.protocol.Message
import dev.eikichi.mactrackpad.protocol.Wire
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** Builds and recognises the UDP datagrams of the protocol's optional UDP channel. Pure. */
object UdpCodec {
    private fun withSid(m: Message, sid: String): ByteArray {
        val obj = Wire.json.parseToJsonElement(Wire.encode(m)).jsonObject
        return JsonObject(obj + ("sid" to JsonPrimitive(sid))).toString().toByteArray()
    }

    fun ping(sid: String): ByteArray = withSid(Message.Ping, sid)

    fun mv(sid: String, dx: Float, dy: Float): ByteArray = withSid(Message.Mv(dx, dy), sid)

    fun isPong(data: ByteArray, len: Int): Boolean =
        runCatching {
            Wire.json.parseToJsonElement(String(data, 0, len)).jsonObject["t"]?.jsonPrimitive?.content == "pong"
        }.getOrDefault(false)
}
