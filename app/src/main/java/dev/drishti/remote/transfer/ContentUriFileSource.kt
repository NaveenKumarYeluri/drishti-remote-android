package dev.drishti.remote.transfer

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.OpenableColumns
import dev.drishti.core.transfer.FileTransferCanceledException
import dev.drishti.core.transfer.FileTransferHash
import dev.drishti.core.transfer.FileTransferSource
import dev.drishti.core.transfer.ResumeKeyCache
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream

/**
 * Streams a file chosen through the Storage Access Framework (`content://` URI).
 *
 * Resume hashing reports progress and can be canceled between chunks. When the provider exposes
 * both a size and a positive last-modified timestamp, the computed SHA-256 resume key is cached
 * in memory per URI + size + timestamp so a retry of the same file does not re-hash it.
 */
class ContentUriFileSource(
    context: Context,
    private val uri: Uri,
    private val resumeKeyCache: ResumeKeyCache = defaultResumeKeyCache,
) : FileTransferSource {
    private val appContext = context.applicationContext
    private val resolver = appContext.contentResolver

    /**
     * Some content providers (for example certain file-manager/cloud READMEs or APK pickers)
     * report an unknown size. The protocol needs the exact byte count before `file_start`, so
     * fall back to a temporary cache copy when metadata is missing.
     */
    private val spooledFile: File? by lazy {
        if (querySize() >= 0L) {
            null
        } else {
            try {
                val directory = File(appContext.cacheDir, "send-spool").apply { mkdirs() }
                val cutoff = System.currentTimeMillis() - 24L * 60L * 60L * 1000L
                directory.listFiles()?.forEach { stale ->
                    if (stale.isFile && stale.lastModified() < cutoff) {
                        try {
                            stale.delete()
                        } catch (_: Exception) {
                            // Best effort cleanup.
                        }
                    }
                }
                val target = File(directory, "upload-${System.nanoTime()}.tmp")
                try {
                    openRaw().use { input ->
                        FileOutputStream(target).use { output ->
                            val buffer = ByteArray(dev.drishti.core.protocol.FileTransferRules.CHUNK_SIZE)
                            var copied = 0L
                            while (true) {
                                val read = input.read(buffer)
                                if (read < 0) break
                                copied += read
                                if (copied > dev.drishti.core.protocol.FileTransferRules.MAX_FILE_SIZE) {
                                    throw IOException("Selected file exceeds the 2 GB limit.")
                                }
                                output.write(buffer, 0, read)
                            }
                            output.flush()
                        }
                    }
                    target
                } catch (e: Exception) {
                    try {
                        target.delete()
                    } catch (_: Exception) {
                        // Best effort cleanup.
                    }
                    throw e
                }
            } catch (_: Exception) {
                null
            }
        }
    }

    override val fileName: String by lazy {
        queryName()
            ?: uri.lastPathSegment?.substringAfterLast('/')?.takeIf { it.isNotBlank() }
            ?: "file"
    }

    override val fileSize: Long by lazy { spooledFile?.length() ?: querySize() }

    private val lastModifiedMs: Long by lazy { queryLastModified() }

    override fun open(): InputStream {
        val spooled = spooledFile
        if (spooled != null && spooled.isFile) {
            return spooled.inputStream()
        }
        return openRaw()
    }

    private fun openRaw(): InputStream =
        resolver.openInputStream(uri) ?: throw IOException("Could not open the selected file.")

    override fun computeResumeKeyWithProgress(
        onProgress: (hashedBytes: Long, totalBytes: Long) -> Unit,
        isCanceled: () -> Boolean,
    ): String {
        if (isCanceled()) {
            throw FileTransferCanceledException()
        }
        val cacheId = uri.toString()
        val size = fileSize
        val modified = lastModifiedMs
        val cached = resumeKeyCache.get(cacheId, size, modified)
        if (cached != null) {
            val total = size.coerceAtLeast(0L)
            onProgress(0L, total)
            if (isCanceled()) {
                throw FileTransferCanceledException()
            }
            onProgress(total, total)
            return cached
        }
        val key = open().use { input ->
            FileTransferHash.computeResumeKey(
                input = input,
                totalBytes = size,
                onProgress = onProgress,
                isCanceled = isCanceled,
            )
        }
        resumeKeyCache.put(cacheId, size, modified, key)
        return key
    }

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

    private fun queryLastModified(): Long {
        val documentModified = queryLongColumn(DocumentsContract.Document.COLUMN_LAST_MODIFIED)
        if (documentModified > 0L) {
            return documentModified
        }
        val mediaSeconds = queryLongColumn(MediaStore.MediaColumns.DATE_MODIFIED)
        return if (mediaSeconds > 0L) mediaSeconds * 1000L else -1L
    }

    private fun queryLongColumn(column: String): Long {
        return try {
            resolver.query(uri, arrayOf(column), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val index = cursor.getColumnIndex(column)
                    if (index >= 0 && !cursor.isNull(index)) cursor.getLong(index) else -1L
                } else {
                    -1L
                }
            } ?: -1L
        } catch (_: Exception) {
            -1L
        }
    }

    companion object {
        /** Process-wide in-memory hash cache shared by all SAF send sources. */
        private val defaultResumeKeyCache = ResumeKeyCache()
    }
}
