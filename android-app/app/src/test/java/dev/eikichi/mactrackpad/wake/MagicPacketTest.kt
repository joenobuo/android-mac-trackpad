package dev.eikichi.mactrackpad.wake

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class MagicPacketTest {
    @Test
    fun bytesAre6xFFThen16xMac() {
        val b = MagicPacket.bytes("aa:bb:cc:dd:ee:ff")
        assertEquals(102, b.size)
        assertArrayEquals(ByteArray(6) { 0xFF.toByte() }, b.copyOfRange(0, 6))
        val mac = byteArrayOf(0xAA.toByte(), 0xBB.toByte(), 0xCC.toByte(), 0xDD.toByte(), 0xEE.toByte(), 0xFF.toByte())
        for (i in 0 until 16) assertArrayEquals("repeat $i", mac, b.copyOfRange(6 + i * 6, 12 + i * 6))
    }

    @Test
    fun acceptsDashesAndUppercase() {
        assertArrayEquals(MagicPacket.bytes("aa:bb:cc:dd:ee:ff"), MagicPacket.bytes("AA-BB-CC-DD-EE-FF"))
    }

    @Test
    fun rejectsMalformedMac() {
        assertThrows(IllegalArgumentException::class.java) { MagicPacket.bytes("aa:bb:cc:dd:ee") }
        assertThrows(IllegalArgumentException::class.java) { MagicPacket.bytes("zz:bb:cc:dd:ee:ff") }
        assertThrows(IllegalArgumentException::class.java) { MagicPacket.bytes("") }
    }

    @Test
    fun broadcastAddressForCommonPrefixes() {
        assertEquals("192.168.1.255", MagicPacket.broadcastAddress("192.168.1.23", 24))
        assertEquals("10.0.3.255", MagicPacket.broadcastAddress("10.0.1.7", 22))
        assertEquals("172.16.255.255", MagicPacket.broadcastAddress("172.16.4.9", 16))
    }

    @Test
    fun targetsOrderAndDedup() {
        assertEquals(
            listOf("255.255.255.255", "192.168.1.255", "192.168.1.50"),
            MagicPacket.targets("192.168.1.50", "192.168.1.255"),
        )
        assertEquals(listOf("255.255.255.255", "192.168.1.50"), MagicPacket.targets("192.168.1.50", null))
        assertEquals(listOf("255.255.255.255"), MagicPacket.targets("255.255.255.255", "255.255.255.255"))
    }
}
