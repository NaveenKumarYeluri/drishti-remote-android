package dev.drishti.remote.ui.input

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TouchInputMathTests {
    @Test
    fun fitRectLetterboxesWidescreenFrameInSquareBounds(): Unit {
        val rect = checkNotNull(DisplayCoordinates.fitRect(1000f, 1000f, 16, 9))
        assertEquals(0f, rect.left, 0.001f)
        assertEquals(218.75f, rect.top, 0.001f)
        assertEquals(1000f, rect.width, 0.001f)
        assertEquals(562.5f, rect.height, 0.001f)

        assertNull(DisplayCoordinates.fitRect(0f, 100f, 16, 9))
        assertNull(DisplayCoordinates.fitRect(100f, 100f, 0, 9))
    }

    @Test
    fun mapPointTranslatesLetterboxedAndClampedCoordinates(): Unit {
        // 1000x500 bounds with 1000x1000 frame -> pillarboxed: 250px bars on each side.
        val center = checkNotNull(DisplayCoordinates.mapPoint(500f, 250f, 1000f, 500f, 1000, 1000, clamp = false))
        assertEquals(0.5, center.x, 0.0001)
        assertEquals(0.5, center.y, 0.0001)

        val leftEdge = checkNotNull(DisplayCoordinates.mapPoint(250f, 0f, 1000f, 500f, 1000, 1000, clamp = false))
        assertEquals(0.0, leftEdge.x, 0.0001)
        assertEquals(0.0, leftEdge.y, 0.0001)

        assertNull(DisplayCoordinates.mapPoint(100f, 250f, 1000f, 500f, 1000, 1000, clamp = false))
        val clamped = checkNotNull(DisplayCoordinates.mapPoint(100f, 600f, 1000f, 500f, 1000, 1000, clamp = true))
        assertEquals(0.0, clamped.x, 0.0001)
        assertEquals(1.0, clamped.y, 0.0001)

        assertNull(DisplayCoordinates.mapPoint(1f, 1f, 1000f, 500f, 0, 0, clamp = true))
    }

    @Test
    fun virtualCursorMovesRelativelyAndClampsToDisplay(): Unit {
        val cursor = VirtualCursor()
        assertEquals(NormalizedPoint(0.5, 0.5), cursor.point)

        val moved = cursor.moveBy(100f, -50f, surfaceWidth = 1000f, surfaceHeight = 1000f, sensitivity = 1.0)
        assertEquals(0.6, moved.x, 0.0001)
        assertEquals(0.45, moved.y, 0.0001)

        val clamped = cursor.moveBy(5000f, -5000f, 1000f, 1000f, sensitivity = 1.0)
        assertEquals(1.0, clamped.x, 0.0)
        assertEquals(0.0, clamped.y, 0.0)

        val ignored = cursor.moveBy(Float.NaN, Float.POSITIVE_INFINITY, 1000f, 1000f)
        assertEquals(1.0, ignored.x, 0.0)
        assertEquals(0.0, ignored.y, 0.0)

        cursor.reset()
        assertEquals(0.5, cursor.x, 0.0)
        assertEquals(0.5, cursor.y, 0.0)
    }

    @Test
    fun scrollAccumulatorEmitsWholeNotchesAndKeepsRemainder(): Unit {
        val scroll = ScrollAccumulator(stepPixels = 48f)
        assertEquals(0, scroll.add(20f))
        assertEquals(0, scroll.add(20f))
        assertEquals(1, scroll.add(20f))
        assertEquals(0, scroll.add(28f))
        scroll.reset()
        assertEquals(-1, scroll.add(-48f))
        assertEquals(0, scroll.add(Float.NaN))
    }

    @Test
    fun zoomAccumulatorEmitsPositiveForSpreadAndNegativeForPinch(): Unit {
        val zoom = ZoomAccumulator(stepPixels = 40f)
        assertEquals(0, zoom.add(25f))
        assertEquals(1, zoom.add(25f))
        // 10px of remainder carries over, so -40px is not a whole notch yet.
        assertEquals(0, zoom.add(-40f))
        assertEquals(-1, zoom.add(-10f))
        assertEquals(0, zoom.add(Float.POSITIVE_INFINITY))
        zoom.reset()
        assertEquals(0, zoom.add(39f))
    }
}
