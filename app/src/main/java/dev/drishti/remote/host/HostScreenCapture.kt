package dev.drishti.remote.host

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.util.DisplayMetrics
import android.view.Display
import android.view.WindowManager
import dev.drishti.core.protocol.DisplayInfo
import dev.drishti.core.protocol.VideoFramePacket
import dev.drishti.core.session.HostStreamConfig
import java.io.ByteArrayOutputStream
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.math.max
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch

/**
 * Captures this device's screen through MediaProjection into JPEG [VideoFramePacket]s. The
 * virtual display's longest side is capped at [maxCaptureDimension] (configurable 1280/1920/2560,
 * default 1920); [HostStreamConfig] quality/FPS/scale/paused requests are applied while encoding.
 * Rotation / display-size changes resize the virtual display, swap the ImageReader and notify
 * [onDisplayChanged] so controllers can refresh their display list. Frames are conflated so slow
 * encoding drops old images instead of building a backlog.
 */
class HostScreenCapture(
    private val context: Context,
    private val resultCode: Int,
    private val resultData: Intent,
    private val maxCaptureDimension: Int = DEFAULT_CAPTURE_DIMENSION,
    private val onFrame: suspend (VideoFramePacket) -> Unit,
    private val onStopped: () -> Unit,
    private val onDisplayChanged: (DisplayInfo) -> Unit = {},
) {
    private val appContext = context.applicationContext
    private val lock = Any()

    @Volatile
    var displayInfo: DisplayInfo = computeDisplayInfo(appContext, maxCaptureDimension)
        private set

    private val normalizedMaxDimension: Int =
        maxCaptureDimension.coerceIn(MIN_CAPTURE_DIMENSION, MAX_CAPTURE_DIMENSION_VALUE)

    @Volatile
    private var config: HostStreamConfig = HostStreamConfig()

    @Volatile
    private var stopped: Boolean = false

    private var projection: MediaProjection? = null
    private var projectionCallback: MediaProjection.Callback? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private var handlerThread: HandlerThread? = null
    private var captureHandler: Handler? = null
    private var displayManager: DisplayManager? = null
    private var displayListener: DisplayManager.DisplayListener? = null
    private var frameChannel: Channel<Bitmap>? = null
    private val bitmapPool = ConcurrentLinkedQueue<Bitmap>()
    private var encoderJob: Job? = null
    private var frameId: Int = 0
    private var lastEncodedAtMs: Long = 0L

    val isRunning: Boolean
        get() = !stopped && projection != null

    /** Active MediaProjection while hosting, for [HostAudioCapture] playback capture. */
    val activeProjection: MediaProjection?
        get() = synchronized(lock) { if (stopped) null else projection }

    fun updateConfig(newConfig: HostStreamConfig) {
        config = newConfig.normalized()
    }

    /** Starts capture; call on the main thread. Returns false when projection cannot start. */
    fun start(scope: CoroutineScope): Boolean {
        synchronized(lock) {
            if (stopped || projection != null) {
                return projection != null
            }
            val manager = appContext.getSystemService(Context.MEDIA_PROJECTION_SERVICE) as? MediaProjectionManager
                ?: return false
            val mediaProjection = try {
                manager.getMediaProjection(resultCode, resultData)
            } catch (_: Exception) {
                null
            } ?: return false

            val mainHandler = Handler(Looper.getMainLooper())
            val callback = object : MediaProjection.Callback() {
                override fun onStop() {
                    val notify: Boolean
                    synchronized(lock) {
                        notify = !stopped
                    }
                    if (notify) {
                        stopInternal()
                        onStopped()
                    }
                }
            }
            try {
                mediaProjection.registerCallback(callback, mainHandler)
            } catch (_: Exception) {
                try {
                    mediaProjection.stop()
                } catch (_: Exception) {
                    // ignored
                }
                return false
            }
            projection = mediaProjection
            projectionCallback = callback

            val thread = HandlerThread("drishti-host-capture").apply { start() }
            handlerThread = thread
            val captureHandler = Handler(thread.looper)
            this.captureHandler = captureHandler
            val currentInfo = computeDisplayInfo(appContext, normalizedMaxDimension)
            displayInfo = currentInfo
            val width = currentInfo.width
            val height = currentInfo.height
            val reader = try {
                ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2)
            } catch (_: Exception) {
                cleanupProjection()
                return false
            }
            imageReader = reader
            val channel = Channel<Bitmap>(
                capacity = Channel.CONFLATED,
                onUndeliveredElement = { bitmap -> releaseBitmap(bitmap) },
            )
            frameChannel = channel
            attachReaderListener(reader, width, height, channel, captureHandler)

            val virtual = try {
                mediaProjection.createVirtualDisplay(
                    "DrishtiRemoteHost",
                    width,
                    height,
                    appContext.resources.displayMetrics.densityDpi,
                    DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                    reader.surface,
                    null,
                    captureHandler,
                )
            } catch (_: Exception) {
                null
            }
            if (virtual == null) {
                cleanupProjection()
                return false
            }
            virtualDisplay = virtual
            registerDisplayListener(mainHandler)
            frameId = 0
            lastEncodedAtMs = 0L
            encoderJob = scope.launch(Dispatchers.Default) {
                encodeLoop(channel)
            }
            return true
        }
    }

    private fun attachReaderListener(
        reader: ImageReader,
        width: Int,
        height: Int,
        channel: Channel<Bitmap>,
        handler: Handler,
    ) {
        reader.setOnImageAvailableListener(
            object : ImageReader.OnImageAvailableListener {
                override fun onImageAvailable(imageReader: ImageReader) {
                    val image: Image = try {
                        imageReader.acquireLatestImage()
                    } catch (_: Exception) {
                        null
                    } ?: return
                    try {
                        if (!stopped && !config.paused) {
                            val bitmap = try {
                                imageToBitmap(image, width, height)
                            } catch (_: Exception) {
                                null
                            }
                            if (bitmap != null) {
                                val sent = channel.trySend(bitmap)
                                if (!sent.isSuccess) {
                                    bitmap.recycle()
                                }
                            }
                        }
                    } finally {
                        try {
                            image.close()
                        } catch (_: Exception) {
                            // ignored
                        }
                    }
                }
            },
            handler,
        )
    }

    private fun registerDisplayListener(mainHandler: Handler) {
        val manager = appContext.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager ?: return
        val listener = object : DisplayManager.DisplayListener {
            override fun onDisplayAdded(displayId: Int) = Unit

            override fun onDisplayRemoved(displayId: Int) = Unit

            override fun onDisplayChanged(displayId: Int) {
                if (displayId != Display.DEFAULT_DISPLAY) {
                    return
                }
                captureHandler?.post { handleDisplayLayoutChange() }
            }
        }
        try {
            manager.registerDisplayListener(listener, mainHandler)
            displayManager = manager
            displayListener = listener
        } catch (_: Exception) {
            // Rotation tracking is best effort; initial capture still works.
        }
    }

    private fun unregisterDisplayListener() {
        val manager = displayManager
        val listener = displayListener
        displayManager = null
        displayListener = null
        if (manager != null && listener != null) {
            try {
                manager.unregisterDisplayListener(listener)
            } catch (_: Exception) {
                // ignored
            }
        }
    }

    private fun handleDisplayLayoutChange() {
        val updated = computeDisplayInfo(appContext, normalizedMaxDimension)
        synchronized(lock) {
            if (stopped) {
                return
            }
            if (updated.width == displayInfo.width && updated.height == displayInfo.height) {
                return
            }
            val display = virtualDisplay ?: return
            val handler = captureHandler ?: return
            val channel = frameChannel ?: return
            val reader = try {
                ImageReader.newInstance(updated.width, updated.height, PixelFormat.RGBA_8888, 2)
            } catch (_: Exception) {
                return
            }
            attachReaderListener(reader, updated.width, updated.height, channel, handler)
            try {
                display.resize(
                    updated.width,
                    updated.height,
                    appContext.resources.displayMetrics.densityDpi,
                )
                display.setSurface(reader.surface)
            } catch (_: Exception) {
                try {
                    reader.setOnImageAvailableListener(null, null)
                    reader.close()
                } catch (_: Exception) {
                    // ignored
                }
                return
            }
            val oldReader = imageReader
            imageReader = reader
            displayInfo = updated
            try {
                oldReader?.setOnImageAvailableListener(null, null)
                oldReader?.close()
            } catch (_: Exception) {
                // ignored
            }
        }
        try {
            onDisplayChanged(updated)
        } catch (_: Exception) {
            // Listener failures must not stop screen capture.
        }
    }

    private suspend fun encodeLoop(channel: Channel<Bitmap>) {
        val output = ByteArrayOutputStream(64 * 1024)
        for (bitmap in channel) {
            try {
                if (stopped) {
                    continue
                }
                val current = config
                if (current.paused) {
                    continue
                }
                val now = System.currentTimeMillis()
                val minIntervalMs = 1000L / current.maxFps.coerceAtLeast(1)
                if (now - lastEncodedAtMs < minIntervalMs) {
                    continue
                }
                lastEncodedAtMs = now
                val scaled = scaleBitmap(bitmap, current.scale)
                output.reset()
                val ok = try {
                    scaled.compress(Bitmap.CompressFormat.JPEG, current.quality.coerceIn(30, 95), output)
                } catch (_: Exception) {
                    false
                }
                if (!ok) {
                    if (scaled !== bitmap) {
                        scaled.recycle()
                    }
                    continue
                }
                val packet = VideoFramePacket(
                    width = scaled.width,
                    height = scaled.height,
                    x = 0,
                    y = 0,
                    format = VideoFramePacket.FORMAT_JPEG,
                    frameId = frameId++,
                    timestampMs = System.currentTimeMillis(),
                    data = output.toByteArray(),
                )
                if (scaled !== bitmap) {
                    scaled.recycle()
                }
                try {
                    onFrame(packet)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // A closed session must not stop capture for other controllers.
                }
            } finally {
                releaseBitmap(bitmap)
            }
        }
    }

    private fun scaleBitmap(source: Bitmap, scale: Double): Bitmap {
        val safeScale = if (scale.isFinite()) scale.coerceIn(HostStreamConfig.MIN_SCALE, 1.0) else 1.0
        if (safeScale >= 0.999) {
            return source
        }
        val width = max(2, (source.width * safeScale).roundToInt())
        val height = max(2, (source.height * safeScale).roundToInt())
        return try {
            Bitmap.createScaledBitmap(source, width, height, true)
        } catch (_: Exception) {
            source
        }
    }

    fun stop() {
        val shouldNotify = synchronized(lock) { !stopped }
        stopInternal()
        if (shouldNotify) {
            onStopped()
        }
    }

    private fun stopInternal() {
        val reader: ImageReader?
        val display: VirtualDisplay?
        val projectionToStop: MediaProjection?
        val callback: MediaProjection.Callback?
        val channel: Channel<Bitmap>?
        val thread: HandlerThread?
        synchronized(lock) {
            if (stopped && projection == null && imageReader == null) {
                return
            }
            stopped = true
            reader = imageReader
            imageReader = null
            display = virtualDisplay
            virtualDisplay = null
            projectionToStop = projection
            projection = null
            callback = projectionCallback
            projectionCallback = null
            channel = frameChannel
            frameChannel = null
            thread = handlerThread
            handlerThread = null
            captureHandler = null
            encoderJob?.cancel()
            encoderJob = null
        }
        unregisterDisplayListener()
        try {
            channel?.close()
        } catch (_: Exception) {
            // ignored
        }
        try {
            reader?.setOnImageAvailableListener(null, null)
        } catch (_: Exception) {
            // ignored
        }
        try {
            reader?.close()
        } catch (_: Exception) {
            // ignored
        }
        try {
            display?.release()
        } catch (_: Exception) {
            // ignored
        }
        val activeProjection = projectionToStop
        if (activeProjection != null) {
            if (callback != null) {
                try {
                    activeProjection.unregisterCallback(callback)
                } catch (_: Exception) {
                    // ignored
                }
            }
            try {
                activeProjection.stop()
            } catch (_: Exception) {
                // ignored
            }
        }
        try {
            thread?.quitSafely()
        } catch (_: Exception) {
            // ignored
        }
        drainBitmapPool()
    }

    private fun cleanupProjection() {
        val reader = imageReader
        imageReader = null
        try {
            reader?.setOnImageAvailableListener(null, null)
        } catch (_: Exception) {
            // ignored
        }
        try {
            reader?.close()
        } catch (_: Exception) {
            // ignored
        }
        val channel = frameChannel
        frameChannel = null
        try {
            channel?.close()
        } catch (_: Exception) {
            // ignored
        }
        val thread = handlerThread
        handlerThread = null
        captureHandler = null
        try {
            thread?.quitSafely()
        } catch (_: Exception) {
            // ignored
        }
        unregisterDisplayListener()
        val activeProjection = projection
        projection = null
        val callback = projectionCallback
        projectionCallback = null
        if (activeProjection != null) {
            if (callback != null) {
                try {
                    activeProjection.unregisterCallback(callback)
                } catch (_: Exception) {
                    // ignored
                }
            }
            try {
                activeProjection.stop()
            } catch (_: Exception) {
                // ignored
            }
        }
        stopped = true
    }

    private fun acquireBitmap(width: Int, height: Int): Bitmap {
        while (true) {
            val candidate = bitmapPool.poll() ?: break
            if (!candidate.isRecycled && candidate.width == width && candidate.height == height) {
                return candidate
            }
            if (!candidate.isRecycled) {
                candidate.recycle()
            }
        }
        return Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
    }

    private fun releaseBitmap(bitmap: Bitmap) {
        if (bitmap.isRecycled) {
            return
        }
        if (stopped || bitmapPool.size >= BITMAP_POOL_SIZE) {
            bitmap.recycle()
            return
        }
        bitmapPool.offer(bitmap)
    }

    private fun drainBitmapPool() {
        while (true) {
            val candidate = bitmapPool.poll() ?: break
            if (!candidate.isRecycled) {
                candidate.recycle()
            }
        }
    }

    private fun imageToBitmap(image: Image, width: Int, height: Int): Bitmap {
        val plane = image.planes[0]
        val buffer = plane.buffer
        val pixelStride = plane.pixelStride
        val rowStride = plane.rowStride
        val rowPadding = rowStride - pixelStride * width
        val paddedWidth = width + if (pixelStride > 0) rowPadding / pixelStride else 0
        val padded = acquireBitmap(paddedWidth, height)
        buffer.rewind()
        padded.copyPixelsFromBuffer(buffer)
        if (paddedWidth == width) {
            return padded
        }
        val cropped = Bitmap.createBitmap(padded, 0, 0, width, height)
        releaseBitmap(padded)
        return cropped
    }

    companion object {
        const val DEFAULT_CAPTURE_DIMENSION = 1920
        private const val BITMAP_POOL_SIZE = 2
        private const val MIN_CAPTURE_DIMENSION = 640
        private const val MAX_CAPTURE_DIMENSION_VALUE = 3840

        fun computeDisplayInfo(
            context: Context,
            maxDimensionLimit: Int = DEFAULT_CAPTURE_DIMENSION,
        ): DisplayInfo {
            val cap = maxDimensionLimit.coerceIn(MIN_CAPTURE_DIMENSION, MAX_CAPTURE_DIMENSION_VALUE)
            val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
            val rawWidth: Int
            val rawHeight: Int
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val bounds = windowManager.currentWindowMetrics.bounds
                rawWidth = bounds.width()
                rawHeight = bounds.height()
            } else {
                val metrics = DisplayMetrics()
                @Suppress("DEPRECATION")
                windowManager.defaultDisplay.getRealMetrics(metrics)
                rawWidth = metrics.widthPixels
                rawHeight = metrics.heightPixels
            }
            val safeWidth = rawWidth.coerceAtLeast(2)
            val safeHeight = rawHeight.coerceAtLeast(2)
            val maxDimension = max(safeWidth, safeHeight)
            val scale = if (maxDimension > cap) cap.toDouble() / maxDimension else 1.0
            val width = even(max(2, (safeWidth * scale).roundToInt()))
            val height = even(max(2, (safeHeight * scale).roundToInt()))
            return DisplayInfo(
                index = 0,
                name = "Android screen",
                x = 0,
                y = 0,
                width = width,
                height = height,
                primary = true,
            )
        }

        private fun even(value: Int): Int = if (value % 2 == 0) value else value + 1
    }
}
