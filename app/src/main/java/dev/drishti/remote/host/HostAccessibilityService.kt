package dev.drishti.remote.host

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.ComponentName
import android.content.Context
import android.graphics.Path
import android.os.Build
import android.os.Bundle
import android.provider.Settings as AndroidSettings
import android.util.DisplayMetrics
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

/**
 * Accessibility service used only for input injection while the user hosts a session on this
 * device. It performs gestures (tap, swipe, long press) and best-effort text insertion into the
 * focused editable node; global Back/Home/Recents actions cover common key controls.
 */
class HostAccessibilityService : AccessibilityService() {
    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
    }

    override fun onDestroy() {
        if (instance === this) {
            instance = null
        }
        super.onDestroy()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit

    override fun onInterrupt() = Unit

    fun dispatchTapNorm(nx: Float, ny: Float, durationMs: Long = 50L): Boolean {
        val (x, y) = toPixels(nx, ny)
        val path = Path().apply { moveTo(x, y) }
        return dispatch(path, durationMs)
    }

    fun dispatchLongPressNorm(nx: Float, ny: Float): Boolean {
        val (x, y) = toPixels(nx, ny)
        val path = Path().apply { moveTo(x, y) }
        return dispatch(path, 650L)
    }

    fun dispatchSwipeNorm(
        fromX: Float,
        fromY: Float,
        toX: Float,
        toY: Float,
        durationMs: Long,
    ): Boolean {
        val (sx, sy) = toPixels(fromX, fromY)
        val (ex, ey) = toPixels(toX, toY)
        val path = Path().apply {
            moveTo(sx, sy)
            lineTo(ex, ey)
        }
        return dispatch(path, durationMs.coerceIn(60L, 1200L))
    }

    fun typeText(text: String): Boolean {
        if (text.isEmpty()) {
            return false
        }
        val focus = try {
            rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
        } catch (_: Exception) {
            null
        } ?: return false
        if (!focus.isEditable) {
            return false
        }
        return try {
            val existing = focus.text?.toString().orEmpty()
            val arguments = Bundle().apply {
                putCharSequence(
                    AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,
                    existing + text,
                )
            }
            focus.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, arguments)
        } catch (_: Exception) {
            false
        }
    }

    private fun dispatch(path: Path, durationMs: Long): Boolean {
        return try {
            val gesture = GestureDescription.Builder()
                .addStroke(GestureDescription.StrokeDescription(path, 0L, durationMs.coerceAtLeast(1L)))
                .build()
            dispatchGesture(gesture, null, null)
        } catch (_: Exception) {
            false
        }
    }

    private fun toPixels(nx: Float, ny: Float): Pair<Float, Float> {
        // Use the real display bounds (same source as MediaProjection capture) rather than
        // resources.displayMetrics, which can exclude system bars/cutouts and shift taps.
        val (width, height) = realDisplaySize()
        val x = (nx.coerceIn(0f, 1f) * width).coerceIn(0f, width - 1f)
        val y = (ny.coerceIn(0f, 1f) * height).coerceIn(0f, height - 1f)
        return x to y
    }

    private fun realDisplaySize(): Pair<Int, Int> {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val windowManager = getSystemService(WindowManager::class.java)
                val bounds = windowManager.maximumWindowMetrics.bounds
                bounds.width().coerceAtLeast(1) to bounds.height().coerceAtLeast(1)
            } else {
                val windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
                val metrics = DisplayMetrics()
                @Suppress("DEPRECATION")
                windowManager.defaultDisplay.getRealMetrics(metrics)
                metrics.widthPixels.coerceAtLeast(1) to metrics.heightPixels.coerceAtLeast(1)
            }
        } catch (_: Exception) {
            val metrics = resources.displayMetrics
            metrics.widthPixels.coerceAtLeast(1) to metrics.heightPixels.coerceAtLeast(1)
        }
    }

    companion object {
        @Volatile
        var instance: HostAccessibilityService? = null
            private set

        fun componentName(context: Context): ComponentName =
            ComponentName(context, HostAccessibilityService::class.java)

        fun isEnabled(context: Context): Boolean {
            if (instance != null) {
                return true
            }
            val expected = componentName(context).flattenToString()
            val expectedShort = componentName(context).flattenToShortString()
            val enabled = try {
                AndroidSettings.Secure.getString(
                    context.contentResolver,
                    AndroidSettings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
                )
            } catch (_: Exception) {
                null
            } ?: return false
            return enabled.split(':').any {
                it.equals(expected, ignoreCase = true) || it.equals(expectedShort, ignoreCase = true)
            }
        }

        fun openAccessibilitySettings(context: Context) {
            try {
                val intent = android.content.Intent(AndroidSettings.ACTION_ACCESSIBILITY_SETTINGS)
                    .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(intent)
            } catch (_: Exception) {
                // Best effort; the Host screen also explains how to enable input.
            }
        }
    }
}
