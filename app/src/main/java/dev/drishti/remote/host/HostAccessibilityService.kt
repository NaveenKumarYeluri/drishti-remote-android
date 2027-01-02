package dev.drishti.remote.host

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.ComponentName
import android.content.Context
import android.graphics.Path
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings as AndroidSettings
import android.util.DisplayMetrics
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

/**
 * Accessibility service used only for input injection while the user hosts a session on this
 * device. It performs gestures (tap, swipe, long press) and best-effort text insertion into the
 * focused editable node; global Back/Home/Recents actions cover common key controls.
 */
class HostAccessibilityService : AccessibilityService() {
    private val keyLock = Any()
    private var keyModifiers = HostKeyModifiers()

    override fun onServiceConnected() {
        super.onServiceConnected()
        resetKeyState()
        instance = this
    }

    override fun onDestroy() {
        resetKeyState()
        if (instance === this) {
            instance = null
        }
        super.onDestroy()
    }

    /** Clears held modifier state when a controller session ends. */
    fun resetKeyState() {
        synchronized(keyLock) {
            keyModifiers = HostKeyModifiers()
        }
    }

    /**
     * Handles a controller `key` control: tracks modifier down/up and applies the mapped editing,
     * global, volume or media action. Returns true when the event was recognized.
     */
    fun handleKey(vk: Int, down: Boolean): Boolean {
        val modifiers = synchronized(keyLock) {
            val modifier = HostKeyMapper.modifierFor(vk)
            if (modifier != null) {
                keyModifiers = HostKeyMapper.withModifier(keyModifiers, modifier, down)
                return true
            }
            if (!down) {
                return false
            }
            keyModifiers
        }
        val focus = focusedEditableNode()
        val action = HostKeyMapper.mapKey(vk, modifiers, focus != null) ?: return false
        return applyKeyAction(action, focus)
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
        val focus = focusedEditableNode() ?: return false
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

    private fun applyKeyAction(action: HostKeyAction, focus: AccessibilityNodeInfo?): Boolean {
        return when (action) {
            is HostKeyAction.InsertText -> insertFocusedText(focus, action.text)
            is HostKeyAction.Edit -> applyTextEdit(action.edit, focus)
            is HostKeyAction.Global -> performHostGlobalAction(action.key)
            is HostKeyAction.Volume -> adjustHostVolume(action.key)
            is HostKeyAction.Media -> dispatchHostMediaKey(action.key)
        }
    }

    private fun focusedEditableNode(): AccessibilityNodeInfo? {
        return try {
            val focus = rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
            if (focus != null && focus.isEditable) {
                refreshNode(focus)
                focus
            } else {
                null
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun focusedAnyNode(): AccessibilityNodeInfo? {
        return try {
            val root = rootInActiveWindow ?: return null
            val focus = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
                ?: root.findFocus(AccessibilityNodeInfo.FOCUS_ACCESSIBILITY)
            if (focus != null) {
                refreshNode(focus)
            }
            focus
        } catch (_: Exception) {
            null
        }
    }

    /** Re-queries cached node properties (text/selection) so rapid edits are not applied to stale text. */
    private fun refreshNode(node: AccessibilityNodeInfo) {
        try {
            node.refresh()
        } catch (_: Exception) {
            // Best effort; callers still validate the node.
        }
    }

    private fun insertFocusedText(focus: AccessibilityNodeInfo?, value: String): Boolean {
        val node = focus ?: return false
        if (!node.isEditable || value.isEmpty()) {
            return false
        }
        refreshNode(node)
        val existing = node.text?.toString().orEmpty()
        val result = HostTextEditing.insert(
            text = existing,
            selectionStart = node.textSelectionStart,
            selectionEnd = node.textSelectionEnd,
            value = value,
        )
        return writeNodeText(node, result)
    }

    private fun applyTextEdit(edit: HostTextEdit, focus: AccessibilityNodeInfo?): Boolean {
        return when (edit) {
            HostTextEdit.SelectAll -> selectAllFocusedText(focus)
            HostTextEdit.Copy -> nodeAction(focus, AccessibilityNodeInfo.ACTION_COPY)
            HostTextEdit.Cut -> nodeAction(focus, AccessibilityNodeInfo.ACTION_CUT)
            HostTextEdit.Paste -> nodeAction(focus, AccessibilityNodeInfo.ACTION_PASTE)
            HostTextEdit.Tab -> focusNextNode()
            HostTextEdit.Enter -> applyEnterKey(focus)
            else -> applyTextCursorEdit(edit, focus)
        }
    }

    private fun selectAllFocusedText(focus: AccessibilityNodeInfo?): Boolean {
        val node = focus ?: return false
        if (!node.isEditable) {
            return false
        }
        refreshNode(node)
        val length = node.text?.length ?: 0
        if (length <= 0) {
            return false
        }
        return setNodeSelection(node, 0, length)
    }

    private fun applyEnterKey(focus: AccessibilityNodeInfo?): Boolean {
        if (focus != null && focus.isEditable) {
            return applyTextCursorEdit(HostTextEdit.Enter, focus)
        }
        val target = focusedAnyNode() ?: return false
        return nodeAction(target, AccessibilityNodeInfo.ACTION_CLICK)
    }

    private fun applyTextCursorEdit(edit: HostTextEdit, focus: AccessibilityNodeInfo?): Boolean {
        val node = focus ?: return false
        if (!node.isEditable) {
            return false
        }
        refreshNode(node)
        val existing = node.text?.toString().orEmpty()
        val result = HostTextEditing.apply(
            text = existing,
            selectionStart = node.textSelectionStart,
            selectionEnd = node.textSelectionEnd,
            edit = edit,
        ) ?: return false
        if (result.textChanged) {
            return writeNodeText(node, result)
        }
        return setNodeSelection(node, result.selectionStart, result.selectionEnd)
    }

    private fun writeNodeText(node: AccessibilityNodeInfo, result: HostTextEditResult): Boolean {
        val updated = try {
            val arguments = Bundle().apply {
                putCharSequence(
                    AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,
                    result.text,
                )
            }
            node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, arguments)
        } catch (_: Exception) {
            false
        }
        if (!updated) {
            return false
        }
        setNodeSelection(node, result.selectionStart, result.selectionEnd)
        return true
    }

    private fun setNodeSelection(node: AccessibilityNodeInfo, start: Int, end: Int): Boolean {
        return try {
            val arguments = Bundle().apply {
                putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, start)
                putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, end)
            }
            node.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, arguments)
        } catch (_: Exception) {
            false
        }
    }

