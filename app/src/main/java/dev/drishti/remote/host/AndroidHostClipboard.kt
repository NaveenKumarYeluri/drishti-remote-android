package dev.drishti.remote.host

import android.content.ClipboardManager
import android.content.Context
import android.os.Handler
import android.os.Looper
import dev.drishti.core.session.HostClipboardSink
import dev.drishti.remote.ui.input.AndroidClipboard

/**
 * Android clipboard bridge for the host session. Text and PNG image reads use the existing safe
 * readers (Android 10+ only allows clipboard reads while the app is in the foreground; a
 * background read simply returns null). Image reads are cached by clip timestamp/URI so the
 * 700 ms host clipboard poller does not decode/re-encode the same image repeatedly. Writes are
 * posted to the main looper for OEM compatibility.
 */
class AndroidHostClipboard(context: Context) : HostClipboardSink {
    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private val clipboardManager =
        appContext.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager

    private var cachedClipStamp: Long? = null
    private var cachedClipUri: String? = null
    private var cachedImagePng: ByteArray? = null

    override fun readText(): String? = AndroidClipboard.read(appContext)

    override fun writeText(text: String) {
        runOnMain { AndroidClipboard.write(appContext, text) }
    }

    override fun readImagePng(): ByteArray? {
        val clip = try {
            clipboardManager?.primaryClip
        } catch (_: Exception) {
            null
        } ?: return null
        val stamp = clip.description.timestamp
        val uri = if (clip.itemCount > 0) clip.getItemAt(0).uri?.toString() else null
        if (cachedClipStamp == stamp && cachedClipUri == uri) {
            return cachedImagePng
        }
        val png = AndroidClipboard.readImagePng(appContext)
        cachedClipStamp = stamp
        cachedClipUri = uri
        cachedImagePng = png
        return png
    }

    override fun writeImagePng(png: ByteArray) {
        runOnMain { AndroidClipboard.writeImagePng(appContext, png) }
    }

    private fun runOnMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            block()
        } else {
            mainHandler.post(block)
        }
    }
}
