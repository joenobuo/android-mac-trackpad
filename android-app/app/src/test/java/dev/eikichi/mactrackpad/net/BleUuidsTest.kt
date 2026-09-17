package dev.eikichi.mactrackpad.net

import org.junit.Assert.assertEquals
import org.junit.Test

class BleUuidsTest {
    @Test
    fun localNameMatchesTheMacsAdvertisement() {
        assertEquals("MT-a1b2c3d4", BleUuids.localName("a1b2c3d4"))
    }

    @Test
    fun uuidsAreTheProtocolsFixedValues() {
        assertEquals("7a4d0001-5f2e-4b0a-9c0d-3f1e2d3c4b5a", BleUuids.SERVICE.toString())
        assertEquals("7a4d0002-5f2e-4b0a-9c0d-3f1e2d3c4b5a", BleUuids.INBOX.toString())
        assertEquals("7a4d0003-5f2e-4b0a-9c0d-3f1e2d3c4b5a", BleUuids.OUTBOX.toString())
        assertEquals("7a4d0004-5f2e-4b0a-9c0d-3f1e2d3c4b5a", BleUuids.IDENT.toString())
        assertEquals("00002902-0000-1000-8000-00805f9b34fb", BleUuids.CCCD.toString())
    }
}
