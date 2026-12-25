package dev.drishti.remote.ui.input

import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntSize
import dev.drishti.core.input.InputControls
import dev.drishti.core.input.RemoteKey
import dev.drishti.core.input.VirtualKeys
import dev.drishti.core.protocol.ControlMessage
import dev.drishti.core.protocol.MouseButtons
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Transparent gesture surface rendered over the video. It maps touches to normalized display
 * coordinates (or relative trackpad movement) and emits protocol input messages. The surface is
 * inert while [interactive] is false, which is how view-only sessions suppress all input.
 */
@Composable
fun TouchSurface(
    interactive: Boolean,
    mode: InputMode,
    frameWidth: Int,
    frameHeight: Int,
    cursor: VirtualCursor,
    onInput: (ControlMessage) -> Unit,
    modifier: Modifier = Modifier,
) {
    val currentOnInput by rememberUpdatedState(onInput)
    val surfaceDescription = when {
        !interactive -> "Remote PC screen. View only."
        mode == InputMode.Trackpad -> "Remote PC screen. Trackpad input mode."
        else -> "Remote PC screen. Direct touch input mode."
    }
    Box(
        modifier = modifier
            .fillMaxSize()
            .semantics { contentDescription = surfaceDescription }
            .pointerInput(interactive, mode, frameWidth, frameHeight) {
                if (!interactive || frameWidth <= 0 || frameHeight <= 0) {
                    return@pointerInput
                }
                when (mode) {
                    InputMode.Direct -> runDirectGestures(
                        frameWidth = frameWidth,
                        frameHeight = frameHeight,
                        send = { currentOnInput(it) },
                    )

                    InputMode.Trackpad -> runTrackpadGestures(
                        cursor = cursor,
                        send = { currentOnInput(it) },
                    )
                }
            },
    )
}

private data class DownInfo(val change: PointerInputChange, val size: IntSize)

private suspend fun PointerInputScope.runDirectGestures(
    frameWidth: Int,
    frameHeight: Int,
    send: (ControlMessage) -> Unit,
) {
    val multi = MultiTouchTracker()
    while (true) {
        val downInfo = awaitPointerEventScope {
            val down = awaitFirstDown(requireUnconsumed = false)
            DownInfo(down, size)
        }
        val width = downInfo.size.width.toFloat()
        val height = downInfo.size.height.toFloat()
        val start = downInfo.change.position
        val startPoint = mapPoint(start, width, height, frameWidth, frameHeight) ?: continue
        multi.reset()

        val completed: Boolean? = withTimeoutOrNull<Boolean>(viewConfiguration.longPressTimeoutMillis) {
            awaitPointerEventScope<Boolean> {
                var leftDown = false
                var multiTouch = false
                var lastPoint = startPoint
                while (true) {
                    val event = awaitPointerEvent()
                    val pressed = event.changes.filter { it.pressed }
                    if (pressed.isEmpty()) {
                        if (leftDown) {
                            send(InputControls.mouseButton(MouseButtons.LEFT, down = false))
                        } else if (!multiTouch) {
                            sendClick(startPoint, send)
                        }
                        break
                    }
                    if (pressed.size >= 2) {
                        if (leftDown) {
                            send(InputControls.mouseButton(MouseButtons.LEFT, down = false))
                            leftDown = false
                        }
                        multiTouch = true
                        multi.onEvent(pressed, send)
                    } else {
                        val change = pressed[0]
                        if (multiTouch) {
                            // Wait for all fingers to lift after a multi-touch gesture.
                        } else if (!leftDown) {
                            if ((change.position - start).getDistance() > viewConfiguration.touchSlop) {
                                send(InputControls.mouseMove(startPoint.x, startPoint.y))
                                send(InputControls.mouseButton(MouseButtons.LEFT, down = true, startPoint.x, startPoint.y))
                                leftDown = true
                            }
                        } else {
                            val point = mapPoint(change.position, width, height, frameWidth, frameHeight) ?: lastPoint
                            if (point != lastPoint) {
                                lastPoint = point
                                send(InputControls.mouseMove(point.x, point.y))
                            }
                        }
                        multi.onEvent(pressed, send)
                    }
                }
                true
            }
        }

        if (completed == null) {
            // Long press: right click at the initial touch point, then wait for release.
            send(InputControls.mouseMove(startPoint.x, startPoint.y))
            send(InputControls.mouseButton(MouseButtons.RIGHT, down = true, startPoint.x, startPoint.y))
            send(InputControls.mouseButton(MouseButtons.RIGHT, down = false, startPoint.x, startPoint.y))
            awaitPointerEventScope {
                var anyPressed = true
                while (anyPressed) {
                    val event = awaitPointerEvent()
                    anyPressed = event.changes.any { it.pressed }
                }
            }
        }
    }
}

