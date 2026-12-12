package dev.eikichi.mactrackpad.net

import dev.eikichi.mactrackpad.protocol.Message
import java.io.File
import org.junit.Assert.*
import org.junit.Test

class FastCodecTest {
    private val sid = "0123456789abcdef0123456789abcdef"
    private val codec = FastCodec.create(sid, true)!!
    private val motion = Message.Motion(17, 8097, -852.9608783721924, 86.50345697943, ms = 5150)

    private fun fixture(name: String): ByteArray {
        val dir = File("../../protocol/fixtures").takeIf { it.isDirectory } ?: File("../protocol/fixtures")
        return File(dir, "$name.hex").readText().trim().chunked(2).map { it.toInt(16).toByte() }.toByteArray()
    }

    @Test fun matchesMacWireSamples() {
        assertArrayEquals(fixture("packed_motion"), codec.motion(motion))
        assertArrayEquals(fixture("packed_scroll"), codec.scroll(-2f, 7.5f))
    }

    @Test fun requiresNegotiationAndCanonicalSessionAndCannotSendButtons() {
        assertNull(FastCodec.create(sid, false))
        assertNull(FastCodec.create("abc", true))
        assertNull(FastCodec.create("g".repeat(32), true))
        assertThrows(IllegalArgumentException::class.java) { codec.motion(motion.copy(b = "l", s = "d")) }
    }
}
