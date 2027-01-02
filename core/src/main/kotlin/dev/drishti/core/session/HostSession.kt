package dev.drishti.core.session

import dev.drishti.core.crypto.SecureChannelException
import dev.drishti.core.protocol.AudioAdpcmCodec
import dev.drishti.core.protocol.AudioRules
import dev.drishti.core.protocol.ChatRules
import dev.drishti.core.protocol.ClipboardRules
import dev.drishti.core.protocol.ControlMessage
import dev.drishti.core.protocol.ControlTypes
import dev.drishti.core.protocol.DisplayInfo
import dev.drishti.core.protocol.FileChunkPacket
import dev.drishti.core.protocol.FileTransferRules
import dev.drishti.core.protocol.SessionPacket
import dev.drishti.core.transfer.FileTransferCanceledException
import dev.drishti.core.transfer.FileTransferDirection
import dev.drishti.core.transfer.FileTransferOutcome
import dev.drishti.core.transfer.FileTransferProgress
import dev.drishti.core.transfer.FileTransferSource
import dev.drishti.core.transfer.FileTransferTarget
import dev.drishti.core.transport.TransportKind
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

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

/** A file copied to the host clipboard, ready to send to a controller. */
data class HostClipboardFile(
    val name: String,
    val source: FileTransferSource,
)

/** Snapshot of copied files currently on the host clipboard. */
data class HostClipboardFileBatch(
    val signature: String,
    val files: List<HostClipboardFile>,
)

/** Platform clipboard bridge used for plain-text, PNG image and copied-file host clipboard sync. */
interface HostClipboardSink {
    /** Returns the current clipboard text, or null when unavailable/empty. */
    fun readText(): String? = null

    /** Replaces the local clipboard with [text]. */
    fun writeText(text: String) {}

    /** Returns the current clipboard image as PNG bytes, or null when unavailable. */
    fun readImagePng(): ByteArray? = null

    /** Replaces the local clipboard with a PNG image (validated by the caller). */
    fun writeImagePng(png: ByteArray) {}

    /** Returns the current copied-file batch (files take precedence over images and text). */
    fun readFileBatch(): HostClipboardFileBatch? = null

    /** Replaces the local clipboard with the given saved file locations (URI/path strings). */
    fun writeFileBatch(locations: List<String>) {}
}

/** Platform receive-folder bridge for controller -> host file transfers. */
fun interface HostFileReceiveSink {
    /**
     * Creates a receive target for [fileName] (already sanitized), optional SHA-256 [resumeKey]
     * and expected size. Returns null when the file cannot be created.
     */
    fun createReceiveTarget(
        fileName: String,
        resumeKey: String?,
        expectedSize: Long,
    ): FileTransferTarget?
}

/** Result of a host session loop, reported after the session ends. */
data class HostSessionEnd(val reason: String, val durationMs: Long)

/**
 * A controller file offer waiting for the Android host user to accept or decline it. Resolve it
 * with [HostSession.acceptIncomingFileOffer] or [HostSession.declineIncomingFileOffer].
 */
data class HostFileOfferRequest(
    val transferId: UUID,
    val fileName: String,
    val fileSize: Long,
    val expiresAtMs: Long,
)

