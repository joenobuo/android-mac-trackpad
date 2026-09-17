package dev.eikichi.mactrackpad.net

import java.util.UUID

/** Identifiers of the Mac's BLE service (protocol/PROTOCOL.md, "BLE チャネル"). */
object BleUuids {
    val SERVICE: UUID = UUID.fromString("7a4d0001-5f2e-4b0a-9c0d-3f1e2d3c4b5a")
    val INBOX: UUID = UUID.fromString("7a4d0002-5f2e-4b0a-9c0d-3f1e2d3c4b5a")
    val OUTBOX: UUID = UUID.fromString("7a4d0003-5f2e-4b0a-9c0d-3f1e2d3c4b5a")
    val IDENT: UUID = UUID.fromString("7a4d0004-5f2e-4b0a-9c0d-3f1e2d3c4b5a")
    val CCCD: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")

    /** Advertised local name for a Mac whose `ready.bleId` is [bleId]. */
    fun localName(bleId: String): String = "MT-$bleId"
}
