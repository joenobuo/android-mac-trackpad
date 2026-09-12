package dev.eikichi.mactrackpad.text

import dev.eikichi.mactrackpad.protocol.Message
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class KeyPanelStateTest {
    @Test
    fun pressWithoutModifiers() {
        val s = KeyPanelState()
        assertEquals(Message.Key("enter", emptyList()), s.press("enter"))
    }

    @Test
    fun stickyModifiersApplyOnceThenClear() {
        val s = KeyPanelState()
        s.toggle(Modifier.CMD)
        s.toggle(Modifier.SHIFT)
        assertEquals(setOf(Modifier.CMD, Modifier.SHIFT), s.active)
        assertEquals(Message.Key("z", listOf("cmd", "shift")), s.press("z"))
        assertTrue(s.active.isEmpty())
        assertEquals(Message.Key("z", emptyList()), s.press("z"))
    }

    @Test
    fun toggleTwiceTurnsOff() {
        val s = KeyPanelState()
        s.toggle(Modifier.CTRL); s.toggle(Modifier.CTRL)
        assertTrue(s.active.isEmpty())
    }

    @Test
    fun textWithoutModifiersIsTxt() {
        val s = KeyPanelState()
        assertEquals(Message.Txt("こんにちは"), s.text("こんにちは"))
    }

    @Test
    fun singleCharTextWithModifierBecomesKey() {
        val s = KeyPanelState()
        s.toggle(Modifier.CMD)
        assertEquals(Message.Key("c", listOf("cmd")), s.text("c"))
        assertTrue(s.active.isEmpty())
    }

    @Test
    fun multiCharTextWithModifierDropsModifier() {
        val s = KeyPanelState()
        s.toggle(Modifier.OPT)
        assertEquals(Message.Txt("ab"), s.text("ab"))
        assertTrue(s.active.isEmpty())
    }

    @Test
    fun backspaceRepeatsWithoutTouchingModifiers() {
        val s = KeyPanelState()
        s.toggle(Modifier.CMD)
        assertEquals(List(3) { Message.Key("backspace", emptyList()) }, s.backspace(3))
        assertEquals(setOf(Modifier.CMD), s.active)
    }
}
