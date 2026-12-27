package dev.drishti.remote.host

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import dev.drishti.remote.logging.AppLog

/**
 * Temporarily extends the system screen-off timeout while Android hosting is active so the
 * phone does not auto-lock when Drishti is minimized to use another app. Requires the
 * user-granted WRITE_SETTINGS special access. Manual power/lock still stops MediaProjection on
 * Android 15 QPR1+/16 and cannot be prevented by this helper.
 */
object HostScreenTimeout {
    private const val PREFS = "host_screen_timeout"
    private const val KEY_ORIGINAL = "original_timeout_ms"

    fun canWrite(context: Context): Boolean = try {
        Settings.System.canWrite(context)
    } catch (_: Exception) {
        false
    }

    fun openPermissionSettings(context: Context) {
        try {
            val intent = Intent(
                Settings.ACTION_MANAGE_WRITE_SETTINGS,
                Uri.parse("package:${context.packageName}"),
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
        } catch (_: Exception) {
            try {
                context.startActivity(
                    Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                )
            } catch (_: Exception) {
                // Best effort; the Host screen explains the permission.
            }
        }
    }

    /**
     * Saves the original timeout on first use and sets the screen timeout to its maximum while
     * hosting. Returns true when the timeout is currently extended.
     */
    fun enable(context: Context): Boolean {
        if (!canWrite(context)) {
            return false
        }
        return try {
            val resolver = context.contentResolver
            val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            if (!prefs.contains(KEY_ORIGINAL)) {
                val current = Settings.System.getInt(
                    resolver,
                    Settings.System.SCREEN_OFF_TIMEOUT,
                    DEFAULT_TIMEOUT_MS,
                )
                prefs.edit().putInt(KEY_ORIGINAL, current).apply()
            }
            Settings.System.putInt(
                resolver,
                Settings.System.SCREEN_OFF_TIMEOUT,
                EXTENDED_TIMEOUT_MS,
            )
            true
        } catch (e: Exception) {
            AppLog.warn(
                "Host",
                "Could not extend screen timeout: ${e.javaClass.simpleName}: ${e.message}",
            )
            false
        }
    }

    /** Restores the saved timeout if a hosting session extended it. Safe to call repeatedly. */
    fun restore(context: Context) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (!prefs.contains(KEY_ORIGINAL)) {
            return
        }
        if (!canWrite(context)) {
            return
        }
        try {
            val original = prefs.getInt(KEY_ORIGINAL, DEFAULT_TIMEOUT_MS)
            Settings.System.putInt(
                context.contentResolver,
                Settings.System.SCREEN_OFF_TIMEOUT,
                original.coerceAtLeast(1),
            )
            prefs.edit().remove(KEY_ORIGINAL).apply()
        } catch (e: Exception) {
            AppLog.warn(
                "Host",
                "Could not restore screen timeout: ${e.javaClass.simpleName}: ${e.message}",
            )
            // Leave the original value saved for a later retry.
        }
    }

    /** Restores a timeout left extended by a previous crashed/force-stopped hosting session. */
    fun restoreIfStale(context: Context) = restore(context)

    private const val DEFAULT_TIMEOUT_MS = 30_000
    private const val EXTENDED_TIMEOUT_MS = 24 * 60 * 60 * 1000 // 24 hours
}
