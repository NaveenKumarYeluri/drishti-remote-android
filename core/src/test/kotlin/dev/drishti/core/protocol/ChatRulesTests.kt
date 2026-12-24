package dev.drishti.core.protocol

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ChatRulesTests {
    @Test
    fun normalizesLineEndingsAndStripsControlCharacters() {
        val result = ChatRules.normalize("  Hello\r\nworld\rnext\u0007\tline  ")
        assertTrue(result.isValid)
        assertNull(result.error)
        assertEquals("Hello\nworld\nnext\tline", result.message)

        val unchanged = ChatRules.normalize("no changes")
        assertTrue(unchanged.isValid)
        assertEquals("no changes", unchanged.message)
    }

    @Test
    fun rejectsBlankWhitespaceAndControlOnlyMessages() {
        listOf(null, "", "   \r\n\t ", "\u0000\u0001\u0007\u001B").forEach { raw ->
            val result = ChatRules.normalize(raw)
            assertFalse(result.isValid)
            assertEquals("", result.message)
            assertEquals("Enter a message to send.", result.error)
        }
    }

    @Test
    fun enforcesMaximumLengthAfterNormalization() {
        val atLimit = "a".repeat(ChatRules.MAX_MESSAGE_CHARS)
        val accepted = ChatRules.normalize(atLimit)
        assertTrue(accepted.isValid)
        assertEquals(atLimit, accepted.message)

        val tooLong = "a".repeat(ChatRules.MAX_MESSAGE_CHARS + 1)
        val rejected = ChatRules.normalize(tooLong)
        assertFalse(rejected.isValid)
        assertEquals("", rejected.message)
        assertTrue(rejected.error.orEmpty().contains(ChatRules.MAX_MESSAGE_CHARS.toString()))

        val padded = ChatRules.normalize("  $atLimit  ")
        assertTrue(padded.isValid)
        assertEquals(atLimit, padded.message)
    }

    @Test
    fun controlMessageRoundTripsChatTextAndLegacyPayload() {
        val serialized = ControlMessageCodec.serialize(
            ControlMessage(
                type = ControlTypes.CHAT,
                chatText = "line 1\nline 2\t\"quoted\"",
                timestampMs = 1234,
            ),
        )
        assertTrue(serialized.contains("\"type\":\"chat\""))
        assertTrue(serialized.contains("\"chatText\""))
        val decoded = ControlMessageCodec.deserialize(serialized)
        assertEquals(ControlTypes.CHAT, decoded?.type)
        assertEquals("line 1\nline 2\t\"quoted\"", decoded?.chatText)
        assertEquals(1234L, decoded?.timestampMs)

        val legacy = ControlMessageCodec.deserialize("""{"type":"chat","id":7}""")
        assertEquals(ControlTypes.CHAT, legacy?.type)
        assertNull(legacy?.chatText)
        assertFalse(ChatRules.normalize(legacy?.chatText).isValid)
    }
}
