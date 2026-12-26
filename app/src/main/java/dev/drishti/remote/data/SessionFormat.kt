package dev.drishti.remote.data

import java.util.Locale

/** Human-readable formatting for session history values. */
object SessionFormat {
    /** History route label; a relay session upgraded to direct UDP is shown as Direct P2P. */
    fun routeLabel(route: ConnectionRoute, p2p: Boolean = false): String =
        if (p2p) "Direct P2P" else route.label

    fun duration(durationMs: Long): String {
        val totalSeconds = (durationMs / 1_000L).coerceAtLeast(0L)
        val hours = totalSeconds / 3_600L
        val minutes = (totalSeconds % 3_600L) / 60L
        val seconds = totalSeconds % 60L
        return when {
            hours > 0L -> "${hours}h ${minutes}m"
            minutes > 0L -> "${minutes}m ${seconds}s"
            else -> "${seconds}s"
        }
    }

    fun bytes(count: Long): String {
        val value = count.coerceAtLeast(0L)
        if (value < 1_024L) {
            return "$value B"
        }
        val units = arrayOf("KB", "MB", "GB", "TB")
        var size = value.toDouble() / 1_024.0
        var unitIndex = 0
        while (size >= 1_024.0 && unitIndex < units.lastIndex) {
            size /= 1_024.0
            unitIndex += 1
        }
        val format = if (size >= 100.0) "%.0f %s" else "%.1f %s"
        return String.format(Locale.US, format, size, units[unitIndex])
    }
}
