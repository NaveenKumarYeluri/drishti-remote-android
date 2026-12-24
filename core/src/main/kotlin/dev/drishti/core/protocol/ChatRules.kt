package dev.drishti.core.protocol

/** Outcome of sending an encrypted in-session chat message. */
data class ChatSendResult(
    val success: Boolean,
    val errorMessage: String? = null,
) {
    companion object {
        fun ok(): ChatSendResult = ChatSendResult(success = true)

        fun fail(message: String): ChatSendResult =
            ChatSendResult(success = false, errorMessage = message)
    }
}

/** A chat message received from the remote peer over the encrypted session. */
data class ChatMessage(
    val text: String,
    val receivedAtMs: Long,
)

/** Validation and normalization rules shared by both chat peers. */
object ChatRules {
    /** Maximum characters accepted in one chat message. */
    const val MAX_MESSAGE_CHARS = 2000

    /** Maximum retained transcript entries per session. */
    const val MAX_HISTORY_ENTRIES = 200

    /**
     * Normalizes line endings, strips control characters other than tab/newline, trims outer
     * whitespace, and enforces [MAX_MESSAGE_CHARS].
     */
    fun normalize(raw: String?): ChatNormalizeResult {
        if (raw.isNullOrBlank()) {
            return ChatNormalizeResult.invalid("Enter a message to send.")
        }

        val normalized = raw.replace("\r\n", "\n").replace('\r', '\n')
        val builder = StringBuilder(normalized.length)
        for (ch in normalized) {
            if (ch == '\n' || ch == '\t' || !ch.isISOControl()) {
                builder.append(ch)
            }
        }

        val cleaned = builder.toString().trim()
        if (cleaned.isEmpty()) {
            return ChatNormalizeResult.invalid("Enter a message to send.")
        }
        if (cleaned.length > MAX_MESSAGE_CHARS) {
            return ChatNormalizeResult.invalid(
                "Chat messages are limited to $MAX_MESSAGE_CHARS characters.",
            )
        }
        return ChatNormalizeResult(cleaned, null)
    }
}

data class ChatNormalizeResult(
    val message: String,
    val error: String?,
) {
    val isValid: Boolean
        get() = error == null

    companion object {
        fun invalid(error: String): ChatNormalizeResult = ChatNormalizeResult("", error)
    }
}
