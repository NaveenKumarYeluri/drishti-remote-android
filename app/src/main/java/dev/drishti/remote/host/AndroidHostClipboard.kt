package dev.drishti.remote.host

import android.content.Context
import android.os.Handler
import android.os.Looper
import dev.drishti.core.session.HostClipboardSink
import dev.drishti.remote.ui.input.AndroidClipboard

/**
 * Android clipboard bridge for the host session. Reads use the existing safe text reader
 * (Android 10+ only allows clipboard reads while the app is in the foreground; a background
 * read simply returns null). Writes are posted to the main looper for OEM compatibility.
 */
class AndroidHostClipboard(context: Context) : HostClipboardSink {
    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())

    override fun readText(): String? = AndroidClipboard.read(appContext)

    override fun writeText(text: String) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            AndroidClipboard.write(appContext, text)
        } else {
            mainHandler.post { AndroidClipboard.write(appContext, text) }
        }
    }
}
