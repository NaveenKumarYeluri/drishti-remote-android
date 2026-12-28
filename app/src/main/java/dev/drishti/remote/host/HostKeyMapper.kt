package dev.drishti.remote.host

import dev.drishti.core.input.VirtualKeys

/** Modifier state for controller `key` events on the Android host. */
enum class HostKeyModifier { Shift, Ctrl, Alt, Meta }

data class HostKeyModifiers(
    val shift: Boolean = false,
    val ctrl: Boolean = false,
    val alt: Boolean = false,
    val meta: Boolean = false,
)

/** Text editing operations performed on the focused editable node. */
enum class HostTextEdit {
    Backspace,
    Delete,
    Enter,
    Tab,
    Left,
    Right,
    Up,
    Down,
    Home,
    End,
    PageUp,
    PageDown,
    SelectAll,
    Copy,
    Cut,
    Paste,
}

/** System actions available through Android's AccessibilityService global actions or services. */
enum class HostGlobalKey { Back, Home, Recents, LockScreen, Screenshot }

enum class HostVolumeKey { Up, Down, Mute }

enum class HostMediaKey { PlayPause, Next, Previous, Stop }

/** One resolved controller key action for the Android host. */
sealed interface HostKeyAction {
    data class InsertText(val text: String) : HostKeyAction
    data class Edit(val edit: HostTextEdit) : HostKeyAction
    data class Global(val key: HostGlobalKey) : HostKeyAction
    data class Volume(val key: HostVolumeKey) : HostKeyAction
    data class Media(val key: HostMediaKey) : HostKeyAction
}

/**
 * Pure Windows-virtual-key to Android-host-action mapper. Printable keys and text editing apply
 * to a focused editable field; navigation/global keys still work elsewhere. Modifier state is
 * tracked by [withModifier]/[modifierFor].
 */
object HostKeyMapper {
    private const val VK_LEFT = 0x25
    private const val VK_UP = 0x26
    private const val VK_RIGHT = 0x27
    private const val VK_DOWN = 0x28
    private const val VK_PRIOR = 0x21
    private const val VK_NEXT = 0x22
    private const val VK_END = 0x23
    private const val VK_HOME = 0x24
    private const val VK_SNAPSHOT = 0x2C
    private const val VK_DELETE = 0x2E
    private const val VK_APPS = 0x5D
    private const val VK_SLEEP = 0x5F
    private const val VK_BROWSER_BACK = 0xA6
    private const val VK_BROWSER_HOME = 0xAC
    private const val VK_VOLUME_MUTE = 0xAD
    private const val VK_VOLUME_DOWN = 0xAE
    private const val VK_VOLUME_UP = 0xAF
    private const val VK_MEDIA_NEXT_TRACK = 0xB0
    private const val VK_MEDIA_PREV_TRACK = 0xB1
    private const val VK_MEDIA_STOP = 0xB2
    private const val VK_MEDIA_PLAY_PAUSE = 0xB3

    private const val VK_A = 0x41
    private const val VK_C = 0x43
    private const val VK_V = 0x56
    private const val VK_X = 0x58
    private const val VK_Z = 0x5A
    private const val VK_0 = 0x30
    private const val VK_9 = 0x39
    private const val VK_NUMPAD0 = 0x60
    private const val VK_NUMPAD9 = 0x69
    private const val VK_MULTIPLY = 0x6A
    private const val VK_ADD = 0x6B
    private const val VK_SEPARATOR = 0x6C
    private const val VK_SUBTRACT = 0x6D
    private const val VK_DECIMAL = 0x6E
    private const val VK_DIVIDE = 0x6F
    private const val VK_OEM_1 = 0xBA
    private const val VK_OEM_PLUS = 0xBB
    private const val VK_OEM_COMMA = 0xBC
    private const val VK_OEM_MINUS = 0xBD
    private const val VK_OEM_PERIOD = 0xBE
    private const val VK_OEM_2 = 0xBF
    private const val VK_OEM_3 = 0xC0
    private const val VK_OEM_4 = 0xDB
    private const val VK_OEM_5 = 0xDC
    private const val VK_OEM_6 = 0xDD
    private const val VK_OEM_7 = 0xDE
    private const val VK_OEM_102 = 0xE2

