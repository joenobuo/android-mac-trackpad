package dev.eikichi.mactrackpad.text

import dev.eikichi.mactrackpad.protocol.Message
import java.util.EnumSet

enum class Modifier(val wire: String) { CMD("cmd"), CTRL("ctrl"), OPT("opt"), SHIFT("shift") }

/** Sticky modifier state for the special-key toolbar. Pure; the UI mirrors [active] for button highlight. */
class KeyPanelState {
    private val set: EnumSet<Modifier> = EnumSet.noneOf(Modifier::class.java)
    val active: Set<Modifier> get() = set.toSet()

    fun toggle(m: Modifier) { if (!set.remove(m)) set.add(m) }

    private fun takeMods(): List<String> {
        val mods = set.map { it.wire }   // EnumSet iterates in declaration order
        set.clear()
        return mods
    }

    fun press(k: String): Message.Key = Message.Key(k, takeMods())

    fun text(s: String): Message {
        val mods = takeMods()
        return if (mods.isNotEmpty() && s.codePointCount(0, s.length) == 1) Message.Key(s, mods) else Message.Txt(s)
    }

    fun backspace(count: Int): List<Message.Key> = List(count) { Message.Key("backspace", emptyList()) }
}
