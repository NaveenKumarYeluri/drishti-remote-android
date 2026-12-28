package dev.drishti.remote.host

import dev.drishti.core.protocol.ChatRules
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HostRuntimeChatTests {
    @Test
    fun appendOpenCloseAndClearChatThreads() {
        HostRuntime.markStarting("123456789", "Test phone", 47821, "")
        try {
            HostRuntime.appendChatMessage("s1", "Controller", fromController = true, text = "hello")
            var state = HostRuntime.state.value
            var thread = state.chatThreads["s1"]
            assertNotNull(thread)
            assertEquals(1, thread!!.lines.size)
            assertTrue(thread.lines[0].fromController)
            assertEquals(1, thread.unread)
            assertEquals(1, state.unreadChatCount)
            assertEquals("New chat message from Controller", state.chatNotice)

            HostRuntime.appendChatMessage("s1", "Controller", fromController = false, text = "reply")
            state = HostRuntime.state.value
            thread = state.chatThreads["s1"]
            assertEquals(2, thread!!.lines.size)
            assertFalse(thread.lines[1].fromController)
            assertEquals(1, thread.unread)

            HostRuntime.openChat("s1", "Controller")
            state = HostRuntime.state.value
            assertEquals(0, state.chatThreads.getValue("s1").unread)
            assertNull(state.chatNotice)

            HostRuntime.appendChatMessage("s1", "Controller", fromController = true, text = "while open")
            assertEquals(0, HostRuntime.state.value.chatThreads.getValue("s1").unread)

            HostRuntime.closeChat("s1")
            HostRuntime.appendChatMessage("s1", "Controller", fromController = true, text = "after close")
            assertEquals(1, HostRuntime.state.value.chatThreads.getValue("s1").unread)

            HostRuntime.setChatError("s1", "Message not sent.")
            assertEquals("Message not sent.", HostRuntime.state.value.chatThreads.getValue("s1").error)
            HostRuntime.clearChatError("s1")
            assertNull(HostRuntime.state.value.chatThreads.getValue("s1").error)

            HostRuntime.removeChatThread("s1")
            assertNull(HostRuntime.state.value.chatThreads["s1"])
        } finally {
            HostRuntime.resetStopped("123456789", "Test phone")
        }
    }

    @Test
    fun chatTranscriptCapsAtHistoryLimit() {
        HostRuntime.markStarting("123456789", "Test phone", 47821, "")
        try {
            repeat(ChatRules.MAX_HISTORY_ENTRIES + 5) { index ->
                HostRuntime.appendChatMessage("s2", "Controller", fromController = true, text = "line $index")
            }
            val thread = HostRuntime.state.value.chatThreads["s2"]
            assertNotNull(thread)
            assertEquals(ChatRules.MAX_HISTORY_ENTRIES, thread!!.lines.size)
            assertEquals("line 5", thread.lines.first().text)
            assertEquals("line 204", thread.lines.last().text)
        } finally {
            HostRuntime.resetStopped("123456789", "Test phone")
        }
    }
}
