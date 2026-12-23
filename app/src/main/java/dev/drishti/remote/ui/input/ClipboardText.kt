package dev.drishti.remote.ui.input

/** Formatting helpers for clipboard text shown in the viewer. */
object ClipboardText {
    const val MAX_CHARS: Int = 1024 * 1024

    /** Collapses whitespace/newlines into a single-line excerpt for compact UI labels. */
    fun preview(text: String, maxChars: Int = 64): String {
        val limit = maxChars.coerceAtLeast(2)
        val collapsed = text.replace(WHITESPACE, " ").trim()
        if (collapsed.isEmpty()) {
            return ""
        }
        return if (collapsed.length <= limit) collapsed else collapsed.take(limit - 1) + "\u2026"
    }

    private val WHITESPACE = Regex("\\s+")
}
