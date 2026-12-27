package dev.drishti.core.session

import dev.drishti.core.crypto.SecureChannelException
import dev.drishti.core.protocol.ChatRules
import dev.drishti.core.protocol.ClipboardRules
import dev.drishti.core.protocol.ControlMessage
import dev.drishti.core.protocol.ControlTypes
import dev.drishti.core.protocol.DisplayInfo
import dev.drishti.core.protocol.SessionPacket
import dev.drishti.core.transport.TransportKind
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** Stream settings requested by the active controller via `set_stream`. */
data class HostStreamConfig(
    val quality: Int = DEFAULT_QUALITY,
    val maxFps: Int = DEFAULT_MAX_FPS,
    val scale: Double = DEFAULT_SCALE,
    val paused: Boolean = false,
) {
    fun normalized(): HostStreamConfig = HostStreamConfig(
        quality = quality.coerceIn(MIN_QUALITY, MAX_QUALITY),
        maxFps = maxFps.coerceIn(MIN_FPS, MAX_FPS),
        scale = if (scale.isFinite()) scale.coerceIn(MIN_SCALE, MAX_SCALE) else DEFAULT_SCALE,
        paused = paused,
    )

    companion object {
        const val DEFAULT_QUALITY = 75
        const val DEFAULT_MAX_FPS = 30
        const val DEFAULT_SCALE = 1.0
        const val MIN_QUALITY = 30
        const val MAX_QUALITY = 95
        const val MIN_FPS = 5
        const val MAX_FPS = 30
        const val MIN_SCALE = 0.25
        const val MAX_SCALE = 1.0
    }
}

/** Platform input bridge invoked by [HostSession] for non-view-only controller controls. */
interface HostInputSink {
    fun onMouseMove(nx: Double, ny: Double) {}
    fun onMouseButton(button: String, down: Boolean, nx: Double?, ny: Double?) {}
    fun onMouseWheel(delta: Int) {}
    fun onKey(vk: Int, down: Boolean, extended: Boolean) {}
    fun onText(text: String) {}
}

/** Platform clipboard bridge used for plain-text and PNG image host clipboard sync. */
interface HostClipboardSink {
    /** Returns the current clipboard text, or null when unavailable/empty. */
    fun readText(): String? = null

    /** Replaces the local clipboard with [text]. */
    fun writeText(text: String) {}

    /** Returns the current clipboard image as PNG bytes, or null when unavailable. */
    fun readImagePng(): ByteArray? = null

    /** Replaces the local clipboard with a PNG image (validated by the caller). */
    fun writeImagePng(png: ByteArray) {}
}

/** Result of a host session loop, reported after the session ends. */
data class HostSessionEnd(val reason: String, val durationMs: Long)

/**
 * Host-side encrypted session after [HostHandshake] approval: handles the controller `hello`,
 * sends `session_info`, serves control/input traffic and forwards outbound JPEG video frames.
 * Plain-text and PNG image host clipboard sync is supported when not view-only; copied-file
 * clipboard batches, file transfer and host audio are not offered by the Android host yet.
 */
