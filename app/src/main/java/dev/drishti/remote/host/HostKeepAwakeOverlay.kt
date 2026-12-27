package dev.drishti.remote.host

import android.content.Context
import android.content.Intent
import android.graphics.PixelFormat
import android.net.Uri
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import dev.drishti.remote.logging.AppLog

/**
 * Keeps the screen awake while Android hosting is active, even when Drishti is minimized and
 * another app is on screen, by holding a tiny non-touchable transparent overlay window with
 * FLAG_KEEP_SCREEN_ON. Requires the user-granted "Display over other apps"
 * (SYSTEM_ALERT_WINDOW) special access. Manual power/lock still stops MediaProjection on
 * Android 15 QPR1+/16 and cannot be prevented by this overlay.
 */
class HostKeepAwakeOverlay(private val context: Context) {
    private var view: View? = null
    private var windowManager: WindowManager? = null

    fun enable(): Boolean {
        if (view != null) {
            return true
        }
        if (!canDrawOverlays(context)) {
            return false
        }
        return try {
            val manager = context.getSystemService(WindowManager::class.java) ?: return false
            val overlay = View(context)
            val params = WindowManager.LayoutParams(
                1,
                1,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                    WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON,
                PixelFormat.TRANSLUCENT,
            ).apply {
                gravity = Gravity.TOP or Gravity.START
                x = 0
                y = 0
            }
            manager.addView(overlay, params)
            view = overlay
            windowManager = manager
            true
        } catch (e: Exception) {
            AppLog.warn(
                "Host",
                "Could not show keep-awake overlay: ${e.javaClass.simpleName}: ${e.message}",
            )
            false
        }
    }

    fun disable() {
        val overlay = view
        val manager = windowManager
        view = null
        windowManager = null
        if (overlay != null && manager != null) {
            try {
                manager.removeViewImmediate(overlay)
            } catch (_: Exception) {
                // The window may already be gone (permission revoked/system teardown).
            }
        }
    }

    companion object {
        fun canDrawOverlays(context: Context): Boolean = try {
            Settings.canDrawOverlays(context)
        } catch (_: Exception) {
            false
        }

        fun openPermissionSettings(context: Context) {
            try {
                val intent = Intent(
                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:${context.packageName}"),
                ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(intent)
            } catch (_: Exception) {
                try {
                    context.startActivity(
                        Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                    )
                } catch (_: Exception) {
                    // Best effort; the Host screen explains the permission.
                }
            }
        }
    }
}
