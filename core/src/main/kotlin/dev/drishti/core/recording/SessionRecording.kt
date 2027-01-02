package dev.drishti.core.recording

import dev.drishti.core.protocol.VideoFramePacket
import java.io.BufferedOutputStream
import java.io.Closeable
import java.io.EOFException
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream
import java.io.RandomAccessFile
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.text.SimpleDateFormat
import java.time.DateTimeException
import java.time.Instant
import java.time.OffsetDateTime
import java.time.format.DateTimeFormatter
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.UUID
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** Raised when a `.drishtirec` file is damaged, incomplete, or from an unsupported version. */
class InvalidRecordingException(message: String) : IOException(message)

/** On-disk format for viewer session recordings (`.drishtirec`) and shared limits. */
object SessionRecordingConstants {
    const val FILE_EXTENSION = ".drishtirec"
    const val PARTIAL_EXTENSION = ".part"
    const val FORMAT_VERSION = 1
    const val MAX_FRAME_BYTES = 16 * 1024 * 1024
    const val MAX_METADATA_BYTES = 64 * 1024
    const val MAX_FRAMES = 500_000
    const val MAX_FILE_BYTES = 4L * 1024 * 1024 * 1024
    const val RECORD_METADATA = 0
    const val RECORD_FRAME = 1
    const val RECORD_FOOTER = 2

    val MAGIC: ByteArray = "DRIREC01".toByteArray(Charsets.US_ASCII)

    /** Default desktop-style recordings folder: `<home>/Videos/DrishtiRemote/Recordings`. */
    fun defaultDirectory(): File {
        val home = System.getProperty("user.home")?.takeIf { it.isNotBlank() }
        val videos = if (home != null) File(home, "Videos") else File("Videos")
        return File(File(videos, "DrishtiRemote"), "Recordings")
    }
}

@Serializable
data class SessionRecordingMetadata(
    val format: Int = SessionRecordingConstants.FORMAT_VERSION,
    val appVersion: String = "",
    val hostName: String = "",
    val startedUtc: String = "",
) {
    val startedUtcMs: Long
        get() = parseUtcMillis(startedUtc)
}

data class SessionRecordingFrameInfo(
    val timestampMs: Long,
    val width: Int,
    val height: Int,
    val offset: Long,
    val length: Int,
)

data class SessionRecordingSummary(
    val filePath: String,
    val fileName: String,
    val hostName: String,
    val startedUtcMs: Long,
    val sizeBytes: Long,
)

data class SessionRecordingStopResult(
    val saved: Boolean = false,
    val filePath: String = "",
    val errorMessage: String? = null,
    val durationMs: Long = 0L,
    val frameCount: Int = 0,
    val sizeBytes: Long = 0L,
)

enum class SessionRecordingWriteStatus {
    Written,
    LimitReached,
    Failed,
}

data class SessionRecordingWriteResult(
    val status: SessionRecordingWriteStatus,
    val errorMessage: String? = null,
) {
    companion object {
        val Written = SessionRecordingWriteResult(SessionRecordingWriteStatus.Written)
    }
}

private val RecordingJson = Json {
    encodeDefaults = true
    ignoreUnknownKeys = true
}

private fun parseUtcMillis(value: String): Long {
    val trimmed = value.trim()
    if (trimmed.isEmpty()) throw DateTimeException("Missing timestamp.")
    return try {
        OffsetDateTime.parse(trimmed).toInstant().toEpochMilli()
    } catch (_: DateTimeException) {
        Instant.parse(trimmed).toEpochMilli()
    }
}

private fun formatUtcMillis(epochMs: Long): String =
    DateTimeFormatter.ISO_INSTANT.format(Instant.ofEpochMilli(epochMs))

private fun OutputStream.writeIntLe(value: Int) {
    write(value and 0xFF)
    write((value ushr 8) and 0xFF)
    write((value ushr 16) and 0xFF)
    write((value ushr 24) and 0xFF)
}

