package dev.drishti.core.transfer

import dev.drishti.core.protocol.FileTransferRules
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.security.MessageDigest
import java.util.UUID

enum class FileTransferDirection { Send, Receive }

/** Progress of the active transfer in one direction. */
data class FileTransferProgress(
    val transferId: UUID,
    val direction: FileTransferDirection,
    val fileName: String,
    val bytesTransferred: Long,
    val totalBytes: Long,
    /** True when the transfer continued from previously staged bytes instead of starting at 0. */
    val resumed: Boolean = false,
    /**
     * True while a resumable receive is copying its finished app-private partial into the final
     * download location. [bytesTransferred] then tracks the copied bytes (0..totalBytes).
     */
    val finalizing: Boolean = false,
    /**
     * True while a send is hashing the source to compute its resume key before `file_start`.
     * [bytesTransferred] then tracks the hashed bytes (0..totalBytes).
     */
    val preparing: Boolean = false,
    /** True while an outgoing send is paused by the user; bytes stay at the paused offset. */
    val paused: Boolean = false,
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
    val resumeKey: String? = null,
    val resumeOffset: Long = 0L,
) {
    val resumed: Boolean
        get() = resumeOffset > 0L

    val resumePercent: Int
        get() = if (fileSize <= 0L) 0 else ((resumeOffset * 100L) / fileSize).coerceIn(0L, 100L).toInt()
}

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
        val resumed: Boolean = false,
        val clipboardGroup: String? = null,
    ) : FileTransferEvent

    data class Failed(
        val transferId: UUID?,
        val direction: FileTransferDirection,
        val fileName: String?,
        val message: String,
        val clipboardGroup: String? = null,
    ) : FileTransferEvent

    data class Canceled(
        val transferId: UUID,
        val direction: FileTransferDirection,
        val fileName: String,
        val clipboardGroup: String? = null,
    ) : FileTransferEvent

    /**
     * Emitted once after the final file of a host clipboard-file batch is saved. [locations] are
     * platform-specific saved file locations (file paths in core, content URIs on Android).
     */
    data class ClipboardFilesReceived(val locations: List<String>) : FileTransferEvent
}

/** Outcome of sending one file to the host. */
data class FileTransferOutcome(
    val success: Boolean,
    val savedFileName: String? = null,
    val errorMessage: String? = null,
    val canceled: Boolean = false,
    val resumed: Boolean = false,
) {
    companion object {
        fun ok(savedFileName: String? = null, resumed: Boolean = false): FileTransferOutcome =
            FileTransferOutcome(success = true, savedFileName = savedFileName, resumed = resumed)

        fun fail(message: String): FileTransferOutcome =
            FileTransferOutcome(success = false, errorMessage = message)

        fun canceled(): FileTransferOutcome =
            FileTransferOutcome(success = false, errorMessage = "Transfer canceled.", canceled = true)
    }
}

/** Thrown when a staged-file final copy is canceled before the destination is committed. */
class FileTransferCanceledException : IOException("The file transfer was canceled.")

/**
 * Copies a staged partial into its final destination in [FileTransferRules.CHUNK_SIZE] chunks,
 * reporting bounded progress updates and polling [isCanceled] between chunks so large final copies
 * stay responsive and cancellable.
 */
object FileTransferCopy {
    fun copy(
        input: InputStream,
        output: OutputStream,
        totalBytes: Long,
        onProgress: (copiedBytes: Long, totalBytes: Long) -> Unit = { _, _ -> },
        isCanceled: () -> Boolean = { false },
    ) {
        if (isCanceled()) {
            throw FileTransferCanceledException()
        }
        val total = totalBytes.coerceAtLeast(0L)
        val step = maxOf(FileTransferRules.CHUNK_SIZE.toLong(), total / 100L).coerceAtLeast(1L)
        val buffer = ByteArray(FileTransferRules.CHUNK_SIZE)
        var copied = 0L
        var lastReported = 0L
        onProgress(0L, total)
        while (true) {
            if (isCanceled()) {
                throw FileTransferCanceledException()
            }
            val read = input.read(buffer)
            if (read < 0) {
                break
            }
            if (read == 0) {
                continue
            }
            output.write(buffer, 0, read)
            copied += read
            if (copied - lastReported >= step) {
                lastReported = copied
                onProgress(copied, total)
            }
        }
        if (copied != total) {
            throw IOException("The file size changed while finishing the download.")
        }
        output.flush()
        if (isCanceled()) {
            throw FileTransferCanceledException()
        }
        if (lastReported != copied) {
            onProgress(copied, total)
        }
    }
}