    private fun nodeAction(node: AccessibilityNodeInfo?, action: Int): Boolean {
        if (node == null) {
            return false
        }
        return try {
            node.performAction(action)
        } catch (_: Exception) {
            false
        }
    }

    private fun focusNextNode(): Boolean {
        return try {
            val root = rootInActiveWindow ?: return false
            val current = focusedAnyNode() ?: root
            val next = current.focusSearch(View.FOCUS_FORWARD) ?: return false
            val focused = next.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
            if (focused) {
                true
            } else if (next.isEditable) {
                next.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            } else {
                false
            }
        } catch (_: Exception) {
            false
        }
    }

    private fun performHostGlobalAction(key: HostGlobalKey): Boolean {
        val action = when (key) {
            HostGlobalKey.Back -> AccessibilityService.GLOBAL_ACTION_BACK
            HostGlobalKey.Home -> AccessibilityService.GLOBAL_ACTION_HOME
            HostGlobalKey.Recents -> AccessibilityService.GLOBAL_ACTION_RECENTS
            HostGlobalKey.LockScreen -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                AccessibilityService.GLOBAL_ACTION_LOCK_SCREEN
            } else {
                return false
            }

            HostGlobalKey.Screenshot -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                AccessibilityService.GLOBAL_ACTION_TAKE_SCREENSHOT
            } else {
                return false
            }
        }
        return try {
            performGlobalAction(action)
        } catch (_: Exception) {
            false
        }
    }

    private fun adjustHostVolume(key: HostVolumeKey): Boolean {
        val manager = getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return false
        return try {
            val direction = when (key) {
                HostVolumeKey.Up -> AudioManager.ADJUST_RAISE
                HostVolumeKey.Down -> AudioManager.ADJUST_LOWER
                HostVolumeKey.Mute -> if (manager.isStreamMute(AudioManager.STREAM_MUSIC)) {
                    AudioManager.ADJUST_UNMUTE
                } else {
                    AudioManager.ADJUST_MUTE
                }
            }
            manager.adjustStreamVolume(AudioManager.STREAM_MUSIC, direction, AudioManager.FLAG_SHOW_UI)
            true
        } catch (_: Exception) {
            false
        }
    }

    private fun dispatchHostMediaKey(key: HostMediaKey): Boolean {
        val manager = getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return false
        val keyCode = when (key) {
            HostMediaKey.PlayPause -> KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
            HostMediaKey.Next -> KeyEvent.KEYCODE_MEDIA_NEXT
            HostMediaKey.Previous -> KeyEvent.KEYCODE_MEDIA_PREVIOUS
            HostMediaKey.Stop -> KeyEvent.KEYCODE_MEDIA_STOP
        }
        return try {
            manager.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, keyCode))
            manager.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, keyCode))
            true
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
