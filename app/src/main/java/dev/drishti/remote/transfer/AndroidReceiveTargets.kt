package dev.drishti.remote.transfer

import android.Manifest
import android.content.ContentResolver
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.webkit.MimeTypeMap
import androidx.annotation.RequiresApi
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import dev.drishti.core.protocol.FileTransferRules
import dev.drishti.core.transfer.FileTransferCanceledException
import dev.drishti.core.transfer.FileTransferCopy
import dev.drishti.core.transfer.FileTransferTarget
import dev.drishti.core.transfer.LocalFileReceiveTargets
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream
import java.util.Locale

/**
 * Opens receive targets under `Downloads/DrishtiRemote`. Android 10+ uses MediaStore with a
 * pending flag so partially received files never appear as finished downloads; Android 8-9
 * writes directly to the public Downloads folder once storage permission is granted.
 *
 * Resumable offers (with a `resumeKey`) stage bytes in app-private storage under
 * `filesDir/transfer-partials/<resumeKey>.part`, matching the Windows host's resumable partials
 * and 14-day pruning. On completion the partial is copied into the final Downloads destination and
 * removed; cancel/session teardown keeps non-empty partials for a retry.
 */
object AndroidReceiveTargets {
    const val FOLDER_NAME = "DrishtiRemote"
    private const val PARTIAL_DIR = "transfer-partials"

    /** Returns how many bytes of an existing staged partial are reusable, or 0. */
    fun inspectResumeOffset(context: Context, resumeKey: String, expectedSize: Long): Long {
        val key = FileTransferRules.tryValidateResumeKey(resumeKey) ?: return 0L
        return try {
            val partial = File(partialDirectory(context), "$key.part")
            if (!partial.isFile) {
                return 0L
            }
            val length = partial.length()
            if (length <= 0L || length > expectedSize) 0L else length
        } catch (_: Exception) {
            0L
        }
    }

