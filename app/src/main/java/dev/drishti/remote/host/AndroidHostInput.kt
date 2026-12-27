package dev.drishti.remote.host

import android.accessibilityservice.AccessibilityService
import dev.drishti.core.protocol.MouseButtons
import dev.drishti.core.session.HostInputSink
import kotlin.math.abs
import kotlin.math.hypot

/**
 * Maps normalized controller mouse/key/text controls to Android Accessibility gestures.
 * Pointer state is tracked here; left button down/up becomes a tap or a swipe (drag), right
 * click becomes a long press, the wheel becomes vertical swipes, and common Windows VK codes map
 * to Back/Home/Recents. When the accessibility service is not enabled all input is ignored.
 */
class AndroidHostInput : HostInputSink {
    private val lock = Any()
    private var pointerX = 0.5f
    private var pointerY = 0.5f
    private var buttonDown = false
    private var downX = 0.5f
    private var downY = 0.5f

    override fun onMouseMove(nx: Double, ny: Double) {
        synchronized(lock) {
            pointerX = nx.toFloat().coerceIn(0f, 1f)
            pointerY = ny.toFloat().coerceIn(0f, 1f)
        }
    }

    override fun onMouseButton(button: String, down: Boolean, nx: Double?, ny: Double?) {
        val service = HostAccessibilityService.instance ?: return
        synchronized(lock) {
            if (nx != null) pointerX = nx.toFloat().coerceIn(0f, 1f)
            if (ny != null) pointerY = ny.toFloat().coerceIn(0f, 1f)
            when (button.lowercase()) {
                MouseButtons.LEFT -> handleLeft(service, down)
                MouseButtons.RIGHT -> if (!down) {
                    service.dispatchLongPressNorm(pointerX, pointerY)
                }

                else -> Unit
            }
        }
    }

    private fun handleLeft(service: HostAccessibilityService, down: Boolean) {
        if (down) {
            buttonDown = true
            downX = pointerX
            downY = pointerY
            return
        }
        if (!buttonDown) {
            return
        }
        buttonDown = false
        val distance = hypot((pointerX - downX).toDouble(), (pointerY - downY).toDouble()).toFloat()
        if (distance < 0.012f) {
            service.dispatchTapNorm(pointerX, pointerY)
        } else {
            val duration = (150f + distance * 900f).toLong().coerceIn(120L, 900L)
            service.dispatchSwipeNorm(downX, downY, pointerX, pointerY, duration)
        }
    }

    override fun onMouseWheel(delta: Int) {
        if (delta == 0) {
            return
        }
        val service = HostAccessibilityService.instance ?: return
        val steps = (abs(delta) / 120).coerceIn(1, 5)
        synchronized(lock) {
            val centerX = pointerX
            val centerY = pointerY
            val direction = if (delta > 0) 1f else -1f
            repeat(steps) {
                val fromY = (centerY - 0.12f * direction).coerceIn(0.05f, 0.95f)
                val toY = (centerY + 0.12f * direction).coerceIn(0.05f, 0.95f)
                service.dispatchSwipeNorm(centerX, fromY, centerX, toY, 120L)
            }
        }
    }

    override fun onKey(vk: Int, down: Boolean, extended: Boolean) {
        if (!down) {
            return
        }
        val service = HostAccessibilityService.instance ?: return
        val action = when (vk) {
            VK_BACK, VK_ESCAPE, VK_BROWSER_BACK -> AccessibilityService.GLOBAL_ACTION_BACK
            VK_HOME -> AccessibilityService.GLOBAL_ACTION_HOME
            VK_APPS -> AccessibilityService.GLOBAL_ACTION_RECENTS
            else -> null
        }
        if (action != null) {
            try {
                service.performGlobalAction(action)
            } catch (_: Exception) {
                // Best effort input injection.
            }
        }
    }

    override fun onText(text: String) {
        if (text.isEmpty()) {
            return
        }
        HostAccessibilityService.instance?.typeText(text)
    }

    companion object {
        private const val VK_BACK = 0x08
        private const val VK_ESCAPE = 0x1B
        private const val VK_HOME = 0x24
        private const val VK_APPS = 0x5D
        private const val VK_BROWSER_BACK = 0xA6
    }
}