/**
 * Computes the SHA-256 resume key used by the host to resume a staged partial, reporting bounded
 * progress updates and polling [isCanceled] between 64 KiB chunks. `totalBytes` is the known file
 * size (or a negative value when unknown); the final hash is identical to
 * [FileTransferRules.computeResumeKey].
 */
object FileTransferHash {
    fun computeResumeKey(
        input: InputStream,
        totalBytes: Long,
        onProgress: (hashedBytes: Long, totalBytes: Long) -> Unit = { _, _ -> },
        isCanceled: () -> Boolean = { false },
    ): String {
        if (isCanceled()) {
            throw FileTransferCanceledException()
        }
        val digest = MessageDigest.getInstance("SHA-256")
        val total = totalBytes.coerceAtLeast(0L)
        val step = maxOf(FileTransferRules.CHUNK_SIZE.toLong(), total / 100L).coerceAtLeast(1L)
        val buffer = ByteArray(FileTransferRules.CHUNK_SIZE)
        var hashed = 0L
        var lastReported = 0L
        onProgress(0L, total)
        while (true) {
            if (isCanceled()) {
                throw FileTransferCanceledException()
            }
            val read = input.read(buffer)
            if (read < 0) {
                break
            }
            if (read == 0) {
                continue
            }
            digest.update(buffer, 0, read)
            hashed += read
            if (hashed - lastReported >= step) {
                lastReported = hashed
                onProgress(hashed, total)
            }
        }
        if (isCanceled()) {
            throw FileTransferCanceledException()
        }
        if (lastReported != hashed) {
            onProgress(hashed, total)
        }
        return FileTransferRules.hexLower(digest.digest())
    }
}

/**
 * Small in-memory LRU cache for resume hashes, keyed by source identity plus size and
 * last-modified timestamp. Entries without a positive timestamp are not cached so a changed file
 * can never reuse a stale key. Never persisted or logged.
 */
class ResumeKeyCache(private val maxEntries: Int = DEFAULT_MAX_ENTRIES) {
    private data class Key(val id: String, val size: Long, val lastModifiedMs: Long)

    private val entries = object : LinkedHashMap<Key, String>(maxEntries.coerceAtLeast(1), 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Key, String>?): Boolean =
            size > maxEntries.coerceAtLeast(1)
    }

    @Synchronized
    fun get(id: String, size: Long, lastModifiedMs: Long): String? {
        if (!isCacheable(id, size, lastModifiedMs)) {
            return null
        }
        return entries[Key(id, size, lastModifiedMs)]
    }

    @Synchronized
    fun put(id: String, size: Long, lastModifiedMs: Long, resumeKey: String) {
        if (!isCacheable(id, size, lastModifiedMs)) {
            return
        }
        val valid = FileTransferRules.tryValidateResumeKey(resumeKey) ?: return
        entries[Key(id, size, lastModifiedMs)] = valid
    }

    @Synchronized
    fun clear() {
        entries.clear()
    }

    @Synchronized
    fun size(): Int = entries.size

    private fun isCacheable(id: String, size: Long, lastModifiedMs: Long): Boolean =
        id.isNotEmpty() && size >= 0L && lastModifiedMs > 0L

    companion object {
        const val DEFAULT_MAX_ENTRIES = 32
    }
}

/** A local file (or content-provider stream) that can be sent to the host. */
interface FileTransferSource {
    val fileName: String
    val fileSize: Long

