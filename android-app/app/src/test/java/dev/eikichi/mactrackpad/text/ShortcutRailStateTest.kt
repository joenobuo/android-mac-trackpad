package dev.eikichi.mactrackpad.text

import dev.eikichi.mactrackpad.protocol.Message
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ShortcutRailStateTest {
    @Test
    fun tapSendsKeyWithStickyThenClearsSticky() {
        val s = ShortcutRailState()
        assertTrue(s.tapModifier(Modifier.CMD).isEmpty())
        assertEquals(setOf(Modifier.CMD), s.sticky)
        assertEquals(listOf(Message.Key("tab", listOf("cmd"))), s.tap("tab"))
        assertTrue(s.sticky.isEmpty())
        assertEquals(listOf(Message.Key("tab", emptyList())), s.tap("tab"))
    }

    @Test
    fun tapModifierTogglesSticky() {
        val s = ShortcutRailState()
        s.tapModifier(Modifier.SHIFT); s.tapModifier(Modifier.SHIFT)
        assertTrue(s.sticky.isEmpty())
    }

    @Test
    fun longPressHoldsAndReleases() {
        val s = ShortcutRailState()
        assertEquals(listOf(Message.Mod("cmd", "d")), s.longPressModifier(Modifier.CMD))
        assertEquals(setOf(Modifier.CMD), s.held)
        // Held modifiers are physically down on the Mac, so they are NOT repeated in key.mod.
        assertEquals(listOf(Message.Key("tab", emptyList())), s.tap("tab"))
        assertEquals(listOf(Message.Mod("cmd", "u")), s.longPressModifier(Modifier.CMD))
        assertTrue(s.held.isEmpty())
    }

    @Test
    fun holdingClearsStickyForSameModifierAndIgnoresTapWhileHeld() {
        val s = ShortcutRailState()
        s.tapModifier(Modifier.CMD)
        s.longPressModifier(Modifier.CMD)
        assertTrue(s.sticky.isEmpty())
        assertTrue(s.tapModifier(Modifier.CMD).isEmpty())
        assertTrue(s.sticky.isEmpty())
        assertEquals(setOf(Modifier.CMD), s.held)
    }

    @Test
    fun stickyAndHeldCombine() {
        val s = ShortcutRailState()
        s.longPressModifier(Modifier.CMD)
        s.tapModifier(Modifier.SHIFT)
        assertEquals(listOf(Message.Key("tab", listOf("shift"))), s.tap("tab"))
    }

    @Test
    fun releaseAllEmitsUpForEachHeldInDeclarationOrderAndIsIdempotent() {
        val s = ShortcutRailState()
        s.longPressModifier(Modifier.SHIFT)
        s.longPressModifier(Modifier.CMD)
        assertEquals(listOf(Message.Mod("cmd", "u"), Message.Mod("shift", "u")), s.releaseAll())
        assertTrue(s.held.isEmpty())
        assertTrue(s.releaseAll().isEmpty())
    }
}