    private const val VK_LSHIFT = 0xA0
    private const val VK_RSHIFT = 0xA1
    private const val VK_LCONTROL = 0xA2
    private const val VK_RCONTROL = 0xA3
    private const val VK_LMENU = 0xA4
    private const val VK_RMENU = 0xA5
    private const val VK_LWIN = 0x5B
    private const val VK_RWIN = 0x5C

    fun modifierFor(vk: Int): HostKeyModifier? = when (vk) {
        VK_LSHIFT, VK_RSHIFT -> HostKeyModifier.Shift
        VK_LCONTROL, VK_RCONTROL -> HostKeyModifier.Ctrl
        VK_LMENU, VK_RMENU -> HostKeyModifier.Alt
        VK_LWIN, VK_RWIN -> HostKeyModifier.Meta
        else -> null
    }

    fun withModifier(modifiers: HostKeyModifiers, modifier: HostKeyModifier, down: Boolean): HostKeyModifiers =
        when (modifier) {
            HostKeyModifier.Shift -> modifiers.copy(shift = down)
            HostKeyModifier.Ctrl -> modifiers.copy(ctrl = down)
            HostKeyModifier.Alt -> modifiers.copy(alt = down)
            HostKeyModifier.Meta -> modifiers.copy(meta = down)
        }

    /** Maps a key-down Windows virtual key to an Android host action, or null when unsupported. */
    fun mapKey(
        vk: Int,
        modifiers: HostKeyModifiers,
        editableFocused: Boolean,
    ): HostKeyAction? {
        when (vk) {
            VK_VOLUME_MUTE -> return HostKeyAction.Volume(HostVolumeKey.Mute)
            VK_VOLUME_DOWN -> return HostKeyAction.Volume(HostVolumeKey.Down)
            VK_VOLUME_UP -> return HostKeyAction.Volume(HostVolumeKey.Up)
            VK_MEDIA_NEXT_TRACK -> return HostKeyAction.Media(HostMediaKey.Next)
            VK_MEDIA_PREV_TRACK -> return HostKeyAction.Media(HostMediaKey.Previous)
            VK_MEDIA_STOP -> return HostKeyAction.Media(HostMediaKey.Stop)
            VK_MEDIA_PLAY_PAUSE -> return HostKeyAction.Media(HostMediaKey.PlayPause)
        }

        if (modifiers.ctrl && !modifiers.alt && !modifiers.meta) {
            if (!editableFocused) {
                return null
            }
            return when (vk) {
                VK_A -> HostKeyAction.Edit(HostTextEdit.SelectAll)
                VK_C -> HostKeyAction.Edit(HostTextEdit.Copy)
                VK_X -> HostKeyAction.Edit(HostTextEdit.Cut)
                VK_V -> HostKeyAction.Edit(HostTextEdit.Paste)
                else -> null
            }
        }
        if (modifiers.ctrl || modifiers.alt || modifiers.meta) {
            return null
        }

        when (vk) {
            VirtualKeys.VK_ESCAPE, VK_BROWSER_BACK -> return HostKeyAction.Global(HostGlobalKey.Back)
            VK_BROWSER_HOME -> return HostKeyAction.Global(HostGlobalKey.Home)
            VK_APPS -> return HostKeyAction.Global(HostGlobalKey.Recents)
            VK_SLEEP -> return HostKeyAction.Global(HostGlobalKey.LockScreen)
            VK_SNAPSHOT -> return HostKeyAction.Global(HostGlobalKey.Screenshot)
            VK_HOME -> {
                return if (editableFocused) {
                    HostKeyAction.Edit(HostTextEdit.Home)
                } else {
                    HostKeyAction.Global(HostGlobalKey.Home)
                }
            }
        }

        if (!editableFocused) {
            return when (vk) {
                VirtualKeys.VK_RETURN -> HostKeyAction.Edit(HostTextEdit.Enter)
                VirtualKeys.VK_TAB -> HostKeyAction.Edit(HostTextEdit.Tab)
                else -> null
            }
        }

        return when (vk) {
            VirtualKeys.VK_BACK -> HostKeyAction.Edit(HostTextEdit.Backspace)
            VK_DELETE -> HostKeyAction.Edit(HostTextEdit.Delete)
            VirtualKeys.VK_RETURN -> HostKeyAction.Edit(HostTextEdit.Enter)
            VirtualKeys.VK_TAB -> HostKeyAction.Edit(HostTextEdit.Tab)
            VK_LEFT -> HostKeyAction.Edit(HostTextEdit.Left)
            VK_RIGHT -> HostKeyAction.Edit(HostTextEdit.Right)
            VK_UP -> HostKeyAction.Edit(HostTextEdit.Up)
            VK_DOWN -> HostKeyAction.Edit(HostTextEdit.Down)
            VK_END -> HostKeyAction.Edit(HostTextEdit.End)
            VK_PRIOR -> HostKeyAction.Edit(HostTextEdit.PageUp)
            VK_NEXT -> HostKeyAction.Edit(HostTextEdit.PageDown)
            else -> printable(vk, modifiers.shift)?.let { HostKeyAction.InsertText(it.toString()) }
        }
    }

