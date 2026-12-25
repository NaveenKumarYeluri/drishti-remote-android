package dev.drishti.remote.update

import dev.drishti.remote.data.UpdateFrequency
import dev.drishti.remote.data.UpdatePreferences
import java.net.URI
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Pure update scheduling, checksum and asset-safety rules shared by the updater and tests. */
object UpdateRules {
    const val DAY_MS: Long = 24L * 60L * 60L * 1000L
    const val MAX_APK_BYTES: Long = 512L * 1024L * 1024L
    const val MAX_RELEASE_NOTES_CHARS: Int = 4_000
    private const val MAX_CHECKSUM_BYTES: Int = 4_096
    private val HEX_64 = Regex("^[0-9a-fA-F]{64}$")

    fun intervalMs(frequency: UpdateFrequency, customDays: Int): Long =
        frequency.intervalDays(customDays).toLong() * DAY_MS

    fun isDue(
        lastCheckedAtMs: Long,
        frequency: UpdateFrequency,
        customDays: Int,
        nowMs: Long,
    ): Boolean {
        if (lastCheckedAtMs <= 0L) return true
        if (nowMs <= lastCheckedAtMs) return false
        return nowMs - lastCheckedAtMs >= intervalMs(frequency, customDays)
    }

    /** Automatic checks require the opt-in toggle; manual checks never go through this. */
    fun shouldAutoCheck(preferences: UpdatePreferences, nowMs: Long): Boolean {
        if (!preferences.autoUpdateEnabled) return false
        return isDue(
            lastCheckedAtMs = preferences.lastCheckedAt,
            frequency = preferences.frequency,
            customDays = preferences.customDays,
            nowMs = nowMs,
        )
    }

    fun formatLastChecked(lastCheckedAtMs: Long): String {
        if (lastCheckedAtMs <= 0L) return "Never checked"
        val formatter = SimpleDateFormat("MMM d, HH:mm", Locale.US)
        return "Last checked ${formatter.format(Date(lastCheckedAtMs))}"
    }

    fun parseChecksum(text: String): String? {
        val firstLine = text.trim().lineSequence().firstOrNull()?.trim().orEmpty()
        if (firstLine.isEmpty()) return null
        val token = firstLine.split(Regex("\\s+")).firstOrNull().orEmpty()
        if (!HEX_64.matches(token)) return null
        return token.lowercase(Locale.US)
    }

    fun isAllowedAssetUrl(url: String): Boolean {
        val uri = try {
            URI(url.trim())
        } catch (_: Exception) {
            return false
        }
        if (!uri.scheme.equals("https", ignoreCase = true)) return false
        if (uri.userInfo != null) return false
        val host = uri.host?.lowercase(Locale.US) ?: return false
        return host == "github.com" ||
            host == "api.github.com" ||
            host.endsWith(".githubusercontent.com")
    }

    fun maxChecksumBytes(): Int = MAX_CHECKSUM_BYTES
}
