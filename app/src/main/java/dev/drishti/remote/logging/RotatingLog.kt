package dev.drishti.remote.logging

import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/** One retained log file with display metadata. */
data class LogFileDetail(
    val file: File,
    val sizeBytes: Long,
    val lastModifiedMs: Long,
)

/**
 * Small privacy-conscious rolling text log mirroring the Windows `RotatingLogWriter`: each line
 * is a single timestamped UTF-8 entry with control characters flattened so callers cannot inject
 * extra lines. When the active file reaches [maxFileBytes] it rolls to `drishti.1.log` and older
 * files shift up, keeping only [maxFiles] files. Failures are swallowed so logging never breaks a
 * session or the UI.
 */
class RotatingLog(
    directory: File,
    private val maxFileBytes: Long = DEFAULT_MAX_FILE_BYTES,
    private val maxFiles: Int = DEFAULT_MAX_FILES,
) {
    private val gate = Any()
    val directory: File = directory.absoluteFile

    init {
        require(directory.path.isNotBlank()) { "A log directory is required." }
        require(maxFileBytes > 0L) { "The log size limit must be positive." }
        require(maxFiles > 0) { "At least one log file must be kept." }
    }

    val activeLogFile: File
        get() = File(this.directory, ACTIVE_FILE_NAME)

    fun info(category: String, message: String) = write("INFO", category, message)

    fun warn(category: String, message: String) = write("WARN", category, message)

    fun error(category: String, message: String, throwable: Throwable? = null) =
        write("ERROR", category, message, throwable)

    fun write(level: String, category: String, message: String, throwable: Throwable? = null) {
        val normalizedLevel = level.trim().uppercase(Locale.US).ifEmpty { "INFO" }.take(5)
        val line = formatLine(
            timestampMs = System.currentTimeMillis(),
            level = normalizedLevel,
            category = category,
            message = message,
            throwable = throwable,
        )
        val lineBytes = line.toByteArray(Charsets.UTF_8).size + 1
        synchronized(gate) {
            try {
                directory.mkdirs()
                rollIfNeeded(lineBytes)
                activeLogFile.appendText(line + "\n", Charsets.UTF_8)
            } catch (_: Exception) {
                // Logging must never break a session or the UI.
            }
        }
    }

    /** Existing log files ordered from oldest to newest (rotated files first, active last). */
    fun logFiles(): List<File> = synchronized(gate) {
        val files = ArrayList<File>(maxFiles)
        for (index in maxFiles - 1 downTo 1) {
            val rotated = rotatedFile(index)
            if (rotated.isFile) files.add(rotated)
        }
        if (activeLogFile.isFile) files.add(activeLogFile)
        files
    }

    /** Retained log files with size and last-modified metadata, newest first. */
    fun logFileDetails(): List<LogFileDetail> = synchronized(gate) {
        logFiles()
            .map { file -> LogFileDetail(file, file.length(), file.lastModified()) }
            .sortedByDescending { it.lastModifiedMs }
    }

    /** Deletes every retained log file. Returns the number of files removed. */
    fun deleteAll(): Int = synchronized(gate) {
        var removed = 0
        for (file in logFiles()) {
            try {
                if (file.delete()) removed++
            } catch (_: Exception) {
                // Best effort; skip files that cannot be removed right now.
            }
        }
        removed
    }

    /**
     * Deletes rotated files older than [cutoffMs] and removes older lines from the active log.
     * Returns the number of files removed or trimmed.
     */
    fun deleteOlderThan(cutoffMs: Long): Int = synchronized(gate) {
        var changed = 0
        for (file in logFiles()) {
            try {
                if (file.canonicalPath == activeLogFile.canonicalPath) {
                    val lines = file.readLines(Charsets.UTF_8)
                    val kept = ArrayList<String>(lines.size)
                    var removed = 0
                    for (line in lines) {
                        val timestamp = parseLineTimestampMs(line)
                        if (timestamp != null && timestamp < cutoffMs) {
                            removed++
                        } else {
                            kept.add(line)
                        }
                    }
                    if (removed > 0) {
                        changed++
                        if (kept.isEmpty()) {
                            file.delete()
                        } else {
                            file.writeText(kept.joinToString("\n") + "\n", Charsets.UTF_8)
                        }
                    }
                } else if (file.lastModified() < cutoffMs) {
                    if (file.delete()) changed++
                }
            } catch (_: Exception) {
                // Best effort; logging must never break the UI.
            }
        }
        changed
    }

    /**
     * Keeps the newest [keepCount] log files (including the active log) and deletes older
     * rotated files. Returns the number of files removed.
     */
    fun keepLatestFiles(keepCount: Int): Int = synchronized(gate) {
        val keep = keepCount.coerceIn(1, maxFiles)
        if (keep >= maxFiles) {
            return@synchronized 0
        }
        var removed = 0
        for (index in keep until maxFiles) {
            val file = rotatedFile(index)
            try {
                if (file.isFile && file.delete()) removed++
            } catch (_: Exception) {
                // Best effort.
            }
        }
        removed
    }

    /** Builds a single text report containing all retained log files. */
    fun buildReport(exportedAtMs: Long = System.currentTimeMillis(), appVersion: String? = null): String =
        synchronized(gate) {
            val files = logFiles()
            buildString {
                appendLine("Drishti Remote logs")
                appendLine("Exported: ${formatUtc(exportedAtMs)}")
                if (!appVersion.isNullOrBlank()) {
                    appendLine("App version: ${clean(appVersion, 64)}")
                }
                appendLine("Files: ${files.size}")
                if (files.isEmpty()) {
                    appendLine()
                    appendLine("(no log entries yet)")
                } else {
                    for (file in files) {
                        appendLine()
                        appendLine("----- ${file.name} -----")
                        val content = try {
                            file.readText(Charsets.UTF_8)
                        } catch (_: Exception) {
                            "(could not read this log file)\n"
                        }
                        append(content.trimEnd())
                        appendLine()
                    }
                }
            }.trimEnd().toString()
        }

    private fun rollIfNeeded(nextLineBytes: Int) {
        val active = activeLogFile
        if (!active.isFile || active.length() == 0L || active.length() + nextLineBytes <= maxFileBytes) {
            return
        }
        if (maxFiles == 1) {
            active.delete()
            return
        }
        val oldest = rotatedFile(maxFiles - 1)
        if (oldest.isFile) oldest.delete()
        for (index in maxFiles - 2 downTo 1) {
            val source = rotatedFile(index)
            if (source.isFile) {
                val target = rotatedFile(index + 1)
                if (target.exists()) target.delete()
                source.renameTo(target)
            }
        }
        val first = rotatedFile(1)
        if (first.exists()) first.delete()
        active.renameTo(first)
    }

    private fun rotatedFile(index: Int): File = File(directory, "drishti.$index.log")

    companion object {
        const val DEFAULT_MAX_FILE_BYTES: Long = 512L * 1024L
        const val DEFAULT_MAX_FILES: Int = 5
        const val ACTIVE_FILE_NAME: String = "drishti.log"
        private const val MAX_CATEGORY_LENGTH = 32
        private const val MAX_MESSAGE_LENGTH = 2_000

        private fun formatLine(
            timestampMs: Long,
            level: String,
            category: String,
            message: String,
            throwable: Throwable?,
        ): String = buildString {
            append('[').append(formatUtcMillis(timestampMs)).append("] [")
            append(level.padEnd(5)).append("] [")
            append(clean(category.ifBlank { "App" }, MAX_CATEGORY_LENGTH)).append("] ")
            append(clean(message, MAX_MESSAGE_LENGTH))
            if (throwable != null) {
                append(" | ").append(throwable.javaClass.simpleName)
                val detail = clean(throwable.message.orEmpty(), 500)
                if (detail.isNotEmpty()) {
                    append(": ").append(detail)
                }
            }
        }

        private fun clean(text: String, maxLength: Int): String = buildString {
            for (ch in text) {
                if (length >= maxLength) break
                append(if (ch.isISOControl()) ' ' else ch)
            }
        }.trim()

        private val utcMillisFormatter: ThreadLocal<SimpleDateFormat> = object : ThreadLocal<SimpleDateFormat>() {
            override fun initialValue(): SimpleDateFormat =
                SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US).apply {
                    timeZone = TimeZone.getTimeZone("UTC")
                }
        }

        private val utcMillisParser: ThreadLocal<SimpleDateFormat> = object : ThreadLocal<SimpleDateFormat>() {
            override fun initialValue(): SimpleDateFormat =
                SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US).apply {
                    timeZone = TimeZone.getTimeZone("UTC")
                    isLenient = false
                }
        }

        private val utcDisplayFormatter: ThreadLocal<SimpleDateFormat> = object : ThreadLocal<SimpleDateFormat>() {
            override fun initialValue(): SimpleDateFormat =
                SimpleDateFormat("yyyy-MM-dd HH:mm:ss 'UTC'", Locale.US).apply {
                    timeZone = TimeZone.getTimeZone("UTC")
                }
        }

        private fun formatUtcMillis(timestampMs: Long): String =
            utcMillisFormatter.get()!!.format(Date(timestampMs.coerceAtLeast(0L)))

        internal fun parseLineTimestampMs(line: String): Long? {
            if (line.length < 26 || line[0] != '[' || line[25] != ']') {
                return null
            }
            return try {
                utcMillisParser.get()!!.parse(line.substring(1, 25))?.time
            } catch (_: Exception) {
                null
            }
        }

        fun formatUtc(timestampMs: Long): String =
            utcDisplayFormatter.get()!!.format(Date(timestampMs.coerceAtLeast(0L)))
    }
}