    private fun printable(vk: Int, shift: Boolean): Char? {
        if (vk in VK_A..VK_Z) {
            val base = ('A'.code + (vk - VK_A))
            val ch = base.toChar()
            return if (shift) ch else ch.lowercaseChar()
        }
        if (vk in VK_0..VK_9) {
            val index = vk - VK_0
            val unshifted = "0123456789"[index]
            val shifted = ")!@#\$%^&*("[index]
            return if (shift) shifted else unshifted
        }
        if (vk in VK_NUMPAD0..VK_NUMPAD9) {
            return '0' + (vk - VK_NUMPAD0)
        }
        return when (vk) {
            VirtualKeys.VK_SPACE -> ' '
            VK_MULTIPLY -> '*'
            VK_ADD -> '+'
            VK_SEPARATOR -> ','
            VK_SUBTRACT -> '-'
            VK_DECIMAL -> '.'
            VK_DIVIDE -> '/'
            VK_OEM_1 -> if (shift) ':' else ';'
            VK_OEM_PLUS -> if (shift) '+' else '='
            VK_OEM_COMMA -> if (shift) '<' else ','
            VK_OEM_MINUS -> if (shift) '_' else '-'
            VK_OEM_PERIOD -> if (shift) '>' else '.'
            VK_OEM_2 -> if (shift) '?' else '/'
            VK_OEM_3 -> if (shift) '~' else '`'
            VK_OEM_4 -> if (shift) '{' else '['
            VK_OEM_5 -> if (shift) '|' else '\\'
            VK_OEM_6 -> if (shift) '}' else ']'
            VK_OEM_7 -> if (shift) '"' else '\''
            VK_OEM_102 -> if (shift) '|' else '\\'
            else -> null
        }
    }
}

/** Result of applying a text editing operation to an editable field's text and selection. */
data class HostTextEditResult(
    val text: String,
    val selectionStart: Int,
    val selectionEnd: Int,
    val textChanged: Boolean,
)

