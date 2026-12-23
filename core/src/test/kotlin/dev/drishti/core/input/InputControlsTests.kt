package dev.drishti.core.input

import dev.drishti.core.protocol.ControlMessageCodec
import dev.drishti.core.protocol.ControlTypes
import dev.drishti.core.protocol.MouseButtons
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class InputControlsTests {
    @Test
    fun mouseMoveClampsAndSerializesNormalizedCoordinates() {
        val message = InputControls.mouseMove(0.25, 0.5)
        assertEquals(ControlTypes.MOUSE_MOVE, message.type)
        assertEquals(0.25, message.nx)
        assertEquals(0.5, message.ny)

        val clamped = InputControls.mouseMove(-2.0, 3.0)
        assertEquals(0.0, clamped.nx)
        assertEquals(1.0, clamped.ny)

        val nonFinite = InputControls.mouseMove(Double.NaN, Double.POSITIVE_INFINITY)
        assertEquals(0.0, nonFinite.nx)
        assertEquals(0.0, nonFinite.ny)

        val json = ControlMessageCodec.serialize(message)
        assertTrue(json.contains("\"type\":\"mouse_move\""))
        assertTrue(json.contains("\"nx\":0.25"))
        assertTrue(json.contains("\"ny\":0.5"))
        assertTrue(!json.contains("\"button\""))
        val decoded = assertNotNull(ControlMessageCodec.deserialize(json))
        assertEquals(message, decoded)
    }

    @Test
    fun mouseButtonNormalizesButtonAndOptionalCoordinates() {
        val down = InputControls.mouseButton(MouseButtons.RIGHT, down = true, nx = 1.5, ny = -0.5)
        assertEquals(ControlTypes.MOUSE_BUTTON, down.type)
        assertEquals("right", down.button)
        assertEquals(true, down.down)
        assertEquals(1.0, down.nx)
        assertEquals(0.0, down.ny)

        val up = InputControls.mouseButton(" LEFT ", down = false)
        assertEquals("left", up.button)
        assertEquals(false, up.down)
        assertNull(up.nx)
        assertNull(up.ny)
        val json = ControlMessageCodec.serialize(up)
        assertTrue(!json.contains("\"nx\""))
        assertTrue(!json.contains("\"ny\""))
        assertEquals(up, ControlMessageCodec.deserialize(json))

        val missingPoint = InputControls.mouseButton("middle", down = true, nx = 0.5, ny = Double.NaN)
        assertEquals("middle", missingPoint.button)
        assertNull(missingPoint.nx)
        assertNull(missingPoint.ny)

        assertFailsWith<IllegalArgumentException> {
            InputControls.mouseButton("back", down = true)
        }
    }

    @Test
    fun mouseWheelClampsToHostRange() {
        val notch = InputControls.mouseWheel(120)
        assertEquals(ControlTypes.MOUSE_WHEEL, notch.type)
        assertEquals(120, notch.delta)

        assertEquals(-1200, InputControls.mouseWheel(-5000).delta)
        assertEquals(1200, InputControls.mouseWheel(5000).delta)
        val decoded = assertNotNull(ControlMessageCodec.deserialize(ControlMessageCodec.serialize(notch)))
        assertEquals(notch, decoded)
    }

    @Test
    fun keyBuildersCarryVirtualKeyDownAndExtendedFlags() {
        val enterDown = InputControls.key(RemoteKey.Enter, down = true)
        assertEquals(ControlTypes.KEY, enterDown.type)
        assertEquals(0x0D, enterDown.vk)
        assertEquals(true, enterDown.down)
        assertEquals(false, enterDown.extended)

        val deleteUp = InputControls.key(RemoteKey.Delete, down = false)
        assertEquals(0x2E, deleteUp.vk)
        assertEquals(false, deleteUp.down)
        assertEquals(true, deleteUp.extended)

        val raw = InputControls.key(0x41, down = true, extended = false)
        assertEquals(0x41, raw.vk)
        assertEquals(true, raw.down)
        assertEquals(false, raw.extended)

        val decoded = assertNotNull(ControlMessageCodec.deserialize(ControlMessageCodec.serialize(deleteUp)))
        assertEquals(deleteUp, decoded)

        assertFailsWith<IllegalArgumentException> { InputControls.key(0, down = true) }
        assertFailsWith<IllegalArgumentException> { InputControls.key(256, down = false) }
    }

    @Test
    fun textRejectsEmptyAndOversizedInput() {
        val message = assertNotNull(InputControls.text("Hello, \u4E16\u754C \uD83D\uDE00"))
        assertEquals(ControlTypes.TEXT, message.type)
        assertEquals("Hello, \u4E16\u754C \uD83D\uDE00", message.text)

        val decoded = assertNotNull(ControlMessageCodec.deserialize(ControlMessageCodec.serialize(message)))
        assertEquals(message, decoded)

        assertNull(InputControls.text(""))
        assertNull(InputControls.text("a".repeat(VirtualKeys.MAX_TEXT_CHARS + 1)))
        assertNotNull(InputControls.text(" ".repeat(VirtualKeys.MAX_TEXT_CHARS)))
    }

    @Test
    fun textChunksSplitLongTextAndKeepSurrogatePairsWhole() {
        assertTrue(InputControls.textChunks("").isEmpty())
        val exact = InputControls.textChunks("abc", maxChars = 3)
        assertEquals(listOf("abc"), exact.map { it.text })

        // Each emoji is two UTF-16 code units; maxChars=3 forces a boundary between emoji.
        val emoji = "\uD83D\uDE00"
        val source = "a$emoji$emoji" + "b".repeat(5)
        val chunks = InputControls.textChunks(source, maxChars = 3)
        assertTrue(chunks.all { it.text != null && it.text.length <= 3 })
        assertEquals(source, chunks.joinToString("") { it.text.orEmpty() })
        chunks.forEach { chunk ->
            val text = chunk.text.orEmpty()
            val startsWithLow = text.isNotEmpty() && text[0].isLowSurrogate()
            val endsWithHigh = text.isNotEmpty() && text.last().isHighSurrogate()
            assertTrue(!startsWithLow && !endsWithHigh, "Chunk split a surrogate pair: $text")
        }
    }
}
