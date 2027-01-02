package dev.drishti.core.session

import dev.drishti.core.crypto.SecureChannelException
import dev.drishti.core.protocol.AudioAdpcmCodec
import dev.drishti.core.protocol.AudioRules
import dev.drishti.core.protocol.ChatMessage
import dev.drishti.core.protocol.ChatRules
import dev.drishti.core.protocol.ChatSendResult
import dev.drishti.core.protocol.ClipboardRules
import dev.drishti.core.protocol.ControlMessage
import dev.drishti.core.protocol.ControlTypes
import dev.drishti.core.protocol.DisplayInfo
import dev.drishti.core.protocol.FileChunkPacket
import dev.drishti.core.protocol.FileSessionEvent
import dev.drishti.core.protocol.SessionPacket
import dev.drishti.core.protocol.isFileTransferControlType
import dev.drishti.core.protocol.VideoFramePacket
import dev.drishti.core.transport.FailoverAwareTransport
import dev.drishti.core.transport.P2PNegotiationResult
import dev.drishti.core.transport.P2PNegotiator
import dev.drishti.core.transport.P2PRelayEndpoint
import dev.drishti.core.transport.Transport
import dev.drishti.core.transport.TransportKind
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull

/** Reasons reported by [ControllerConnectionState.Closed]. */
object ControllerCloseReasons {
    const val DISCONNECTED = "disconnected"
    const val HOST_CLOSED = "host_closed"
    const val CONNECTION_LOST = "connection_lost"
    const val SECURITY_ERROR = "security_error"
}

/** Progress stages reported while [ControllerSession.connect] is setting up a session. */
enum class ControllerConnectStage {
    /** SRP hello/challenge/proof exchange with the host. */
    Authenticating,

    /** Proof verified; waiting for the person at the host to accept or reject the request. */
    WaitingForApproval,

    /** Accepted; waiting for the host's `session_info` message. */
    NegotiatingSession,
}

/** Connection state of a live [ControllerSession]. */
sealed interface ControllerConnectionState {
    data object Connected : ControllerConnectionState

    /** The session ended; [reason] is one of [ControllerCloseReasons] or a host-supplied reason. */
    data class Closed(val reason: String) : ControllerConnectionState
}

/** Capabilities and display layout reported by the host in its `session_info` control message. */
data class ControllerSessionInfo(
    val hostName: String,
    val platform: String? = null,
    val version: String? = null,
    val displays: List<DisplayInfo> = emptyList(),
    val viewOnly: Boolean = false,
    val supportsClipboard: Boolean = false,
    val supportsFileTransfer: Boolean = false,
    val supportsAudio: Boolean = false,
    val supportsMicrophone: Boolean = false,
    val supportsControllerMicrophone: Boolean = false,
    val audioCodec: String = AudioAdpcmCodec.CODEC_PCM,
    val protocolVersion: Int? = null,
) {
    val supportsAdpcmAudio: Boolean
        get() = audioCodec == AudioAdpcmCodec.CODEC_ADPCM
}

/** Result of opening a [ControllerSession]. */
data class ControllerSessionResult(
    val success: Boolean,
    val session: ControllerSession? = null,
    val errorCode: String? = null,
    val errorMessage: String? = null,
) {
    companion object {
        fun fail(code: String, message: String? = null): ControllerSessionResult =
            ControllerSessionResult(
                success = false,
                errorCode = code,
                errorMessage = message ?: HandshakeErrors.toUserMessage(code),
            )
    }
}

/**
 * A connected controller session: SRP handshake, host approval, `hello`/`session_info`
 * negotiation, then a receive pump and a 2-second latency probe.
 *
 * The transport is owned by the session once [connect] succeeds. Collect [videoFrames],
 * [controlMessages], [clipboard], [fileChunks] and [audioChunks] for session traffic, [latencyMs]
 * for the round-trip time, and [state] for the terminal close reason. Call [disconnect] for a
 * graceful close; [close] aborts immediately.
 */
