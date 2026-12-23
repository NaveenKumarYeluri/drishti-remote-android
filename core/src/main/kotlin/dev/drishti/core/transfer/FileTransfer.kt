package dev.drishti.core.transfer

import dev.drishti.core.protocol.FileTransferRules
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID

enum class FileTransferDirection { Send, Receive }

/** Progress of the active transfer in one direction. */
data class FileTransferProgress(
    val transferId: UUID,
    val direction: FileTransferDirection,
    val fileName: String,
    val bytesTransferred: Long,
    val totalBytes: Long,
) {
    val percent: Int
        get() = if (totalBytes <= 0L) {
            100
        } else {
            ((bytesTransferred.coerceAtLeast(0L) * 100L) / totalBytes).coerceIn(0L, 100L).toInt()
        }
}

/** A file offered by the host and waiting for the user to accept or decline it. */
data class FileTransferOffer(
    val transferId: UUID,
    val fileName: String,
    val fileSize: Long,
    val expiresAtMs: Long,
)

/** One-shot notifications emitted while transfers run. */
sealed interface FileTransferEvent {
    data class Offered(val offer: FileTransferOffer) : FileTransferEvent

    data class Started(val progress: FileTransferProgress) : FileTransferEvent

    data class Progress(val progress: FileTransferProgress) : FileTransferEvent

    data class Completed(
        val transferId: UUID,
        val direction: FileTransferDirection,
        val fileName: String,
        val fileSize: Long,
    ) : FileTransferEvent

    data class Failed(
        val transferId: UUID?,
        val direction: FileTransferDirection,
        val fileName: String?,
        val message: String,
    ) : FileTransferEvent

    data class Canceled(
        val transferId: UUID,
        val direction: FileTransferDirection,
        val fileName: String,
    ) : FileTransferEvent
}

/** Outcome of sending one file to the host. */
data class FileTransferOutcome(
    val success: Boolean,
    val savedFileName: String? = null,
    val errorMessage: String? = null,
    val canceled: Boolean = false,
) {
    companion object {
        fun ok(savedFileName: String? = null): FileTransferOutcome =
            FileTransferOutcome(success = true, savedFileName = savedFileName)

        fun fail(message: String): FileTransferOutcome =
            FileTransferOutcome(success = false, errorMessage = message)

        fun canceled(): FileTransferOutcome =
            FileTransferOutcome(success = false, errorMessage = "Transfer canceled.", canceled = true)
    }
}

/** A local file (or content-provider stream) that can be sent to the host. */
interface FileTransferSource {
    val fileName: String
    val fileSize: Long

    /** Opens the bytes to send. Called off the main thread. */
    fun open(): InputStream
}

/**
 * Destination for a received file. The engine writes chunks through the stream returned by
 * [open], calls [commit] once the announced size arrived, or [abort] to delete partial data.
 */
interface FileTransferTarget {
    /** Actual saved file name; may differ from the offered name after collision handling. */
    val fileName: String

    fun open(): OutputStream

    fun commit()

    fun abort()
}

/** Sends a regular local file. */
class LocalFileSource(private val file: File) : FileTransferSource {
    override val fileName: String
        get() = file.name

    override val fileSize: Long
        get() = file.length()

    override fun open(): InputStream = FileInputStream(file)
}

/**
 * Creates collision-free receive targets under [directory] using the same `name (1).ext`
 * convention as the Windows host. Useful for tests and for Android 8-9 direct file saves.
 */
class LocalFileReceiveTargets(private val directory: File) {
    fun create(offeredFileName: String): FileTransferTarget? {
        val safeName = FileTransferRules.sanitizeFileName(offeredFileName)
        if (safeName.isEmpty()) {
            return null
        }
        if (!directory.exists() && !directory.mkdirs() && !directory.isDirectory) {
            return null
        }
        if (!directory.isDirectory) {
            return null
        }

        val dot = safeName.lastIndexOf('.')
        val stem = if (dot > 0) safeName.substring(0, dot) else safeName
        val extension = if (dot > 0) safeName.substring(dot) else ""

        for (attempt in 0 until MAX_NAME_ATTEMPTS) {
            val candidateName = if (attempt == 0) safeName else "$stem ($attempt)$extension"
            val candidate = File(directory, candidateName)
            try {
                if (candidate.createNewFile()) {
                    return LocalFileTarget(candidate, candidateName)
                }
            } catch (_: Exception) {
                return null
            }
        }
        return null
    }

    private class LocalFileTarget(
        private val file: File,
        override val fileName: String,
    ) : FileTransferTarget {
        private var stream: FileOutputStream? = null
        private var aborted = false

        override fun open(): OutputStream {
            val output = FileOutputStream(file, false)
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
        }

        override fun abort() {
            if (aborted) {
                return
            }
            aborted = true
            try {
                stream?.close()
            } catch (_: Exception) {
                // Best effort partial-file cleanup.
            }
            stream = null
            try {
                file.delete()
            } catch (_: Exception) {
                // Best effort partial-file cleanup.
            }
        }
    }

    companion object {
        private const val MAX_NAME_ATTEMPTS = 1000
    }
}
