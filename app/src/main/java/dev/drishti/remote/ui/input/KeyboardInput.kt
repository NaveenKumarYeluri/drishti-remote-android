package dev.drishti.remote.ui.input

import dev.drishti.core.input.InputControls
import dev.drishti.core.input.RemoteKey
import dev.drishti.core.protocol.ControlMessage

/** Difference between the previous and the new IME text field contents. */
data class TextEdit(val backspaces: Int, val inserted: String)

/**
 * Turns IME text field edits into host input messages: removed characters become Backspace key
 * messages and inserted text travels through the `text` control (chunked and with Enter for line
 * breaks) so non-Latin scripts and emoji reach the host intact.
 */
object KeyboardInput {
    fun diff(old: String, new: String): TextEdit {
        var prefix = 0
        val limit = minOf(old.length, new.length)
        while (prefix < limit && old[prefix] == new[prefix]) {
            prefix += 1
        }
        return TextEdit(
            backspaces = old.length - prefix,
            inserted = new.substring(prefix),
        )
    }

    fun textMessages(
        inserted: String,
        maxChars: Int = InputControls.MAX_TEXT_CHARS,
    ): List<ControlMessage> {
        if (inserted.isEmpty()) {
            return emptyList()
        }
        val normalized = inserted.replace("\r\n", "\n").replace('\r', '\n')
        val parts = normalized.split('\n')
        val messages = mutableListOf<ControlMessage>()
        parts.forEachIndexed { index, part ->
            if (part.isNotEmpty()) {
                messages += InputControls.textChunks(part, maxChars)
            }
            if (index < parts.lastIndex) {
                messages += InputControls.key(RemoteKey.Enter, down = true)
                messages += InputControls.key(RemoteKey.Enter, down = false)
            }
        }
        return messages
    }

    fun deltaMessages(
        old: String,
        new: String,
        maxChars: Int = InputControls.MAX_TEXT_CHARS,
    ): List<ControlMessage> {
        if (old == new) {
            return emptyList()
        }
        val edit = diff(old, new)
        val messages = mutableListOf<ControlMessage>()
        repeat(edit.backspaces) {
            messages += InputControls.key(RemoteKey.Backspace, down = true)
            messages += InputControls.key(RemoteKey.Backspace, down = false)
        }
        messages += textMessages(edit.inserted, maxChars)
        return messages
    }
}
