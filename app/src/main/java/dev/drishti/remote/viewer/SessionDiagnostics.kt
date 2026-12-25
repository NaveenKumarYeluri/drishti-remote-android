package dev.drishti.remote.viewer

import dev.drishti.core.session.ConnectionQuality
import dev.drishti.core.session.ConnectionQualityRules
import dev.drishti.remote.data.SessionFormat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/** Snapshot of a viewer session's connection and stream health, printable for clipboard reports. */
data class SessionDiagnostics(
    val appVersion: String = "unknown",
    val hostName: String = "unknown",
    val transport: String = "unknown",
    val authentication: String = "unknown",
    val connected: Boolean = false,
    val roundTripMs: Int = 0,
    val frameWidth: Int = 0,
    val frameHeight: Int = 0,
    val fps: Int = 0,
    val framesReceived: Long = 0L,
    val bytesReceived: Long = 0L,
    val durationMs: Long = 0L,
    val generatedAtMs: Long = 0L,
) {
    val quality: ConnectionQuality
        get() = ConnectionQualityRules.classify(roundTripMs)

    /** Plain-text report suitable for pasting into a bug report or chat; no secrets included. */
    fun toText(): String = buildString {
        val qualityLabel = ConnectionQualityRules.label(quality)
        appendLine("Drishti Remote session diagnostics")
        appendLine("Generated: ${formatUtc(generatedAtMs)}")
        appendLine("App version: ${appVersion.ifBlank { "unknown" }}")
        appendLine("Status: ${if (connected) "Connected" else "Disconnected"}")
        appendLine("Host: ${hostName.ifBlank { "unknown" }}")
        appendLine("Transport: ${transport.ifBlank { "unknown" }}")
        appendLine("Authentication: ${authentication.ifBlank { "unknown" }}")
        appendLine(
            if (roundTripMs > 0) {
                "Quality: $qualityLabel (RTT $roundTripMs ms)"
            } else {
                "Quality: Unknown (no ping response yet)"
            },
        )
        appendLine(
            if (frameWidth > 0 && frameHeight > 0) {
                "Stream: ${frameWidth}x$frameHeight at $fps fps"
            } else {
                "Stream: waiting for video"
            },
        )
        appendLine("Received: $framesReceived frames, ${SessionFormat.bytes(bytesReceived)}")
        appendLine("Duration: ${formatDuration(durationMs)}")
    }.trimEnd()

    companion object {
        fun formatUtc(epochMs: Long): String {
            val formatter = SimpleDateFormat("yyyy-MM-dd HH:mm:ss 'UTC'", Locale.US)
            formatter.timeZone = TimeZone.getTimeZone("UTC")
            return formatter.format(Date(epochMs.coerceAtLeast(0L)))
        }

        fun formatDuration(durationMs: Long): String {
            val totalSeconds = (durationMs.coerceAtLeast(0L) / 1_000L)
            val hours = totalSeconds / 3_600L
            val minutes = (totalSeconds % 3_600L) / 60L
            val seconds = totalSeconds % 60L
            return String.format(Locale.US, "%02d:%02d:%02d", hours, minutes, seconds)
        }
    }
}
