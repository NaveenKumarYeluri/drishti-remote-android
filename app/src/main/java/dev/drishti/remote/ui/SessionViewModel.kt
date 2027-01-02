package dev.drishti.remote.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.ConnectivityManager
import android.net.Network
import android.net.Uri
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import dev.drishti.core.protocol.ChatMessage
import dev.drishti.core.protocol.ChatRules
import dev.drishti.core.protocol.ClipboardRules
import dev.drishti.core.protocol.ControlMessage
import dev.drishti.core.protocol.ControlTypes
import dev.drishti.core.protocol.DisplayInfo
import dev.drishti.core.protocol.VideoFramePacket
import dev.drishti.core.session.ControllerCloseReasons
import dev.drishti.core.session.ControllerConnectStage
import dev.drishti.core.session.ControllerConnectionState
import dev.drishti.core.session.ControllerSession
import dev.drishti.core.session.ControllerSessionInfo
import dev.drishti.core.session.HandshakeErrors
import dev.drishti.core.transport.RelaySession
import dev.drishti.core.transport.TcpTransport
import dev.drishti.core.transfer.FileTransferDirection
import dev.drishti.core.transfer.FileTransferEngine
import dev.drishti.core.transfer.FileTransferEvent
import dev.drishti.core.transfer.FileTransferOffer
import dev.drishti.core.transfer.FileTransferProgress
import dev.drishti.core.transfer.FileTransferSource
import dev.drishti.core.transport.Transport
import dev.drishti.core.transport.TransportKind
import dev.drishti.remote.BuildConfig
import dev.drishti.remote.audio.AudioFocusManager
import dev.drishti.remote.audio.AudioPlayback
import dev.drishti.remote.audio.AndroidAudioFocusManager
import dev.drishti.remote.audio.AndroidAudioPlayback
import dev.drishti.remote.audio.AudioUiState
import dev.drishti.remote.audio.NoOpAudioFocusManager
import dev.drishti.remote.audio.SessionAudioController
import dev.drishti.remote.host.HostMicrophoneCapture
import dev.drishti.remote.data.AppSettings
import dev.drishti.remote.data.ConnectErrors
import dev.drishti.remote.data.ConnectRules
import dev.drishti.remote.data.ConnectionRoute
import dev.drishti.remote.data.DirectAddress
import dev.drishti.remote.data.SavedDevice
import dev.drishti.remote.data.SessionFormat
import dev.drishti.remote.data.SessionOutcomes
import dev.drishti.remote.data.SessionRecord
import dev.drishti.remote.data.SettingsStore
import dev.drishti.remote.data.StreamDefaults
import dev.drishti.remote.data.normalizeSavedDevices
import dev.drishti.remote.logging.AppLog
import dev.drishti.remote.recording.AppRecordings
import dev.drishti.remote.recording.RecordingUiState
import dev.drishti.remote.recording.SessionRecordingManager
import dev.drishti.remote.transfer.AndroidReceiveTargets
import dev.drishti.remote.transfer.ContentUriFileSource
import dev.drishti.remote.transfer.TransferCancelBus
import dev.drishti.remote.transfer.TransferNotifications
import dev.drishti.remote.viewer.SessionDiagnostics
import dev.drishti.remote.viewer.StreamStats
import dev.drishti.remote.viewer.ViewerStatsSnapshot
import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.cancel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** Phases shown while a session is being established. */
enum class ConnectPhase {
    OpeningTransport,
    Authenticating,
    WaitingForApproval,
    NegotiatingSession;

    val label: String
        get() = when (this) {
            OpeningTransport -> "Opening connection\u2026"
            Authenticating -> "Connecting securely\u2026"
            WaitingForApproval -> "Waiting for approval on the PC\u2026"
            NegotiatingSession -> "Starting session\u2026"
        }
}

/** Non-persisted connection request. Secrets stay in memory only and never reach logs or storage. */
data class ConnectRequest(
    val route: ConnectionRoute,
    val directAddress: DirectAddress? = null,
    val deviceId: String = "",
    val relayUrl: String = "",
    val authMode: String = ControlTypes.AUTH_CODE,
    val secret: String = "",
    val viewOnly: Boolean = false,
    val saveDevice: Boolean = true,
    val fallbackHostName: String = "Remote PC",
) {
    val targetText: String
        get() = when (route) {
            ConnectionRoute.Relay -> deviceId.trim()
            ConnectionRoute.Direct, ConnectionRoute.Lan -> directAddress?.label.orEmpty()
        }

    val displayLabel: String
        get() = when (route) {
            ConnectionRoute.Relay -> "Relay \u2022 ${deviceId.trim()}"
            ConnectionRoute.Direct -> "Direct \u2022 ${directAddress?.label.orEmpty()}"
            ConnectionRoute.Lan -> "LAN \u2022 ${directAddress?.label.orEmpty()}"
        }

    override fun toString(): String =
        "ConnectRequest(route=$route, target=$targetText, authMode=$authMode, viewOnly=$viewOnly)"
}

/** Failed or canceled outgoing file send retained so the user can retry it quickly. */
data class FailedFileSendUi(
    val fileName: String,
    val message: String,
)

/** The latest decoded video frame, kept off the main thread and conflated to the newest one. */
data class DecodedFrame(
    val image: ImageBitmap,
    val width: Int,
    val height: Int,
    val frameId: Int,
    val receivedAtMs: Long,
)

/** App-level session state; [Idle] and [Failed] keep the normal navigation shell visible. */
sealed interface SessionUiState {
    data object Idle : SessionUiState
    data class Connecting(
        val phase: ConnectPhase,
        val route: ConnectionRoute,
        val targetLabel: String,
    ) : SessionUiState
    data class Connected(
        val info: ControllerSessionInfo,
        val route: ConnectionRoute,
        val targetLabel: String,
        val startedAt: Long,
        val transportKind: TransportKind = TransportKind.DirectTcp,
    ) : SessionUiState
    data class Closed(
        val info: ControllerSessionInfo,
        val route: ConnectionRoute,
        val targetLabel: String,
        val reason: String,
        val transportKind: TransportKind = TransportKind.DirectTcp,
    ) : SessionUiState
    data class Failed(val code: String?, val message: String) : SessionUiState
}

