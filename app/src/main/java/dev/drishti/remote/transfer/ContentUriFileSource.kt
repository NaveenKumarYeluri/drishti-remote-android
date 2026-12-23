package dev.drishti.remote.transfer

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import dev.drishti.core.transfer.FileTransferSource
import java.io.IOException
import java.io.InputStream

/** Streams a file chosen through the Storage Access Framework (`content://` URI). */
class ContentUriFileSource(
    context: Context,
    private val uri: Uri,
) : FileTransferSource {
    private val resolver = context.applicationContext.contentResolver

    override val fileName: String by lazy {
        queryName()
            ?: uri.lastPathSegment?.substringAfterLast('/')?.takeIf { it.isNotBlank() }
            ?: "file"
    }

    override val fileSize: Long by lazy { querySize() }

    override fun open(): InputStream =
        resolver.openInputStream(uri) ?: throw IOException("Could not open the selected file.")

    private fun queryName(): String? {
        return try {
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (index >= 0 && !cursor.isNull(index)) cursor.getString(index) else null
                } else {
                    null
                }
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun querySize(): Long {
        val queried = try {
            resolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val index = cursor.getColumnIndex(OpenableColumns.SIZE)
                    if (index >= 0 && !cursor.isNull(index)) cursor.getLong(index) else -1L
                } else {
                    -1L
                }
            } ?: -1L
        } catch (_: Exception) {
            -1L
        }
        if (queried >= 0L) {
            return queried
        }
        return try {
            resolver.openAssetFileDescriptor(uri, "r")?.use { descriptor ->
                if (descriptor.length >= 0L) descriptor.length else -1L
            } ?: -1L
        } catch (_: Exception) {
            -1L
        }
    }
}
