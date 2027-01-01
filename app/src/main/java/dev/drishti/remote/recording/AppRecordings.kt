package dev.drishti.remote.recording

import android.content.Context
import android.os.Environment
import dev.drishti.core.recording.SessionRecordingConstants
import dev.drishti.core.recording.SessionRecordingFile
import dev.drishti.remote.data.AppSettings
import dev.drishti.remote.data.SessionFormat
import java.io.File
import java.io.IOException
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Local-only recordings folder helpers and recent-recordings listing rules. */
object AppRecordings {
    const val MAX_ROWS = 50

    private val startedFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm", Locale.US)

    /**
     * Default app-specific folder for session recordings:
     * `<external files>/Movies/DrishtiRemote/Recordings`, or an app-private fallback when shared
     * storage is unavailable. No storage permission is required.
     */
    fun defaultDirectory(context: Context): File {
        val appContext = context.applicationContext
        val external = appContext.getExternalFilesDir(Environment.DIRECTORY_MOVIES)
        val base = external ?: File(appContext.filesDir, "recordings")
        return File(File(base, "DrishtiRemote"), "Recordings")
    }

    fun formatStarted(startedUtcMs: Long): String =
        startedFormatter.format(
            Instant.ofEpochMilli(startedUtcMs).atZone(ZoneId.systemDefault()),
        )
}

/** One valid `.drishtirec` file shown in Settings. */
data class RecordingRow(
    val filePath: String,
    val fileName: String,
    val hostName: String,
    val startedUtcMs: Long,
    val sizeBytes: Long,
) {
    val startedText: String
        get() = AppRecordings.formatStarted(startedUtcMs)

    val sizeText: String
        get() = SessionFormat.bytes(sizeBytes)

    val detailText: String
        get() = if (hostName.isBlank()) {
            "$startedText \u2022 $sizeText"
        } else {
            "$hostName \u2022 $startedText \u2022 $sizeText"
        }
}

/** UI state for the Settings "Recordings" card. */
data class RecordingsUiState(
    val directoryPath: String = "",
    val items: List<RecordingRow> = emptyList(),
    val totalCount: Int = 0,
    val limit: Int = AppSettings.DEFAULT_RECORDING_LIST_LIMIT,
    val statusMessage: String = "",
    val isStatusError: Boolean = false,
    val exportingPath: String = "",
    val exportProgressPercent: Int = 0,
) {
    val hasItems: Boolean get() = items.isNotEmpty()
    val isEmpty: Boolean get() = items.isEmpty()
    val hasStatus: Boolean get() = statusMessage.isNotEmpty()
    val isTruncated: Boolean get() = totalCount > items.size
    val isExporting: Boolean get() = exportingPath.isNotEmpty()
    val summaryText: String
        get() = when {
            items.isEmpty() -> ""
            isTruncated ->
                "Showing the latest ${items.size} of $totalCount recordings. Older recordings are still in the folder."
            else -> "Showing ${items.size} recording${if (items.size == 1) "" else "s"}."
        }
}

/** One page of recent recordings plus the total number of valid files in the folder. */
data class RecordingsPage(
    val items: List<RecordingRow>,
    val totalCount: Int,
)

/** Lists recent valid `.drishtirec` recordings newest first, capped at the configured limit. */
object RecordingsList {
    fun load(directory: File, limit: Int = AppSettings.DEFAULT_RECORDING_LIST_LIMIT): RecordingsPage {
        if (!directory.isDirectory) {
            return RecordingsPage(emptyList(), 0)
        }
        val files = directory.listFiles { file ->
            file.isFile && file.name.endsWith(SessionRecordingConstants.FILE_EXTENSION, ignoreCase = true)
        } ?: throw IOException("Could not read the recordings folder.")
        val rows = ArrayList<RecordingRow>(files.size)
        for (file in files) {
            val summary = SessionRecordingFile.tryReadSummary(file.path) ?: continue
            rows.add(
                RecordingRow(
                    filePath = summary.filePath,
                    fileName = summary.fileName,
                    hostName = summary.hostName,
                    startedUtcMs = summary.startedUtcMs,
                    sizeBytes = summary.sizeBytes,
                ),
            )
        }
        val sorted = rows.sortedWith(
            compareByDescending<RecordingRow> { it.startedUtcMs }
                .thenComparator { a, b ->
                    String.CASE_INSENSITIVE_ORDER.compare(b.fileName, a.fileName)
                },
        )
        val capped = sorted.take(AppSettings.normalizeRecordingListLimit(limit))
        return RecordingsPage(capped, sorted.size)
    }
}
