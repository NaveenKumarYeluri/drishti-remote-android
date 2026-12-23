package dev.drishti.remote.ui.input

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context

/** Thin wrapper around the Android clipboard with safe fallbacks for empty or locked clips. */
object AndroidClipboard {
    fun read(context: Context): String? {
        val manager = clipboardManager(context) ?: return null
        return try {
            val clip = manager.primaryClip ?: return null
            if (clip.itemCount == 0) {
                return null
            }
            val text = clip.getItemAt(0).coerceToText(context)?.toString() ?: return null
            if (text.isEmpty()) null else text.take(ClipboardText.MAX_CHARS)
        } catch (_: Exception) {
            null
        }
    }

    fun write(context: Context, text: String) {
        val manager = clipboardManager(context) ?: return
        try {
            manager.setPrimaryClip(
                ClipData.newPlainText("Drishti Remote", text.take(ClipboardText.MAX_CHARS)),
            )
        } catch (_: Exception) {
            // Some OEMs restrict clipboard writes while the app is not in the foreground.
        }
    }

    private fun clipboardManager(context: Context): ClipboardManager? =
        context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
}
