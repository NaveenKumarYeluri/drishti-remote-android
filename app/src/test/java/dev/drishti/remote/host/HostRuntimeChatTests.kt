package dev.drishti.remote.host

import dev.drishti.core.protocol.ChatRules
import dev.drishti.core.session.HostFileOfferRequest
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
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
    fun removeChatThreadClearsOnlyItsChatNotice() {
        HostRuntime.markStarting("123456789", "Test phone", 47821, "")
        try {
            HostRuntime.appendChatMessage("s1", "Controller", fromController = true, text = "hello")
            assertEquals("New chat message from Controller", HostRuntime.state.value.chatNotice)

            HostRuntime.removeChatThread("s1")
            assertNull(HostRuntime.state.value.chatThreads["s1"])
            assertNull(HostRuntime.state.value.chatNotice)
            assertEquals(0, HostRuntime.state.value.unreadChatCount)

            HostRuntime.appendChatMessage("s2", "Controller", fromController = true, text = "two")
            HostRuntime.appendChatMessage("s3", "Controller", fromController = true, text = "three")
            HostRuntime.removeChatThread("s2")
            assertEquals("New chat message from Controller", HostRuntime.state.value.chatNotice)

            HostRuntime.removeChatThread("s3")
            assertNull(HostRuntime.state.value.chatNotice)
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

    @Test
    fun clearSessionFileStateRemovesOnlyEndedSessionUi() {
        HostRuntime.markStarting("123456789", "Test phone", 47821, "")
        HostRuntime.update {
            it.copy(
                isRunning = true,
                isStarting = false,
                activeFileSend = HostFileSendUi("s1", "Controller", "a.bin", 10L, 100L),
                activeFileReceive = HostFileReceiveUi("s2", "Controller", "b.bin", 5L, 50L),
                failedFileSend = HostFailedFileSendUi("s1", "Controller", "c.bin", "canceled"),
                fileSendNotice = "File sent: d.bin",
            )
        }
        try {
            HostRuntime.clearSessionFileState("s1", clearNotice = true)
            var state = HostRuntime.state.value
            assertNull(state.activeFileSend)
            assertNull(state.failedFileSend)
            assertNull(state.fileSendNotice)
            assertNotNull(state.activeFileReceive)
            assertEquals("s2", state.activeFileReceive?.sessionId)

            HostRuntime.clearSessionFileState("s2", clearNotice = false)
            state = HostRuntime.state.value
            assertNull(state.activeFileReceive)
        } finally {
            HostRuntime.resetStopped("123456789", "Test phone")
        }
    }

    @Test
    fun fileOfferPromptAutoAcceptAppliesOnlyToAcceptedSession() = runBlocking {
        HostRuntime.markStarting("123456789", "Test phone", 47821, "")
        HostRuntime.update { it.copy(isRunning = true, isStarting = false) }
        try {
            val request = HostFileOfferRequest(
                transferId = UUID.randomUUID(),
                fileName = "photo.jpg",
                fileSize = 1024L,
                expiresAtMs = System.currentTimeMillis() + 5_000L,
            )
            var accepted = false
            val askJob = launch(Dispatchers.Default) {
                accepted = HostRuntime.askFileOffer("session-1", "Controller", request, 5_000L)
            }
            var offer = HostRuntime.state.value.pendingFileOffer
            val deadline = System.currentTimeMillis() + 5_000L
            while (offer == null && System.currentTimeMillis() < deadline) {
                delay(10L)
                offer = HostRuntime.state.value.pendingFileOffer
            }
            assertNotNull(offer)
            assertFalse(HostRuntime.isFileOfferAutoAccepted("session-1"))

            HostRuntime.respondFileOffer(offer!!.id, accept = true, autoAcceptForSession = true)
            askJob.join()
            assertTrue(accepted)
            assertTrue(HostRuntime.isFileOfferAutoAccepted("session-1"))
            assertFalse(HostRuntime.isFileOfferAutoAccepted("session-2"))
        } finally {
            HostRuntime.resetStopped("123456789", "Test phone")
        }
        assertFalse(HostRuntime.isFileOfferAutoAccepted("session-1"))
    }
}
