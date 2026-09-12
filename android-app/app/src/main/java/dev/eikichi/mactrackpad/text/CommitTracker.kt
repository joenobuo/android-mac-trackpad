package dev.eikichi.mactrackpad.text

sealed interface TextEvent {
    data class Text(val s: String) : TextEvent
    data class Backspace(val count: Int) : TextEvent
}

data class CommitResult(val events: List<TextEvent>, val clearField: Boolean)

/**
 * Turns successive text-field values (text + IME composition start) into the events needed to
 * mirror the committed part of the field on the Mac. Pure; `String.length` is in UTF-16 units,
 * backspace counts are in code points (one Mac backspace removes one code point/emoji).
 */
class CommitTracker {
    private var sentText: String = ""

    fun onChange(text: String, compositionStart: Int?): CommitResult {
        val stable = if (compositionStart != null) text.substring(0, compositionStart.coerceIn(0, text.length)) else text
        val common = commonPrefixLength(sentText, stable)
        val events = mutableListOf<TextEvent>()
        if (common < sentText.length) {
            val removed = sentText.substring(common)
            events += TextEvent.Backspace(removed.codePointCount(0, removed.length))
        }
        if (common < stable.length) events += TextEvent.Text(stable.substring(common))
        sentText = stable
        return CommitResult(events, clearField = compositionStart == null && text.isNotEmpty())
    }

    fun reset() { sentText = "" }

    private fun commonPrefixLength(a: String, b: String): Int {
        val n = minOf(a.length, b.length)
        var i = 0
        while (i < n && a[i] == b[i]) i++
        // Don't split a surrogate pair.
        if (i in 1 until n && Character.isHighSurrogate(a[i - 1])) i--
        return i
    }
}
