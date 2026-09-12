package dev.eikichi.mactrackpad.text

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CommitTrackerTest {
    @Test
    fun composingTextIsNotSent() {
        val t = CommitTracker()
        val r = t.onChange("こんにちは", compositionStart = 0)
        assertEquals(emptyList<TextEvent>(), r.events)
        assertFalse(r.clearField)
    }

    @Test
    fun commitSendsTextAndAsksToClear() {
        val t = CommitTracker()
        t.onChange("こんにちは", compositionStart = 0)
        val r = t.onChange("こんにちは", compositionStart = null)
        assertEquals(listOf(TextEvent.Text("こんにちは")), r.events)
        assertTrue(r.clearField)
    }

    @Test
    fun commitFollowedByNewCompositionSendsOnlyStablePart() {
        val t = CommitTracker()
        t.onChange("こんにちは", compositionStart = 0)
        // IME committed "こんにちは" and immediately started composing "せ" in the same value
        val r = t.onChange("こんにちはせ", compositionStart = 5)
        assertEquals(listOf(TextEvent.Text("こんにちは")), r.events)
        assertFalse(r.clearField)
        // committing the rest sends only the new part
        val r2 = t.onChange("こんにちは世界", compositionStart = null)
        assertEquals(listOf(TextEvent.Text("世界")), r2.events)
        assertTrue(r2.clearField)
    }

    @Test
    fun resetForgetsSentLength() {
        val t = CommitTracker()
        t.onChange("ab", compositionStart = null)
        t.reset()
        val r = t.onChange("cd", compositionStart = null)
        assertEquals(listOf(TextEvent.Text("cd")), r.events)
    }

    @Test
    fun deletingSentTextEmitsBackspaces() {
        val t = CommitTracker()
        t.onChange("abc", compositionStart = 3)   // "abc" stable? no: composition covers nothing before 3
        // stable = "abc" (composition starts at 3, so everything before is committed)
        val r = t.onChange("a", compositionStart = null)
        assertEquals(listOf(TextEvent.Backspace(2)), r.events)
        assertTrue(r.clearField)
    }

    @Test
    fun backspaceCountsCodePoints() {
        val t = CommitTracker()
        t.onChange("a😀", compositionStart = null)   // sends "a😀"
        val r = t.onChange("", compositionStart = null)
        assertEquals(listOf(TextEvent.Backspace(2)), r.events)
        assertFalse(r.clearField)
    }

    @Test
    fun replacedPrefixIsCorrectedWithBackspaceThenText() {
        val t = CommitTracker()
        t.onChange("abc", compositionStart = null)
        val r = t.onChange("abX", compositionStart = null)
        assertEquals(listOf(TextEvent.Backspace(1), TextEvent.Text("X")), r.events)
    }

    @Test
    fun noChangeEmitsNothing() {
        val t = CommitTracker()
        t.onChange("abc", compositionStart = null)
        val r = t.onChange("abc", compositionStart = null)
        assertEquals(emptyList<TextEvent>(), r.events)
    }
}