private suspend fun PointerInputScope.runTrackpadGestures(
    cursor: VirtualCursor,
    send: (ControlMessage) -> Unit,
) {
    val multi = MultiTouchTracker()
    var lastTapUptime = 0L

    while (true) {
        val downInfo = awaitPointerEventScope {
            val down = awaitFirstDown(requireUnconsumed = false)
            DownInfo(down, size)
        }
        val width = downInfo.size.width.toFloat()
        val height = downInfo.size.height.toFloat()
        if (width <= 0f || height <= 0f) {
            continue
        }
        val down = downInfo.change
        val doubleTapCandidate = lastTapUptime > 0L &&
            down.uptimeMillis - lastTapUptime in 0L..viewConfiguration.doubleTapTimeoutMillis
        multi.reset()

        awaitPointerEventScope {
            var moved = false
            var dragging = false
            var multiTouch = false
            var lastPosition = down.position
            while (true) {
                val event = awaitPointerEvent()
                val pressed = event.changes.filter { it.pressed }
                if (pressed.isEmpty()) {
                    val upTime = event.changes.firstOrNull()?.uptimeMillis ?: down.uptimeMillis
                    if (dragging) {
                        send(InputControls.mouseButton(MouseButtons.LEFT, down = false))
                        lastTapUptime = 0L
                    } else if (!multiTouch && !moved) {
                        sendClick(cursor.point, send)
                        lastTapUptime = upTime
                    } else {
                        lastTapUptime = 0L
                    }
                    return@awaitPointerEventScope
                }
                if (pressed.size >= 2) {
                    if (dragging) {
                        send(InputControls.mouseButton(MouseButtons.LEFT, down = false))
                        dragging = false
                    }
                    multiTouch = true
                    multi.onEvent(pressed, send)
                    lastPosition = pressed[0].position
                    continue
                }
                val change = pressed[0]
                val position = change.position
                if (multiTouch) {
                    lastPosition = position
                    continue
                }
                val delta = position - lastPosition
                lastPosition = position
                if (!moved && (position - down.position).getDistance() > viewConfiguration.touchSlop) {
                    moved = true
                }
                if (moved) {
                    val point = cursor.moveBy(delta.x, delta.y, width, height)
                    send(InputControls.mouseMove(point.x, point.y))
                    if (doubleTapCandidate && !dragging) {
                        send(InputControls.mouseButton(MouseButtons.LEFT, down = true, point.x, point.y))
                        dragging = true
                    }
                }
                multi.onEvent(pressed, send)
            }
        }
    }
}

private fun sendClick(point: NormalizedPoint, send: (ControlMessage) -> Unit) {
    send(InputControls.mouseMove(point.x, point.y))
    send(InputControls.mouseButton(MouseButtons.LEFT, down = true, point.x, point.y))
    send(InputControls.mouseButton(MouseButtons.LEFT, down = false, point.x, point.y))
}

private fun mapPoint(
    position: Offset,
    width: Float,
    height: Float,
    frameWidth: Int,
    frameHeight: Int,
): NormalizedPoint? = DisplayCoordinates.mapPoint(
    x = position.x,
    y = position.y,
    boundsWidth = width,
    boundsHeight = height,
    frameWidth = frameWidth,
    frameHeight = frameHeight,
    clamp = true,
)

/**
 * Shared two-finger gesture state: centroid movement becomes vertical wheel notches and pinch
 * distance changes become Ctrl+wheel zoom notches.
 */
private class MultiTouchTracker {
    private val scroll = ScrollAccumulator()
    private val zoom = ZoomAccumulator()
    private var lastCentroid: Offset? = null
    private var lastDistance = 0f
    private var lastCount = 0

    fun reset() {
        scroll.reset()
        zoom.reset()
        lastCentroid = null
        lastDistance = 0f
        lastCount = 0
    }

    fun onEvent(pressed: List<PointerInputChange>, send: (ControlMessage) -> Unit) {
        if (pressed.size < 2) {
            lastCentroid = null
            lastDistance = 0f
            lastCount = pressed.size
            return
        }
        var sumX = 0f
        var sumY = 0f
        pressed.forEach { change ->
            sumX += change.position.x
            sumY += change.position.y
        }
        val centroid = Offset(sumX / pressed.size, sumY / pressed.size)
        val distance = (pressed[0].position - pressed[1].position).getDistance()
        val previous = lastCentroid
        if (previous != null && lastCount >= 2) {
            val notches = scroll.add(centroid.y - previous.y)
            if (notches != 0) {
                send(InputControls.mouseWheel(notches * VirtualKeys.WHEEL_NOTCH))
            }
            val zoomNotches = zoom.add(distance - lastDistance)
            if (zoomNotches != 0) {
                send(InputControls.key(RemoteKey.LeftCtrl, down = true))
                send(InputControls.mouseWheel(zoomNotches * VirtualKeys.WHEEL_NOTCH))
                send(InputControls.key(RemoteKey.LeftCtrl, down = false))
            }
        }
        lastCentroid = centroid
        lastDistance = distance
        lastCount = pressed.size
    }
}
