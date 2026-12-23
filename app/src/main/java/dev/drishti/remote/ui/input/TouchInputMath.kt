package dev.drishti.remote.ui.input

/** Normalized coordinates relative to the selected remote display (0..1 on both axes). */
data class NormalizedPoint(val x: Double, val y: Double)

/** Touch input modes offered by the viewer. */
enum class InputMode(val label: String, val hint: String) {
    Direct(
        label = "Direct touch",
        hint = "Tap to click \u2022 long-press for right click \u2022 drag \u2022 two fingers scroll or pinch",
    ),
    Trackpad(
        label = "Trackpad",
        hint = "Drag to move cursor \u2022 tap to click \u2022 double-tap and drag \u2022 two fingers scroll",
    ),
}

object DisplayCoordinates {
    data class FitRect(val left: Float, val top: Float, val width: Float, val height: Float)

    /** The aspect-fit rectangle of a frame inside bounds, matching Compose `ContentScale.Fit`. */
    fun fitRect(boundsWidth: Float, boundsHeight: Float, frameWidth: Int, frameHeight: Int): FitRect? {
        if (boundsWidth <= 0f || boundsHeight <= 0f || frameWidth <= 0 || frameHeight <= 0) {
            return null
        }
        val scale = minOf(boundsWidth / frameWidth.toFloat(), boundsHeight / frameHeight.toFloat())
        val renderedWidth = frameWidth * scale
        val renderedHeight = frameHeight * scale
        return FitRect(
            left = (boundsWidth - renderedWidth) / 2f,
            top = (boundsHeight - renderedHeight) / 2f,
            width = renderedWidth,
            height = renderedHeight,
        )
    }

    /**
     * Maps a surface pixel position to normalized display coordinates. With [clamp] false,
     * touches in the letterbox bars return null; with true they clamp to the nearest edge.
     */
    fun mapPoint(
        x: Float,
        y: Float,
        boundsWidth: Float,
        boundsHeight: Float,
        frameWidth: Int,
        frameHeight: Int,
        clamp: Boolean,
    ): NormalizedPoint? {
        val rect = fitRect(boundsWidth, boundsHeight, frameWidth, frameHeight) ?: return null
        if (rect.width <= 0f || rect.height <= 0f) {
            return null
        }
        val nx = (x - rect.left) / rect.width
        val ny = (y - rect.top) / rect.height
        if (!clamp && (nx < 0f || nx > 1f || ny < 0f || ny > 1f)) {
            return null
        }
        return NormalizedPoint(
            x = nx.coerceIn(0f, 1f).toDouble(),
            y = ny.coerceIn(0f, 1f).toDouble(),
        )
    }
}

/**
 * Tracks the host cursor position in normalized coordinates for trackpad mode, where movement
 * is relative to the finger delta rather than absolute on the video surface.
 */
class VirtualCursor(startX: Double = 0.5, startY: Double = 0.5) {
    var x: Double = startX.coerceIn(0.0, 1.0)
        private set
    var y: Double = startY.coerceIn(0.0, 1.0)
        private set

    val point: NormalizedPoint
        get() = NormalizedPoint(x, y)

    fun moveBy(
        dxPixels: Float,
        dyPixels: Float,
        surfaceWidth: Float,
        surfaceHeight: Float,
        sensitivity: Double = DEFAULT_SENSITIVITY,
    ): NormalizedPoint {
        if (surfaceWidth > 0f && dxPixels.isFinite() && sensitivity > 0.0) {
            x = (x + (dxPixels / surfaceWidth) * sensitivity).coerceIn(0.0, 1.0)
        }
        if (surfaceHeight > 0f && dyPixels.isFinite() && sensitivity > 0.0) {
            y = (y + (dyPixels / surfaceHeight) * sensitivity).coerceIn(0.0, 1.0)
        }
        return point
    }

    fun reset() {
        x = 0.5
        y = 0.5
    }

    companion object {
        const val DEFAULT_SENSITIVITY: Double = 1.5
    }
}

/**
 * Converts continuous finger travel into whole scroll-wheel notches. One notch is one wheel
 * delta of 120 on the wire; leftover travel carries over to the next event.
 */
class ScrollAccumulator(private val stepPixels: Float = DEFAULT_STEP_PIXELS) {
    private var accumulated = 0f

    init {
        require(stepPixels > 0f) { "stepPixels must be positive." }
    }

    /** Adds finger deltas (pixels) and returns the number of whole notches to send. */
    fun add(deltaPixels: Float): Int {
        if (!deltaPixels.isFinite()) {
            return 0
        }
        accumulated += deltaPixels
        var notches = 0
        while (accumulated >= stepPixels) {
            accumulated -= stepPixels
            notches += 1
        }
        while (accumulated <= -stepPixels) {
            accumulated += stepPixels
            notches -= 1
        }
        return notches
    }

    fun reset() {
        accumulated = 0f
    }

    companion object {
        const val DEFAULT_STEP_PIXELS: Float = 48f
    }
}

/**
 * Converts pinch-distance changes into zoom-wheel notches (sent as Ctrl + mouse wheel).
 * Positive deltas mean fingers moving apart (zoom in).
 */
class ZoomAccumulator(private val stepPixels: Float = DEFAULT_STEP_PIXELS) {
    private var accumulated = 0f

    init {
        require(stepPixels > 0f) { "stepPixels must be positive." }
    }

    fun add(distanceDeltaPixels: Float): Int {
        if (!distanceDeltaPixels.isFinite()) {
            return 0
        }
        accumulated += distanceDeltaPixels
        var notches = 0
        while (accumulated >= stepPixels) {
            accumulated -= stepPixels
            notches += 1
        }
        while (accumulated <= -stepPixels) {
            accumulated += stepPixels
            notches -= 1
        }
        return notches
    }

    fun reset() {
        accumulated = 0f
    }

    companion object {
        const val DEFAULT_STEP_PIXELS: Float = 48f
    }
}
