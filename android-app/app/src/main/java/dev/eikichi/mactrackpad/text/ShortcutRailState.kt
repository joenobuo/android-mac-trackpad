package dev.eikichi.mactrackpad.text

import dev.eikichi.mactrackpad.protocol.Message
import java.util.EnumSet

/**
 * Pure state for the shortcut rail: `sticky` modifiers ride on the next key only (like
 * [KeyPanelState]); `held` modifiers are physically down on the Mac via `mod` messages until
 * long-pressed again or [releaseAll]. The UI mirrors both sets for button colors.
 */
class ShortcutRailState {
    private val stickySet: EnumSet<Modifier> = EnumSet.noneOf(Modifier::class.java)
    private val heldSet: EnumSet<Modifier> = EnumSet.noneOf(Modifier::class.java)

    val sticky: Set<Modifier> get() = stickySet.toSet()
    val held: Set<Modifier> get() = heldSet.toSet()

    /** Press [key] once with the sticky modifiers, then clear them. Held ones are merged by the Mac. */
    fun tap(key: String): List<Message> {
        val mods = stickySet.map { it.wire }
        stickySet.clear()
        return listOf(Message.Key(key, mods))
    }

    /** Toggle a sticky modifier. Ignored while that modifier is held. */
    fun tapModifier(m: Modifier): List<Message> {
        if (m in heldSet) return emptyList()
        if (!stickySet.remove(m)) stickySet.add(m)
        return emptyList()
    }

    /** Toggle hold. Entering hold also drops the sticky flag for the same modifier. */
    fun longPressModifier(m: Modifier): List<Message> {
        return if (heldSet.remove(m)) {
            listOf(Message.Mod(m.wire, "u"))
        } else {
            heldSet.add(m)
            stickySet.remove(m)
            listOf(Message.Mod(m.wire, "d"))
        }
    }

    /** Release every held modifier (rail closed by a safety hook, focus lost, disconnected). */
    fun releaseAll(): List<Message> {
        val out = heldSet.map { Message.Mod(it.wire, "u") }   // EnumSet iterates in declaration order
        heldSet.clear()
        return out
    }
}