    /** Opens the bytes to send. Called off the main thread. */
    fun open(): InputStream

    /**
     * Computes the SHA-256 content hash used by the host to resume a staged partial. The default
     * delegates to [computeResumeKeyWithProgress]; sources with cheaper metadata or a cache can
     * override either method.
     */
    fun computeResumeKey(): String = computeResumeKeyWithProgress()

    /**
     * Computes the SHA-256 content hash used by the host to resume a staged partial, reporting
     * progress and polling [isCanceled] between chunks. The default reads [open] once. Override
     * this (or [computeResumeKey]) when the source has cached metadata or a cheaper hash.
     */
    fun computeResumeKeyWithProgress(
        onProgress: (hashedBytes: Long, totalBytes: Long) -> Unit = { _, _ -> },
        isCanceled: () -> Boolean = { false },
    ): String {
        if (isCanceled()) {
            throw FileTransferCanceledException()
        }
        return open().use { input ->
            FileTransferHash.computeResumeKey(
                input = input,
                totalBytes = fileSize,
                onProgress = onProgress,
                isCanceled = isCanceled,
            )
        }
    }
}

/**
 * Destination for a received file. The engine writes chunks through the stream returned by
 * [open], calls [commit] once the announced size arrived, or [abort] to clean up partial data.
 */
interface FileTransferTarget {
    /** Actual candidate saved file name; the final name may differ after collision handling. */
    val fileName: String

    /** Bytes already staged when this target was opened (0 for legacy non-resumable transfers). */
    val resumeOffset: Long
        get() = 0L

    /**
     * Platform-specific location of the committed file (absolute path or content URI), used for
     * host clipboard-file batches. Available after [commit]; null when the target cannot expose it.
     */
    val savedLocation: String?
        get() = null

    fun open(): OutputStream

    /** Finalizes the file and returns the actual saved file name. */
    fun commit(): String

    /**
     * Finalizes the file and returns the actual saved file name. Targets that copy staged bytes
     * into a final destination should override this to report copy progress and check
     * [isCanceled] between chunks, throwing [FileTransferCanceledException] when canceled. The
     * default delegates to [commit].
     */
    fun commitWithProgress(
        onProgress: (copiedBytes: Long, totalBytes: Long) -> Unit = { _, _ -> },
        isCanceled: () -> Boolean = { false },
    ): String {
        if (isCanceled()) {
            throw FileTransferCanceledException()
        }
        return commit()
    }

