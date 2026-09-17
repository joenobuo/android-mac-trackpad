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
        assertEquals(21, files.size)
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

    @Test
    fun readyCarriesOptionalUdpSid() {
        assertEquals(Message.Ready("Mac Studio", "0123456789abcdef0123456789abcdef"),
            Wire.decode(File(fixtures, "ready.json").readText()))
        assertEquals(Message.Ready("X"), Wire.decode("""{"t":"ready","hostName":"X"}"""))
        assertEquals("""{"t":"ready","hostName":"X"}""", Wire.encode(Message.Ready("X")))
    }

    @Test
    fun readyCarriesOptionalBleId() {
        assertEquals(Message.Ready("Mac Studio", "0123456789abcdef0123456789abcdef", "a1b2c3d4"),
            Wire.decode(File(fixtures, "ready_ble.json").readText()))
        assertEquals(Message.Ready("X", bleId = "deadbeef"), Wire.decode("""{"t":"ready","hostName":"X","bleId":"deadbeef"}"""))
        assertEquals("""{"t":"ready","hostName":"X"}""", Wire.encode(Message.Ready("X")))
    }

    @Test
    fun udpMvFixtureDecodesIgnoringSid() {
        assertEquals(Message.Mv(1.5f, -0.5f), Wire.decode(File(fixtures, "udp_mv.json").readText()))
    }

    @Test
    fun modDecodesFromFixtures() {
        assertEquals(Message.Mod("cmd", "d"), Wire.decode(File(fixtures, "mod_down.json").readText()))
        assertEquals(Message.Mod("shift", "u"), Wire.decode(File(fixtures, "mod_up.json").readText()))
        val obj = Wire.json.parseToJsonElement(Wire.encode(Message.Mod("opt", "d"))) as JsonObject
        assertEquals(setOf("t", "m", "s"), obj.keys)
    }
}
