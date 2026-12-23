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
import dev.drishti.core.protocol.FileTransferRules
import dev.drishti.core.transfer.FileTransferTarget
import dev.drishti.core.transfer.LocalFileReceiveTargets
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.util.Locale

/**
 * Opens receive targets under `Downloads/DrishtiRemote`. Android 10+ uses MediaStore with a
 * pending flag so partially received files never appear as finished downloads; Android 8-9
 * writes directly to the public Downloads folder once storage permission is granted.
 */
object AndroidReceiveTargets {
    const val FOLDER_NAME = "DrishtiRemote"

    fun create(context: Context, offeredFileName: String): FileTransferTarget? {
        val safeName = FileTransferRules.sanitizeFileName(offeredFileName)
        if (safeName.isEmpty()) {
            return null
        }
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            createMediaStoreTarget(context.applicationContext, safeName)
        } else {
            createLegacyTarget(context.applicationContext, safeName)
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
            LocalFileReceiveTargets(directory).create(safeName)
        } catch (_: Exception) {
            null
        }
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

    @RequiresApi(Build.VERSION_CODES.Q)
    private class MediaStoreTarget(
        private val resolver: ContentResolver,
        private val uri: Uri,
        override val fileName: String,
    ) : FileTransferTarget {
        private var stream: OutputStream? = null
        private var finished = false

        override fun open(): OutputStream {
            val output = resolver.openOutputStream(uri, "w")
                ?: throw IOException("Could not open the download.")
            stream = output
            return output
        }

        override fun commit() {
            val output = stream ?: return
            stream = null
            try {
                output.flush()
            } finally {
                output.close()
            }
            val values = ContentValues().apply {
                put(MediaStore.Downloads.IS_PENDING, 0)
            }
            resolver.update(uri, values, null, null)
            finished = true
        }

        override fun abort() {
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
