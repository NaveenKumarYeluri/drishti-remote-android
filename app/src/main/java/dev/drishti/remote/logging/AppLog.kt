package dev.drishti.remote.logging

import android.content.Context
import java.io.File
import java.io.OutputStream

/**
 * App-wide rotating log facade. Call [initialize] once at startup; before that writes are no-ops.
 * Log only operational metadata: never passwords, one-time codes, SRP material, clipboard/chat
 * contents, screen contents or file bytes.
 */
object AppLog {
    @Volatile
    private var writer: RotatingLog? = null

    fun initialize(
        context: Context,
        maxFileBytes: Long = RotatingLog.DEFAULT_MAX_FILE_BYTES,
        maxFiles: Int = RotatingLog.DEFAULT_MAX_FILES,
    ) {
        val target = directory(context)
        val log = RotatingLog(target, maxFileBytes, maxFiles)
        try {
            target.mkdirs()
        } catch (_: Exception) {
            // The writer retries when writing; logging must not block startup.
        }
        writer = log
    }

    /** App-private log folder: `<filesDir>/logs` (no external storage permission needed). */
    fun directory(context: Context): File =
        File(context.applicationContext.filesDir, "logs")

    fun info(category: String, message: String) {
        writer?.info(category, message)
    }

    fun warn(category: String, message: String) {
        writer?.warn(category, message)
    }

    fun error(category: String, message: String, throwable: Throwable? = null) {
        writer?.error(category, message, throwable)
    }

    fun buildReport(context: Context, appVersion: String? = null): String {
        val log = writer ?: RotatingLog(directory(context))
        return log.buildReport(appVersion = appVersion)
    }

    /** Writes the combined report to a user-chosen document (SAF export). */
    fun writeReport(
        context: Context,
        output: OutputStream,
        appVersion: String? = null,
    ) {
        output.use { stream ->
            stream.write((buildReport(context, appVersion) + "\n").toByteArray(Charsets.UTF_8))
            stream.flush()
        }
    }

    fun logFileDetails(context: Context): List<LogFileDetail> = current(context).logFileDetails()

    fun deleteAll(context: Context): Int = current(context).deleteAll()

    fun deleteOlderThan(context: Context, days: Int, nowMs: Long = System.currentTimeMillis()): Int {
        if (days <= 0) return 0
        val cutoffMs = nowMs - days.toLong() * 24L * 60L * 60L * 1000L
        return current(context).deleteOlderThan(cutoffMs)
    }

    fun keepLatestFiles(context: Context, keepCount: Int): Int =
        current(context).keepLatestFiles(keepCount)

    private fun current(context: Context): RotatingLog =
        writer ?: RotatingLog(directory(context))
}
