package dev.drishti.core.input

import dev.drishti.core.protocol.ControlMessage
import dev.drishti.core.protocol.ControlTypes
import dev.drishti.core.protocol.MouseButtons
import java.util.Locale

/**
 * Builders for controller-to-host input control messages. Builders clamp coordinates and wheel
 * deltas to the ranges the Windows host expects and reject invalid keys/buttons early so the UI
 * cannot emit malformed input.
 */
object InputControls {
    const val MAX_TEXT_CHARS: Int = VirtualKeys.MAX_TEXT_CHARS

    /** Builds `mouse_move {nx, ny}` with normalized display coordinates clamped to 0..1. */
    fun mouseMove(nx: Double, ny: Double): ControlMessage = ControlMessage(
        type = ControlTypes.MOUSE_MOVE,
        nx = clampCoordinate(nx),
        ny = clampCoordinate(ny),
    )

    /**
     * Builds `mouse_button {button, down, nx?, ny?}`. When [nx] and [ny] are both finite they
     * are clamped to 0..1; otherwise the button event uses the host's current cursor position.
     */
    fun mouseButton(
        button: String,
        down: Boolean,
        nx: Double? = null,
        ny: Double? = null,
    ): ControlMessage {
        val normalizedButton = when (button.trim().lowercase(Locale.US)) {
            MouseButtons.LEFT -> MouseButtons.LEFT
            MouseButtons.RIGHT -> MouseButtons.RIGHT
            MouseButtons.MIDDLE -> MouseButtons.MIDDLE
            else -> throw IllegalArgumentException("Unsupported mouse button: $button")
        }
        val hasPoint = nx != null && ny != null && nx.isFinite() && ny.isFinite()
        return ControlMessage(
            type = ControlTypes.MOUSE_BUTTON,
            button = normalizedButton,
            down = down,
            nx = if (hasPoint) clampCoordinate(nx!!) else null,
            ny = if (hasPoint) clampCoordinate(ny!!) else null,
        )
    }

    /** Builds `mouse_wheel {delta}` and clamps it to the host's +/-1200 range. */
    fun mouseWheel(delta: Int): ControlMessage = ControlMessage(
        type = ControlTypes.MOUSE_WHEEL,
        delta = delta.coerceIn(-VirtualKeys.MAX_WHEEL_DELTA, VirtualKeys.MAX_WHEEL_DELTA),
    )

    /** Builds `key {vk, down, extended}` for a raw Windows virtual-key code (1..255). */
    fun key(virtualKey: Int, down: Boolean, extended: Boolean = false): ControlMessage {
        require(virtualKey in 0x01..0xFF) { "Virtual key must be in 1..255." }
        return ControlMessage(
            type = ControlTypes.KEY,
            vk = virtualKey,
            down = down,
            extended = extended,
        )
    }

    /** Builds `key {vk, down, extended}` from the portable [RemoteKey] map. */
    fun key(key: RemoteKey, down: Boolean): ControlMessage = ControlMessage(
        type = ControlTypes.KEY,
        vk = key.virtualKey,
        down = down,
        extended = key.extended,
    )

    /**
     * Builds `text {text}`. Returns null for empty input or text longer than the host's 4096
     * character limit; use [textChunks] to split longer input safely.
     */
    fun text(text: String): ControlMessage? {
        if (text.isEmpty() || text.length > MAX_TEXT_CHARS) {
            return null
        }
        return ControlMessage(type = ControlTypes.TEXT, text = text)
    }

    /**
     * Splits [text] into host-sized `text` messages. Chunks never end between the two halves of
     * a surrogate pair (for example an emoji), so keyboard/IME text arrives intact.
     */
    fun textChunks(text: String, maxChars: Int = MAX_TEXT_CHARS): List<ControlMessage> {
        require(maxChars in 1..MAX_TEXT_CHARS) { "maxChars must be in 1..$MAX_TEXT_CHARS." }
        if (text.isEmpty()) {
            return emptyList()
        }
        val chunks = mutableListOf<ControlMessage>()
        var start = 0
        while (start < text.length) {
            var end = minOf(start + maxChars, text.length)
            if (
                end < text.length &&
                end - start > 1 &&
                text[end - 1].isHighSurrogate() &&
                text[end].isLowSurrogate()
            ) {
                end -= 1
            }
            chunks += ControlMessage(type = ControlTypes.TEXT, text = text.substring(start, end))
            start = end
        }
        return chunks
    }

    private fun clampCoordinate(value: Double): Double =
        if (value.isFinite()) value.coerceIn(0.0, 1.0) else 0.0
}
