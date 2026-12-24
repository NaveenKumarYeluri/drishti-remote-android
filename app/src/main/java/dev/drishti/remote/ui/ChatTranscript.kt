package dev.drishti.remote.ui

import dev.drishti.core.protocol.ChatRules

/** One line in the in-memory session chat transcript. Never persisted. */
data class ChatLine(
    val id: Long,
    val fromHost: Boolean,
    val text: String,
    val timestampMs: Long,
)

/** Ephemeral chat transcript state for one session; cleared when the session ends. */
data class ChatTranscriptState(
    val lines: List<ChatLine> = emptyList(),
    val unread: Int = 0,
)

/** Pure transcript rules mirroring the Windows controller's chat panel. */
object ChatTranscriptRules {
    fun appendOutgoing(
        state: ChatTranscriptState,
        text: String,
        timestampMs: Long,
        newId: Long,
    ): ChatTranscriptState = state.copy(
        lines = state.lines.appendTrimmed(ChatLine(newId, fromHost = false, text = text, timestampMs = timestampMs)),
    )

    fun appendIncoming(
        state: ChatTranscriptState,
        text: String,
        timestampMs: Long,
        newId: Long,
        markRead: Boolean,
    ): ChatTranscriptState {
        val lines = state.lines.appendTrimmed(ChatLine(newId, fromHost = true, text = text, timestampMs = timestampMs))
        return state.copy(
            lines = lines,
            unread = if (markRead) 0 else (state.unread + 1).coerceAtMost(ChatRules.MAX_HISTORY_ENTRIES),
        )
    }

    fun markRead(state: ChatTranscriptState): ChatTranscriptState =
        if (state.unread == 0) state else state.copy(unread = 0)

    private fun List<ChatLine>.appendTrimmed(line: ChatLine): List<ChatLine> {
        val combined = this + line
        return if (combined.size > ChatRules.MAX_HISTORY_ENTRIES) {
            combined.takeLast(ChatRules.MAX_HISTORY_ENTRIES)
        } else {
            combined
        }
    }
}