/**
 * Host-side encrypted session after [HostHandshake] approval: handles the controller `hello`,
 * sends `session_info`, serves control/input traffic, forwards outbound JPEG video frames,
 * receives controller file transfers when a [HostFileReceiveSink] is configured and sends local
 * files to the controller via [sendFile]. Plain-text, PNG image and copied-file batch clipboard
 * sync is supported when not view-only; host-to-controller system audio (packet kind 6) is
 * available when [audioSupported] is true, including in view-only sessions.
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
    private val fileReceiver: HostFileReceiveSink? = null,
    private val onFileOffered: ((HostFileOfferRequest) -> Unit)? = null,
    private val audioSupported: Boolean = false,
    private val audioAdpcmSupported: Boolean = false,
    private val microphoneSupported: Boolean = false,
    private val controllerMicrophoneSupported: Boolean = false,
    private val onControllerMicrophone: ((ByteArray) -> Unit)? = null,
    private val onChat: (String) -> Unit = {},
    private val onStreamChanged: (HostStreamConfig) -> Unit = {},
    private val onIncomingFileProgress: ((FileTransferProgress?) -> Unit)? = null,
) {
    private val closed = AtomicBoolean(false)
    private val startedAtMs = System.currentTimeMillis()

    @Volatile
    private var clipboardSignature: String? = null

    @Volatile
    private var clipboardAppliedAtNanos: Long = 0L

    private val incomingLock = Any()
    private var incomingFile: IncomingFile? = null
    private var pendingIncomingOffer: PendingIncomingOffer? = null

    @Volatile
    private var sessionScope: CoroutineScope? = null

    private val clipboardFileGroups = mutableMapOf<String, IncomingClipboardGroup>()
    private val clipboardGroupTimestamps = ArrayDeque<Long>()
    private val clipboardFileQueue = Channel<List<HostClipboardFile>>(Channel.CONFLATED)

    private val outgoingLock = Any()
    private var outgoingFile: OutgoingFile? = null

    @Volatile
    private var outgoingCancelPending: Boolean = false

    private val _streamConfig = MutableStateFlow(HostStreamConfig())
    val streamConfig: StateFlow<HostStreamConfig> = _streamConfig.asStateFlow()

    @Volatile
    private var currentDisplays: List<DisplayInfo> = displays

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
        sessionScope = this
        var reason = "connection_lost"
        var clipboardJob: Job? = null
        var clipboardFileJob: Job? = null
        try {
            val helloPacket = secure.receive() ?: return@coroutineScope finish(reason)
            val hello = (helloPacket as? SessionPacket.Control)?.message
            if (hello == null || hello.type != ControlTypes.HELLO) {
                return@coroutineScope finish("protocol_error")
            }
            val controllerVersion = hello.version
            sendSessionInfo()
            if (controllerVersion != null) {
                // Controller version is informational only; protocol compatibility is negotiated
                // by the handshake version.
            }
            if (!viewOnly) {
                clipboardFileJob = launch {
                    for (files in clipboardFileQueue) {
                        try {
                            sendClipboardFileBatch(files)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            // Clipboard file sync is best effort; a bad provider entry must not end the session.
                        }
                    }
                }
                // Snapshot the current clipboard so polling only pushes changes made after connect;
                // the controller asks for the initial value with clipboard_get.
                readLocalClipboardSnapshot()?.let { clipboardSignature = it.signature }
                clipboardJob = launch {
                    try {
                        clipboardLoop()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        // Background clipboard polling must not end the remote session.
                    }
                }
            }

            loop@ while (!closed.get()) {
                val packet = secure.receive() ?: break@loop
                try {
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

                        is SessionPacket.FileChunk -> {
                            if (!viewOnly) {
                                handleFileChunk(packet.chunk)
                            }
                        }

                        is SessionPacket.Video -> Unit
                        is SessionPacket.Audio -> Unit
                        is SessionPacket.AudioAdpcm -> Unit
                        is SessionPacket.MicrophoneAudio -> {
                            if (controllerMicrophoneSupported && !viewOnly && AudioRules.isValidChunk(packet.pcm)) {
                                onControllerMicrophone?.invoke(packet.pcm)
                            }
                        }
                        is SessionPacket.MicrophoneAudioAdpcm -> {
                            if (controllerMicrophoneSupported && !viewOnly && audioAdpcmSupported) {
                                AudioAdpcmCodec.decodeChunk(packet.data)?.let { pcm ->
                                    if (AudioRules.isValidChunk(pcm)) {
                                        onControllerMicrophone?.invoke(pcm)
                                    }
                                }
                            }
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: IOException) {
                    throw e
                } catch (_: Exception) {
                    // A single malformed control or platform input failure must not end the session.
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
            sessionScope = null
            clipboardJob?.cancel()
            clipboardFileJob?.cancel()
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

    /**
     * Sends an encrypted chat message to the connected controller. Chat remains available in
     * view-only sessions because it does not control the controller.
     */
    suspend fun sendChat(text: String): dev.drishti.core.protocol.ChatSendResult {
        val normalized = ChatRules.normalize(text)
        if (!normalized.isValid) {
            return dev.drishti.core.protocol.ChatSendResult.fail(
                normalized.error ?: "Enter a message to send.",
            )
        }
        if (closed.get()) {
            return dev.drishti.core.protocol.ChatSendResult.fail("The session is not connected.")
        }
        return try {
            sendControl(
                ControlMessage(
                    type = ControlTypes.CHAT,
                    chatText = normalized.message,
                    timestampMs = System.currentTimeMillis(),
                ),
            )
            dev.drishti.core.protocol.ChatSendResult.ok()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            dev.drishti.core.protocol.ChatSendResult.fail("The connection to the controller was lost.")
        }
    }

    /**
     * Replaces the advertised display layout (for example after Android screen rotation or a
     * Windows monitor change) and re-sends `session_info` so controllers refresh display choices.
     */
    suspend fun updateDisplays(newDisplays: List<DisplayInfo>) {
        if (closed.get() || newDisplays.isEmpty()) {
            return
        }
        val normalized = newDisplays.mapIndexed { index, display -> display.copy(index = index) }
        if (normalized == currentDisplays) {
            return
        }
        currentDisplays = normalized
        if (normalized.none { it.index == _selectedDisplay.value }) {
            _selectedDisplay.value = normalized.first().index
        }
        sendSessionInfo()
    }

    private suspend fun sendSessionInfo() {
        sendControl(
            ControlMessage(
                type = ControlTypes.SESSION_INFO,
                hostName = hostName,
                platform = platform,
                version = version,
                protocolVersion = HostHandshake.PROTOCOL_VERSION,
                displays = currentDisplays,
                viewOnly = viewOnly,
                supportsClipboard = !viewOnly,
                supportsFileTransfer = !viewOnly && fileReceiver != null,
                supportsAudio = audioSupported,
                supportsMicrophone = microphoneSupported,
                supportsControllerMicrophone = if (controllerMicrophoneSupported && !viewOnly) true else null,
                audioCodec = if ((audioSupported || microphoneSupported || (controllerMicrophoneSupported && !viewOnly)) && audioAdpcmSupported) {
                    AudioAdpcmCodec.CODEC_ADPCM
                } else {
                    null
                },
            ),
        )
    }

    /**
     * Sends one raw 48 kHz/16-bit/stereo PCM audio chunk (packet kind 6) when audio sharing is
     * enabled for this session. Invalid/oversized chunks are ignored. Audio works in view-only.
     */
    suspend fun sendAudio(pcm: ByteArray) {
        if (closed.get() || !audioSupported || !AudioRules.isValidChunk(pcm)) {
            return
        }
        if (audioAdpcmSupported) {
            secure.sendAudioAdpcm(AudioAdpcmCodec.encodeChunk(pcm))
        } else {
            secure.sendAudio(pcm)
        }
    }

    /**
     * Sends one opt-in microphone 48 kHz/16-bit/stereo PCM chunk (packet kind 8, or ADPCM kind 9
     * when negotiated). Invalid/oversized chunks are ignored. Available in view-only sessions.
     */
    suspend fun sendMicrophoneAudio(pcm: ByteArray) {
        if (closed.get() || !microphoneSupported || !AudioRules.isValidChunk(pcm)) {
            return
        }
        if (audioAdpcmSupported) {
            secure.sendMicrophoneAudioAdpcm(AudioAdpcmCodec.encodeChunk(pcm))
        } else {
            secure.sendMicrophoneAudio(pcm)
        }
    }

    /**
     * Sends one local file to the connected controller through the standard `host_file_*` flow
     * (`host_file_start` -> `host_file_accept` -> chunks -> `host_file_complete` ->
     * `host_file_done`). Only one outgoing transfer is allowed at a time. Cancelling the calling
     * coroutine sends `host_file_cancel` and returns a canceled [FileTransferOutcome].
     */
    suspend fun sendFile(
        source: FileTransferSource,
        clipboardGroup: UUID? = null,
        clipboardLast: Boolean = false,
        onProgress: ((FileTransferProgress) -> Unit)? = null,
    ): FileTransferOutcome {
        if (viewOnly) {
            return FileTransferOutcome.fail("File transfer is disabled in view-only sessions.")
        }
        if (closed.get()) {
            return FileTransferOutcome.fail("The session is not connected.")
        }
        if (clipboardGroup != null &&
            clipboardGroup.mostSignificantBits == 0L &&
            clipboardGroup.leastSignificantBits == 0L
        ) {
            return FileTransferOutcome.fail("The clipboard file group is not valid.")
        }
        val pendingCancel = synchronized(outgoingLock) {
            if (outgoingCancelPending) {
                outgoingCancelPending = false
                true
            } else {
                false
            }
        }
        if (pendingCancel) {
            return FileTransferOutcome.fail(CANCELED_MESSAGE)
        }
        val safeName = FileTransferRules.sanitizeFileName(
            try {
                source.fileName
            } catch (_: Exception) {
                return FileTransferOutcome.fail("Could not read the file.")
            },
        )
        if (safeName.isEmpty()) {
            return FileTransferOutcome.fail("The file name is not valid.")
        }
        val size = try {
            source.fileSize
        } catch (_: Exception) {
            -1L
        }
        if (size < 0L) {
            return FileTransferOutcome.fail("Could not determine the file size.")
        }
        if (clipboardGroup != null && size > ClipboardRules.MAX_FILE_BYTES) {
            return FileTransferOutcome.fail(
                "Clipboard sync skips files larger than ${ClipboardRules.MAX_FILE_BYTES / (1024 * 1024)} MB.",
            )
        }
        if (size > FileTransferRules.MAX_FILE_SIZE) {
            return FileTransferOutcome.fail("Files larger than 2 GB are not supported.")
        }
        val state = OutgoingFile(
            id = UUID.randomUUID(),
            fileName = safeName,
            size = size,
            clipboardGroup = clipboardGroup?.toString(),
        )
        val busy = synchronized(outgoingLock) {
            if (outgoingFile != null) {
                true
            } else {
                outgoingFile = state
                false
            }
        }
        if (busy) {
            return FileTransferOutcome.fail("Another file transfer is already in progress.")
        }
        var started = false
        val job = currentCoroutineContext()[Job]
        try {
            currentCoroutineContext().ensureActive()
            reportOutgoingPreparing(state, 0L, onProgress)
            val resumeKey = try {
                source.computeResumeKeyWithProgress(
                    onProgress = { hashed, _ -> reportOutgoingPreparing(state, hashed, onProgress) },
                    isCanceled = {
                        state.errorMessage != null || closed.get() || job?.isActive != true
                    },
                )
            } catch (e: CancellationException) {
                throw e
            } catch (_: FileTransferCanceledException) {
                throw CancellationException("The transfer was canceled.")
            } catch (_: Exception) {
                return FileTransferOutcome.fail("Could not read the file.")
            }
            currentCoroutineContext().ensureActive()
            state.errorMessage?.let { error -> return finishOutgoingError(state, error) }
            try {
                sendControl(
                    ControlMessage(
                        type = ControlTypes.HOST_FILE_START,
                        transferId = state.id.toString(),
                        fileName = state.fileName,
                        fileSize = state.size,
                        resumeKey = resumeKey,
                        clipboardGroup = state.clipboardGroup,
                        clipboardLast = if (state.clipboardGroup == null) null else clipboardLast,
                    ),
                )
            } catch (_: Exception) {
                return FileTransferOutcome.fail("The connection was lost.")
            }
            started = true
            state.started = true
            state.errorMessage?.let { error -> return finishOutgoingError(state, error) }

            val accept = withTimeoutOrNull(ACCEPT_TIMEOUT_MS) { state.accepted.await() }
                ?: return failOutgoingFile(state, "The remote PC did not respond to the file offer.", sendCancel = true)
            if (accept.error != null) {
                return finishOutgoingError(state, accept.error)
            }
            val displayName = accept.fileName?.takeIf { it.isNotBlank() } ?: state.fileName
            state.acceptedName = displayName
            val resumeOffset = accept.resumeOffset
            if (resumeOffset < 0L || resumeOffset > state.size) {
                return failOutgoingFile(state, "The remote PC sent an invalid resume position.", sendCancel = true)
            }
            state.resumed = resumeOffset > 0L

            val startProgress = FileTransferProgress(
                transferId = state.id,
                direction = FileTransferDirection.Send,
                fileName = displayName,
                bytesTransferred = resumeOffset,
                totalBytes = state.size,
                resumed = state.resumed,
                paused = state.paused,
            )
            if (state.clipboardGroup == null) {
                onProgress?.invoke(startProgress)
            }

            val input = try {
                source.open()
            } catch (_: Exception) {
                return failOutgoingFile(state, "Could not read the file.", sendCancel = true)
            }
            var offset = resumeOffset
            var lastReportNanos = System.nanoTime()
            input.use { stream ->
                if (resumeOffset > 0L) {
                    try {
                        skipFully(stream, resumeOffset)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        return failOutgoingFile(state, "Could not read the file.", sendCancel = true)
                    }
                }
                val buffer = ByteArray(FileTransferRules.CHUNK_SIZE)
                while (offset < state.size) {
                    currentCoroutineContext().ensureActive()
                    state.errorMessage?.let { error ->
                        return finishOutgoingError(state, error)
                    }
                    while (state.paused) {
                        currentCoroutineContext().ensureActive()
                        state.errorMessage?.let { error ->
                            return finishOutgoingError(state, error)
                        }
                        withTimeoutOrNull(200L) { state.resumeSignal.receive() }
                    }
                    val toRead = minOf(buffer.size.toLong(), state.size - offset).toInt()
                    val read = try {
                        stream.read(buffer, 0, toRead)
                    } catch (_: Exception) {
                        return failOutgoingFile(state, "Could not read the file.", sendCancel = true)
                    }
                    if (read <= 0) {
                        return failOutgoingFile(state, "The file changed during the transfer.", sendCancel = true)
                    }
                    try {
                        secure.sendFileChunk(
                            FileChunkPacket(
                                transferId = state.id,
                                offset = offset,
                                data = buffer.copyOf(read),
                            ),
                        )
                    } catch (_: Exception) {
                        return FileTransferOutcome.fail("The connection was lost.")
                    }
                    offset += read
                    val now = System.nanoTime()
                    if (state.clipboardGroup == null &&
                        (offset >= state.size ||
                            state.paused ||
                            now - lastReportNanos >= PROGRESS_INTERVAL_NANOS)
                    ) {
                        lastReportNanos = now
                        onProgress?.invoke(
                            FileTransferProgress(
                                transferId = state.id,
                                direction = FileTransferDirection.Send,
                                fileName = displayName,
                                bytesTransferred = offset,
                                totalBytes = state.size,
                                resumed = state.resumed,
                                paused = state.paused,
                            ),
                        )
                    }
                }
            }

            state.errorMessage?.let { error ->
                return finishOutgoingError(state, error)
            }
            currentCoroutineContext().ensureActive()
            try {
                sendControl(
                    ControlMessage(
                        type = ControlTypes.HOST_FILE_COMPLETE,
                        transferId = state.id.toString(),
                        fileSize = state.size,
                    ),
                )
            } catch (_: Exception) {
                return FileTransferOutcome.fail("The connection was lost.")
            }

            val done = withTimeoutOrNull(RESPONSE_TIMEOUT_MS) { state.finished.await() }
                ?: return failOutgoingFile(state, "The remote PC did not confirm the transfer.", sendCancel = true)
            if (done.error != null) {
                return finishOutgoingError(state, done.error)
            }
            val savedName = done.fileName?.takeIf { it.isNotBlank() } ?: displayName
            if (state.clipboardGroup == null) {
                onProgress?.invoke(
                    FileTransferProgress(
                        transferId = state.id,
                        direction = FileTransferDirection.Send,
                        fileName = savedName,
                        bytesTransferred = state.size,
                        totalBytes = state.size,
                        resumed = state.resumed,
                    ),
                )
            }
            return FileTransferOutcome.ok(savedName, resumed = state.resumed)
        } catch (e: CancellationException) {
            val message = state.errorMessage
            if (message != null) {
                return FileTransferOutcome.fail(message)
            }
            if (started && !closed.get()) {
                withContext(NonCancellable) {
                    sendHostFileCancel(state.id)
                }
            }
            return FileTransferOutcome.canceled()
        } finally {
            synchronized(outgoingLock) {
                if (outgoingFile === state) {
                    outgoingFile = null
                }
            }
        }
    }

    /** Pauses the active outgoing host file transfer between chunks. */
    fun pauseOutgoingFile(): Boolean {
        val state = synchronized(outgoingLock) { outgoingFile } ?: return false
        state.paused = true
        return true
    }

    /** Resumes the paused outgoing host file transfer. */
    fun resumeOutgoingFile(): Boolean {
        val state = synchronized(outgoingLock) { outgoingFile } ?: return false
        state.paused = false
        state.resumeSignal.trySend(Unit)
        return true
    }

    /** True while the active outgoing host file transfer is paused. */
    fun isOutgoingFilePaused(): Boolean =
        synchronized(outgoingLock) { outgoingFile }?.paused ?: false

    /**
     * Marks the active outgoing host file transfer as canceled and wakes any waiting send loop.
     * Returns the transfer id when the remote side may need an explicit `host_file_cancel`.
     */
    fun requestCancelOutgoingFile(): UUID? {
        val state = synchronized(outgoingLock) { outgoingFile }
        if (state == null) {
            outgoingCancelPending = true
            return null
        }
        val message = CANCELED_MESSAGE
        state.errorMessage = message
        state.paused = false
        state.accepted.complete(OutgoingAccepted(null, message, 0L))
        state.finished.complete(OutgoingFinished(null, message))
        state.resumeSignal.trySend(Unit)
        return state.id
    }

    /** Clears a cancel requested before the next send coroutine opened its transfer state. */
    fun clearPendingOutgoingCancel() {
        outgoingCancelPending = false
    }

    /** Sends `host_file_cancel` for [transferId] outside a canceled send coroutine. */
    suspend fun notifyOutgoingFileCancel(transferId: UUID) {
        sendHostFileCancel(transferId)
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
                if (requested != null && currentDisplays.any { it.index == requested }) {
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

            ControlTypes.FILE_START -> handleFileStart(message)

            ControlTypes.FILE_COMPLETE -> handleFileComplete(message)

            ControlTypes.FILE_CANCEL -> handleFileCancel(message)

            ControlTypes.HOST_FILE_ACCEPT,
            ControlTypes.HOST_FILE_REJECT,
            ControlTypes.HOST_FILE_DONE,
            ControlTypes.HOST_FILE_ERROR,
            -> handleHostFileResponse(message)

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

    private data class IncomingFile(
        val transferId: UUID,
        val fileName: String,
        val size: Long,
        val target: FileTransferTarget,
        val stream: OutputStream,
        var received: Long,
        val clipboardGroup: String? = null,
        val clipboardLast: Boolean = false,
        val wasResumed: Boolean = false,
        var lastReportNanos: Long = 0L,
    )

    private class PendingIncomingOffer(
        val transferId: UUID,
        val safeName: String,
        val size: Long,
        val resumeKey: String?,
        val clipboardGroup: String?,
        val clipboardLast: Boolean,
    ) {
        var expiryJob: Job? = null
    }

    private class IncomingClipboardGroup(
        val createdAtMs: Long = System.currentTimeMillis(),
    ) {
        val locations = mutableListOf<String>()
        var totalBytes: Long = 0L
    }

    private fun pruneClipboardGroupsLocked(nowMs: Long) {
        val iterator = clipboardFileGroups.entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            if (nowMs - entry.value.createdAtMs > CLIPBOARD_GROUP_TTL_MS) {
                iterator.remove()
            }
        }
        val windowCutoff = nowMs - CLIPBOARD_GROUP_RATE_WINDOW_MS
        while (clipboardGroupTimestamps.isNotEmpty() && clipboardGroupTimestamps.first() < windowCutoff) {
            clipboardGroupTimestamps.removeFirst()
        }
    }

    private class OutgoingFile(
        val id: UUID,
        val fileName: String,
        val size: Long,
        val clipboardGroup: String? = null,
    ) {
        val accepted = CompletableDeferred<OutgoingAccepted>()
        val finished = CompletableDeferred<OutgoingFinished>()

        @Volatile
        var errorMessage: String? = null

        @Volatile
        var acceptedName: String? = null

        @Volatile
        var resumed: Boolean = false

        @Volatile
        var lastPreparingBytes: Long = -1L

        @Volatile
        var paused: Boolean = false

        @Volatile
        var started: Boolean = false

        val resumeSignal = Channel<Unit>(Channel.CONFLATED)
    }

    private data class OutgoingAccepted(
        val fileName: String?,
        val error: String?,
        val resumeOffset: Long,
    )

    private data class OutgoingFinished(val fileName: String?, val error: String?)

    private fun reportOutgoingPreparing(
        state: OutgoingFile,
        hashedBytes: Long,
        onProgress: ((FileTransferProgress) -> Unit)?,
    ) {
        if (state.clipboardGroup != null) {
            return
        }
        val total = state.size.coerceAtLeast(0L)
        val hashed = hashedBytes.coerceIn(0L, total)
        if (state.lastPreparingBytes == hashed) {
            return
        }
        state.lastPreparingBytes = hashed
        onProgress?.invoke(
            FileTransferProgress(
                transferId = state.id,
                direction = FileTransferDirection.Send,
                fileName = state.fileName,
                bytesTransferred = hashed,
                totalBytes = total,
                preparing = true,
                paused = state.paused,
            ),
        )
    }

    private fun handleHostFileResponse(message: ControlMessage) {
        val transferId = parseTransferId(message.transferId) ?: return
        val state = synchronized(outgoingLock) {
            outgoingFile?.takeIf { it.id == transferId }
        } ?: return
        when (message.type) {
            ControlTypes.HOST_FILE_ACCEPT -> {
                state.accepted.complete(
                    OutgoingAccepted(
                        fileName = message.fileName,
                        error = null,
                        resumeOffset = message.resumeOffset ?: 0L,
                    ),
                )
            }

            ControlTypes.HOST_FILE_REJECT -> {
                val error = message.message?.takeIf { it.isNotBlank() }
                    ?: "The remote PC declined the file."
                state.errorMessage = error
                state.accepted.complete(OutgoingAccepted(null, error, 0L))
                state.finished.complete(OutgoingFinished(null, error))
            }

            ControlTypes.HOST_FILE_DONE -> {
                state.finished.complete(OutgoingFinished(message.fileName, null))
            }

            ControlTypes.HOST_FILE_ERROR -> {
                val error = message.message?.takeIf { it.isNotBlank() }
                    ?: "The remote PC could not receive the file."
                state.errorMessage = error
                state.accepted.complete(OutgoingAccepted(null, error, 0L))
                state.finished.complete(OutgoingFinished(null, error))
            }
        }
    }

    private suspend fun failOutgoingFile(
        state: OutgoingFile,
        message: String,
        sendCancel: Boolean,
    ): FileTransferOutcome {
        if (sendCancel && !closed.get()) {
            sendHostFileCancel(state.id)
        }
        return FileTransferOutcome.fail(message)
    }

    private suspend fun finishOutgoingError(
        state: OutgoingFile,
        message: String,
    ): FileTransferOutcome {
        if (message == CANCELED_MESSAGE && state.started && !closed.get()) {
            sendHostFileCancel(state.id)
        }
        return FileTransferOutcome.fail(message)
    }

    private suspend fun sendHostFileCancel(transferId: UUID) {
        try {
            withTimeoutOrNull(2_000L) {
                sendControl(
                    ControlMessage(
                        type = ControlTypes.HOST_FILE_CANCEL,
                        transferId = transferId.toString(),
                    ),
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Best effort; the session may already be closed.
        }
    }

    private fun failOutgoingOnClose() {
        val state = synchronized(outgoingLock) { outgoingFile } ?: return
        val error = "The connection was lost."
        if (state.errorMessage == null) {
            state.errorMessage = error
        }
        state.accepted.complete(OutgoingAccepted(null, error, 0L))
        state.finished.complete(OutgoingFinished(null, error))
    }

    private suspend fun skipFully(stream: InputStream, bytes: Long) {
        var remaining = bytes
        val buffer = ByteArray(FileTransferRules.CHUNK_SIZE)
        while (remaining > 0L) {
            currentCoroutineContext().ensureActive()
            val skipped = try {
                stream.skip(remaining)
            } catch (_: Exception) {
                0L
            }
            if (skipped > 0L) {
                remaining -= skipped
                continue
            }
            val read = stream.read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
            if (read <= 0) {
                throw IOException("The file ended before the resume position.")
            }
            remaining -= read
        }
    }

    private data class ClipboardSnapshot(
        val signature: String,
        val text: String? = null,
        val imagePng: ByteArray? = null,
        val files: List<HostClipboardFile>? = null,
    )

    private fun parseTransferId(raw: String?): UUID? {
        if (raw.isNullOrBlank()) {
            return null
        }
        return try {
            val id = UUID.fromString(raw.trim())
            if (id.mostSignificantBits == 0L && id.leastSignificantBits == 0L) null else id
        } catch (_: Exception) {
            null
        }
    }

    private suspend fun handleFileStart(message: ControlMessage) {
        val transferId = parseTransferId(message.transferId) ?: return
        if (viewOnly) {
            sendFileError(transferId, "File transfer is disabled in view-only sessions.")
            return
        }
        if (fileReceiver == null) {
            sendFileError(transferId, "File transfer is not available on this Android host.")
            return
        }
        val busy = synchronized(incomingLock) { incomingFile != null || pendingIncomingOffer != null }
        if (busy) {
            sendFileError(transferId, "Another file transfer is already in progress on the host.")
            return
        }
        val size = message.fileSize
        if (size == null || size < 0L || size > FileTransferRules.MAX_FILE_SIZE) {
            sendFileError(transferId, "The file size is not supported (maximum 2 GB).")
            return
        }
        val safeName = FileTransferRules.sanitizeFileName(message.fileName)
        if (safeName.isEmpty()) {
            sendFileError(transferId, "The file name is not valid.")
            return
        }
        var resumeKey: String? = null
        if (!message.resumeKey.isNullOrEmpty()) {
            val normalized = FileTransferRules.tryValidateResumeKey(message.resumeKey)
            if (normalized == null) {
                sendFileError(transferId, "The resume key is not valid.")
                return
            }
            resumeKey = normalized
        }
        var clipboardGroup: String? = null
        var clipboardLast = false
        if (!message.clipboardGroup.isNullOrEmpty()) {
            val parsedGroup = try {
                UUID.fromString(message.clipboardGroup.trim())
            } catch (_: Exception) {
                null
            }
            if (parsedGroup == null ||
                (parsedGroup.mostSignificantBits == 0L && parsedGroup.leastSignificantBits == 0L)
            ) {
                sendFileError(transferId, "The clipboard file group is not valid.")
                return
            }
            if (size > ClipboardRules.MAX_FILE_BYTES) {
                sendFileError(
                    transferId,
                    "Clipboard sync skips files larger than ${ClipboardRules.MAX_FILE_BYTES / (1024 * 1024)} MB.",
                )
                return
            }
            clipboardGroup = parsedGroup.toString()
            clipboardLast = message.clipboardLast ?: false
            val nowMs = System.currentTimeMillis()
            val limitError = synchronized(incomingLock) {
                pruneClipboardGroupsLocked(nowMs)
                val batch = clipboardFileGroups[clipboardGroup]
                when {
                    batch == null && clipboardFileGroups.size >= MAX_ACTIVE_CLIPBOARD_GROUPS ->
                        "Too many clipboard file batches are already in progress."

                    batch == null && clipboardGroupTimestamps.size >= MAX_CLIPBOARD_GROUPS_PER_WINDOW ->
                        "Too many clipboard file batches received. Wait a moment and try again."

                    batch != null && batch.locations.size >= ClipboardRules.MAX_FILES ->
                        "Clipboard sync supports at most ${ClipboardRules.MAX_FILES} files at a time."

                    batch != null && batch.totalBytes + size > ClipboardRules.MAX_FILES_TOTAL_BYTES ->
                        "Clipboard sync skips more than ${ClipboardRules.MAX_FILES_TOTAL_BYTES / (1024 * 1024)} MB of files at a time."

                    else -> {
                        if (batch == null) {
                            clipboardGroupTimestamps.addLast(nowMs)
                        }
                        null
                    }
                }
            }
            if (limitError != null) {
                synchronized(incomingLock) { clipboardFileGroups.remove(clipboardGroup) }
                sendFileError(transferId, limitError)
                return
            }
        }

        if (onFileOffered != null && clipboardGroup == null) {
            val pending = PendingIncomingOffer(
                transferId = transferId,
                safeName = safeName,
                size = size,
                resumeKey = resumeKey,
                clipboardGroup = null,
                clipboardLast = false,
            )
            val alreadyPending = synchronized(incomingLock) {
                if (incomingFile != null || pendingIncomingOffer != null) {
                    true
                } else {
                    pendingIncomingOffer = pending
                    false
                }
            }
            if (alreadyPending) {
                sendFileError(transferId, "Another file transfer is already in progress on the host.")
                return
            }
            val request = HostFileOfferRequest(
                transferId = transferId,
                fileName = safeName,
                fileSize = size,
                expiresAtMs = System.currentTimeMillis() + FILE_OFFER_TIMEOUT_MS,
            )
            val timerScope = sessionScope
            if (timerScope != null) {
                pending.expiryJob = timerScope.launch {
                    delay(FILE_OFFER_TIMEOUT_MS)
                    declineIncomingOfferInternal(transferId, "The file offer timed out.")
                }
            }
            try {
                onFileOffered.invoke(request)
            } catch (_: Exception) {
                declineIncomingOfferInternal(transferId, "The host declined the file.")
            }
            return
        }

        acceptIncomingTransfer(
            transferId = transferId,
            safeName = safeName,
            size = size,
            resumeKey = resumeKey,
            clipboardGroup = clipboardGroup,
            clipboardLast = clipboardLast,
        )
    }

    /**
     * Accepts a pending controller file offer previously delivered to `onFileOffered`. Returns
     * false when the offer is no longer pending (expired, declined, canceled or replaced).
     */
    suspend fun acceptIncomingFileOffer(transferId: UUID): Boolean {
        val pending = synchronized(incomingLock) {
            val current = pendingIncomingOffer?.takeIf { it.transferId == transferId } ?: return false
            pendingIncomingOffer = null
            current
        }
        pending.expiryJob?.cancel()
        return acceptIncomingTransfer(
            transferId = pending.transferId,
            safeName = pending.safeName,
            size = pending.size,
            resumeKey = pending.resumeKey,
            clipboardGroup = pending.clipboardGroup,
            clipboardLast = pending.clipboardLast,
        )
    }

    /** Declines a pending controller file offer and sends `file_error` with [reason]. */
    suspend fun declineIncomingFileOffer(
        transferId: UUID,
        reason: String = "The file transfer was declined on the host.",
    ): Boolean = declineIncomingOfferInternal(transferId, reason)

    private suspend fun declineIncomingOfferInternal(transferId: UUID, reason: String): Boolean {
        val pending = synchronized(incomingLock) {
            val current = pendingIncomingOffer?.takeIf { it.transferId == transferId } ?: return false
            pendingIncomingOffer = null
            current.clipboardGroup?.let { clipboardFileGroups.remove(it) }
            current
        }
        pending.expiryJob?.cancel()
        sendFileError(transferId, reason)
        return true
    }

    private suspend fun acceptIncomingTransfer(
        transferId: UUID,
        safeName: String,
        size: Long,
        resumeKey: String?,
        clipboardGroup: String?,
        clipboardLast: Boolean,
    ): Boolean {
        val receiver = fileReceiver ?: run {
            sendFileError(transferId, "File transfer is not available on this Android host.")
            return false
        }
        val target = try {
            receiver.createReceiveTarget(safeName, resumeKey, size)
        } catch (_: Exception) {
            null
        }
        if (target == null) {
            sendFileError(transferId, "The host could not create the file in its receive folder.")
            return false
        }
        val offset = target.resumeOffset
        if (offset < 0L || offset > size) {
            try {
                target.abort(false)
            } catch (_: Exception) {
                // ignored
            }
            sendFileError(transferId, "The host could not create the file in its receive folder.")
            return false
        }
        val stream = try {
            target.open()
        } catch (_: Exception) {
            try {
                target.abort(false)
            } catch (_: Exception) {
                // ignored
            }
            sendFileError(transferId, "The host could not create the file in its receive folder.")
            return false
        }
        val displayName = target.fileName.ifBlank { safeName }
        val active = IncomingFile(
            transferId = transferId,
            fileName = displayName,
            size = size,
            target = target,
            stream = stream,
            received = offset,
            clipboardGroup = clipboardGroup,
            clipboardLast = clipboardLast,
            wasResumed = offset > 0L,
        )
        val installed = synchronized(incomingLock) {
            if (incomingFile != null) {
                false
            } else {
                incomingFile = active
                true
            }
        }
        if (!installed) {
            try {
                stream.close()
            } catch (_: Exception) {
                // ignored
            }
            try {
                target.abort(preservePartial = resumeKey != null)
            } catch (_: Exception) {
                // ignored
            }
            sendFileError(transferId, "Another file transfer is already in progress on the host.")
            return false
        }
        sendControl(
            ControlMessage(
                type = ControlTypes.FILE_ACCEPT,
                transferId = transferId.toString(),
                fileName = displayName,
                resumeOffset = offset,
            ),
        )
        synchronized(incomingLock) { incomingFile?.takeIf { it.transferId == transferId } }?.let { current ->
            current.lastReportNanos = System.nanoTime()
            if (current.clipboardGroup == null) {
                onIncomingFileProgress?.invoke(
                    FileTransferProgress(
                        transferId = current.transferId,
                        direction = FileTransferDirection.Receive,
                        fileName = current.fileName,
                        bytesTransferred = current.received,
                        totalBytes = current.size,
                        resumed = current.wasResumed,
                    ),
                )
            }
        }
        return true
    }

    private suspend fun handleFileChunk(chunk: FileChunkPacket) {
        val incoming = synchronized(incomingLock) { incomingFile } ?: return
        if (incoming.transferId != chunk.transferId) {
            return
        }
        if (chunk.offset != incoming.received) {
            failIncomingFile(incoming, "The file data arrived out of order.")
            return
        }
        if (incoming.received + chunk.data.size > incoming.size) {
            failIncomingFile(incoming, "The file was larger than announced.")
            return
        }
        try {
            incoming.stream.write(chunk.data)
            incoming.received += chunk.data.size
        } catch (_: Exception) {
            failIncomingFile(incoming, "The host could not write the file.")
            return
        }
        val now = System.nanoTime()
        if (incoming.clipboardGroup == null &&
            (incoming.received >= incoming.size || now - incoming.lastReportNanos >= PROGRESS_INTERVAL_NANOS)
        ) {
            incoming.lastReportNanos = now
            onIncomingFileProgress?.invoke(
                FileTransferProgress(
                    transferId = incoming.transferId,
                    direction = FileTransferDirection.Receive,
                    fileName = incoming.fileName,
                    bytesTransferred = incoming.received,
                    totalBytes = incoming.size,
                    resumed = incoming.wasResumed,
                ),
            )
        }
    }

    private suspend fun handleFileComplete(message: ControlMessage) {
        val transferId = parseTransferId(message.transferId) ?: return
        val incoming = synchronized(incomingLock) { incomingFile } ?: return
        if (incoming.transferId != transferId) {
            return
        }
        if (incoming.received != incoming.size) {
            failIncomingFile(incoming, "The file size did not match the announcement.")
            return
        }
        val finalName = try {
            incoming.target.commit().ifBlank { incoming.fileName }
        } catch (_: Exception) {
            failIncomingFile(incoming, "The host could not finish writing the file.")
            return
        }
        synchronized(incomingLock) {
            if (incomingFile === incoming) {
                incomingFile = null
            }
        }
        var clipboardLocations: List<String>? = null
        val group = incoming.clipboardGroup
        if (group != null) {
            val savedLocation = try {
                incoming.target.savedLocation
            } catch (_: Exception) {
                null
            }
            synchronized(incomingLock) {
                if (!savedLocation.isNullOrEmpty()) {
                    val batch = clipboardFileGroups.getOrPut(group) { IncomingClipboardGroup() }
                    batch.locations += savedLocation
                    batch.totalBytes += incoming.size
                    if (incoming.clipboardLast) {
                        clipboardLocations = batch.locations.toList()
                        clipboardFileGroups.remove(group)
                    }
                } else if (incoming.clipboardLast) {
                    clipboardFileGroups.remove(group)
                }
            }
        }
        sendControl(
            ControlMessage(
                type = ControlTypes.FILE_DONE,
                transferId = transferId.toString(),
                fileName = finalName,
                fileSize = incoming.size,
            ),
        )
        if (incoming.clipboardGroup == null) {
            onIncomingFileProgress?.invoke(
                FileTransferProgress(
                    transferId = transferId,
                    direction = FileTransferDirection.Receive,
                    fileName = finalName,
                    bytesTransferred = incoming.size,
                    totalBytes = incoming.size,
                    resumed = incoming.wasResumed,
                ),
            )
            onIncomingFileProgress?.invoke(null)
        }
        if (clipboardLocations != null && !viewOnly) {
            applyClipboardFilesFromController(clipboardLocations)
        }
    }

    /**
     * Cancels an active controller->host file transfer, preserves any resumable partial, and
     * replies with `file_error` so the controller stops sending. Returns false when idle.
     */
    suspend fun cancelIncomingFile(): Boolean {
        val incoming = synchronized(incomingLock) {
            val current = incomingFile ?: return false
            incomingFile = null
            current.clipboardGroup?.let { clipboardFileGroups.remove(it) }
            current
        }
        try {
            incoming.stream.close()
        } catch (_: Exception) {
            // ignored
        }
        try {
            incoming.target.abort(preservePartial = true)
        } catch (_: Exception) {
            // ignored
        }
        if (incoming.clipboardGroup == null) {
            onIncomingFileProgress?.invoke(null)
        }
        sendFileError(incoming.transferId, "The file transfer was canceled.")
        return true
    }

    private suspend fun handleFileCancel(message: ControlMessage) {
        val transferId = parseTransferId(message.transferId) ?: return
        val cancelledPending = synchronized(incomingLock) {
            val pending = pendingIncomingOffer
            if (pending != null && pending.transferId == transferId) {
                pendingIncomingOffer = null
                pending.clipboardGroup?.let { clipboardFileGroups.remove(it) }
                pending
            } else {
                null
            }
        }
        if (cancelledPending != null) {
            cancelledPending.expiryJob?.cancel()
            return
        }
        val incoming = synchronized(incomingLock) {
            val current = incomingFile?.takeIf { it.transferId == transferId } ?: return
            incomingFile = null
            current.clipboardGroup?.let { clipboardFileGroups.remove(it) }
            current
        }
        try {
            incoming.stream.close()
        } catch (_: Exception) {
            // ignored
        }
        try {
            incoming.target.abort(preservePartial = true)
        } catch (_: Exception) {
            // ignored
        }
        if (incoming.clipboardGroup == null) {
            onIncomingFileProgress?.invoke(null)
        }
    }

    private suspend fun failIncomingFile(incoming: IncomingFile, error: String) {
        synchronized(incomingLock) {
            if (incomingFile === incoming) {
                incomingFile = null
            }
            incoming.clipboardGroup?.let { clipboardFileGroups.remove(it) }
        }
        try {
            incoming.stream.close()
        } catch (_: Exception) {
            // ignored
        }
        try {
            incoming.target.abort(preservePartial = false)
        } catch (_: Exception) {
            // ignored
        }
        if (incoming.clipboardGroup == null) {
            onIncomingFileProgress?.invoke(null)
        }
        sendFileError(incoming.transferId, error)
    }

    private suspend fun sendFileError(transferId: UUID, error: String) {
        try {
            sendControl(
                ControlMessage(
                    type = ControlTypes.FILE_ERROR,
                    transferId = transferId.toString(),
                    message = error,
                ),
            )
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Best effort; the receive loop notices transport failures.
        }
    }

    private fun cleanupIncomingFile(preservePartial: Boolean) {
        val pending: PendingIncomingOffer?
        val incoming: IncomingFile?
        synchronized(incomingLock) {
            pending = pendingIncomingOffer
            pendingIncomingOffer = null
            incoming = incomingFile
            incomingFile = null
        }
        pending?.expiryJob?.cancel()
        if (incoming == null) {
            return
        }
        if (incoming.clipboardGroup == null) {
            onIncomingFileProgress?.invoke(null)
        }
        try {
            incoming.stream.close()
        } catch (_: Exception) {
            // ignored
        }
        try {
            incoming.target.abort(preservePartial)
        } catch (_: Exception) {
            // ignored
        }
    }

    private fun truncateClipboardText(text: String): String =
        if (text.length > MAX_CLIPBOARD_CHARS) text.substring(0, MAX_CLIPBOARD_CHARS) else text

    private fun readLocalClipboardSnapshot(): ClipboardSnapshot? {
        // Match Windows clipboard precedence: copied files, then image, then text.
        try {
            val files = clipboard.readFileBatch()
            if (files != null && files.files.isNotEmpty()) {
                return ClipboardSnapshot(
                    signature = files.signature,
                    files = files.files,
                )
            }
        } catch (_: Exception) {
            // Fall through to image/text.
        }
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

    private suspend fun sendLocalClipboardSnapshot(snapshot: ClipboardSnapshot) {
        val files = snapshot.files
        if (files != null) {
            clipboardFileQueue.trySend(files)
            return
        }
        val image = snapshot.imagePng
        if (image != null) {
            secure.sendClipboardImage(image)
        } else {
            snapshot.text?.let { secure.sendClipboard(it) }
        }
    }

    private suspend fun sendClipboardFileBatch(files: List<HostClipboardFile>) {
        if (files.isEmpty() || viewOnly || closed.get()) {
            return
        }
        val group = UUID.randomUUID()
        for ((index, file) in files.withIndex()) {
            if (closed.get()) {
                return
            }
            val outcome = sendFile(
                source = file.source,
                clipboardGroup = group,
                clipboardLast = index == files.lastIndex,
            )
            if (!outcome.success) {
                return
            }
        }
    }

    private suspend fun answerClipboardGet() {
        val snapshot = readLocalClipboardSnapshot() ?: return
        try {
            clipboardSignature = snapshot.signature
            sendLocalClipboardSnapshot(snapshot)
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

    private fun applyClipboardFilesFromController(locations: List<String>) {
        if (viewOnly || locations.isEmpty()) {
            return
        }
        clipboardSignature = ClipboardRules.filesSignature(locations)
        clipboardAppliedAtNanos = System.nanoTime()
        try {
            clipboard.writeFileBatch(locations)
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
                sendLocalClipboardSnapshot(snapshot)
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
        cleanupIncomingFile(preservePartial = true)
        synchronized(incomingLock) {
            clipboardFileGroups.clear()
            clipboardGroupTimestamps.clear()
        }
        failOutgoingOnClose()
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
        const val CANCELED_MESSAGE = "Transfer canceled."
        private const val CLIPBOARD_POLL_MS = 700L
        private const val ACCEPT_TIMEOUT_MS = 75_000L
        private const val RESPONSE_TIMEOUT_MS = 30_000L
        private const val PROGRESS_INTERVAL_NANOS = 100_000_000L
        const val FILE_OFFER_TIMEOUT_MS = 60_000L
        private const val CLIPBOARD_GROUP_TTL_MS = 60_000L
        private const val CLIPBOARD_GROUP_RATE_WINDOW_MS = 60_000L
        private const val MAX_ACTIVE_CLIPBOARD_GROUPS = 2
        private const val MAX_CLIPBOARD_GROUPS_PER_WINDOW = 10
    }
}
