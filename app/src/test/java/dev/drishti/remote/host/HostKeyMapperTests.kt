package dev.drishti.remote.host

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HostKeyMapperTests {
    @Test
    fun modifiersTrackPressAndRelease(): Unit {
        assertEquals(HostKeyModifier.Shift, HostKeyMapper.modifierFor(0xA0))
        assertEquals(HostKeyModifier.Shift, HostKeyMapper.modifierFor(0xA1))
        assertEquals(HostKeyModifier.Ctrl, HostKeyMapper.modifierFor(0xA2))
        assertEquals(HostKeyModifier.Alt, HostKeyMapper.modifierFor(0xA5))
        assertEquals(HostKeyModifier.Meta, HostKeyMapper.modifierFor(0x5B))
        assertNull(HostKeyMapper.modifierFor(0x41))

        var modifiers = HostKeyModifiers()
        modifiers = HostKeyMapper.withModifier(modifiers, HostKeyModifier.Shift, true)
        modifiers = HostKeyMapper.withModifier(modifiers, HostKeyModifier.Ctrl, true)
        assertTrue(modifiers.shift)
        assertTrue(modifiers.ctrl)
        modifiers = HostKeyMapper.withModifier(modifiers, HostKeyModifier.Shift, false)
        assertFalse(modifiers.shift)
        assertTrue(modifiers.ctrl)
    }

    @Test
    fun printableKeysUseUsLayoutWithShift(): Unit {
        assertEquals(
            HostKeyAction.InsertText("a"),
            HostKeyMapper.mapKey(0x41, HostKeyModifiers(), editableFocused = true),
        )
        val shift = HostKeyModifiers(shift = true)
        assertEquals(
            HostKeyAction.InsertText("A"),
            HostKeyMapper.mapKey(0x41, shift, editableFocused = true),
        )
        assertEquals(
            HostKeyAction.InsertText("!"),
            HostKeyMapper.mapKey(0x31, shift, editableFocused = true),
        )
        assertEquals(
            HostKeyAction.InsertText("4"),
            HostKeyMapper.mapKey(0x34, HostKeyModifiers(), editableFocused = true),
        )
        assertEquals(
            HostKeyAction.InsertText(" "),
            HostKeyMapper.mapKey(0x20, HostKeyModifiers(), editableFocused = true),
        )
        assertEquals(
            HostKeyAction.InsertText("?"),
            HostKeyMapper.mapKey(0xBF, shift, editableFocused = true),
        )
        assertEquals(
            HostKeyAction.InsertText("7"),
            HostKeyMapper.mapKey(0x67, HostKeyModifiers(), editableFocused = true),
        )
        assertNull(HostKeyMapper.mapKey(0x41, HostKeyModifiers(), editableFocused = false))
        assertNull(HostKeyMapper.mapKey(0x41, HostKeyModifiers(alt = true), editableFocused = true))
    }

    @Test
    fun ctrlShortcutsMapOnlyWhenEditableFocused(): Unit {
        val ctrl = HostKeyModifiers(ctrl = true)
        assertEquals(
            HostKeyAction.Edit(HostTextEdit.SelectAll),
            HostKeyMapper.mapKey(0x41, ctrl, editableFocused = true),
        )
        assertEquals(
            HostKeyAction.Edit(HostTextEdit.Copy),
            HostKeyMapper.mapKey(0x43, ctrl, editableFocused = true),
        )
        assertEquals(
            HostKeyAction.Edit(HostTextEdit.Cut),
            HostKeyMapper.mapKey(0x58, ctrl, editableFocused = true),
        )
        assertEquals(
            HostKeyAction.Edit(HostTextEdit.Paste),
            HostKeyMapper.mapKey(0x56, ctrl, editableFocused = true),
        )
        assertNull(HostKeyMapper.mapKey(0x5A, ctrl, editableFocused = true))
        assertNull(HostKeyMapper.mapKey(0x43, ctrl, editableFocused = false))
        assertNull(
            HostKeyMapper.mapKey(
                0x43,
                HostKeyModifiers(ctrl = true, alt = true),
                editableFocused = true,
            ),
        )
    }

    @Test
    fun editingNavigationAndGlobalActionsAreMapped(): Unit {
        val none = HostKeyModifiers()
        assertEquals(
            HostKeyAction.Edit(HostTextEdit.Backspace),
            HostKeyMapper.mapKey(0x08, none, editableFocused = true),
        )
        assertNull(HostKeyMapper.mapKey(0x08, none, editableFocused = false))
        assertEquals(
            HostKeyAction.Edit(HostTextEdit.Delete),
            HostKeyMapper.mapKey(0x2E, none, editableFocused = true),
        )
        assertEquals(
            HostKeyAction.Edit(HostTextEdit.Enter),
            HostKeyMapper.mapKey(0x0D, none, editableFocused = true),
        )
        assertEquals(
            HostKeyAction.Edit(HostTextEdit.Enter),
            HostKeyMapper.mapKey(0x0D, none, editableFocused = false),
        )
        assertEquals(
            HostKeyAction.Edit(HostTextEdit.Tab),
            HostKeyMapper.mapKey(0x09, none, editableFocused = true),
        )
        assertEquals(
            HostKeyAction.Edit(HostTextEdit.Left),
            HostKeyMapper.mapKey(0x25, none, editableFocused = true),
        )
        assertEquals(
            HostKeyAction.Edit(HostTextEdit.Right),
            HostKeyMapper.mapKey(0x27, none, editableFocused = true),
        )
        assertEquals(
            HostKeyAction.Edit(HostTextEdit.Up),
            HostKeyMapper.mapKey(0x26, none, editableFocused = true),
        )
        assertEquals(
            HostKeyAction.Edit(HostTextEdit.Down),
            HostKeyMapper.mapKey(0x28, none, editableFocused = true),
        )
        assertEquals(
            HostKeyAction.Edit(HostTextEdit.Home),
            HostKeyMapper.mapKey(0x24, none, editableFocused = true),
        )
        assertEquals(
            HostKeyAction.Global(HostGlobalKey.Home),
            HostKeyMapper.mapKey(0x24, none, editableFocused = false),
        )
        assertEquals(
            HostKeyAction.Global(HostGlobalKey.Back),
            HostKeyMapper.mapKey(0x1B, none, editableFocused = true),
        )
        assertEquals(
            HostKeyAction.Global(HostGlobalKey.Back),
            HostKeyMapper.mapKey(0xA6, none, editableFocused = true),
        )
        assertEquals(
            HostKeyAction.Global(HostGlobalKey.Home),
            HostKeyMapper.mapKey(0xAC, none, editableFocused = false),
        )
        assertEquals(
            HostKeyAction.Global(HostGlobalKey.Recents),
            HostKeyMapper.mapKey(0x5D, none, editableFocused = false),
        )
        assertEquals(
            HostKeyAction.Global(HostGlobalKey.LockScreen),
            HostKeyMapper.mapKey(0x5F, none, editableFocused = false),
        )
        assertEquals(
            HostKeyAction.Global(HostGlobalKey.Screenshot),
            HostKeyMapper.mapKey(0x2C, none, editableFocused = false),
        )
    }

    @Test
    fun volumeAndMediaKeysAlwaysMap(): Unit {
        val none = HostKeyModifiers()
        assertEquals(
            HostKeyAction.Volume(HostVolumeKey.Mute),
            HostKeyMapper.mapKey(0xAD, none, editableFocused = false),
        )
        assertEquals(
            HostKeyAction.Volume(HostVolumeKey.Down),
            HostKeyMapper.mapKey(0xAE, none, editableFocused = true),
        )
        assertEquals(
            HostKeyAction.Volume(HostVolumeKey.Up),
            HostKeyMapper.mapKey(0xAF, none, editableFocused = true),
        )
        assertEquals(
            HostKeyAction.Media(HostMediaKey.Next),
            HostKeyMapper.mapKey(0xB0, none, editableFocused = false),
        )
        assertEquals(
            HostKeyAction.Media(HostMediaKey.Previous),
            HostKeyMapper.mapKey(0xB1, none, editableFocused = false),
        )
        assertEquals(
            HostKeyAction.Media(HostMediaKey.Stop),
            HostKeyMapper.mapKey(0xB2, none, editableFocused = false),
        )
        assertEquals(
            HostKeyAction.Media(HostMediaKey.PlayPause),
            HostKeyMapper.mapKey(0xB3, none, editableFocused = false),
        )
    }

    @Test
    fun textEditingHandlesSelectionDeletionInsertAndNavigation(): Unit {
        val backspace = HostTextEditing.apply("hello", 5, 5, HostTextEdit.Backspace)!!
        assertEquals("hell", backspace.text)
        assertEquals(4, backspace.selectionStart)
        assertTrue(backspace.textChanged)

        val deleteSelection = HostTextEditing.apply("hello", 1, 4, HostTextEdit.Delete)!!
        assertEquals("ho", deleteSelection.text)
        assertEquals(1, deleteSelection.selectionStart)

        val replaced = HostTextEditing.insert("hello", 1, 4, "i")!!
        assertEquals("hio", replaced.text)
        assertEquals(2, replaced.selectionStart)

        val left = HostTextEditing.apply("abc", 2, 2, HostTextEdit.Left)!!
        assertEquals(1, left.selectionStart)
        assertFalse(left.textChanged)
        val leftCollapse = HostTextEditing.apply("abc", 0, 3, HostTextEdit.Left)!!
        assertEquals(0, leftCollapse.selectionStart)
        val right = HostTextEditing.apply("abc", 1, 1, HostTextEdit.Right)!!
        assertEquals(2, right.selectionStart)
        val rightCollapse = HostTextEditing.apply("abc", 0, 2, HostTextEdit.Right)!!
        assertEquals(2, rightCollapse.selectionStart)

        val text = "line one\nline two\nthree"
        val lineEnd = HostTextEditing.apply(text, 3, 3, HostTextEdit.End)!!
        assertEquals(8, lineEnd.selectionStart)
        val lineStart = HostTextEditing.apply(text, 10, 10, HostTextEdit.Home)!!
        assertEquals(9, lineStart.selectionStart)
        val up = HostTextEditing.apply(text, 14, 14, HostTextEdit.Up)!!
        assertEquals(5, up.selectionStart)
        val down = HostTextEditing.apply(text, 2, 2, HostTextEdit.Down)!!
        assertEquals(11, down.selectionStart)
        val enter = HostTextEditing.apply("ab", 1, 1, HostTextEdit.Enter)!!
        assertEquals("a\nb", enter.text)
        assertEquals(2, enter.selectionStart)
    }
}