    fun create(
        context: Context,
        offeredFileName: String,
        resumeKey: String? = null,
        expectedSize: Long = 0L,
    ): FileTransferTarget? {
        val appContext = context.applicationContext
        val safeName = FileTransferRules.sanitizeFileName(offeredFileName)
        if (safeName.isEmpty()) {
            return null
        }
        if (resumeKey != null) {
            val key = FileTransferRules.tryValidateResumeKey(resumeKey) ?: return null
            val partialDir = partialDirectory(appContext)
            if (!partialDir.exists() && !partialDir.mkdirs() && !partialDir.isDirectory) {
                return null
            }
            pruneStalePartials(appContext)
            val partial = File(partialDir, "$key.part")
            var offset = if (partial.isFile) partial.length() else 0L
            if (offset > expectedSize || offset < 0L) {
                try {
                    partial.delete()
                } catch (_: Exception) {
                    // Best effort cleanup of an oversized partial.
                }
                offset = 0L
            }
            return ResumableAndroidTarget(appContext, partial, safeName, offset, key)
        }
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            createMediaStoreTarget(appContext, safeName)
        } else {
            createLegacyTarget(appContext, safeName)
        }
    }

    private fun partialDirectory(context: Context): File = File(context.filesDir, PARTIAL_DIR)

    private fun pruneStalePartials(context: Context) {
        val cutoff = System.currentTimeMillis() - FileTransferRules.PARTIAL_RETENTION_MS
        try {
            partialDirectory(context).listFiles()
                ?.filter { it.isFile && it.name.endsWith(".part") && it.lastModified() < cutoff }
                ?.forEach { stale ->
                    try {
                        stale.delete()
                    } catch (_: Exception) {
                        // Best effort stale partial cleanup.
                    }
                }
        } catch (_: Exception) {
            // Best effort stale partial cleanup.
        }
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private fun createMediaStoreTarget(context: Context, safeName: String): FileTransferTarget? {
        val resolver = context.contentResolver
        val relativePath = "${Environment.DIRECTORY_DOWNLOADS}/$FOLDER_NAME/"
        val name = TransferFileNames.uniqueName(safeName, existingMediaStoreNames(resolver, relativePath))
            ?: return null
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, name)
            put(MediaStore.Downloads.MIME_TYPE, mimeTypeFor(name))
            put(MediaStore.Downloads.RELATIVE_PATH, relativePath)
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val uri = try {
            resolver.insert(MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), values)
        } catch (_: Exception) {
            null
        } ?: return null
        val savedName = queryDisplayName(resolver, uri) ?: name
        return MediaStoreTarget(resolver, uri, savedName)
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private fun existingMediaStoreNames(resolver: ContentResolver, relativePath: String): Set<String> {
        val names = mutableSetOf<String>()
        try {
            val collection = MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            resolver.query(
                collection,
                arrayOf(MediaStore.Downloads.DISPLAY_NAME),
                "${MediaStore.Downloads.RELATIVE_PATH} = ?",
                arrayOf(relativePath),
                null,
            )?.use { cursor ->
                val index = cursor.getColumnIndex(MediaStore.Downloads.DISPLAY_NAME)
                if (index >= 0) {
                    while (cursor.moveToNext()) {
                        if (!cursor.isNull(index)) {
                            names += cursor.getString(index)
                        }
                    }
                }
            }
        } catch (_: Exception) {
            // Fall back to MediaStore's own rename-on-conflict when the query is unavailable.
        }
        return names
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private fun queryDisplayName(resolver: ContentResolver, uri: Uri): String? {
        return try {
            resolver.query(uri, arrayOf(MediaStore.Downloads.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val index = cursor.getColumnIndex(MediaStore.Downloads.DISPLAY_NAME)
                    if (index >= 0 && !cursor.isNull(index)) cursor.getString(index) else null
                } else {
                    null
                }
            }
        } catch (_: Exception) {
            null
        }
    }

    @Suppress("DEPRECATION")
    private fun createLegacyTarget(context: Context, safeName: String): FileTransferTarget? {
        val granted = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.WRITE_EXTERNAL_STORAGE,
        ) == PackageManager.PERMISSION_GRANTED
        if (!granted) {
            return null
        }
        return try {
            val downloads = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
            val directory = File(downloads, FOLDER_NAME)
            val delegate = LocalFileReceiveTargets(directory)
                .create(safeName, resumeKey = null, expectedSize = 0L)
                ?: return null
            val appContext = context.applicationContext
            object : FileTransferTarget {
                private var location: String? = null

                override val fileName: String
                    get() = delegate.fileName
                override val resumeOffset: Long
                    get() = delegate.resumeOffset
                override val savedLocation: String?
                    get() = location

                override fun open(): OutputStream = delegate.open()

                override fun commit(): String {
                    val savedName = delegate.commit()
                    location = try {
                        FileProvider.getUriForFile(
                            appContext,
                            "${appContext.packageName}.fileprovider",
                            File(directory, savedName),
                        ).toString()
                    } catch (_: Exception) {
                        null
                    }
                    return savedName
                }

                override fun abort(preservePartial: Boolean) {
                    delegate.abort(preservePartial)
                }
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun createFinalTarget(context: Context, safeName: String): FileTransferTarget? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            createMediaStoreTarget(context, safeName)
        } else {
            createLegacyTarget(context, safeName)
        }

    private fun mimeTypeFor(fileName: String): String {
        val dot = fileName.lastIndexOf('.')
        if (dot <= 0 || dot == fileName.lastIndex) {
            return "application/octet-stream"
        }
        val extension = fileName.substring(dot + 1).lowercase(Locale.ROOT)
        return MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension)
            ?: "application/octet-stream"
    }

    private class ResumableAndroidTarget(
        private val context: Context,
        private val partial: File,
        private val offeredName: String,
        override val resumeOffset: Long,
        private val expectedResumeKey: String,
    ) : FileTransferTarget {
        override val fileName: String = offeredName
        private var stream: FileOutputStream? = null
        private var finished = false
        private var location: String? = null

        override val savedLocation: String?
            get() = location

        override fun open(): OutputStream {
            val output = FileOutputStream(partial, resumeOffset > 0L)
            stream = output
            return output
        }

        override fun commit(): String = commitWithProgress(
            onProgress = { _, _ -> },
            isCanceled = { false },
        )

        override fun commitWithProgress(
            onProgress: (copiedBytes: Long, totalBytes: Long) -> Unit,
            isCanceled: () -> Boolean,
        ): String {
            val output = stream
            stream = null
            if (output != null) {
                try {
                    output.flush()
                } finally {
                    output.close()
                }
            }
            if (!partial.isFile) {
                throw IOException("The partial transfer file is missing.")
            }
            if (isCanceled()) {
                throw FileTransferCanceledException()
            }
            val totalBytes = try {
                partial.length()
            } catch (_: Exception) {
                throw IOException("Could not read the partial transfer file.")
            }
            val actualHash = try {
                FileInputStream(partial).use { input ->
                    FileTransferRules.computeResumeKey(input)
                }
            } catch (_: Exception) {
                throw IOException("Could not verify the partial transfer file.")
            }
            if (!actualHash.equals(expectedResumeKey, ignoreCase = true)) {
                try {
                    partial.delete()
                } catch (_: Exception) {
                    // Best effort cleanup of a corrupted partial.
                }
                finished = true
                throw IOException("The received file failed integrity verification.")
            }
            if (isCanceled()) {
                throw FileTransferCanceledException()
            }
            val finalTarget = createFinalTarget(context, offeredName)
                ?: throw IOException("Could not create the download.")
            try {
                val destination = finalTarget.open()
                try {
                    FileInputStream(partial).use { source ->
                        FileTransferCopy.copy(
                            input = source,
                            output = destination,
                            totalBytes = totalBytes,
                            onProgress = onProgress,
                            isCanceled = isCanceled,
                        )
                    }
                } catch (e: Exception) {
                    try {
                        destination.close()
                    } catch (_: Exception) {
                        // Best effort cleanup of the unfinished download.
                    }
                    throw e
                }
                if (isCanceled()) {
                    throw FileTransferCanceledException()
                }
                val savedName = finalTarget.commit()
                location = finalTarget.savedLocation
                finished = true
                try {
                    partial.delete()
                } catch (_: Exception) {
                    // The final file is already saved; partial cleanup is best effort.
                }
                return savedName
            } catch (e: FileTransferCanceledException) {
                try {
                    finalTarget.abort(false)
                } catch (_: Exception) {
                    // Best effort cleanup of the unfinished download.
                }
                throw e
            } catch (e: Exception) {
                try {
                    finalTarget.abort(false)
                } catch (_: Exception) {
                    // Best effort cleanup of the unfinished download.
                }
                throw IOException("Could not finish saving the file.", e)
            }
        }

        override fun abort(preservePartial: Boolean) {
            if (finished) {
                return
            }
            finished = true
            try {
                stream?.close()
            } catch (_: Exception) {
                // Best effort cleanup.
            }
            stream = null
            val keep = preservePartial && partial.isFile && partial.length() > 0L
            if (!keep) {
                try {
                    partial.delete()
                } catch (_: Exception) {
                    // Best effort cleanup.
                }
            }
        }
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private class MediaStoreTarget(
        private val resolver: ContentResolver,
        private val uri: Uri,
        override val fileName: String,
    ) : FileTransferTarget {
        private var stream: OutputStream? = null
        private var finished = false

        override val savedLocation: String?
            get() = if (finished) uri.toString() else null

        override fun open(): OutputStream {
            val output = resolver.openOutputStream(uri, "w")
                ?: throw IOException("Could not open the download.")
            stream = output
            return output
        }

        override fun commit(): String {
            val output = stream ?: return fileName
            try {
                output.flush()
            } finally {
                output.close()
            }
            stream = null
            val values = ContentValues().apply {
                put(MediaStore.Downloads.IS_PENDING, 0)
            }
            resolver.update(uri, values, null, null)
            finished = true
            return fileName
        }

        override fun abort(preservePartial: Boolean) {
            if (finished) {
                return
            }
            finished = true
            try {
                stream?.close()
            } catch (_: Exception) {
                // Best effort cleanup of the partial download.
            }
            stream = null
            try {
                resolver.delete(uri, null, null)
            } catch (_: Exception) {
                // Best effort cleanup of the partial download.
            }
        }
    }
}