/** Pure selection/text editing logic mirroring desktop arrow/backspace/enter behavior. */
object HostTextEditing {
    fun apply(
        text: String,
        selectionStart: Int,
        selectionEnd: Int,
        edit: HostTextEdit,
    ): HostTextEditResult? {
        val length = text.length
        val a = selectionStart.coerceIn(0, length)
        val b = selectionEnd.coerceIn(0, length)
        val selStart = minOf(a, b)
        val selEnd = maxOf(a, b)
        return when (edit) {
            HostTextEdit.Backspace -> {
                if (selStart != selEnd) {
                    replaceRange(text, selStart, selEnd, "")
                } else if (selStart > 0) {
                    replaceRange(text, selStart - 1, selStart, "")
                } else {
                    HostTextEditResult(text, 0, 0, textChanged = false)
                }
            }

            HostTextEdit.Delete -> {
                if (selStart != selEnd) {
                    replaceRange(text, selStart, selEnd, "")
                } else if (selStart < length) {
                    replaceRange(text, selStart, selStart + 1, "")
                } else {
                    HostTextEditResult(text, length, length, textChanged = false)
                }
            }

            HostTextEdit.Enter -> replaceRange(text, selStart, selEnd, "\n")
            HostTextEdit.Left -> {
                val target = if (selStart != selEnd) selStart else (selStart - 1).coerceAtLeast(0)
                HostTextEditResult(text, target, target, textChanged = false)
            }

            HostTextEdit.Right -> {
                val target = if (selStart != selEnd) selEnd else (selEnd + 1).coerceAtMost(length)
                HostTextEditResult(text, target, target, textChanged = false)
            }

            HostTextEdit.Home -> {
                val target = lineStart(text, selStart)
                HostTextEditResult(text, target, target, textChanged = false)
            }

            HostTextEdit.End -> {
                val target = lineEnd(text, selEnd)
                HostTextEditResult(text, target, target, textChanged = false)
            }

            HostTextEdit.Up -> moveLine(text, selStart, -1)
            HostTextEdit.Down -> moveLine(text, selEnd, 1)
            HostTextEdit.PageUp -> moveLines(text, selStart, -10)
            HostTextEdit.PageDown -> moveLines(text, selEnd, 10)
            HostTextEdit.Tab,
            HostTextEdit.SelectAll,
            HostTextEdit.Copy,
            HostTextEdit.Cut,
            HostTextEdit.Paste,
            -> null
        }
    }

    /** Inserts [value] at the current selection, replacing selected text when non-empty. */
    fun insert(
        text: String,
        selectionStart: Int,
        selectionEnd: Int,
        value: String,
    ): HostTextEditResult {
        if (value.isEmpty()) {
            val length = text.length
            val start = selectionStart.coerceIn(0, length)
            val end = selectionEnd.coerceIn(0, length)
            return HostTextEditResult(text, start, end, textChanged = false)
        }
        val length = text.length
        val a = selectionStart.coerceIn(0, length)
        val b = selectionEnd.coerceIn(0, length)
        return replaceRange(text, minOf(a, b), maxOf(a, b), value)
    }

    private fun replaceRange(text: String, start: Int, end: Int, replacement: String): HostTextEditResult {
        val updated = text.substring(0, start) + replacement + text.substring(end)
        val cursor = start + replacement.length
        return HostTextEditResult(updated, cursor, cursor, textChanged = true)
    }

    private fun lineStart(text: String, index: Int): Int {
        val clamped = index.coerceIn(0, text.length)
        if (clamped == 0) {
            return 0
        }
        val newline = text.lastIndexOf('\n', clamped - 1)
        return if (newline < 0) 0 else newline + 1
    }

    private fun lineEnd(text: String, index: Int): Int {
        val clamped = index.coerceIn(0, text.length)
        val newline = text.indexOf('\n', clamped)
        return if (newline < 0) text.length else newline
    }

    private fun moveLine(text: String, index: Int, direction: Int): HostTextEditResult {
        val clamped = index.coerceIn(0, text.length)
        val currentStart = lineStart(text, clamped)
        val column = clamped - currentStart
        if (direction < 0) {
            if (currentStart == 0) {
                return HostTextEditResult(text, 0, 0, textChanged = false)
            }
            val prevEnd = currentStart - 1
            val prevStart = lineStart(text, prevEnd)
            val target = (prevStart + column).coerceAtMost(prevEnd)
            return HostTextEditResult(text, target, target, textChanged = false)
        }
        val currentEnd = lineEnd(text, clamped)
        if (currentEnd >= text.length) {
            return HostTextEditResult(text, text.length, text.length, textChanged = false)
        }
        val nextStart = currentEnd + 1
        val nextEnd = lineEnd(text, nextStart)
        val target = (nextStart + column).coerceAtMost(nextEnd)
        return HostTextEditResult(text, target, target, textChanged = false)
    }

    private fun moveLines(text: String, index: Int, lines: Int): HostTextEditResult {
        var result = HostTextEditResult(text, index.coerceIn(0, text.length), index.coerceIn(0, text.length), false)
        val direction = if (lines < 0) -1 else 1
        repeat(kotlin.math.abs(lines)) {
            val next = moveLine(result.text, result.selectionStart, direction)
            if (next.selectionStart == result.selectionStart) {
                return result
            }
            result = next
        }
        return result
    }
}
