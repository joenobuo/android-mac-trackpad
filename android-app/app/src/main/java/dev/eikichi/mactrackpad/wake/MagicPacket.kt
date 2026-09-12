package dev.eikichi.mactrackpad.wake

/** Wake-on-LAN magic packet construction and target enumeration. Pure. */
object MagicPacket {
    const val PORT = 9
    private val macPattern = Regex("^([0-9A-Fa-f]{2})[:-]([0-9A-Fa-f]{2})[:-]([0-9A-Fa-f]{2})[:-]([0-9A-Fa-f]{2})[:-]([0-9A-Fa-f]{2})[:-]([0-9A-Fa-f]{2})$")

    fun bytes(mac: String): ByteArray {
        val m = macPattern.matchEntire(mac) ?: throw IllegalArgumentException("bad MAC: $mac")
        val hw = ByteArray(6) { m.groupValues[it + 1].toInt(16).toByte() }
        val out = ByteArray(102)
        for (i in 0 until 6) out[i] = 0xFF.toByte()
        for (i in 0 until 16) hw.copyInto(out, 6 + i * 6)
        return out
    }

    fun broadcastAddress(ip: String, prefixLength: Int): String {
        require(prefixLength in 0..32) { "bad prefix $prefixLength" }
        val parts = ip.split(".").map { it.toInt() }
        require(parts.size == 4) { "bad IPv4 $ip" }
        val addr = parts.fold(0L) { acc, p -> (acc shl 8) or p.toLong() }
        val hostMask = if (prefixLength == 0) 0xFFFFFFFFL else (1L shl (32 - prefixLength)) - 1
        val bcast = addr or hostMask
        return (3 downTo 0).joinToString(".") { ((bcast shr (it * 8)) and 0xFF).toString() }
    }

    fun targets(savedHost: String, subnetBroadcast: String?): List<String> =
        listOfNotNull("255.255.255.255", subnetBroadcast, savedHost).distinct()
}
