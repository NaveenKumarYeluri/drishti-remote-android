package dev.drishti.remote.ui.input

import android.view.KeyEvent
import dev.drishti.core.input.RemoteKey

/**
 * Maps Android hardware key codes to the Windows virtual-key codes sent to the host. Keys that
 * Android reserves for system navigation (Back, Home, Recents) are intentionally omitted.
 */
object AndroidKeyMap {
    fun toRemoteKey(keyCode: Int): RemoteKey? {
        if (keyCode in KeyEvent.KEYCODE_A..KeyEvent.KEYCODE_Z) {
            return RemoteKey.valueOf(('A' + (keyCode - KeyEvent.KEYCODE_A)).toString())
        }
        if (keyCode in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9) {
            return RemoteKey.valueOf("D" + (keyCode - KeyEvent.KEYCODE_0))
        }
        if (keyCode in KeyEvent.KEYCODE_NUMPAD_0..KeyEvent.KEYCODE_NUMPAD_9) {
            return RemoteKey.valueOf("Numpad" + (keyCode - KeyEvent.KEYCODE_NUMPAD_0))
        }
        if (keyCode in KeyEvent.KEYCODE_F1..KeyEvent.KEYCODE_F12) {
            return RemoteKey.valueOf("F" + (keyCode - KeyEvent.KEYCODE_F1 + 1))
        }
        return when (keyCode) {
            KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> RemoteKey.Enter
            KeyEvent.KEYCODE_DEL -> RemoteKey.Backspace
            KeyEvent.KEYCODE_FORWARD_DEL -> RemoteKey.Delete
            KeyEvent.KEYCODE_TAB -> RemoteKey.Tab
            KeyEvent.KEYCODE_ESCAPE -> RemoteKey.Escape
            KeyEvent.KEYCODE_SPACE -> RemoteKey.Space
            KeyEvent.KEYCODE_DPAD_UP -> RemoteKey.Up
            KeyEvent.KEYCODE_DPAD_DOWN -> RemoteKey.Down
            KeyEvent.KEYCODE_DPAD_LEFT -> RemoteKey.Left
            KeyEvent.KEYCODE_DPAD_RIGHT -> RemoteKey.Right
            KeyEvent.KEYCODE_MOVE_HOME -> RemoteKey.Home
            KeyEvent.KEYCODE_MOVE_END -> RemoteKey.End
            KeyEvent.KEYCODE_PAGE_UP -> RemoteKey.PageUp
            KeyEvent.KEYCODE_PAGE_DOWN -> RemoteKey.PageDown
            KeyEvent.KEYCODE_INSERT -> RemoteKey.Insert
            KeyEvent.KEYCODE_SHIFT_LEFT -> RemoteKey.LeftShift
            KeyEvent.KEYCODE_SHIFT_RIGHT -> RemoteKey.RightShift
            KeyEvent.KEYCODE_CTRL_LEFT -> RemoteKey.LeftCtrl
            KeyEvent.KEYCODE_CTRL_RIGHT -> RemoteKey.RightCtrl
            KeyEvent.KEYCODE_ALT_LEFT -> RemoteKey.LeftAlt
            KeyEvent.KEYCODE_ALT_RIGHT -> RemoteKey.RightAlt
            KeyEvent.KEYCODE_META_LEFT -> RemoteKey.LWin
            KeyEvent.KEYCODE_META_RIGHT -> RemoteKey.RWin
            KeyEvent.KEYCODE_CAPS_LOCK -> RemoteKey.CapsLock
            KeyEvent.KEYCODE_SCROLL_LOCK -> RemoteKey.Scroll
            KeyEvent.KEYCODE_NUM_LOCK -> RemoteKey.NumLock
            KeyEvent.KEYCODE_SYSRQ -> RemoteKey.PrintScreen
            KeyEvent.KEYCODE_BREAK -> RemoteKey.Pause
            KeyEvent.KEYCODE_MENU -> RemoteKey.Apps
            KeyEvent.KEYCODE_PLUS -> RemoteKey.OemPlus
            KeyEvent.KEYCODE_MINUS -> RemoteKey.OemMinus
            KeyEvent.KEYCODE_EQUALS -> RemoteKey.OemPlus
            KeyEvent.KEYCODE_LEFT_BRACKET -> RemoteKey.OemOpenBrackets
            KeyEvent.KEYCODE_RIGHT_BRACKET -> RemoteKey.OemCloseBrackets
            KeyEvent.KEYCODE_BACKSLASH -> RemoteKey.OemPipe
            KeyEvent.KEYCODE_SEMICOLON -> RemoteKey.OemSemicolon
            KeyEvent.KEYCODE_APOSTROPHE -> RemoteKey.OemQuotes
            KeyEvent.KEYCODE_GRAVE -> RemoteKey.OemTilde
            KeyEvent.KEYCODE_COMMA -> RemoteKey.OemComma
            KeyEvent.KEYCODE_PERIOD -> RemoteKey.OemPeriod
            KeyEvent.KEYCODE_SLASH -> RemoteKey.OemQuestion
            KeyEvent.KEYCODE_STAR -> RemoteKey.Multiply
            KeyEvent.KEYCODE_POUND -> RemoteKey.Oem8
            KeyEvent.KEYCODE_NUMPAD_ADD -> RemoteKey.Add
            KeyEvent.KEYCODE_NUMPAD_SUBTRACT -> RemoteKey.Subtract
            KeyEvent.KEYCODE_NUMPAD_MULTIPLY -> RemoteKey.Multiply
            KeyEvent.KEYCODE_NUMPAD_DIVIDE -> RemoteKey.Divide
            KeyEvent.KEYCODE_NUMPAD_DOT -> RemoteKey.Decimal
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> RemoteKey.MediaPlayPause
            KeyEvent.KEYCODE_MEDIA_NEXT -> RemoteKey.MediaNextTrack
            KeyEvent.KEYCODE_MEDIA_PREVIOUS -> RemoteKey.MediaPreviousTrack
            KeyEvent.KEYCODE_MEDIA_STOP -> RemoteKey.MediaStop
            else -> null
        }
    }
}