private fun OutputStream.writeLongLe(value: Long) {
    for (shift in 0 until 64 step 8) {
        write(((value ushr shift) and 0xFF).toInt())
    }
}

private fun RandomAccessFile.readExact(length: Int): ByteArray {
    if (length < 0) throw EOFException("Negative read length.")
    val buffer = ByteArray(length)
    readFully(buffer)
    return buffer
}

private fun RandomAccessFile.readIntLe(): Int {
    val bytes = readExact(4)
    return (bytes[0].toInt() and 0xFF) or
        ((bytes[1].toInt() and 0xFF) shl 8) or
        ((bytes[2].toInt() and 0xFF) shl 16) or
        ((bytes[3].toInt() and 0xFF) shl 24)
}

private fun RandomAccessFile.readLongLe(): Long {
    val bytes = readExact(8)
    var value = 0L
    for (index in 0 until 8) {
        value = value or ((bytes[index].toLong() and 0xFFL) shl (index * 8))
    }
    return value
}

/**
 * Writes incoming session JPEG frames to a `.drishtirec` file with elapsed timestamps.
 * Frames are written to a `.part` file and atomically renamed after the footer is written.
 */
class SessionRecorder private constructor(
    private val finalFile: File,
    stream: BufferedOutputStream,
    val hostName: String,
    val appVersion: String,
    val startedUtcMs: Long,
    private val elapsedProvider: (() -> Long)?,
) : Closeable {
    private val gate = Any()
    private val tempFile = File(finalFile.path + SessionRecordingConstants.PARTIAL_EXTENSION)
    private val startNanos = System.nanoTime()
    private var stream: BufferedOutputStream? = stream
    private var bytesWritten = 0L
    private var lastTimestampMs = 0L
    private var lastFlushMs = 0L
    private var frameCountValue = 0
    private var stopped = false
    private var failed = false
    private var failure: String? = null
    private var stopResult: SessionRecordingStopResult? = null

    init {
        writeHeader()
    }

    val filePath: String
        get() = finalFile.path

    val isRecording: Boolean
        get() = synchronized(gate) { !stopped && !failed }

    val frameCount: Int
        get() = synchronized(gate) { frameCountValue }

    val elapsedMs: Long
        get() = maxOf(0L, currentElapsedMs())

    private fun currentElapsedMs(): Long =
        elapsedProvider?.invoke() ?: ((System.nanoTime() - startNanos) / 1_000_000L)

    fun writeFrame(frame: VideoFramePacket): SessionRecordingWriteResult {
        synchronized(gate) {
            if (stopped) {
                return SessionRecordingWriteResult(
                    SessionRecordingWriteStatus.Failed,
                    "The recording is not active.",
                )
            }
            if (failed) {
                return SessionRecordingWriteResult(
                    SessionRecordingWriteStatus.Failed,
                    failure ?: "The recording failed.",
                )
            }
            val output = stream
            if (output == null ||
                frame.data.isEmpty() ||
                frame.data.size > SessionRecordingConstants.MAX_FRAME_BYTES ||
                frame.width <= 0 ||
                frame.height <= 0 ||
                frame.width > 65535 ||
                frame.height > 65535
            ) {
                return SessionRecordingWriteResult(
                    SessionRecordingWriteStatus.Failed,
                    "The frame could not be recorded.",
                )
            }
            if (frameCountValue >= SessionRecordingConstants.MAX_FRAMES) {
                return SessionRecordingWriteResult(
                    SessionRecordingWriteStatus.LimitReached,
                    "The recording reached its maximum length.",
                )
            }
            val recordBytes = 21L + frame.data.size
            if (bytesWritten + recordBytes + 24L > SessionRecordingConstants.MAX_FILE_BYTES) {
                return SessionRecordingWriteResult(
                    SessionRecordingWriteStatus.LimitReached,
                    "The recording reached its maximum file size.",
                )
            }
            val timestampMs = maxOf(lastTimestampMs, maxOf(0L, currentElapsedMs()))
            try {
                output.write(SessionRecordingConstants.RECORD_FRAME)
                output.writeLongLe(timestampMs)
                output.writeIntLe(frame.width)
                output.writeIntLe(frame.height)
                output.writeIntLe(frame.data.size)
                output.write(frame.data)
                frameCountValue += 1
                lastTimestampMs = timestampMs
                bytesWritten += recordBytes
                if (timestampMs - lastFlushMs >= 2000L || frame.data.size >= 512 * 1024) {
                    output.flush()
                    lastFlushMs = timestampMs
                }
                return SessionRecordingWriteResult.Written
            } catch (_: IOException) {
                failed = true
                failure = "The recording could not be written to disk."
                return SessionRecordingWriteResult(SessionRecordingWriteStatus.Failed, failure)
            }
        }
    }

    /** Finishes the recording, writes the footer, and renames the `.part` file to `.drishtirec`. */
    fun stop(): SessionRecordingStopResult {
        synchronized(gate) {
            if (stopped) {
                return stopResult ?: SessionRecordingStopResult(
                    errorMessage = "The recording is not active.",
                )
            }
            stopped = true
            val durationMs = maxOf(0L, currentElapsedMs())
            try {
                if (failed) {
                    closeStreams()
                    tempFile.delete()
                    return finish(
                        SessionRecordingStopResult(
                            errorMessage = failure ?: "The recording failed.",
                            frameCount = frameCountValue,
                            durationMs = durationMs,
                        ),
                    )
                }
                val output = stream
                if (frameCountValue == 0 || output == null) {
                    closeStreams()
                    tempFile.delete()
                    return finish(
                        SessionRecordingStopResult(
                            frameCount = 0,
                            durationMs = durationMs,
                        ),
                    )
                }
                output.write(SessionRecordingConstants.RECORD_FOOTER)
                output.writeLongLe(System.currentTimeMillis())
                output.writeLongLe(durationMs)
                output.writeIntLe(frameCountValue)
                output.flush()
                closeStreams()
                if (finalFile.exists()) {
                    throw IOException("The recording file already exists.")
                }
                try {
                    Files.move(
                        tempFile.toPath(),
                        finalFile.toPath(),
                        StandardCopyOption.ATOMIC_MOVE,
                    )
                } catch (_: AtomicMoveNotSupportedException) {
                    Files.move(tempFile.toPath(), finalFile.toPath())
                }
                val size = finalFile.length()
                return finish(
                    SessionRecordingStopResult(
                        saved = true,
                        filePath = finalFile.path,
                        frameCount = frameCountValue,
                        durationMs = durationMs,
                        sizeBytes = size,
                    ),
                )
            } catch (_: Exception) {
                closeStreams()
                tempFile.delete()
                return finish(
                    SessionRecordingStopResult(
                        errorMessage = "The recording could not be saved.",
                        frameCount = frameCountValue,
                        durationMs = durationMs,
                    ),
                )
            }
        }
    }

    override fun close() {
        stop()
    }

    private fun finish(result: SessionRecordingStopResult): SessionRecordingStopResult {
        stopResult = result
        return result
    }

    private fun writeHeader() {
        val metadata = SessionRecordingMetadata(
            format = SessionRecordingConstants.FORMAT_VERSION,
            appVersion = appVersion,
            hostName = hostName,
            startedUtc = formatUtcMillis(startedUtcMs),
        )
        val metadataBytes = RecordingJson.encodeToString(metadata).toByteArray(Charsets.UTF_8)
        if (metadataBytes.size > SessionRecordingConstants.MAX_METADATA_BYTES) {
            throw IllegalStateException("Recording metadata is too large.")
        }
        val output = stream ?: throw IOException("The recording is not active.")
        output.write(SessionRecordingConstants.MAGIC)
        output.write(SessionRecordingConstants.RECORD_METADATA)
        output.writeIntLe(metadataBytes.size)
        output.write(metadataBytes)
        bytesWritten = SessionRecordingConstants.MAGIC.size + 5L + metadataBytes.size
    }

    private fun closeStreams() {
        try {
            stream?.close()
        } catch (_: Exception) {
            // ignored
        }
        stream = null
    }

    companion object {
        /**
         * Starts writing a new recording. Without [filePath], a timestamped unique
         * `session-YYYYMMDD-HHMMSS.drishtirec` path is created in [destinationDirectory].
         */
        fun start(
            hostName: String,
            destinationDirectory: String? = null,
            appVersion: String? = null,
            startedUtcMs: Long? = null,
            elapsedMilliseconds: (() -> Long)? = null,
            filePath: String? = null,
        ): SessionRecorder {
            val startMs = startedUtcMs ?: System.currentTimeMillis()
            val explicit = filePath?.trim().orEmpty()
            val finalFile: File
            if (explicit.isNotEmpty()) {
                val candidate = File(explicit).absoluteFile
                val parent = candidate.parentFile
                    ?: throw IllegalArgumentException("The recording file path is not valid.")
                ensureDirectory(parent)
                if (candidate.exists()) {
                    throw IOException("The recording file already exists.")
                }
                finalFile = candidate
            } else {
                val directoryPath = destinationDirectory?.trim().orEmpty()
                val directory = if (directoryPath.isEmpty()) {
                    SessionRecordingConstants.defaultDirectory()
                } else {
                    File(directoryPath)
                }.absoluteFile
                ensureDirectory(directory)
                finalFile = File(createUniqueFilePath(directory.path, startMs))
            }
            val tempFile = File(finalFile.path + SessionRecordingConstants.PARTIAL_EXTENSION)
            if (tempFile.exists()) {
                throw IOException("The recording file already exists.")
            }
            var output: BufferedOutputStream? = null
            try {
                if (!tempFile.createNewFile()) {
                    throw IOException("The recording file already exists.")
                }
                output = BufferedOutputStream(FileOutputStream(tempFile), 256 * 1024)
                val recorder = SessionRecorder(
                    finalFile = finalFile,
                    stream = output,
                    hostName = hostName.trim(),
                    appVersion = appVersion?.trim().orEmpty(),
                    startedUtcMs = startMs,
                    elapsedProvider = elapsedMilliseconds,
                )
                output = null
                return recorder
            } catch (error: Exception) {
                try {
                    output?.close()
                } catch (_: Exception) {
                    // ignored
                }
                tryDelete(tempFile)
                throw error
            }
        }

        fun ensureExtension(path: String): String =
            if (path.endsWith(SessionRecordingConstants.FILE_EXTENSION, ignoreCase = true)) {
                path
            } else {
                path + SessionRecordingConstants.FILE_EXTENSION
            }

        /** Builds a collision-free `session-YYYYMMDD-HHMMSS.drishtirec` path (with -2, -3 suffixes). */
        fun createUniqueFilePath(directory: String, startedUtcMs: Long): String {
            val formatter = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US)
            formatter.timeZone = TimeZone.getDefault()
            val baseName = "session-" + formatter.format(Date(startedUtcMs))
            for (attempt in 1 until 10_000) {
                val suffix = if (attempt == 1) "" else "-$attempt"
                val candidate = File(
                    directory,
                    baseName + suffix + SessionRecordingConstants.FILE_EXTENSION,
                )
                val partial = File(candidate.path + SessionRecordingConstants.PARTIAL_EXTENSION)
                if (!candidate.exists() && !partial.exists()) {
                    return candidate.path
                }
            }
            val unique = UUID.randomUUID().toString().replace("-", "")
            return File(
                directory,
                baseName + "-" + unique + SessionRecordingConstants.FILE_EXTENSION,
            ).path
        }

        private fun ensureDirectory(directory: File) {
            if (directory.isDirectory) return
            if (!directory.mkdirs() && !directory.isDirectory) {
                throw IOException("Could not create the recordings folder.")
            }
        }

        private fun tryDelete(file: File) {
            try {
                if (file.exists()) file.delete()
            } catch (_: Exception) {
                // Best effort cleanup.
            }
        }
    }
}