class HostSession(
    private val secure: SecureSession,
    val controllerName: String,
    val viewOnly: Boolean,
    private val hostName: String,
    private val platform: String = "android",
    private val version: String = "0.1.0",
    val displays: List<DisplayInfo>,
    private val input: HostInputSink = object : HostInputSink {},
    private val clipboard: HostClipboardSink = object : HostClipboardSink {},
    private val onChat: (String) -> Unit = {},
    private val onStreamChanged: (HostStreamConfig) -> Unit = {},
) {
    private val closed = AtomicBoolean(false)
    private val startedAtMs = System.currentTimeMillis()

    @Volatile
    private var clipboardSignature: String? = null

    @Volatile
    private var clipboardAppliedAtNanos: Long = 0L

    private val _streamConfig = MutableStateFlow(HostStreamConfig())
    val streamConfig: StateFlow<HostStreamConfig> = _streamConfig.asStateFlow()

    private val _selectedDisplay = MutableStateFlow(displays.firstOrNull()?.index ?: 0)
    val selectedDisplay: StateFlow<Int> = _selectedDisplay.asStateFlow()

    val transportKind: TransportKind
        get() = secure.transportKind

    val isClosed: Boolean
        get() = closed.get()

    /**
     * Runs the host session until disconnect, transport close or cancellation, then disposes the
     * secure session and returns the end reason metadata.
     */
    suspend fun run(): HostSessionEnd = coroutineScope {
        var reason = "connection_lost"
        var clipboardJob: Job? = null
        try {
            val helloPacket = secure.receive() ?: return@coroutineScope finish(reason)
            val hello = (helloPacket as? SessionPacket.Control)?.message
            if (hello == null || hello.type != ControlTypes.HELLO) {
                return@coroutineScope finish("protocol_error")
            }
            val controllerVersion = hello.version
            sendControl(
                ControlMessage(
                    type = ControlTypes.SESSION_INFO,
                    hostName = hostName,
                    platform = platform,
                    version = version,
                    protocolVersion = HostHandshake.PROTOCOL_VERSION,
                    displays = displays,
                    viewOnly = viewOnly,
                    supportsClipboard = !viewOnly,
                    supportsFileTransfer = false,
                    supportsAudio = false,
                ),
            )
            if (controllerVersion != null) {
                // Controller version is informational only; protocol compatibility is negotiated
                // by the handshake version.
            }
            if (!viewOnly) {
                // Snapshot the current clipboard so polling only pushes changes made after connect;
                // the controller asks for the initial value with clipboard_get.
                readLocalClipboardSnapshot()?.let { clipboardSignature = it.signature }
                clipboardJob = launch { clipboardLoop() }
            }

            loop@ while (!closed.get()) {
                val packet = secure.receive() ?: break@loop
                when (packet) {
                    is SessionPacket.Control -> {
                        val ended = handleControl(packet.message)
                        if (ended != null) {
                            reason = ended
                            break@loop
                        }
                    }

                    is SessionPacket.ClipboardText -> {
                        if (!viewOnly) {
                            applyClipboardFromController(packet.text)
                        }
                    }

                    is SessionPacket.ClipboardImage -> {
                        if (!viewOnly) {
                            applyClipboardImageFromController(packet.png)
                        }
                    }

                    is SessionPacket.FileChunk -> Unit
                    is SessionPacket.Video -> Unit
                    is SessionPacket.Audio -> Unit
                }
            }
        } catch (e: CancellationException) {
            finish("disconnected")
            throw e
        } catch (_: SecureChannelException) {
            reason = "security_error"
        } catch (_: IOException) {
            reason = "connection_lost"
        } catch (_: Exception) {
            reason = "connection_lost"
        } finally {
            clipboardJob?.cancel()
        }
        finish(reason)
    }

    /** Sends one JPEG video frame to the controller. Safe to call from a capture coroutine. */
    suspend fun sendVideoFrame(frame: dev.drishti.core.protocol.VideoFramePacket) {
        if (closed.get()) {
            return
        }
        secure.sendVideoFrame(frame)
    }

    /** Sends a notice control to the controller. */
    suspend fun sendNotice(message: String, level: String? = null) {
        if (closed.get()) {
            return
        }
        secure.sendControl(
            ControlMessage(type = ControlTypes.NOTICE, message = message, level = level),
        )
    }

    /** Aborts the session immediately. */
    fun abort() {
        if (closed.compareAndSet(false, true)) {
            secure.dispose()
        }
    }

    private suspend fun handleControl(message: ControlMessage): String? {
        when (message.type) {
            ControlTypes.PING -> {
                sendControl(
                    ControlMessage(
                        type = ControlTypes.PONG,
                        id = message.id,
                        timestampMs = message.timestampMs,
                        hostTimeMs = System.currentTimeMillis(),
                    ),
                )
            }

            ControlTypes.SET_STREAM -> {
                val current = _streamConfig.value
                val updated = HostStreamConfig(
                    quality = message.quality ?: current.quality,
                    maxFps = message.maxFps ?: current.maxFps,
                    scale = message.scale ?: current.scale,
                    paused = message.paused ?: current.paused,
                ).normalized()
                _streamConfig.value = updated
                try {
                    onStreamChanged(updated)
                } catch (_: Exception) {
                    // Listener errors must not break the session loop.
                }
            }

            ControlTypes.SELECT_DISPLAY -> {
                val requested = message.display
                if (requested != null && displays.any { it.index == requested }) {
                    _selectedDisplay.value = requested
                }
            }

            ControlTypes.MOUSE_MOVE -> {
                if (!viewOnly) {
                    val nx = message.nx
                    val ny = message.ny
                    if (nx != null && ny != null) {
                        input.onMouseMove(nx.coerceIn(0.0, 1.0), ny.coerceIn(0.0, 1.0))
                    }
                }
            }

            ControlTypes.MOUSE_BUTTON -> {
                if (!viewOnly) {
                    input.onMouseButton(
                        button = message.button ?: "left",
                        down = message.down ?: false,
                        nx = message.nx?.coerceIn(0.0, 1.0),
                        ny = message.ny?.coerceIn(0.0, 1.0),
                    )
                }
            }

            ControlTypes.MOUSE_WHEEL -> {
                if (!viewOnly && message.delta != null) {
                    input.onMouseWheel(message.delta)
                }
            }

            ControlTypes.KEY -> {
                if (!viewOnly && message.vk != null) {
                    input.onKey(
                        vk = message.vk,
                        down = message.down ?: false,
                        extended = message.extended ?: false,
                    )
                }
            }

            ControlTypes.TEXT -> {
                val text = message.text
                if (!viewOnly && !text.isNullOrEmpty()) {
                    input.onText(text)
                }
            }

            ControlTypes.CHAT -> {
                val normalized = ChatRules.normalize(message.chatText)
                if (normalized.isValid) {
                    try {
                        onChat(normalized.message)
                    } catch (_: Exception) {
                        // Chat listener errors must not break the session loop.
                    }
                }
            }

            ControlTypes.CLIPBOARD_GET -> {
                if (!viewOnly) {
                    answerClipboardGet()
                }
            }

            ControlTypes.CLIPBOARD_SET -> {
                if (!viewOnly) {
                    applyClipboardFromController(message.text ?: "")
                }
            }

            ControlTypes.FILE_START -> {
                sendControl(
                    ControlMessage(
                        type = ControlTypes.FILE_ERROR,
                        transferId = message.transferId,
                        message = "File transfer is not available on this Android host.",
                    ),
                )
            }

            ControlTypes.DISCONNECT -> {
                try {
                    secure.closeGracefully("disconnect")
                } catch (_: Exception) {
                    // ignored
                }
                return "disconnected"
            }

            else -> Unit
        }
        return null
    }

    private data class ClipboardSnapshot(
        val signature: String,
        val text: String? = null,
        val imagePng: ByteArray? = null,
    )

    private fun truncateClipboardText(text: String): String =
        if (text.length > MAX_CLIPBOARD_CHARS) text.substring(0, MAX_CLIPBOARD_CHARS) else text

    private fun readLocalClipboardSnapshot(): ClipboardSnapshot? {
        // Match Windows clipboard precedence: image before text (copied-file batches are not
        // offered by the Android host yet).
        try {
            val image = clipboard.readImagePng()
            if (image != null && ClipboardRules.isValidImage(image)) {
                return ClipboardSnapshot(
                    signature = ClipboardRules.imageSignature(image),
                    imagePng = image,
                )
            }
        } catch (_: Exception) {
            // Fall through to text.
        }
        return try {
            val text = clipboard.readText()
            if (text.isNullOrEmpty()) {
                null
            } else {
                val truncated = truncateClipboardText(text)
                ClipboardSnapshot(
                    signature = ClipboardRules.textSignature(truncated),
                    text = truncated,
                )
            }
        } catch (_: Exception) {
            null
        }
    }

    private suspend fun answerClipboardGet() {
        val snapshot = readLocalClipboardSnapshot() ?: return
        try {
            clipboardSignature = snapshot.signature
            val image = snapshot.imagePng
            if (image != null) {
                secure.sendClipboardImage(image)
            } else {
                snapshot.text?.let { secure.sendClipboard(it) }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Best effort; the receive loop reports transport failures.
        }
    }

    private fun applyClipboardFromController(raw: String) {
        if (viewOnly) {
            return
        }
        val text = truncateClipboardText(raw)
        if (text.isEmpty()) {
            return
        }
        clipboardSignature = ClipboardRules.textSignature(text)
        clipboardAppliedAtNanos = System.nanoTime()
        try {
            clipboard.writeText(text)
        } catch (_: Exception) {
            // Best effort; OEM clipboard restrictions are ignored.
        }
    }

    private fun applyClipboardImageFromController(png: ByteArray) {
        if (viewOnly || !ClipboardRules.isValidImage(png)) {
            return
        }
        clipboardSignature = ClipboardRules.imageSignature(png)
        clipboardAppliedAtNanos = System.nanoTime()
        try {
            clipboard.writeImagePng(png)
        } catch (_: Exception) {
            // Best effort; OEM clipboard restrictions are ignored.
        }
    }

    private suspend fun clipboardLoop() {
        while (kotlinx.coroutines.currentCoroutineContext().isActive && !closed.get()) {
            delay(CLIPBOARD_POLL_MS)
            val snapshot = readLocalClipboardSnapshot() ?: continue
            if (snapshot.signature == clipboardSignature) {
                continue
            }
            val appliedAt = clipboardAppliedAtNanos
            if (appliedAt != 0L && (System.nanoTime() - appliedAt) / 1_000_000 <= 1500L) {
                continue
            }
            clipboardSignature = snapshot.signature
            try {
                val image = snapshot.imagePng
                if (image != null) {
                    secure.sendClipboardImage(image)
                } else {
                    snapshot.text?.let { secure.sendClipboard(it) }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                break
            }
        }
    }

    private suspend fun sendControl(message: ControlMessage) {
        secure.sendControl(message)
    }

    private fun finish(reason: String): HostSessionEnd {
        if (closed.compareAndSet(false, true)) {
            try {
                secure.dispose()
            } catch (_: Exception) {
                // ignored
            }
        }
        val duration = (System.currentTimeMillis() - startedAtMs).coerceAtLeast(0L)
        return HostSessionEnd(reason = reason, durationMs = duration)
    }

    companion object {
        const val MAX_CLIPBOARD_CHARS = 1024 * 1024
        private const val CLIPBOARD_POLL_MS = 700L
    }
}
