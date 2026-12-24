package dev.drishti.remote.ui.input

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.core.content.FileProvider
import dev.drishti.core.protocol.ClipboardRules
import java.io.ByteArrayOutputStream
import java.io.File

/** Thin wrapper around the Android clipboard with safe fallbacks for empty or locked clips. */
object AndroidClipboard {
    private const val MAX_SOURCE_IMAGE_BYTES = 64 * 1024 * 1024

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

    /**
     * Reads an image from the local clipboard as PNG bytes (max 12 MiB, matching the Windows
     * ClipboardRules limit). Large images are downsampled and re-encoded until they fit.
     */
    fun readImagePng(context: Context): ByteArray? {
        val manager = clipboardManager(context) ?: return null
        val clip = try {
            manager.primaryClip
        } catch (_: Exception) {
            null
        } ?: return null
        val resolver = context.applicationContext.contentResolver
        for (index in 0 until clip.itemCount) {
            val uri = clip.getItemAt(index).uri ?: continue
            val mimeType = try {
                resolver.getType(uri)
            } catch (_: Exception) {
                null
            }
            if (mimeType != null && !mimeType.startsWith("image/", ignoreCase = true)) {
                continue
            }
            val raw = try {
                resolver.openInputStream(uri)?.use { input -> readLimited(input, MAX_SOURCE_IMAGE_BYTES) }
            } catch (_: Exception) {
                null
            } ?: continue
            if (raw.size <= ClipboardRules.MAX_IMAGE_BYTES && ClipboardRules.isValidImage(raw)) {
                return raw
            }
            val png = encodePngWithinLimit(raw, MAX_SOURCE_IMAGE_BYTES)
            if (png != null) {
                return png
            }
        }
        return null
    }

    /**
     * Writes a PNG image to the local clipboard through a cache FileProvider URI so other apps
     * can paste it. Returns true when the clipboard write was accepted.
     */
    fun writeImagePng(context: Context, png: ByteArray): Boolean {
        if (!ClipboardRules.isValidImage(png)) {
            return false
        }
        val manager = clipboardManager(context) ?: return false
        return try {
            val appContext = context.applicationContext
            val directory = File(appContext.cacheDir, "clipboard")
            if (!directory.exists() && !directory.mkdirs() && !directory.isDirectory) {
                return false
            }
            val file = File(directory, "clipboard.png")
            file.writeBytes(png)
            val uri = FileProvider.getUriForFile(
                appContext,
                "${appContext.packageName}.fileprovider",
                file,
            )
            manager.setPrimaryClip(ClipData.newUri(appContext.contentResolver, "Drishti Remote", uri))
            true
        } catch (_: Exception) {
            false
        }
    }

    private fun encodePngWithinLimit(source: ByteArray, maxSourceBytes: Int): ByteArray? {
        if (source.size > maxSourceBytes) {
            return null
        }
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(source, 0, source.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
            return null
        }
        var sample = 1
        val longest = maxOf(bounds.outWidth, bounds.outHeight)
        while (longest / sample > 2048) {
            sample *= 2
        }
        val options = BitmapFactory.Options().apply { inSampleSize = sample }
        var bitmap = try {
            BitmapFactory.decodeByteArray(source, 0, source.size, options)
        } catch (_: Exception) {
            null
        } catch (_: OutOfMemoryError) {
            null
        } ?: return null
        try {
            val output = ByteArrayOutputStream()
            while (true) {
                output.reset()
                if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, output)) {
                    return null
                }
                val bytes = output.toByteArray()
                if (ClipboardRules.isValidImage(bytes)) {
                    return bytes
                }
                if (bitmap.width <= 64 || bitmap.height <= 64) {
                    return null
                }
                val nextWidth = maxOf(64, bitmap.width * 3 / 4)
                val nextHeight = maxOf(64, bitmap.height * 3 / 4)
                val scaled = try {
                    Bitmap.createScaledBitmap(bitmap, nextWidth, nextHeight, true)
                } catch (_: Exception) {
                    null
                } catch (_: OutOfMemoryError) {
                    null
                } ?: return null
                if (scaled !== bitmap) {
                    bitmap.recycle()
                }
                bitmap = scaled
            }
        } finally {
            if (!bitmap.isRecycled) {
                bitmap.recycle()
            }
        }
    }

    private fun readLimited(input: java.io.InputStream, limit: Int): ByteArray? {
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(64 * 1024)
        var total = 0
        while (true) {
            val read = input.read(buffer)
            if (read < 0) {
                break
            }
            total += read
            if (total > limit) {
                return null
            }
            output.write(buffer, 0, read)
        }
        return output.toByteArray()
    }

    private fun clipboardManager(context: Context): ClipboardManager? =
        context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
}