/** Reader/validator for `.drishtirec` files (metadata, frame index, frame payloads). */
class SessionRecordingFile private constructor(
    val filePath: String,
    val metadata: SessionRecordingMetadata,
    val frames: List<SessionRecordingFrameInfo>,
    val endedUtcMs: Long,
    val durationMs: Long,
    val sizeBytes: Long,
) {
    fun readFrameData(index: Int): ByteArray {
        require(index in frames.indices) { "Frame index is out of range." }
        val frame = frames[index]
        RandomAccessFile(File(filePath), "r").use { stream ->
            stream.seek(frame.offset)
            return stream.readExact(frame.length)
        }
    }

    /** Opens a reusable random-access reader to avoid reopening the file for every frame. */
    fun openFrameReader(): FrameReader = FrameReader(File(filePath), frames)

    class FrameReader internal constructor(
        file: File,
        private val frames: List<SessionRecordingFrameInfo>,
    ) : Closeable {
        private val stream = RandomAccessFile(file, "r")

        fun readFrameData(index: Int): ByteArray {
            require(index in frames.indices) { "Frame index is out of range." }
            val frame = frames[index]
            stream.seek(frame.offset)
            return stream.readExact(frame.length)
        }

        override fun close() {
            stream.close()
        }
    }

    companion object {
        private const val MAX_ACCEPTED_FILE_BYTES =
            SessionRecordingConstants.MAX_FILE_BYTES + 1024L * 1024L

        fun open(filePath: String): SessionRecordingFile {
            if (filePath.isBlank()) {
                throw IllegalArgumentException("A recording file path is required.")
            }
            val file = File(filePath).absoluteFile
            try {
                RandomAccessFile(file, "r").use { stream ->
                    val fileLength = stream.length()
                    if (fileLength > MAX_ACCEPTED_FILE_BYTES) {
                        throw InvalidRecordingException("The recording file is too large.")
                    }
                    val magic = stream.readExact(SessionRecordingConstants.MAGIC.size)
                    if (!magic.contentEquals(SessionRecordingConstants.MAGIC)) {
                        throw InvalidRecordingException("The file is not a Drishti Remote recording.")
                    }
                    val kind = stream.read()
                    if (kind != SessionRecordingConstants.RECORD_METADATA) {
                        throw InvalidRecordingException("The recording metadata is missing.")
                    }
                    val metadataLength = stream.readIntLe()
                    if (metadataLength <= 0 ||
                        metadataLength > SessionRecordingConstants.MAX_METADATA_BYTES
                    ) {
                        throw InvalidRecordingException("The recording metadata is not valid.")
                    }
                    val metadataBytes = stream.readExact(metadataLength)
                    val rawMetadata = try {
                        RecordingJson.decodeFromString<SessionRecordingMetadata>(
                            String(metadataBytes, Charsets.UTF_8),
                        )
                    } catch (_: Exception) {
                        throw InvalidRecordingException("The recording metadata is not valid.")
                    }
                    if (rawMetadata.format != SessionRecordingConstants.FORMAT_VERSION) {
                        throw InvalidRecordingException(
                            "This recording was made by an unsupported version.",
                        )
                    }
                    val metadata = rawMetadata.copy(
                        appVersion = rawMetadata.appVersion.trim(),
                        hostName = rawMetadata.hostName.trim(),
                    )
                    try {
                        metadata.startedUtcMs
                    } catch (_: Exception) {
                        throw InvalidRecordingException("The recording metadata is not valid.")
                    }

                    val frames = ArrayList<SessionRecordingFrameInfo>()
                    var lastTimestampMs = 0L
                    while (true) {
                        val recordKind = stream.read()
                        if (recordKind < 0) {
                            throw InvalidRecordingException(
                                "The recording is incomplete or damaged (missing footer).",
                            )
                        }
                        if (recordKind == SessionRecordingConstants.RECORD_FOOTER) {
                            val endedUnixMs = stream.readLongLe()
                            val durationMs = stream.readLongLe()
                            val frameCount = stream.readIntLe()
                            if (frameCount != frames.size || durationMs < 0L) {
                                throw InvalidRecordingException("The recording footer is not valid.")
                            }
                            try {
                                Instant.ofEpochMilli(endedUnixMs)
                            } catch (_: DateTimeException) {
                                throw InvalidRecordingException("The recording footer is not valid.")
                            }
                            if (stream.read() != -1) {
                                throw InvalidRecordingException(
                                    "The recording contains unexpected trailing data.",
                                )
                            }
                            val effectiveDuration = maxOf(
                                durationMs,
                                if (frames.isNotEmpty()) frames.last().timestampMs else 0L,
                            )
                            return SessionRecordingFile(
                                filePath = file.path,
                                metadata = metadata,
                                frames = frames.toList(),
                                endedUtcMs = endedUnixMs,
                                durationMs = effectiveDuration,
                                sizeBytes = fileLength,
                            )
                        }
                        if (recordKind != SessionRecordingConstants.RECORD_FRAME) {
                            throw InvalidRecordingException("The recording contains an unknown record.")
                        }
                        if (frames.size >= SessionRecordingConstants.MAX_FRAMES) {
                            throw InvalidRecordingException("The recording contains too many frames.")
                        }
                        val timestampMs = stream.readLongLe()
                        val width = stream.readIntLe()
                        val height = stream.readIntLe()
                        val dataLength = stream.readIntLe()
                        if (timestampMs < 0L ||
                            timestampMs < lastTimestampMs ||
                            width <= 0 ||
                            height <= 0 ||
                            width > 65535 ||
                            height > 65535 ||
                            dataLength <= 0 ||
                            dataLength > SessionRecordingConstants.MAX_FRAME_BYTES
                        ) {
                            throw InvalidRecordingException(
                                "The recording contains an invalid frame header.",
                            )
                        }
                        val offset = stream.filePointer
                        if (offset + dataLength > fileLength) {
                            throw InvalidRecordingException("The recording is incomplete or damaged.")
                        }
                        frames.add(
                            SessionRecordingFrameInfo(
                                timestampMs = timestampMs,
                                width = width,
                                height = height,
                                offset = offset,
                                length = dataLength,
                            ),
                        )
                        lastTimestampMs = timestampMs
                        stream.seek(offset + dataLength)
                    }
                }
            } catch (error: InvalidRecordingException) {
                throw error
            } catch (error: EOFException) {
                throw InvalidRecordingException("The recording is incomplete or damaged.")
            }
        }

        /** Reads only the header metadata and file size for fast listings. */
        fun tryReadSummary(filePath: String): SessionRecordingSummary? {
            if (filePath.isBlank()) return null
            return try {
                val file = File(filePath).absoluteFile
                if (!file.isFile) return null
                RandomAccessFile(file, "r").use { stream ->
                    val length = stream.length()
                    if (length < SessionRecordingConstants.MAGIC.size + 5L) return null
                    val magic = stream.readExact(SessionRecordingConstants.MAGIC.size)
                    if (!magic.contentEquals(SessionRecordingConstants.MAGIC)) return null
                    val kind = stream.read()
                    if (kind != SessionRecordingConstants.RECORD_METADATA) return null
                    val metadataLength = stream.readIntLe()
                    if (metadataLength <= 0 ||
                        metadataLength > SessionRecordingConstants.MAX_METADATA_BYTES
                    ) {
                        return null
                    }
                    val metadata = RecordingJson.decodeFromString<SessionRecordingMetadata>(
                        String(stream.readExact(metadataLength), Charsets.UTF_8),
                    )
                    if (metadata.format != SessionRecordingConstants.FORMAT_VERSION) return null
                    val startedUtcMs = metadata.startedUtcMs
                    SessionRecordingSummary(
                        filePath = file.path,
                        fileName = file.name,
                        hostName = metadata.hostName.trim(),
                        startedUtcMs = startedUtcMs,
                        sizeBytes = length,
                    )
                }
            } catch (_: Exception) {
                null
            }
        }
    }
}
