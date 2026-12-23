package dev.drishti.core.input

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class VirtualKeysTests {
    @Test
    fun virtualKeysMatchWindowsCodesAndExtendedFlags() {
        assertEquals(0x08, VirtualKeys.VK_BACK)
        assertEquals(0x09, VirtualKeys.VK_TAB)
        assertEquals(0x0D, VirtualKeys.VK_RETURN)
        assertEquals(0x1B, VirtualKeys.VK_ESCAPE)
        assertEquals(0x20, VirtualKeys.VK_SPACE)

        assertEquals(0x41, RemoteKey.A.virtualKey)
        assertEquals(0x5A, RemoteKey.Z.virtualKey)
        assertEquals(0x30, RemoteKey.D0.virtualKey)
        assertEquals(0x39, RemoteKey.D9.virtualKey)
        assertEquals(0x60, RemoteKey.Numpad0.virtualKey)
        assertEquals(0x69, RemoteKey.Numpad9.virtualKey)
        assertEquals(0x70, RemoteKey.F1.virtualKey)
        assertEquals(0x87, RemoteKey.F24.virtualKey)
        assertEquals(0x08, RemoteKey.Backspace.virtualKey)
        assertEquals(0x0D, RemoteKey.Enter.virtualKey)
        assertEquals(0x1B, RemoteKey.Escape.virtualKey)
    }

    @Test
    fun extendedKeysCarryWindowsExtendedFlag() {
        val extended = listOf(
            RemoteKey.PageUp, RemoteKey.PageDown, RemoteKey.End, RemoteKey.Home,
            RemoteKey.Left, RemoteKey.Up, RemoteKey.Right, RemoteKey.Down,
            RemoteKey.PrintScreen, RemoteKey.Insert, RemoteKey.Delete,
            RemoteKey.LWin, RemoteKey.RWin, RemoteKey.Apps,
            RemoteKey.Divide, RemoteKey.NumLock,
            RemoteKey.RightCtrl, RemoteKey.RightAlt,
            RemoteKey.VolumeMute, RemoteKey.VolumeDown, RemoteKey.VolumeUp,
            RemoteKey.MediaNextTrack, RemoteKey.MediaPreviousTrack,
            RemoteKey.MediaStop, RemoteKey.MediaPlayPause,
            RemoteKey.LaunchMail, RemoteKey.SelectMedia,
            RemoteKey.LaunchApplication1, RemoteKey.LaunchApplication2,
        )
        extended.forEach { key ->
            assertTrue(key.extended, "Expected extended key: $key")
        }
        assertFalse(RemoteKey.LeftShift.extended)
        assertFalse(RemoteKey.LeftCtrl.extended)
        assertFalse(RemoteKey.Enter.extended)
        assertFalse(RemoteKey.F24.extended)
        assertFalse(RemoteKey.OemQuotes.extended)
    }

    @Test
    fun textKeysMatchWindowsIsTextKey() {
        val textKeys = listOf(
            RemoteKey.A, RemoteKey.Z, RemoteKey.D0, RemoteKey.D9,
            RemoteKey.Numpad0, RemoteKey.Numpad9, RemoteKey.Space,
            RemoteKey.Multiply, RemoteKey.Add, RemoteKey.Separator,
            RemoteKey.Subtract, RemoteKey.Decimal,
            RemoteKey.OemSemicolon, RemoteKey.OemPlus, RemoteKey.OemComma,
            RemoteKey.OemMinus, RemoteKey.OemPeriod, RemoteKey.OemQuestion,
            RemoteKey.OemTilde, RemoteKey.OemOpenBrackets, RemoteKey.OemPipe,
            RemoteKey.OemCloseBrackets, RemoteKey.OemQuotes, RemoteKey.Oem8, RemoteKey.Oem102,
        )
        textKeys.forEach { assertTrue(it.isTextKey, "Expected text key: $it") }

        val nonTextKeys = listOf(
            RemoteKey.Enter, RemoteKey.Escape, RemoteKey.Tab, RemoteKey.Backspace,
            RemoteKey.Left, RemoteKey.Up, RemoteKey.F1, RemoteKey.Delete,
            RemoteKey.LeftCtrl, RemoteKey.LeftShift, RemoteKey.LeftAlt, RemoteKey.LWin,
            RemoteKey.Divide, RemoteKey.NumLock, RemoteKey.VolumeUp, RemoteKey.BrowserBack,
        )
        nonTextKeys.forEach { assertFalse(it.isTextKey, "Expected non-text key: $it") }
    }

    @Test
    fun modifierHelpersIdentifyEachModifierFamily() {
        val modifiers = listOf(
            RemoteKey.LeftCtrl, RemoteKey.RightCtrl, RemoteKey.LeftShift, RemoteKey.RightShift,
            RemoteKey.LeftAlt, RemoteKey.RightAlt, RemoteKey.LWin, RemoteKey.RWin,
        )
        modifiers.forEach { assertTrue(it.isModifierKey, "Expected modifier: $it") }
        assertFalse(RemoteKey.A.isModifierKey)

        assertTrue(RemoteKey.LeftCtrl.isControlKey)
        assertTrue(RemoteKey.RightCtrl.isControlKey)
        assertFalse(RemoteKey.LeftShift.isControlKey)

        assertTrue(RemoteKey.LeftAlt.isAltKey)
        assertTrue(RemoteKey.RightAlt.isAltKey)
        assertFalse(RemoteKey.RWin.isAltKey)

        assertTrue(RemoteKey.LeftShift.isShiftKey)
        assertTrue(RemoteKey.RightShift.isShiftKey)
        assertFalse(RemoteKey.LWin.isShiftKey)

        assertTrue(RemoteKey.LWin.isWindowsKey)
        assertTrue(RemoteKey.RWin.isWindowsKey)
        assertFalse(RemoteKey.RightAlt.isWindowsKey)
    }

    @Test
    fun everyVirtualKeyIsUniqueAndResolvable() {
        val seen = mutableSetOf<Int>()
        RemoteKey.entries.forEach { key ->
            assertTrue(seen.add(key.virtualKey), "Duplicate virtual key ${key.virtualKey}")
            assertEquals(key, VirtualKeys.fromVirtualKey(key.virtualKey))
        }
        assertNull(VirtualKeys.fromVirtualKey(0))
        assertNull(VirtualKeys.fromVirtualKey(0xFE))
    }
}
