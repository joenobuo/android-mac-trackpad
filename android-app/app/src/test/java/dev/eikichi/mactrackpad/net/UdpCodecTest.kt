package dev.eikichi.mactrackpad.net

import dev.eikichi.mactrackpad.protocol.Message
import dev.eikichi.mactrackpad.protocol.Wire
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UdpCodecTest {
    @Test
    fun pingCarriesTypeAndSid() {
        val obj = Wire.json.parseToJsonElement(String(UdpCodec.ping("abc"))) as JsonObject
        assertEquals(JsonPrimitive("ping"), obj["t"])
        assertEquals(JsonPrimitive("abc"), obj["sid"])
        assertEquals(setOf("t", "sid"), obj.keys)
    }

    @Test
    fun mvDecodesAsMvOnTheWireAndCarriesSid() {
        val bytes = UdpCodec.mv("abc", 1.5f, -0.5f)
        assertEquals(Message.Mv(1.5f, -0.5f), Wire.decode(String(bytes)))   // sid is ignored by Wire
        val obj = Wire.json.parseToJsonElement(String(bytes)) as JsonObject
        assertEquals(JsonPrimitive("abc"), obj["sid"])
    }

    @Test
    fun isPongMatchesOnlyPong() {
        val pong = """{"t":"pong"}""".toByteArray()
        assertTrue(UdpCodec.isPong(pong, pong.size))
        val ping = """{"t":"ping"}""".toByteArray()
        assertFalse(UdpCodec.isPong(ping, ping.size))
        assertFalse(UdpCodec.isPong("garbage".toByteArray(), 7))
        // trailing buffer bytes beyond len must be ignored
        val padded = pong + ByteArray(8)
        assertTrue(UdpCodec.isPong(padded, pong.size))
    }

    @Test
    fun scrDecodesAsScrAndCarriesSid() {
        val bytes = UdpCodec.scr("abc", -2f, 7.5f)
        assertEquals(Message.Scr(-2f, 7.5f), Wire.decode(String(bytes)))
        val obj = Wire.json.parseToJsonElement(String(bytes)) as JsonObject
        assertEquals(JsonPrimitive("abc"), obj["sid"])
    }
}
