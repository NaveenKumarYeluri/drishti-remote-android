package dev.drishti.remote.ui

import dev.drishti.core.protocol.ChatRules
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatTranscriptRulesTests {
    @Test
    fun appendsOutgoingIncomingAndTracksUnread() {
        var state = ChatTranscriptState()
        state = ChatTranscriptRules.appendOutgoing(state, "hi", 1_000L, newId = 1L)
        assertEquals(1, state.lines.size)
        assertFalse(state.lines[0].fromHost)
        assertEquals(0, state.unread)

        state = ChatTranscriptRules.appendIncoming(state, "hello", 2_000L, newId = 2L, markRead = false)
        assertEquals(2, state.lines.size)
        assertTrue(state.lines[1].fromHost)
        assertEquals(1, state.unread)

        state = ChatTranscriptRules.appendIncoming(state, "again", 3_000L, newId = 3L, markRead = false)
        assertEquals(2, state.unread)

        state = ChatTranscriptRules.markRead(state)
        assertEquals(0, state.unread)

        state = ChatTranscriptRules.appendIncoming(state, "seen", 4_000L, newId = 4L, markRead = true)
        assertEquals(0, state.unread)
        assertEquals(4, state.lines.size)
    }

    @Test
    fun capsTranscriptAtHistoryLimit() {
        var state = ChatTranscriptState()
        repeat(ChatRules.MAX_HISTORY_ENTRIES + 5) { index ->
            state = ChatTranscriptRules.appendIncoming(
                state,
                "line $index",
                timestampMs = index.toLong(),
                newId = index.toLong(),
                markRead = false,
            )
        }
        assertEquals(ChatRules.MAX_HISTORY_ENTRIES, state.lines.size)
        assertEquals("line 5", state.lines.first().text)
        assertEquals("line 204", state.lines.last().text)
    }
}