    /**
     * Cleans up unfinished data. Resumable non-empty partials are kept when [preservePartial] is
     * true (cancel/session teardown) so a later attempt can resume; otherwise they are deleted.
     */
    fun abort(preservePartial: Boolean = false)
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
 * Creates receive targets under [directory] using the same `name (1).ext` convention as the
 * Windows host. Resumable offers stage bytes in `.drishti-partials/<resumeKey>.part` and allocate
 * the final unique name at completion; legacy offers without a resume key write directly to the
 * final unique file. Useful for tests and Android 8-9 direct file saves.
 */
class LocalFileReceiveTargets(
    private val directory: File,
    private val nowMs: () -> Long = { System.currentTimeMillis() },
) {
    private val partialDirectory: File
        get() = File(directory, FileTransferRules.PARTIAL_DIRECTORY_NAME)

    /** Returns how many bytes of an existing staged partial are reusable, or 0. */
    fun inspectResumeOffset(resumeKey: String, expectedSize: Long): Long {
        val key = FileTransferRules.tryValidateResumeKey(resumeKey) ?: return 0L
        val partial = File(partialDirectory, "$key.part")
        return try {
            if (!partial.isFile) {
                return 0L
            }
            val length = partial.length()
            if (length <= 0L || length > expectedSize) 0L else length
        } catch (_: Exception) {
            0L
        }
    }

    /**
     * Creates a target for [offeredFileName]. When [resumeKey] is valid, the staged partial is
     * opened for appending at [resumeOffset]; otherwise a new collision-free final file is created.
     */
    fun create(
        offeredFileName: String,
        resumeKey: String? = null,
        expectedSize: Long = 0L,
    ): FileTransferTarget? {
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

        if (resumeKey != null) {
            val key = FileTransferRules.tryValidateResumeKey(resumeKey) ?: return null
            if (!partialDirectory.exists() && !partialDirectory.mkdirs() && !partialDirectory.isDirectory) {
                return null
            }
            pruneStalePartials()
            val partial = File(partialDirectory, "$key.part")
            var offset = if (partial.isFile) partial.length() else 0L
            if (offset > expectedSize || offset < 0L) {
                try {
                    partial.delete()
                } catch (_: Exception) {
                    // Best effort cleanup of an oversized partial.
                }
                offset = 0L
            }
            return ResumableLocalTarget(partial, directory, safeName, offset, key)
        }

        val candidate = allocateUniqueFile(directory, safeName) ?: return null
        return LocalFileTarget(candidate.first, candidate.second)
    }

    private fun pruneStalePartials() {
        val cutoff = nowMs() - FileTransferRules.PARTIAL_RETENTION_MS
        try {
            partialDirectory.listFiles()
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

    private class LocalFileTarget(
        private val file: File,
        override val fileName: String,
    ) : FileTransferTarget {
        private var stream: FileOutputStream? = null
        private var finished = false

        override val savedLocation: String
            get() = file.absolutePath

        override fun open(): OutputStream {
            val output = FileOutputStream(file, false)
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

    private class ResumableLocalTarget(
        private val partial: File,
        private val directory: File,
        private val offeredName: String,
        override val resumeOffset: Long,
        private val expectedResumeKey: String,
    ) : FileTransferTarget {
        override val fileName: String = offeredName
        private var stream: FileOutputStream? = null
        private var finished = false
        private var committedPath: String? = null

        override val savedLocation: String?
            get() = committedPath

        override fun open(): OutputStream {
            val output = FileOutputStream(partial, resumeOffset > 0L)
            stream = output
            return output
        }

        override fun commit(): String {
            val output = stream
            stream = null
            if (output != null) {
                try {
                    output.flush()
                } finally {
                    output.close()
                }
            }
            stream = null
            if (!partial.isFile) {
                throw IOException("The partial transfer file is missing.")
            }
            val actualHash = FileInputStream(partial).use { input ->
                FileTransferRules.computeResumeKey(input)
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
            val (stem, extension) = LocalFileReceiveTargets.splitName(offeredName)
            val maxAttempts = LocalFileReceiveTargets.MAX_NAME_ATTEMPTS
            for (attempt in 0 until maxAttempts) {
                val candidateName = if (attempt == 0) offeredName else "$stem ($attempt)$extension"
                val candidate = File(directory, candidateName)
                if (candidate.exists()) {
                    continue
                }
                try {
                    Files.move(partial.toPath(), candidate.toPath())
                    committedPath = candidate.absolutePath
                    finished = true
                    return candidateName
                } catch (_: FileAlreadyExistsException) {
                    // Another file claimed the name; try the next suffix.
                }
            }
            throw IOException("Could not allocate a unique file name.")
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

    companion object {
        const val MAX_NAME_ATTEMPTS = 1000

        fun splitName(safeName: String): Pair<String, String> {
            val dot = safeName.lastIndexOf('.')
            val stem = if (dot > 0) safeName.substring(0, dot) else safeName
            val extension = if (dot > 0) safeName.substring(dot) else ""
            return stem to extension
        }

        private fun allocateUniqueFile(directory: File, safeName: String): Pair<File, String>? {
            val (stem, extension) = splitName(safeName)
            for (attempt in 0 until MAX_NAME_ATTEMPTS) {
                val candidateName = if (attempt == 0) safeName else "$stem ($attempt)$extension"
                val candidate = File(directory, candidateName)
                try {
                    if (candidate.createNewFile()) {
                        return candidate to candidateName
                    }
                } catch (_: Exception) {
                    return null
                }
            }
            return null
        }
    }
}