/** Owns the active [ControllerSession], connection progress and session history recording. */
class SessionViewModel(
    private val store: SettingsStore,
    appContext: Context,
    recordingsDirectory: File = AppRecordings.defaultDirectory(appContext),
    audioPlayback: AudioPlayback? = null,
    audioFocus: AudioFocusManager? = null,
) : ViewModel() {
    private val appContext: Context = appContext.applicationContext
    private val recordingManager = SessionRecordingManager(recordingsDirectory)
    private val audioController = SessionAudioController(
        playback = audioPlayback ?: AndroidAudioPlayback(),
        audioFocus = audioFocus ?: if (audioPlayback == null) {
            AndroidAudioFocusManager(appContext)
        } else {
            NoOpAudioFocusManager()
        },
    )

    val recordingState: StateFlow<RecordingUiState> = recordingManager.state
    val recordingMessages: SharedFlow<String> = recordingManager.messages

    val audioState: StateFlow<AudioUiState> = audioController.state
    val audioMessages: SharedFlow<String> = audioController.messages

    private val microphoneController = SessionAudioController(
        playback = AndroidAudioPlayback(),
        audioFocus = NoOpAudioFocusManager(),
    )
    val microphoneState: StateFlow<AudioUiState> = microphoneController.state
    val microphoneMessages: SharedFlow<String> = microphoneController.messages

    private var controllerMicCapture: HostMicrophoneCapture? = null
    private val _controllerMicActive = MutableStateFlow(false)
    val controllerMicActive: StateFlow<Boolean> = _controllerMicActive.asStateFlow()

    private val _uiState = MutableStateFlow<SessionUiState>(SessionUiState.Idle)
    val uiState: StateFlow<SessionUiState> = _uiState.asStateFlow()

    private val _activeSession = MutableStateFlow<ControllerSession?>(null)
    val activeSession: StateFlow<ControllerSession?> = _activeSession.asStateFlow()

    private val _reconnectNeedsSecret = MutableStateFlow(false)
    val reconnectNeedsSecret: StateFlow<Boolean> = _reconnectNeedsSecret.asStateFlow()

    private val _reconnectError = MutableStateFlow<String?>(null)
    val reconnectError: StateFlow<String?> = _reconnectError.asStateFlow()

    private val _reconnectUsesPassword = MutableStateFlow(false)
    val reconnectUsesPassword: StateFlow<Boolean> = _reconnectUsesPassword.asStateFlow()

    private val _frame = MutableStateFlow<DecodedFrame?>(null)
    val frame: StateFlow<DecodedFrame?> = _frame.asStateFlow()

    private val _stats = MutableStateFlow(ViewerStatsSnapshot())
    val stats: StateFlow<ViewerStatsSnapshot> = _stats.asStateFlow()

    private val _remoteClipboard = MutableStateFlow<String?>(null)
    val remoteClipboard: StateFlow<String?> = _remoteClipboard.asStateFlow()

    private val _clipboardEvents = MutableSharedFlow<String>(extraBufferCapacity = 16)
    val clipboardEvents: SharedFlow<String> = _clipboardEvents.asSharedFlow()

    private val _remoteClipboardImage = MutableStateFlow<ByteArray?>(null)
    val remoteClipboardImage: StateFlow<ByteArray?> = _remoteClipboardImage.asStateFlow()

    private val _clipboardImageEvents = MutableSharedFlow<ByteArray>(
        extraBufferCapacity = 4,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    val clipboardImageEvents: SharedFlow<ByteArray> = _clipboardImageEvents.asSharedFlow()

    private val _remoteClipboardFiles = MutableStateFlow<List<String>?>(null)
    val remoteClipboardFiles: StateFlow<List<String>?> = _remoteClipboardFiles.asStateFlow()

    private val _clipboardFilesEvents = MutableSharedFlow<List<String>>(
        extraBufferCapacity = 4,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    val clipboardFilesEvents: SharedFlow<List<String>> = _clipboardFilesEvents.asSharedFlow()

    private val _latencyMs = MutableStateFlow<Long?>(null)
    val latencyMs: StateFlow<Long?> = _latencyMs.asStateFlow()

    private val _selectedDisplay = MutableStateFlow(0)
    val selectedDisplay: StateFlow<Int> = _selectedDisplay.asStateFlow()

    private val _activeTransfers = MutableStateFlow<List<FileTransferProgress>>(emptyList())
    val activeTransfers: StateFlow<List<FileTransferProgress>> = _activeTransfers.asStateFlow()

    private val _failedSend = MutableStateFlow<FailedFileSendUi?>(null)
    val failedSend: StateFlow<FailedFileSendUi?> = _failedSend.asStateFlow()

    private val _pendingOffer = MutableStateFlow<FileTransferOffer?>(null)
    val pendingOffer: StateFlow<FileTransferOffer?> = _pendingOffer.asStateFlow()

    private val _transferMessages = MutableSharedFlow<String>(extraBufferCapacity = 16)
    val transferMessages: SharedFlow<String> = _transferMessages.asSharedFlow()

    private val _chat = MutableStateFlow(ChatTranscriptState())
    val chat: StateFlow<ChatTranscriptState> = _chat.asStateFlow()

    private val _chatError = MutableStateFlow<String?>(null)
    val chatError: StateFlow<String?> = _chatError.asStateFlow()

    private val chatLineIds = AtomicLong(0L)

    @Volatile
    private var chatOpen: Boolean = false

    private var connectJob: Job? = null
    private var watchJob: Job? = null
    private var inputJob: Job? = null
    private var inputChannel: Channel<ControlMessage>? = null
    private var transferEngine: FileTransferEngine? = null
    private var transferScope: CoroutineScope? = null
    private var transferCollectorJob: Job? = null
    private var sendQueueJob: Job? = null
    private var sendQueueChannel: Channel<SendQueueItem>? = null
    private var lastFailedSendItem: SendQueueItem.Single? = null
    private var active: ActiveConnection? = null
    private var streamStats = StreamStats()
    private var lastRequest: ConnectRequest? = null

    @Volatile
    private var framesReceived: Long = 0L

    @Volatile
    private var bytesReceived: Long = 0L

    fun connect(request: ConnectRequest) {
        if (connectJob?.isActive == true || active != null) {
            return
        }
        lastRequest = request
        connectJob = viewModelScope.launch { runConnect(request) }
    }

    /**
     * Reconnects to the host that just closed unexpectedly, reusing the in-memory request.
     * When [newSecret] is supplied after an authentication failure, it is used only for this
     * attempt and kept in memory for the new session.
     */
    fun reconnect(newSecret: String? = null) {
        val closed = _uiState.value as? SessionUiState.Closed ?: return
        val request = lastRequest ?: return
        if (connectJob?.isActive == true || active != null) {
            return
        }
        val suppliedSecret = newSecret.orEmpty()
        val attempt = if (suppliedSecret.isBlank()) {
            request
        } else {
            val normalized = if (request.authMode == ControlTypes.AUTH_CODE) {
                dev.drishti.core.crypto.OneTimeCode.normalize(suppliedSecret)
            } else {
                suppliedSecret
            }
            val copy = request.copy(secret = normalized)
            lastRequest = copy
            copy
        }
        _reconnectError.value = null
        _reconnectNeedsSecret.value = false
        _reconnectUsesPassword.value = false
        connectJob = viewModelScope.launch { runConnect(attempt, reconnectClosed = closed) }
    }

    fun cancelConnect() {
        connectJob?.cancel()
        connectJob = null
        _uiState.update { current ->
            if (current is SessionUiState.Connecting) SessionUiState.Idle else current
        }
    }

    fun disconnect() {
        val session = active?.session ?: _activeSession.value
        if (session == null) {
            if (_uiState.value is SessionUiState.Closed) {
                dismissClosed()
            } else {
                _uiState.value = SessionUiState.Idle
                clearMedia()
            }
            return
        }
        viewModelScope.launch { session.disconnect() }
    }

    fun dismissClosed() {
        if (_uiState.value is SessionUiState.Closed) {
            _uiState.value = SessionUiState.Idle
            lastRequest = null
            _reconnectNeedsSecret.value = false
            _reconnectUsesPassword.value = false
            _reconnectError.value = null
            clearMedia()
        }
    }

    /** Starts recording incoming video frames locally to a `.drishtirec` file. */
    fun startRecording(filePath: String? = null): Boolean = recordingManager.start(filePath)

    /** Stops the active recording and saves the file. */
    fun stopRecording() {
        recordingManager.stop()
    }

    /** Toggles local session recording; allowed in view-only sessions. */
    fun toggleRecording() {
        recordingManager.toggle()
    }

    /** Toggles host system audio playback mute; allowed in view-only sessions. */
    fun toggleAudioMute() {
        audioController.toggleMute()
    }

    fun toggleMicrophoneMute() {
        microphoneController.toggleMute()
    }

    fun toggleControllerMicrophone() {
        val current = active ?: return
        if (!current.info.supportsControllerMicrophone || current.info.viewOnly) {
            return
        }
        if (_controllerMicActive.value) {
            stopControllerMicrophone()
            return
        }
        val session = current.session
        val capture = HostMicrophoneCapture(
            context = appContext,
            onChunk = { pcm ->
                if (_controllerMicActive.value) {
                    viewModelScope.launch(Dispatchers.IO) {
                        runCatching { session.sendMicrophoneAudio(pcm) }
                    }
                }
            },
            onFailure = { reason ->
                stopControllerMicrophone()
                AppLog.warn("Audio", "Controller microphone stopped: $reason")
            },
        )
        if (capture.start()) {
            controllerMicCapture = capture
            _controllerMicActive.value = true
        } else {
            capture.stop()
            AppLog.warn("Audio", "Controller microphone failed to start.")
        }
    }

    private fun stopControllerMicrophone() {
        val capture = controllerMicCapture
        controllerMicCapture = null
        _controllerMicActive.value = false
        try {
            capture?.stop()
        } catch (_: Exception) {
            // ignored
        }
    }

    /**
     * Queues a mouse/keyboard/text control message for ordered delivery. Input is dropped when
     * there is no active session or when the host negotiated view-only mode.
     */
    fun sendInput(message: ControlMessage) {
        val current = active ?: return
        if (current.info.viewOnly) {
            return
        }
        inputChannel?.trySend(message)
    }

    /** Asks the host for its current clipboard text; ignored in view-only or unsupported sessions. */
    fun requestClipboard() {
        val current = active ?: return
        if (current.info.viewOnly || !current.info.supportsClipboard) {
            return
        }
        val session = current.session
        viewModelScope.launch(Dispatchers.IO) {
            try {
                session.requestClipboard()
            } catch (_: Exception) {
                // The connection watcher reports a closed session.
            }
        }
    }

    /** Replaces the host clipboard with [text]; ignored in view-only or unsupported sessions. */
    fun setClipboard(text: String) {
        val current = active ?: return
        if (current.info.viewOnly || !current.info.supportsClipboard) {
            return
        }
        val safe = text.take(MAX_CLIPBOARD_CHARS)
        if (safe.isEmpty()) {
            return
        }
        val session = current.session
        viewModelScope.launch(Dispatchers.IO) {
            try {
                session.setClipboard(safe)
            } catch (_: Exception) {
                // The connection watcher reports a closed session.
            }
        }
    }

    /** Replaces the host clipboard with a PNG image; ignored in view-only or unsupported sessions. */
    fun setClipboardImage(png: ByteArray) {
        val current = active ?: return
        if (current.info.viewOnly || !current.info.supportsClipboard) {
            return
        }
        if (!ClipboardRules.isValidImage(png)) {
            return
        }
        val session = current.session
        viewModelScope.launch(Dispatchers.IO) {
            try {
                session.sendClipboardImage(png)
            } catch (_: Exception) {
                // The connection watcher reports a closed session.
            }
        }
    }

    /**
     * Sends a validated copied-file batch to the host through the serialized file-send queue so the
     * files reach the host clipboard in order and a second batch cannot interleave with it.
     */
    fun setClipboardFiles(uris: List<Uri>) {
        val current = active ?: return
        if (current.info.viewOnly || !current.info.supportsClipboard) {
            return
        }
        if (!current.info.supportsFileTransfer) {
            _transferMessages.tryEmit("File transfer is not supported by this session.")
            return
        }
        val unique = uris.distinct()
        if (unique.isEmpty()) {
            return
        }
        val channel = sendQueueChannel ?: return
        channel.trySend(SendQueueItem.ClipboardBatch(UUID.randomUUID(), unique))
    }

    /** Sends a stream preset to the host and remembers it as the default for future sessions. */
    fun applyStreamDefaults(defaults: StreamDefaults) {
        val normalized = defaults.normalized()
        val session = active?.session
        viewModelScope.launch(Dispatchers.IO) {
            try {
                store.setStreamDefaults(normalized)
            } catch (_: Exception) {
                // Keep the live session usable even if persistence fails.
            }
            if (session != null) {
                try {
                    session.setStream(
                        quality = normalized.quality,
                        maxFps = normalized.maxFps,
                        scale = normalized.scale,
                    )
                } catch (_: Exception) {
                    // The state watcher reports a closed connection if sending failed.
                }
            }
        }
    }

    /** Switches the host to another display from the negotiated session info. */
    fun selectDisplay(index: Int) {
        val session = active?.session ?: return
        if (session.displays.value.none { it.index == index }) {
            return
        }
        _selectedDisplay.value = index
        viewModelScope.launch {
            try {
                session.selectDisplay(index)
            } catch (_: Exception) {
                // Ignore transient send failures; the connection state is the source of truth.
            }
        }
    }

    /** Queues files picked through the Storage Access Framework to be sent one at a time. */
    fun queueFileSend(uris: List<Uri>) {
        val current = active ?: return
        if (!current.info.supportsFileTransfer) {
            _transferMessages.tryEmit(
                if (current.info.viewOnly) {
                    "File transfer is disabled in view-only sessions."
                } else {
                    "File transfer is not supported by this session."
                },
            )
            return
        }
        val channel = sendQueueChannel ?: return
        if (uris.isEmpty()) {
            return
        }
        lastFailedSendItem = null
        _failedSend.value = null
        uris.forEach { uri -> channel.trySend(SendQueueItem.Single(ContentUriFileSource(appContext, uri))) }
    }

    /** Cancels the active outgoing file send; queued files continue afterwards. */
    fun cancelSendTransfer() {
        transferEngine?.cancelSend()
    }

    /** Pauses or resumes the active outgoing file send. */
    fun toggleSendPause() {
        transferEngine?.toggleSendPause()
    }

    /** Retries the last failed/canceled outgoing file send (resuming a staged partial when available). */
    fun retryFailedSend() {
        val item = lastFailedSendItem ?: return
        val channel = sendQueueChannel ?: return
        lastFailedSendItem = null
        _failedSend.value = null
        channel.trySend(item)
    }

    fun dismissFailedSend() {
        lastFailedSendItem = null
        _failedSend.value = null
    }

    /** Cancels the active incoming file transfer and deletes its partial download. */
    fun cancelReceiveTransfer() {
        transferEngine?.cancelReceive()
    }

    fun acceptTransferOffer(transferId: UUID, autoAcceptForSession: Boolean = false) {
        transferEngine?.acceptOffer(transferId, autoAcceptForSession)
    }

    fun declineTransferOffer(transferId: UUID) {
        transferEngine?.declineOffer(transferId)
    }

    /**
     * Sends an encrypted chat message. Chat stays available in view-only sessions because it
     * does not control the remote PC; invalid/blank messages set [chatError] instead.
     */
    fun sendChat(raw: String) {
        val current = active
        if (current == null) {
            _chatError.value = "The session is not connected."
            return
        }
        val normalized = ChatRules.normalize(raw)
        if (!normalized.isValid) {
            _chatError.value = normalized.error ?: "Enter a message to send."
            return
        }
        _chatError.value = null
        val session = current.session
        viewModelScope.launch(Dispatchers.IO) {
            val result = session.sendChat(normalized.message)
            if (result.success) {
                val id = chatLineIds.incrementAndGet()
                _chat.update { state ->
                    ChatTranscriptRules.appendOutgoing(
                        state = state,
                        text = normalized.message,
                        timestampMs = System.currentTimeMillis(),
                        newId = id,
                    )
                }
            } else {
                _chatError.value = result.errorMessage ?: "Message not sent."
            }
        }
    }

    /** Marks the chat panel visible; incoming messages are read immediately while it is open. */
    fun setChatOpen(open: Boolean) {
        chatOpen = open
        if (open) {
            _chat.update { ChatTranscriptRules.markRead(it) }
        }
    }

    fun clearChatError() {
        if (_chatError.value != null) {
            _chatError.value = null
        }
    }

    private fun handleIncomingChat(message: ChatMessage) {
        val id = chatLineIds.incrementAndGet()
        val markRead = chatOpen
        _chat.update { state ->
            ChatTranscriptRules.appendIncoming(
                state = state,
                text = message.text,
                timestampMs = message.receivedAtMs,
                newId = id,
                markRead = markRead,
            )
        }
        if (!markRead) {
            val hostName = active?.info?.hostName ?: "the PC"
            _transferMessages.tryEmit("New chat message from $hostName")
        }
    }

    private fun startTransferEngine(session: ControllerSession) {
        stopTransferEngine()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        transferScope = scope
        val engine = FileTransferEngine.forSession(
            session = session,
            createReceiveTarget = { name, resumeKey, expectedSize ->
                AndroidReceiveTargets.create(appContext, name, resumeKey, expectedSize)
            },
            inspectResumeOffset = { resumeKey, expectedSize ->
                AndroidReceiveTargets.inspectResumeOffset(appContext, resumeKey, expectedSize)
            },
            scope = scope,
        )
        transferEngine = engine

        val channel = Channel<SendQueueItem>(Channel.UNLIMITED)
        sendQueueChannel = channel
        sendQueueJob = scope.launch {
            for (item in channel) {
                if (transferEngine !== engine) {
                    break
                }
                when (item) {
                    is SendQueueItem.Single -> {
                        val source = item.source
                        val size = try {
                            source.fileSize
                        } catch (_: Exception) {
                            0L
                        }
                        if (size >= PREPARING_NOTICE_THRESHOLD_BYTES) {
                            _transferMessages.tryEmit("Preparing ${source.fileName}\u2026")
                        }
                        val outcome = engine.send(source)
                        if (outcome.success) {
                            if (lastFailedSendItem === item) {
                                lastFailedSendItem = null
                            }
                            _failedSend.value = null
                        } else {
                            val message = outcome.errorMessage?.takeIf { it.isNotBlank() }
                                ?: if (outcome.canceled) "Transfer canceled." else "The file was not sent."
                            lastFailedSendItem = item
                            _failedSend.value = FailedFileSendUi(source.fileName, message)
                            if (!outcome.canceled) {
                                _transferMessages.tryEmit(message)
                            }
                        }
                    }

                    is SendQueueItem.ClipboardBatch -> {
                        for ((index, uri) in item.uris.withIndex()) {
                            if (transferEngine !== engine) {
                                break
                            }
                            val outcome = engine.send(
                                source = ContentUriFileSource(appContext, uri),
                                clipboardGroup = item.group,
                                clipboardLast = index == item.uris.lastIndex,
                            )
                            if (!outcome.success) {
                                if (!outcome.canceled) {
                                    val detail = outcome.errorMessage?.takeIf { it.isNotBlank() }
                                        ?: "The connection was lost."
                                    _transferMessages.tryEmit("Clipboard files not synced: $detail")
                                }
                                break
                            }
                        }
                    }
                }
            }
        }

        TransferCancelBus.cancelSend = { engine.cancelSend() }
        TransferCancelBus.cancelReceive = { engine.cancelReceive() }

        transferCollectorJob = viewModelScope.launch {
            launch {
                engine.activeTransfers.collect { activeTransfersNow ->
                    _activeTransfers.value = activeTransfersNow
                    TransferNotifications.update(appContext, activeTransfersNow)
                }
            }
            launch {
                engine.pendingOffer.collect { offer -> _pendingOffer.value = offer }
            }
            launch {
                engine.events.collect { event -> handleTransferEvent(event) }
            }
        }
    }

    private fun stopTransferEngine() {
        TransferCancelBus.cancelSend = null
        TransferCancelBus.cancelReceive = null
        transferCollectorJob?.cancel()
        transferCollectorJob = null
        sendQueueChannel?.close()
        sendQueueChannel = null
        sendQueueJob?.cancel()
        sendQueueJob = null
        val engine = transferEngine
        transferEngine = null
        try {
            engine?.close()
        } catch (_: Exception) {
            // Best effort cleanup when the session is already gone.
        }
        transferScope?.cancel()
        transferScope = null
        _activeTransfers.value = emptyList()
        _pendingOffer.value = null
        _failedSend.value = null
        lastFailedSendItem = null
        TransferNotifications.update(appContext, emptyList())
    }

    private fun handleTransferEvent(event: FileTransferEvent) {
        when (event) {
            is FileTransferEvent.Completed -> {
                val size = SessionFormat.bytes(event.fileSize)
                val resumed = if (event.resumed) " (resumed)" else ""
                if (event.direction == FileTransferDirection.Send) {
                    _transferMessages.tryEmit("Sent ${event.fileName} ($size)$resumed")
                } else {
                    _transferMessages.tryEmit(
                        "Received ${event.fileName} ($size)$resumed to Downloads/${AndroidReceiveTargets.FOLDER_NAME}",
                    )
                }
            }

            is FileTransferEvent.Failed -> {
                if (event.direction == FileTransferDirection.Receive) {
                    _transferMessages.tryEmit(event.message)
                }
            }

            is FileTransferEvent.Canceled -> {
                _transferMessages.tryEmit(
                    if (event.direction == FileTransferDirection.Send) {
                        "Transfer canceled."
                    } else {
                        "Receive canceled."
                    },
                )
            }

            is FileTransferEvent.ClipboardFilesReceived -> {
                val locations = event.locations
                _remoteClipboard.value = null
                _remoteClipboardImage.value = null
                _remoteClipboardFiles.value = locations
                _clipboardFilesEvents.tryEmit(locations)
            }

            else -> Unit
        }
    }

    private fun clearMedia() {
        _frame.value = null
        _stats.value = ViewerStatsSnapshot()
        _latencyMs.value = null
        _selectedDisplay.value = 0
        _remoteClipboard.value = null
        _remoteClipboardImage.value = null
        _remoteClipboardFiles.value = null
        _failedSend.value = null
        lastFailedSendItem = null
        chatOpen = false
        _chat.value = ChatTranscriptState()
        _chatError.value = null
    }

    private suspend fun runConnect(
        request: ConnectRequest,
        reconnectClosed: SessionUiState.Closed? = null,
    ) {
        val label = request.displayLabel
        clearMedia()
        stopTransferEngine()
        _uiState.value = SessionUiState.Connecting(ConnectPhase.OpeningTransport, request.route, label)
        AppLog.info(
            "Session",
            "Connecting via ${request.route.label} (auth=${request.authMode}, viewOnly=${request.viewOnly}).",
        )

        val initialSettings = try {
            store.settings.first()
        } catch (_: Exception) {
            null
        }
        val controllerName = initialSettings?.controllerName ?: AppSettings.DEFAULT_CONTROLLER_NAME
        val initialStream = (initialSettings?.stream ?: StreamDefaults()).normalized()

        val transport: Transport = try {
            openTransport(request, controllerName, initialSettings?.proxyUrl.orEmpty())
        } catch (e: CancellationException) {
            _uiState.update { if (it is SessionUiState.Connecting) SessionUiState.Idle else it }
            throw e
        } catch (e: Exception) {
            val failure = ConnectErrors.fromThrowable(e, request.targetText)
            AppLog.warn("Session", "Connection failed while opening transport: ${failure.code}.")
            if (reconnectClosed != null) {
                restoreReconnectFailure(reconnectClosed, failure.code, failure.message)
            } else {
                _uiState.value = SessionUiState.Failed(failure.code, failure.message)
            }
            return
        }

        _uiState.value = SessionUiState.Connecting(ConnectPhase.Authenticating, request.route, label)
        val result = try {
            ControllerSession.connect(
                transport = transport,
                secret = request.secret,
                authMode = request.authMode,
                controllerName = controllerName,
                viewOnly = request.viewOnly,
                platform = "android",
                appVersion = BuildConfig.VERSION_NAME,
                fallbackHostName = request.fallbackHostName,
                scope = null,
                onStage = { stage ->
                    val phase = when (stage) {
                        ControllerConnectStage.Authenticating -> ConnectPhase.Authenticating
                        ControllerConnectStage.WaitingForApproval -> ConnectPhase.WaitingForApproval
                        ControllerConnectStage.NegotiatingSession -> ConnectPhase.NegotiatingSession
                    }
                    _uiState.update { current ->
                        if (current is SessionUiState.Connecting) current.copy(phase = phase) else current
                    }
                },
            )
        } catch (e: CancellationException) {
            try {
                transport.close()
            } catch (_: Exception) {
                // ignored
            }
            _uiState.update { if (it is SessionUiState.Connecting) SessionUiState.Idle else it }
            throw e
        } catch (e: Exception) {
            try {
                transport.close()
            } catch (_: Exception) {
                // ignored
            }
            val failure = ConnectErrors.fromThrowable(e, request.targetText)
            AppLog.warn("Session", "Connection failed during handshake: ${failure.code}.")
            if (reconnectClosed != null) {
                restoreReconnectFailure(reconnectClosed, failure.code, failure.message)
            } else {
                _uiState.value = SessionUiState.Failed(failure.code, failure.message)
            }
            return
        }

        val session = result.session
        if (!result.success || session == null) {
            val code = result.errorCode
            val message = result.errorMessage?.takeIf { it.isNotBlank() }
                ?: ConnectErrors.toUserMessage(code)
            AppLog.warn("Session", "Connection rejected: ${code ?: "unknown"}.")
            if (reconnectClosed != null) {
                restoreReconnectFailure(reconnectClosed, code, message)
            } else {
                _uiState.value = SessionUiState.Failed(code, message)
            }
            return
        }

        try {
            session.setStream(
                quality = initialStream.quality,
                maxFps = initialStream.maxFps,
                scale = initialStream.scale,
            )
        } catch (_: Exception) {
            // If the transport dropped, the state watcher will report the closed session.
        }

        val info = session.info
        val transportKind = session.transportKind
        val isP2P = transportKind == TransportKind.DirectUdp
        val connectedLabel = if (isP2P) "Direct P2P \u2022 ${request.targetText}" else label
        val startedAt = System.currentTimeMillis()
        active = ActiveConnection(session, request, info, startedAt, connectedLabel, transportKind)
        ControllerSessionHolder.current = HeldControllerSession(
            session = session,
            request = request,
            info = info,
            startedAt = startedAt,
            targetLabel = connectedLabel,
            transportKind = transportKind,
        )
        if (isP2P) {
            attachFailoverListener(session)
        }
        streamStats = StreamStats()
        framesReceived = 0L
        bytesReceived = 0L
        clearMedia()
        _activeSession.value = session
        _reconnectNeedsSecret.value = false
        _reconnectUsesPassword.value = false
        _reconnectError.value = null
        audioController.onConnected(info.supportsAudio)
        microphoneController.onConnected(info.supportsMicrophone)
        _uiState.value = SessionUiState.Connected(
            info = info,
            route = request.route,
            targetLabel = connectedLabel,
            startedAt = startedAt,
            transportKind = transportKind,
        )
        AppLog.info(
            "Session",
            "Connected via ${if (isP2P) "Direct P2P" else request.route.label} (auth=${request.authMode}, viewOnly=${info.viewOnly}).",
        )
        recordingManager.onConnected(info.hostName)
        startInputSender(session)
        startTransferEngine(session)
        if (request.saveDevice) {
            saveConnectedDevice(request, info, startedAt)
        }
        startWatch(session)
    }

    private fun restoreReconnectFailure(
        closed: SessionUiState.Closed,
        code: String?,
        message: String,
    ) {
        _uiState.value = closed
        val isAuthFailure = code == HandshakeErrors.AUTH_FAILED ||
            message.contains("incorrect", ignoreCase = true) ||
            message.contains("Authentication failed", ignoreCase = true)
        _reconnectNeedsSecret.value = isAuthFailure
        val isPassword = lastRequest?.authMode == ControlTypes.AUTH_PASSWORD
        _reconnectUsesPassword.value = isAuthFailure && isPassword
        val friendly = when {
            isAuthFailure && isPassword ->
                "Reconnect failed: authentication failed. Enter the current unattended password."
            isAuthFailure ->
                "Reconnect failed: authentication failed. Enter the current one-time code."
            else -> "Reconnect failed: $message"
        }
        _reconnectError.value = friendly
    }

    private fun startInputSender(session: ControllerSession) {
        stopInputSender()
        val channel = Channel<ControlMessage>(Channel.UNLIMITED)
        inputChannel = channel
        inputJob = viewModelScope.launch(Dispatchers.Default) {
            for (message in channel) {
                try {
                    session.sendControl(message)
                } catch (_: Exception) {
                    break
                }
            }
        }
    }

    private fun stopInputSender() {
        inputChannel?.close()
        inputChannel = null
        inputJob?.cancel()
        inputJob = null
    }

    private suspend fun openTransport(request: ConnectRequest, controllerName: String, proxyUrl: String): Transport =
        when (request.route) {
            ConnectionRoute.Relay -> RelaySession.open(
                relayUrl = request.relayUrl,
                targetId = request.deviceId.trim(),
                controllerName = controllerName,
                proxyUrl = proxyUrl,
            )

            ConnectionRoute.Direct, ConnectionRoute.Lan -> {
                val address = request.directAddress
                    ?: throw IllegalArgumentException("Enter a valid host address.")
                openDirectTransport(address)
            }
        }

    /**
     * Opens a direct TCP connection and retries automatically if Android's default network
     * changes while the attempt is in flight (for example, the user joins the target Wi-Fi
     * after tapping Connect on another network). A socket stuck on the old network is closed
     * via cancellation and the new network gets a fresh attempt.
     */
    private suspend fun openDirectTransport(address: DirectAddress): Transport {
        var retriesLeft = MAX_DIRECT_CONNECT_NETWORK_RETRIES
        while (true) {
            val connectivity = appContext.getSystemService(ConnectivityManager::class.java)
            if (connectivity == null) {
                return TcpTransport.connect(address.host, address.port)
            }
            val initialNetwork = runCatching { connectivity.activeNetwork }.getOrNull()
            val networkChanged = java.util.concurrent.atomic.AtomicBoolean(false)
            var attempt: kotlinx.coroutines.Deferred<TcpTransport>? = null
            var registered = false
            var retry = false
            val callback = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    if (initialNetwork == null || network != initialNetwork) {
                        networkChanged.set(true)
                        attempt?.cancel()
                    }
                }
            }
            val transport: TcpTransport? = supervisorScope {
                try {
                    registered = runCatching {
                        connectivity.registerDefaultNetworkCallback(callback)
                    }.isSuccess
                    val connecting = async(Dispatchers.IO) {
                        TcpTransport.connect(address.host, address.port)
                    }
                    attempt = connecting
                    try {
                        connecting.await()
                    } catch (e: CancellationException) {
                        if (networkChanged.get() && retriesLeft > 0 && currentCoroutineContext().isActive) {
                            retry = true
                            null
                        } else {
                            throw e
                        }
                    } catch (e: Exception) {
                        if (networkChanged.get() && retriesLeft > 0) {
                            retry = true
                            null
                        } else {
                            throw e
                        }
                    }
                } finally {
                    attempt = null
                    if (registered) {
                        runCatching { connectivity.unregisterNetworkCallback(callback) }
                    }
                }
            }
            if (!retry && transport != null) {
                return transport
            }
            if (!retry) {
                throw IllegalStateException("Direct connection ended unexpectedly.")
            }
            retriesLeft--
        }
    }

    private suspend fun saveConnectedDevice(
        request: ConnectRequest,
        info: ControllerSessionInfo,
        connectedAt: Long,
    ) {
        val relay = request.route == ConnectionRoute.Relay
        val deviceId = if (relay) request.deviceId.trim() else ""
        val relayUrl = if (relay) request.relayUrl.trim() else ""
        val addressLabel = if (relay) "" else request.directAddress?.label.orEmpty()
        val fallbackId = ConnectRules.savedDeviceId(
            route = request.route,
            address = request.directAddress,
            deviceId = deviceId,
            relayUrl = relayUrl,
        )
        try {
            store.update { current ->
                val existing = current.savedDevices.firstOrNull { saved ->
                    if (relay) {
                        saved.route == ConnectionRoute.Relay &&
                            saved.deviceId.equals(deviceId, ignoreCase = true)
                    } else {
                        (saved.route == ConnectionRoute.Direct || saved.route == ConnectionRoute.Lan) &&
                            saved.address.equals(addressLabel, ignoreCase = true)
                    }
                }
                val id = existing?.id ?: fallbackId
                val hostName = info.hostName.trim().take(SavedDevice.MAX_NAME_LENGTH)
                val device = SavedDevice(
                    id = id,
                    name = existing?.name?.takeIf { it.isNotBlank() } ?: hostName,
                    route = request.route,
                    address = addressLabel,
                    deviceId = deviceId,
                    relayUrl = when {
                        !relay -> ""
                        relayUrl.isNotEmpty() -> relayUrl
                        else -> existing?.relayUrl.orEmpty()
                    },
                    lastConnectedAt = connectedAt,
                    favorite = existing?.favorite ?: false,
                    group = existing?.group.orEmpty(),
                ).normalized()
                current.copy(
                    savedDevices = normalizeSavedDevices(
                        listOf(device) + current.savedDevices.filterNot { it.id == id },
                    ),
                )
            }
        } catch (_: Exception) {
            // Saving a device is a convenience; never fail the session over storage.
        }
    }

    private fun startWatch(session: ControllerSession) {
        watchJob?.cancel()
        watchJob = viewModelScope.launch(Dispatchers.Default) {
            val stats = streamStats
            val pendingFrames = Channel<VideoFramePacket>(Channel.CONFLATED)

            val frameCollector = launch {
                session.videoFrames.collect { frame ->
                    recordingManager.recordFrame(frame)
                    framesReceived += 1L
                    bytesReceived += frame.data.size.toLong()
                    _stats.value = stats.onFrame(
                        receivedAtMs = nowMs(),
                        width = frame.width,
                        height = frame.height,
                        byteCount = frame.data.size,
                    )
                    pendingFrames.trySend(frame)
                }
            }
            val latencyCollector = launch {
                session.latencyMs.collect { _latencyMs.value = it }
            }
            val clipboardCollector = launch {
                session.clipboard.collect { text ->
                    _remoteClipboard.value = text
                    _remoteClipboardImage.value = null
                    _remoteClipboardFiles.value = null
                    _clipboardEvents.tryEmit(text)
                }
            }
            val clipboardImageCollector = launch {
                session.clipboardImages.collect { png ->
                    _remoteClipboardImage.value = png
                    _remoteClipboard.value = null
                    _remoteClipboardFiles.value = null
                    _clipboardImageEvents.tryEmit(png)
                }
            }
            val chatCollector = launch {
                session.chatMessages.collect { message -> handleIncomingChat(message) }
            }
            val audioCollector = launch {
                session.audioChunks.collect { pcm -> audioController.onAudio(pcm) }
            }
            val microphoneCollector = launch {
                session.microphoneChunks.collect { pcm -> microphoneController.onAudio(pcm) }
            }
            val displaysCollector = launch {
                session.displays.collect { displays -> applyDisplaysUpdate(session, displays) }
            }
            val decoder = launch {
                for (frame in pendingFrames) {
                    val image = decodeFrame(frame) ?: continue
                    _frame.value = DecodedFrame(
                        image = image,
                        width = frame.width,
                        height = frame.height,
                        frameId = frame.frameId,
                        receivedAtMs = nowMs(),
                    )
                }
            }
            val statsTicker = launch {
                while (isActive) {
                    delay(STATS_TICK_MS)
                    _stats.value = stats.snapshot(nowMs())
                    recordingManager.refreshIndicator()
                }
            }

            try {
                val closed = session.state.first {
                    it is ControllerConnectionState.Closed
                } as ControllerConnectionState.Closed
                handleClosed(session, closed.reason)
            } finally {
                pendingFrames.close()
                frameCollector.cancel()
                latencyCollector.cancel()
                clipboardCollector.cancel()
                clipboardImageCollector.cancel()
                chatCollector.cancel()
                audioCollector.cancel()
                microphoneCollector.cancel()
                displaysCollector.cancel()
                decoder.cancel()
                statsTicker.cancel()
            }
        }
    }

    private fun applyDisplaysUpdate(session: ControllerSession, displays: List<DisplayInfo>) {
        val current = active ?: return
        if (current.session !== session || current.info.displays == displays) {
            return
        }
        val updatedInfo = current.info.copy(displays = displays)
        active = current.copy(info = updatedInfo)
        _uiState.update { state ->
            when (state) {
                is SessionUiState.Connected -> state.copy(info = state.info.copy(displays = displays))
                is SessionUiState.Closed -> state.copy(info = state.info.copy(displays = displays))
                else -> state
            }
        }
        if (displays.none { it.index == _selectedDisplay.value }) {
            _selectedDisplay.value = displays.firstOrNull()?.index ?: 0
        }
    }

    private fun decodeFrame(frame: VideoFramePacket): ImageBitmap? {
        if (frame.format != VideoFramePacket.FORMAT_JPEG || frame.data.isEmpty()) {
            return null
        }
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(frame.data, 0, frame.data.size, bounds)
            val actualWidth = bounds.outWidth
            val actualHeight = bounds.outHeight
            if (actualWidth <= 0 || actualHeight <= 0 ||
                actualWidth > MAX_RAW_JPEG_DIMENSION || actualHeight > MAX_RAW_JPEG_DIMENSION
            ) {
                return null
            }
            val options = BitmapFactory.Options().apply {
                inPreferredConfig = Bitmap.Config.ARGB_8888
                var sample = 1
                val longest = maxOf(actualWidth, actualHeight)
                if (longest > MAX_DECODE_DIMENSION) {
                    while (longest / sample > MAX_DECODE_DIMENSION) {
                        sample *= 2
                    }
                }
                inSampleSize = sample
            }
            val bitmap = BitmapFactory.decodeByteArray(frame.data, 0, frame.data.size, options)
                ?: return null
            bitmap.asImageBitmap()
        } catch (_: Exception) {
            null
        } catch (_: OutOfMemoryError) {
            null
        }
    }

    /** Snapshot of connection/stream health for the viewer's copyable diagnostics report. */
    fun buildDiagnostics(): SessionDiagnostics {
        val current = active
        val state = _uiState.value
        val snapshot = _stats.value
        val hostName = current?.info?.hostName
            ?: (state as? SessionUiState.Closed)?.info?.hostName
            ?: "unknown"
        val route = current?.request?.route ?: (state as? SessionUiState.Closed)?.route
        val transportKind = current?.transportKind ?: (state as? SessionUiState.Closed)?.transportKind
        val transport = when {
            transportKind == TransportKind.DirectUdp -> "Direct P2P connection"
            route == ConnectionRoute.Relay -> "Relay connection"
            route == ConnectionRoute.Direct || route == ConnectionRoute.Lan -> "Direct connection"
            else -> "unknown"
        }
        val authentication = when (current?.request?.authMode) {
            ControlTypes.AUTH_PASSWORD -> "Unattended password"
            ControlTypes.AUTH_CODE -> "One-time code"
            else -> "unknown"
        }
        val now = System.currentTimeMillis()
        val durationMs = current?.let { (now - it.startedAt).coerceAtLeast(0L) } ?: 0L
        return SessionDiagnostics(
            appVersion = BuildConfig.VERSION_NAME,
            hostName = hostName,
            transport = transport,
            authentication = authentication,
            connected = current != null && state is SessionUiState.Connected,
            roundTripMs = _latencyMs.value?.toInt() ?: 0,
            frameWidth = snapshot.width,
            frameHeight = snapshot.height,
            fps = snapshot.fps.roundToInt(),
            framesReceived = framesReceived,
            bytesReceived = bytesReceived,
            durationMs = durationMs,
            generatedAtMs = now,
        )
    }

    private fun nowMs(): Long = System.nanoTime() / 1_000_000L

    private suspend fun handleClosed(session: ControllerSession, reason: String) {
        val current = active ?: return
        if (current.session !== session) {
            return
        }
        val held = ControllerSessionHolder.current
        if (held?.session === session) {
            ControllerSessionHolder.current = null
        }
        active = null
        _activeSession.value = null
        recordingManager.endSession()
        audioController.onSessionClosed()
        microphoneController.onSessionClosed()
        stopControllerMicrophone()
        stopTransferEngine()
        stopInputSender()
        _reconnectNeedsSecret.value = false
        _reconnectUsesPassword.value = false
        _reconnectError.value = null
        val endedAt = System.currentTimeMillis()
        val outcome = SessionOutcomes.fromCloseReason(reason)
        AppLog.info(
            "Session",
            "Session ended: ${outcome.name.lowercase()} (reason=${reason.take(40)}, durationMs=${(endedAt - current.startedAt).coerceAtLeast(0L)}).",
        )
        val record = SessionRecord(
            id = UUID.randomUUID().toString(),
            hostName = current.info.hostName,
            route = current.request.route,
            startedAt = current.startedAt,
            endedAt = endedAt,
            outcome = outcome,
            errorCode = reason.takeIf {
                it.isNotBlank() && it != ControllerCloseReasons.DISCONNECTED
            },
            framesReceived = framesReceived,
            bytesReceived = bytesReceived,
            viewOnly = current.info.viewOnly,
            target = current.request.targetText,
            relayUrl = if (current.request.route == ConnectionRoute.Relay) {
                current.request.relayUrl.trim()
            } else {
                ""
            },
            p2p = current.transportKind == TransportKind.DirectUdp,
        )
        try {
            store.addSessionRecord(record)
        } catch (_: Exception) {
            // History is best effort.
        }
        if (reason == ControllerCloseReasons.DISCONNECTED) {
            _uiState.value = SessionUiState.Idle
            lastRequest = null
            clearMedia()
        } else {
            _uiState.value = SessionUiState.Closed(
                info = current.info,
                route = current.request.route,
                targetLabel = current.targetLabel,
                reason = reason,
                transportKind = current.transportKind,
            )
        }
        session.close()
    }

    override fun onCleared() {
        connectJob?.cancel()
        watchJob?.cancel()
        recordingManager.dispose()
        audioController.dispose()
        microphoneController.dispose()
        stopControllerMicrophone()
        stopTransferEngine()
        stopInputSender()
        // Do not close a live controller session when only the Activity/ViewModel is destroyed:
        // the process-wide holder lets a recreated Activity reattach to the same connection.
        // Session completion/disconnect always clears the holder in handleClosed.
        active = null
        _activeSession.value = null
        lastRequest = null
        clearMedia()
        super.onCleared()
    }

    private fun attachFailoverListener(session: ControllerSession) {
        session.setOnTransportFailedOver {
            viewModelScope.launch {
                val current = active
                if (current == null || current.session !== session) {
                    return@launch
                }
                val fallbackLabel = current.request.displayLabel
                active = current.copy(
                    transportKind = TransportKind.Relay,
                    targetLabel = fallbackLabel,
                )
                val held = ControllerSessionHolder.current
                if (held?.session === session) {
                    ControllerSessionHolder.current = held.copy(
                        transportKind = TransportKind.Relay,
                        targetLabel = fallbackLabel,
                    )
                }
                val state = _uiState.value
                if (state is SessionUiState.Connected) {
                    _uiState.value = state.copy(
                        transportKind = TransportKind.Relay,
                        targetLabel = fallbackLabel,
                    )
                }
                AppLog.info("Session", "Direct P2P path failed; continuing over relay.")
            }
        }
    }

    private fun reattachHeldSession() {
        val held = ControllerSessionHolder.current ?: return
        val session = held.session
        if (session.isClosed) {
            if (ControllerSessionHolder.current?.session === session) {
                ControllerSessionHolder.current = null
            }
            val closed = session.state.value as? ControllerConnectionState.Closed
            lastRequest = held.request
            _uiState.value = SessionUiState.Closed(
                info = held.info,
                route = held.request.route,
                targetLabel = held.targetLabel,
                reason = closed?.reason ?: ControllerCloseReasons.CONNECTION_LOST,
                transportKind = held.transportKind,
            )
            return
        }
        val reattachedKind = session.transportKind
        val reattachedLabel = if (held.transportKind == TransportKind.DirectUdp &&
            reattachedKind == TransportKind.Relay
        ) {
            held.request.displayLabel
        } else {
            held.targetLabel
        }
        active = ActiveConnection(
            session = session,
            request = held.request,
            info = held.info,
            startedAt = held.startedAt,
            targetLabel = reattachedLabel,
            transportKind = reattachedKind,
        )
        if (ControllerSessionHolder.current?.session === session) {
            ControllerSessionHolder.current = held.copy(
                targetLabel = reattachedLabel,
                transportKind = reattachedKind,
            )
        }
        lastRequest = held.request
        _activeSession.value = session
        clearMedia()
        _uiState.value = SessionUiState.Connected(
            info = held.info,
            route = held.request.route,
            targetLabel = reattachedLabel,
            startedAt = held.startedAt,
            transportKind = reattachedKind,
        )
        audioController.onConnected(held.info.supportsAudio)
        microphoneController.onConnected(held.info.supportsMicrophone)
        recordingManager.onConnected(held.info.hostName)
        if (reattachedKind == TransportKind.DirectUdp) {
            attachFailoverListener(session)
        }
        startInputSender(session)
        startTransferEngine(session)
        startWatch(session)
    }

    init {
        reattachHeldSession()
    }

    private data class ActiveConnection(
        val session: ControllerSession,
        val request: ConnectRequest,
        val info: ControllerSessionInfo,
        val startedAt: Long,
        val targetLabel: String,
        val transportKind: TransportKind,
    )

    private sealed interface SendQueueItem {
        data class Single(val source: FileTransferSource) : SendQueueItem
        data class ClipboardBatch(val group: UUID, val uris: List<Uri>) : SendQueueItem
    }

    companion object {
        private const val MAX_DIRECT_CONNECT_NETWORK_RETRIES = 2

        private const val STATS_TICK_MS = 500L
        private const val MAX_DECODE_DIMENSION = 2560
        private const val MAX_RAW_JPEG_DIMENSION = 16_384
        private const val MAX_CLIPBOARD_CHARS = 1024 * 1024
        private const val PREPARING_NOTICE_THRESHOLD_BYTES = 8L * 1024 * 1024

        fun factory(store: SettingsStore, appContext: Context): ViewModelProvider.Factory = viewModelFactory {
            initializer { SessionViewModel(store, appContext) }
        }
    }
}
