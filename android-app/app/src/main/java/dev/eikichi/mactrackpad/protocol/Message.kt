package dev.eikichi.mactrackpad.protocol

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
sealed class Message {
    @Serializable @SerialName("hello")
    data class Hello(val v: Int = 1, val deviceId: String, val name: String, val token: String? = null, val probe: Boolean? = null) : Message()

    @Serializable @SerialName("pairPin") data object PairPin : Message()

    @Serializable @SerialName("pair") data class Pair(val pin: String) : Message()

    @Serializable @SerialName("paired")
    data class Paired(val token: String, val macAddr: String, val hostName: String,
        val udpSid: String? = null, val bleId: String? = null, val ordered: Boolean? = null, val packed: Boolean? = null) : Message()

    @Serializable @SerialName("ready") data class Ready(val hostName: String, val udpSid: String? = null, val bleId: String? = null, val ordered: Boolean? = null, val packed: Boolean? = null) : Message()

    @Serializable @SerialName("err") data class Err(val code: String, val msg: String) : Message()

    @Serializable @SerialName("mv") data class Mv(val dx: Float, val dy: Float) : Message()

    /** b: "l" | "r", s: "d" | "u" */
    /** Cumulative displacement within one button interval. Only WebSocket can carry a button. */
    @Serializable @SerialName("motion")
    data class Motion(
        val epoch: Long, val seq: Long, val x: Double, val y: Double,
        val b: String? = null, val s: String? = null, val n: Int? = null, val ms: Long? = null,
    ) : Message()

    @Serializable @SerialName("btn") data class Btn(val b: String, val s: String) : Message()

    @Serializable @SerialName("click") data class Click(val b: String, val n: Int = 1) : Message()

    @Serializable @SerialName("scr") data class Scr(val dx: Float, val dy: Float) : Message()

    @Serializable @SerialName("zoom") data class Zoom(val s: Float) : Message()

    @Serializable @SerialName("txt") data class Txt(val s: String) : Message()

    @Serializable @SerialName("key") data class Key(val k: String, val mod: List<String> = emptyList()) : Message()

    /** Hold (s="d") or release (s="u") a modifier: m is cmd | ctrl | opt | shift. */
    @Serializable @SerialName("mod") data class Mod(val m: String, val s: String) : Message()

    @Serializable @SerialName("wakeDisplay") data object WakeDisplay : Message()

    @Serializable @SerialName("ping") data object Ping : Message()

    @Serializable @SerialName("pong") data object Pong : Message()
}

object Wire {
    val json = Json {
        classDiscriminator = "t"
        ignoreUnknownKeys = true
        encodeDefaults = true
        explicitNulls = false
    }

    fun encode(m: Message): String = json.encodeToString(Message.serializer(), m)
    fun decode(s: String): Message = json.decodeFromString(Message.serializer(), s)
}