class ControllerSession private constructor(
    private val secureSession: SecureSession,
    private val scope: CoroutineScope,
    val info: ControllerSessionInfo,
    initialFrames: List<VideoFramePacket>,
    pingIntervalMs: Long,
) : AutoCloseable {
    private val closed = AtomicBoolean(false)
    private val nextPingId = AtomicInteger(0)
    private var pingJob: Job? = null

    private val _state = MutableStateFlow<ControllerConnectionState>(ControllerConnectionState.Connected)
    val state: StateFlow<ControllerConnectionState> = _state.asStateFlow()

    private val _latencyMs = MutableStateFlow<Long?>(null)
    val latencyMs: StateFlow<Long?> = _latencyMs.asStateFlow()

    private val _videoFrames = MutableSharedFlow<VideoFramePacket>(
        replay = 1,
        extraBufferCapacity = 8,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    val videoFrames: SharedFlow<VideoFramePacket> = _videoFrames.asSharedFlow()

    private val _controlMessages = MutableSharedFlow<ControlMessage>(extraBufferCapacity = 64)
    val controlMessages: SharedFlow<ControlMessage> = _controlMessages.asSharedFlow()

    private val _displays = MutableStateFlow(info.displays)
    val displays: StateFlow<List<DisplayInfo>> = _displays.asStateFlow()

    private val _clipboard = MutableSharedFlow<String>(extraBufferCapacity = 16)
    val clipboard: SharedFlow<String> = _clipboard.asSharedFlow()

    private val _clipboardImages = MutableSharedFlow<ByteArray>(
        extraBufferCapacity = 4,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    val clipboardImages: SharedFlow<ByteArray> = _clipboardImages.asSharedFlow()

    private val _chatMessages = MutableSharedFlow<ChatMessage>(extraBufferCapacity = 64)
    val chatMessages: SharedFlow<ChatMessage> = _chatMessages.asSharedFlow()

    private val _fileChunks = MutableSharedFlow<FileChunkPacket>(extraBufferCapacity = 64)
    val fileChunks: SharedFlow<FileChunkPacket> = _fileChunks.asSharedFlow()

    /**
     * File-transfer controls and chunks in exact arrival order. Suspends the receive loop while
     * the buffer is full so a slow receiver applies backpressure instead of losing chunks.
     */
    private val _fileEvents = MutableSharedFlow<FileSessionEvent>(extraBufferCapacity = 64)
    val fileEvents: SharedFlow<FileSessionEvent> = _fileEvents.asSharedFlow()

    /**
     * Validated PCM chunks (48 kHz, 16-bit stereo little-endian) from the host, emitted only when
     * the host advertised `supportsAudio`. Old chunks are dropped if playback falls behind.
     */
    private val _audioChunks = MutableSharedFlow<ByteArray>(
        extraBufferCapacity = 64,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    val audioChunks: SharedFlow<ByteArray> = _audioChunks.asSharedFlow()

    /**
     * Validated opt-in microphone PCM chunks from the host, emitted only when the host
     * advertised `supportsMicrophone`. Old chunks are dropped if playback falls behind.
     */
    private val _microphoneChunks = MutableSharedFlow<ByteArray>(
        extraBufferCapacity = 64,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    val microphoneChunks: SharedFlow<ByteArray> = _microphoneChunks.asSharedFlow()

    val transportKind: TransportKind
        get() = secureSession.transportKind

    val isClosed: Boolean
        get() = closed.get()

    init {
        initialFrames.forEach { _videoFrames.tryEmit(it) }
        scope.launch { receiveLoop() }
        pingJob = scope.launch { pingLoop(pingIntervalMs) }
    }

    /** Registers a callback invoked once if a P2P UDP transport fails over to the relay mid-session. */
    fun setOnTransportFailedOver(listener: (() -> Unit)?) {
        (secureSession.transport as? FailoverAwareTransport)?.onSwitchedToFallback = listener
    }

    /** Sends an arbitrary encrypted control message to the host. */
    suspend fun sendControl(message: ControlMessage) {
        secureSession.sendControl(message)
    }

    /** Sends one encrypted file-chunk packet to the host. */
    suspend fun sendFileChunk(chunk: FileChunkPacket) {
        secureSession.sendFileChunk(chunk)
    }

    /** Applies a stream preset on the host. Null fields are left unchanged by the host. */
    suspend fun setStream(
        quality: Int? = null,
        maxFps: Int? = null,
        scale: Double? = null,
        paused: Boolean? = null,
    ) {
        secureSession.sendControl(
            ControlMessage(
                type = ControlTypes.SET_STREAM,
                quality = quality,
                maxFps = maxFps,
                scale = scale,
                paused = paused,
            ),
        )
    }

    /** Switches the host to the display at [index] from [ControllerSessionInfo.displays]. */
    suspend fun selectDisplay(index: Int) {
        secureSession.sendControl(ControlMessage(type = ControlTypes.SELECT_DISPLAY, display = index))
    }

    /**
     * Sends one opt-in controller-to-host microphone PCM chunk (encoded as IMA ADPCM when
     * negotiated). Silently ignored in view-only sessions or when the host did not opt in.
     */
    suspend fun sendMicrophoneAudio(pcm: ByteArray) {
        if (!info.supportsControllerMicrophone || info.viewOnly || !AudioRules.isValidChunk(pcm)) {
            return
        }
        if (info.supportsAdpcmAudio) {
            secureSession.sendMicrophoneAudioAdpcm(AudioAdpcmCodec.encodeChunk(pcm))
        } else {
            secureSession.sendMicrophoneAudio(pcm)
        }
    }

    /** Asks the host to send its current clipboard text. */
    suspend fun requestClipboard() {
        secureSession.sendControl(ControlMessage(type = ControlTypes.CLIPBOARD_GET))
    }

    /** Replaces the host clipboard with [text]. */
    suspend fun setClipboard(text: String) {
        secureSession.sendControl(ControlMessage(type = ControlTypes.CLIPBOARD_SET, text = text))
    }

    /** Replaces the host clipboard with a PNG image (max [ClipboardRules.MAX_IMAGE_BYTES]). */
    suspend fun sendClipboardImage(png: ByteArray) {
        require(ClipboardRules.isValidImage(png)) {
            "Clipboard image is not a valid PNG or is too large."
        }
        secureSession.sendClipboardImage(png)
    }

    /**
     * Validates and sends an encrypted in-session chat message. Chat works in view-only sessions
     * because it does not control the remote PC.
     */
    suspend fun sendChat(raw: String): ChatSendResult {
        val normalized = ChatRules.normalize(raw)
        if (!normalized.isValid) {
            return ChatSendResult.fail(normalized.error ?: "Enter a message to send.")
        }
        return try {
            secureSession.sendControl(
                ControlMessage(type = ControlTypes.CHAT, chatText = normalized.message),
            )
            ChatSendResult.ok()
        } catch (_: Exception) {
            ChatSendResult.fail("Message not sent.")
        }
    }

    /** Sends a single latency probe. The periodic probe already runs every 2 seconds. */
    suspend fun ping() {
        val id = nextPingId.incrementAndGet()
        secureSession.sendControl(
            ControlMessage(
                type = ControlTypes.PING,
                id = id,
                timestampMs = System.currentTimeMillis(),
            ),
        )
    }

    /** Gracefully tells the host we are leaving, then closes the transport. Idempotent. */
    suspend fun disconnect() {
        if (!closed.compareAndSet(false, true)) {
            return
        }
        _state.value = ControllerConnectionState.Closed(ControllerCloseReasons.DISCONNECTED)
        pingJob?.cancel()
        try {
            withTimeoutOrNull(2_000L) { secureSession.closeGracefully("disconnect") }
        } finally {
            secureSession.dispose()
            scope.cancel()
        }
    }

    /** Aborts the session immediately without notifying the host. Prefer [disconnect]. */
    override fun close() {
        finish(ControllerCloseReasons.DISCONNECTED)
    }

    private suspend fun receiveLoop() {
        var reason = ControllerCloseReasons.CONNECTION_LOST
        try {
            loop@ while (true) {
                val packet = secureSession.receive() ?: break@loop
                when (packet) {
                    is SessionPacket.Video -> _videoFrames.tryEmit(packet.frame)
                    is SessionPacket.ClipboardText -> _clipboard.tryEmit(packet.text)
                    is SessionPacket.ClipboardImage -> _clipboardImages.tryEmit(packet.png)
                    is SessionPacket.FileChunk -> {
                        _fileChunks.tryEmit(packet.chunk)
                        _fileEvents.emit(FileSessionEvent.Chunk(packet.chunk))
                    }
                    is SessionPacket.Audio -> {
                        if (info.supportsAudio) {
                            _audioChunks.tryEmit(packet.pcm)
                        }
                    }
                    is SessionPacket.AudioAdpcm -> {
                        if (info.supportsAudio && info.supportsAdpcmAudio) {
                            AudioAdpcmCodec.decodeChunk(packet.data)?.let { pcm ->
                                _audioChunks.tryEmit(pcm)
                            }
                        }
                    }
                    is SessionPacket.MicrophoneAudio -> {
                        if (info.supportsMicrophone) {
                            _microphoneChunks.tryEmit(packet.pcm)
                        }
                    }
                    is SessionPacket.MicrophoneAudioAdpcm -> {
                        if (info.supportsMicrophone && info.supportsAdpcmAudio) {
                            AudioAdpcmCodec.decodeChunk(packet.data)?.let { pcm ->
                                _microphoneChunks.tryEmit(pcm)
                            }
                        }
                    }
                    is SessionPacket.Control -> {
                        val message = packet.message
                        when (message.type) {
                            ControlTypes.DISCONNECT -> {
                                reason = message.reason?.takeIf { it.isNotBlank() }
                                    ?: ControllerCloseReasons.HOST_CLOSED
                                break@loop
                            }
                            ControlTypes.PONG -> {
                                message.timestampMs?.let { sentAt ->
                                    _latencyMs.value = (System.currentTimeMillis() - sentAt).coerceAtLeast(0L)
                                }
                                _controlMessages.tryEmit(message)
                            }
                            ControlTypes.CHAT -> {
                                val normalized = ChatRules.normalize(message.chatText)
                                if (normalized.isValid) {
                                    _chatMessages.tryEmit(
                                        ChatMessage(normalized.message, System.currentTimeMillis()),
                                    )
                                }
                            }
                            ControlTypes.SESSION_INFO -> {
                                val raw = message.displays
                                if (!raw.isNullOrEmpty()) {
                                    val normalized = normalizeDisplays(raw)
                                    if (_displays.value != normalized) {
                                        _displays.value = normalized
                                    }
                                }
                                _controlMessages.tryEmit(message)
                            }
                            else -> {
                                if (isFileTransferControlType(message.type)) {
                                    _fileEvents.emit(FileSessionEvent.Control(message))
                                }
                                _controlMessages.tryEmit(message)
                            }
                        }
                    }
                }
            }
        } catch (_: SecureChannelException) {
            reason = ControllerCloseReasons.SECURITY_ERROR
        } catch (_: IOException) {
            reason = ControllerCloseReasons.CONNECTION_LOST
        } catch (e: CancellationException) {
            reason = ControllerCloseReasons.DISCONNECTED
            throw e
        } finally {
            finish(reason)
        }
    }

    private suspend fun pingLoop(intervalMs: Long) {
        while (scope.isActive) {
            delay(intervalMs)
            if (closed.get()) {
                return
            }
            try {
                ping()
            } catch (_: Exception) {
                return
            }
        }
    }

    private fun finish(reason: String) {
        if (!closed.compareAndSet(false, true)) {
            return
        }
        _state.value = ControllerConnectionState.Closed(reason)
        pingJob?.cancel()
        secureSession.dispose()
        scope.cancel()
    }

    companion object {
        const val DEFAULT_SESSION_INFO_TIMEOUT_MS = 12_000L
        const val DEFAULT_PING_INTERVAL_MS = 2_000L
        const val DEFAULT_P2P_TIMEOUT_MS = 3_000L

        /**
         * Authenticates [transport], announces this controller, waits for the host `session_info`
         * and starts the session pumps. The caller opens the transport (TCP or relay) first.
         *
         * [scope] is optional: pass a lifecycle scope to tie the pumps to it. The session creates a
         * child job, so cancelling it never cancels the caller's scope.
         */
        suspend fun connect(
            transport: Transport,
            secret: String,
            authMode: String,
            controllerName: String = "Controller",
            viewOnly: Boolean = false,
            platform: String = "android",
            appVersion: String = "0.1.0",
            fallbackHostName: String = "Remote PC",
            handshakeTimeoutMs: Long = ControllerHandshake.DEFAULT_HANDSHAKE_TIMEOUT_MS,
            approvalTimeoutMs: Long = ControllerHandshake.DEFAULT_APPROVAL_TIMEOUT_MS,
            sessionInfoTimeoutMs: Long = DEFAULT_SESSION_INFO_TIMEOUT_MS,
            pingIntervalMs: Long = DEFAULT_PING_INTERVAL_MS,
            scope: CoroutineScope? = null,
            onStage: ((ControllerConnectStage) -> Unit)? = null,
            enableP2P: Boolean = true,
            p2pTimeoutMs: Long = DEFAULT_P2P_TIMEOUT_MS,
        ): ControllerSessionResult {
            var activeTransport = transport
            val upgrade = tryUpgradeRelayToP2P(activeTransport, enableP2P, p2pTimeoutMs)
            if (upgrade.upgraded && !upgrade.retainsRelay) {
                closeQuietly(transport)
            }
            activeTransport = upgrade.transport
            val handshake = try {
                ControllerHandshake.connect(
                    transport = activeTransport,
                    secret = secret,
                    authMode = authMode,
                    controllerName = controllerName,
                    viewOnly = viewOnly,
                    handshakeTimeoutMs = handshakeTimeoutMs,
                    approvalTimeoutMs = approvalTimeoutMs,
                    onStage = onStage?.let { callback ->
                        { stage ->
                            callback(
                                when (stage) {
                                    ControllerHandshakeStage.Authenticating -> ControllerConnectStage.Authenticating
                                    ControllerHandshakeStage.WaitingForApproval -> ControllerConnectStage.WaitingForApproval
                                },
                            )
                        }
                    },
                )
            } catch (e: CancellationException) {
                closeQuietly(activeTransport)
                throw e
            }
            val secure = handshake.session
            if (!handshake.success || secure == null) {
                closeQuietly(activeTransport)
                return ControllerSessionResult.fail(
                    handshake.errorCode ?: HandshakeErrors.PROTOCOL_ERROR,
                    handshake.errorMessage,
                )
            }
            notifyStage(onStage, ControllerConnectStage.NegotiatingSession)

            val earlyFrames = mutableListOf<VideoFramePacket>()
            val sessionInfo: ControlMessage = try {
                withTimeout(sessionInfoTimeoutMs) {
                    secure.sendControl(
                        ControlMessage(
                            type = ControlTypes.HELLO,
                            name = controllerName,
                            version = appVersion,
                            platform = platform,
                        ),
                    )
                    var found: ControlMessage? = null
                    loop@ while (true) {
                        val packet = secure.receive() ?: throw SessionInfoClosedException()
                        when (packet) {
                            is SessionPacket.Control -> when (packet.message.type) {
                                ControlTypes.SESSION_INFO -> {
                                    found = packet.message
                                    break@loop
                                }
                                ControlTypes.ERROR -> throw HostSessionError(
                                    packet.message.reason,
                                    packet.message.message,
                                )
                                else -> Unit
                            }
                            is SessionPacket.Video -> earlyFrames += packet.frame
                            else -> Unit
                        }
                    }
                    found ?: throw SessionInfoClosedException()
                }
            } catch (e: HostSessionError) {
                secure.dispose()
                return ControllerSessionResult.fail(
                    e.code?.takeIf { it.isNotBlank() } ?: HandshakeErrors.PROTOCOL_ERROR,
                    e.message,
                )
            } catch (_: SessionInfoClosedException) {
                secure.dispose()
                return ControllerSessionResult.fail(HandshakeErrors.CONNECTION_CLOSED)
            } catch (_: TimeoutCancellationException) {
                secure.dispose()
                return ControllerSessionResult.fail(
                    HandshakeErrors.TIMEOUT,
                    "Connected, but the remote device did not describe its session in time.",
                )
            } catch (_: SecureChannelException) {
                secure.dispose()
                return ControllerSessionResult.fail(
                    HandshakeErrors.PROTOCOL_ERROR,
                    "The session failed its security check. The connection may have been tampered with.",
                )
            } catch (_: IOException) {
                secure.dispose()
                return ControllerSessionResult.fail(HandshakeErrors.CONNECTION_CLOSED)
            } catch (e: CancellationException) {
                secure.dispose()
                throw e
            }

            val effectiveViewOnly = viewOnly || handshake.viewOnly || sessionInfo.viewOnly == true
            val resolvedInfo = ControllerSessionInfo(
                hostName = sessionInfo.hostName?.takeIf { it.isNotBlank() } ?: fallbackHostName,
                platform = sessionInfo.platform,
                version = sessionInfo.version,
                displays = normalizeDisplays(sessionInfo.displays),
                viewOnly = effectiveViewOnly,
                supportsClipboard = !effectiveViewOnly && (sessionInfo.supportsClipboard ?: true),
                supportsFileTransfer = !effectiveViewOnly && (sessionInfo.supportsFileTransfer ?: false),
                // Audio is playback only, so it stays available in view-only sessions.
                supportsAudio = sessionInfo.supportsAudio ?: false,
                supportsMicrophone = sessionInfo.supportsMicrophone ?: false,
                supportsControllerMicrophone = !effectiveViewOnly && (sessionInfo.supportsControllerMicrophone ?: false),
                audioCodec = if (((sessionInfo.supportsAudio ?: false) ||
                        (sessionInfo.supportsMicrophone ?: false) ||
                        (!effectiveViewOnly && (sessionInfo.supportsControllerMicrophone ?: false))) &&
                    sessionInfo.audioCodec.equals(AudioAdpcmCodec.CODEC_ADPCM, ignoreCase = true)
                ) {
                    AudioAdpcmCodec.CODEC_ADPCM
                } else {
                    AudioAdpcmCodec.CODEC_PCM
                },
                protocolVersion = sessionInfo.protocolVersion,
            )

            val sessionScope = if (scope == null) {
                CoroutineScope(SupervisorJob() + Dispatchers.Default)
            } else {
                CoroutineScope(scope.coroutineContext + SupervisorJob(scope.coroutineContext[Job]))
            }
            val session = ControllerSession(
                secureSession = secure,
                scope = sessionScope,
                info = resolvedInfo,
                initialFrames = earlyFrames,
                pingIntervalMs = pingIntervalMs,
            )
            return ControllerSessionResult(success = true, session = session)
        }

        private fun normalizeDisplays(displays: List<DisplayInfo>?): List<DisplayInfo> {
            val valid = displays.orEmpty()
                .filter { it.width > 0 && it.height > 0 }
                .sortedWith(
                    compareByDescending<DisplayInfo> { it.primary }
                        .thenBy { it.x }
                        .thenBy { it.y },
                )
            if (valid.isEmpty()) {
                return listOf(
                    DisplayInfo(
                        index = 0,
                        name = "DISPLAY1",
                        width = 1920,
                        height = 1080,
                        primary = true,
                    ),
                )
            }
            return valid.mapIndexed { index, display -> display.copy(index = index) }
        }

        private fun notifyStage(onStage: ((ControllerConnectStage) -> Unit)?, stage: ControllerConnectStage) {
            try {
                onStage?.invoke(stage)
            } catch (_: Exception) {
                // Progress listeners must never break session setup.
            }
        }

        /**
         * Upgrades a relay transport to direct UDP when the server advertised P2P and both peers
         * support it. Failures and disabled support fall back to the existing relay transport.
         */
        private suspend fun tryUpgradeRelayToP2P(
            transport: Transport,
            enableP2P: Boolean,
            timeoutMs: Long,
        ): P2PNegotiationResult {
            val endpoint = transport as? P2PRelayEndpoint
            val port = endpoint?.udpReflectorPort
            if (!enableP2P || endpoint == null || !endpoint.supportsP2P || port == null || port !in 1..65535) {
                return P2PNegotiationResult(false, transport)
            }
            return try {
                P2PNegotiator.tryUpgradeAsync(
                    relay = transport,
                    isHost = false,
                    relayHost = endpoint.relayHost,
                    udpReflectorPort = port,
                    timeoutMs = timeoutMs,
                )
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                P2PNegotiationResult(false, transport)
            }
        }

        private fun closeQuietly(transport: Transport) {
            try {
                transport.close()
            } catch (_: Exception) {
                // ignored
            }
        }
    }
}

private class HostSessionError(val code: String?, message: String?) : Exception(message)

private class SessionInfoClosedException : Exception("The host closed the connection before session_info.")
