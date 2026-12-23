package dev.drishti.remote.ui.input

import dev.drishti.core.input.RemoteKey
import dev.drishti.core.protocol.ControlTypes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class KeyboardInputTests {
    @Test
    fun diffFindsCommonPrefixRemovedSuffixAndInsertion(): Unit {
        assertEquals(TextEdit(0, "abc"), KeyboardInput.diff("", "abc"))
        assertEquals(TextEdit(0, "d"), KeyboardInput.diff("abc", "abcd"))
        assertEquals(TextEdit(2, ""), KeyboardInput.diff("abcd", "ab"))
        assertEquals(TextEdit(1, "Xc"), KeyboardInput.diff("abc", "abXc"))
        assertEquals(TextEdit(0, ""), KeyboardInput.diff("same", "same"))
    }

    @Test
    fun deltaMessagesSendBackspacesThenInsertedText(): Unit {
        assertTrue(KeyboardInput.deltaMessages("abc", "abc").isEmpty())

        val backspace = KeyboardInput.deltaMessages("abcd", "ab")
        assertEquals(4, backspace.size)
        assertEquals(ControlTypes.KEY, backspace[0].type)
        assertEquals(RemoteKey.Backspace.virtualKey, backspace[0].vk)
        assertEquals(true, backspace[0].down)
        assertEquals(false, backspace[1].down)
        assertEquals(true, backspace[2].down)
        assertEquals(false, backspace[3].down)

        val inserted = KeyboardInput.deltaMessages("ab", "ab\u4E16\u754C")
        assertEquals(1, inserted.size)
        assertEquals(ControlTypes.TEXT, inserted[0].type)
        assertEquals("\u4E16\u754C", inserted[0].text)
    }

    @Test
    fun lineBreaksBecomeEnterKeyMessages(): Unit {
        val messages = KeyboardInput.textMessages("one\ntwo\r\nthree")
        assertEquals(7, messages.size)
        assertEquals(ControlTypes.TEXT, messages[0].type)
        assertEquals("one", messages[0].text)
        assertEquals(ControlTypes.KEY, messages[1].type)
        assertEquals(RemoteKey.Enter.virtualKey, messages[1].vk)
        assertEquals(true, messages[1].down)
        assertEquals(false, messages[2].down)
        assertEquals("two", messages[3].text)
        assertEquals(RemoteKey.Enter.virtualKey, messages[4].vk)
        assertEquals("three", messages[6].text)
    }

    @Test
    fun longInsertedTextIsChunkedUnderHostLimit(): Unit {
        val messages = KeyboardInput.textMessages("abcdefghij", maxChars = 4)
        assertEquals(listOf("abcd", "efgh", "ij"), messages.map { it.text })
        assertTrue(messages.all { it.type == ControlTypes.TEXT })
    }
}
