package dev.drishti.remote.host

import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import dev.drishti.core.session.HostClipboardFile
import dev.drishti.core.session.HostClipboardFileBatch
import dev.drishti.core.session.HostClipboardSink
import dev.drishti.remote.transfer.ContentUriFileSource
import dev.drishti.remote.ui.input.AndroidClipboard
import java.lang.ref.SoftReference

/**
 * Android clipboard bridge for the host session. Text, PNG image and copied-file reads use the
 * existing safe readers (Android 10+ only allows clipboard reads while the app is in the
 * foreground; a background read simply returns null). Image and file reads are cached by clip
 * timestamp/URI so the 700 ms host clipboard poller does not repeatedly query/decode the same clip.
 * Writes are posted to the main looper for OEM compatibility.
 */
class AndroidHostClipboard(context: Context) : HostClipboardSink {
    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private val clipboardManager =
        appContext.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager

    private var cachedClipStamp: Long? = null
    private var cachedClipUri: String? = null
    private var cachedImagePng: SoftReference<ByteArray>? = null

    private var cachedFilesStamp: Long? = null
    private var cachedFilesKey: String? = null
    private var cachedFileBatch: HostClipboardFileBatch? = null

    fun clearCache() {
        cachedClipStamp = null
        cachedClipUri = null
        cachedImagePng = null
        cachedFilesStamp = null
        cachedFilesKey = null
        cachedFileBatch = null
    }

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
            cachedImagePng?.get()?.let { return it }
        }
        val png = AndroidClipboard.readImagePng(appContext)
        cachedClipStamp = stamp
        cachedClipUri = uri
        cachedImagePng = png?.let { SoftReference(it) }
        return png
    }

    override fun writeImagePng(png: ByteArray) {
        runOnMain { AndroidClipboard.writeImagePng(appContext, png) }
    }

    override fun readFileBatch(): HostClipboardFileBatch? {
        val clip = try {
            clipboardManager?.primaryClip
        } catch (_: Exception) {
            null
        } ?: return null
        val stamp = clip.description.timestamp
        val key = buildString {
            for (index in 0 until clip.itemCount) {
                append(clip.getItemAt(index).uri?.toString() ?: "")
                append('\u0000')
            }
        }
        if (cachedFilesStamp == stamp && cachedFilesKey == key) {
            return cachedFileBatch
        }
        val batch = AndroidClipboard.readFileBatch(appContext)
        val converted = if (batch == null) {
            null
        } else {
            HostClipboardFileBatch(
                signature = batch.signature,
                files = batch.uris.zip(batch.names).map { (uri, name) ->
                    HostClipboardFile(
                        name = name,
                        source = ContentUriFileSource(appContext, uri),
                    )
                },
            )
        }
        cachedFilesStamp = stamp
        cachedFilesKey = key
        cachedFileBatch = converted
        return converted
    }

    override fun writeFileBatch(locations: List<String>) {
        val uris = locations.mapNotNull { raw ->
            if (raw.isBlank()) {
                null
            } else {
                try {
                    Uri.parse(raw)
                } catch (_: Exception) {
                    null
                }
            }
        }
        if (uris.isEmpty()) {
            return
        }
        runOnMain { AndroidClipboard.writeUris(appContext, uris) }
    }

    private fun runOnMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            block()
        } else {
            mainHandler.post(block)
        }
    }
}
