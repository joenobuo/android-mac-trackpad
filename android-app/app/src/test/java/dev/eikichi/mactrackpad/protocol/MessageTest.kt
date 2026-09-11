package dev.eikichi.mactrackpad.protocol

import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class MessageTest {
    private val fixtures = File("../../protocol/fixtures").takeIf { it.isDirectory } ?: File("../protocol/fixtures")

    @Test
    fun everyFixtureDecodesAndRoundTrips() {
        val files = fixtures.listFiles { f -> f.name.endsWith(".json") }!!.sortedBy { it.name }
        assertEquals(17, files.size)
        for (f in files) {
            val msg = Wire.decode(f.readText())
            val again = Wire.decode(Wire.encode(msg))
            assertEquals(f.name, msg, again)
        }
    }

    @Test
    fun helloOmitsNullTokenAndUsesTypeKey() {
        val json = Wire.encode(Message.Hello(deviceId = "d", name = "n"))
        val obj = Wire.json.parseToJsonElement(json) as JsonObject
        assertEquals("hello", obj["t"]!!.toString().trim('"'))
        assertEquals(setOf("t", "v", "deviceId", "name"), obj.keys)
    }

    @Test
    fun decodesSpecificMessages() {
        assertEquals(Message.Mv(3.5f, -2f), Wire.decode(File(fixtures, "mv.json").readText()))
        assertEquals(Message.Click("r", 2), Wire.decode(File(fixtures, "click.json").readText()))
        assertEquals(Message.Paired("deadbeef", "9c:76:0e:38:0d:8b", "Mac Studio"),
            Wire.decode(File(fixtures, "paired.json").readText()))
        assertTrue(Wire.decode("""{"t":"pong"}""") is Message.Pong)
    }

    @Test
    fun objectsEncodeAsBareType() {
        assertEquals("""{"t":"ping"}""", Wire.encode(Message.Ping))
    }
}
