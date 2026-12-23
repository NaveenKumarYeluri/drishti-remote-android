package dev.drishti.remote.ui.input

import org.junit.Assert.assertEquals
import org.junit.Test

class ClipboardTextTests {
    @Test
    fun previewCollapsesWhitespaceAndTruncates(): Unit {
        assertEquals("", ClipboardText.preview(""))
        assertEquals("", ClipboardText.preview("  \n\t "))
        assertEquals("hello world", ClipboardText.preview("hello\n\tworld"))
        assertEquals("abcdef\u2026", ClipboardText.preview("abcdefghij", maxChars = 7))
        assertEquals("ab", ClipboardText.preview("ab", maxChars = 2))
        assertEquals("a\u2026", ClipboardText.preview("abc", maxChars = 1))
    }
}
