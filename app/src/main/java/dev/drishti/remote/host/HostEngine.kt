package dev.drishti.remote.host

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.Build
import androidx.annotation.RequiresApi
import dev.drishti.core.crypto.OneTimeCode
import dev.drishti.core.protocol.ChatRules
import dev.drishti.core.protocol.DisplayInfo
import dev.drishti.core.protocol.VideoFramePacket
import dev.drishti.core.session.HostConsentRequest
import dev.drishti.core.session.HostHandshake
import dev.drishti.core.session.HostSession
import dev.drishti.core.session.HostHandshakeResult
import dev.drishti.core.session.HostStreamConfig
import dev.drishti.core.transfer.FileTransferOutcome
import dev.drishti.core.transport.LanDiscoveryAnnouncer
import dev.drishti.core.transport.HostTcpServer
import dev.drishti.core.transport.FailoverAwareTransport
import dev.drishti.core.transport.ProxyRules
import dev.drishti.core.transport.RelayException
import dev.drishti.core.transport.RelayHostConnection
import dev.drishti.core.transport.TcpTransport
import dev.drishti.core.transport.Transport
import dev.drishti.core.transport.upgradeHostRelayToP2P
import dev.drishti.remote.BuildConfig
import dev.drishti.remote.audio.AndroidAudioPlayback
import dev.drishti.remote.audio.NoOpAudioFocusManager
import dev.drishti.remote.audio.SessionAudioController
import dev.drishti.remote.data.ConnectionRoute
import dev.drishti.remote.data.HostRules
import dev.drishti.remote.data.SessionDirection
import dev.drishti.remote.data.SessionOutcomes
import dev.drishti.remote.data.SessionRecord
import dev.drishti.remote.data.SettingsStore
import dev.drishti.remote.logging.AppLog
import dev.drishti.remote.recording.AppRecordings
import dev.drishti.remote.recording.SessionRecordingManager
import dev.drishti.remote.transfer.ContentUriFileSource
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Android host engine: owns the MediaProjection screen capture, direct TCP server, LAN
 * discovery announcer, optional relay host connection, rotating one-time code, consent prompts
 * and active [HostSession]s. Runs inside [AndroidHostService]'s foreground lifetime.
 */
class HostEngine(
    private val context: Context,
    private val config: HostLaunchConfig,
    private val onHostStopped: () -> Unit,
) {
    data class HostLaunchConfig(
        val deviceId: String,
        val hostName: String,
        val directPort: Int,
        val relayUrl: String,
        val resultCode: Int,
        val resultData: Intent,
        val unattendedSalt: String = "",
        val unattendedVerifier: String = "",
        val shareAudio: Boolean = false,
        val shareMicrophone: Boolean = false,
        val acceptControllerMicrophone: Boolean = false,
        val enableP2P: Boolean = true,
        val captureMaxDimension: Int = HostRules.DEFAULT_CAPTURE_MAX_DIMENSION,
        val autoAcceptFiles: Boolean = false,
        val proxyUrl: String = "",
    )

    private data class ActiveSessionEntry(
        val session: HostSession,
        var transportLabel: String,
        val connectedAtMs: Long,
        val videoQueue: Channel<VideoFramePacket>,
        val audioQueue: Channel<ByteArray>,
        val micQueue: Channel<ByteArray>,
        val senderJob: Job,
    )

    private class AuthAttemptState(
        var failures: Int = 0,
        var lockedUntilMs: Long = 0L,
    )

    private val authRateLock = Any()
    private val authAttempts = HashMap<String, AuthAttemptState>()
    private var consecutiveCodeFailures = 0

    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val input = AndroidHostInput()
    private val clipboard = AndroidHostClipboard(appContext)
    private val fileReceiver = AndroidHostFileReceive(appContext)
    private val hostRecording = SessionRecordingManager(
        recordingsDirectory = AppRecordings.defaultDirectory(appContext),
        appVersion = BuildConfig.VERSION_NAME,
    )
    private val settingsStore = SettingsStore.from(appContext)
    private val unattendedVerifier = HostUnattended.parse(
        config.unattendedSalt,
        config.unattendedVerifier,
    )
    private val sessions = ConcurrentHashMap<String, ActiveSessionEntry>()

    private val effectiveHostName: String = HostRules.normalizeHostName(
        config.hostName,
        defaultHostName(),
    )
    private val effectivePort: Int = HostRules.normalizePort(config.directPort)

    @Volatile
    private var running = false

    @Volatile
    private var currentCode: String = ""

    private var capture: HostScreenCapture? = null
    private var audioCapture: HostAudioCapture? = null
    private var audioJob: Job? = null
    private var audioChannel: Channel<ByteArray>? = null
    private var micCapture: HostMicrophoneCapture? = null
    private var micJob: Job? = null
    private var micChannel: Channel<ByteArray>? = null
    private var tcpServer: HostTcpServer? = null
    private var announcer: LanDiscoveryAnnouncer? = null
    private var multicastLock: WifiManager.MulticastLock? = null
    private var relayJob: Job? = null
    private val relayLock = Any()
    private var codeRotateJob: Job? = null

    @Volatile
    private var relayConnection: RelayHostConnection? = null

    private val fileSendLock = Any()
    private val sessionFileUiLock = Any()
    private var fileSendJob: Job? = null
    private var activeFileSendSession: HostSession? = null
    private var lastFailedFileSend: PendingFileRetry? = null

    @Volatile
    private var lastFileSendNoticeSessionId: String? = null

    @Volatile
    private var suppressFailedFileSend: Boolean = false

    @Volatile
    private var activeFileReceiveSession: HostSession? = null

    private data class PendingFileRetry(
        val sessionId: String,
        val controllerName: String,
        val fileName: String,
        val uri: Uri,
    )

    val isRunning: Boolean
        get() = running

    /**
     * Starts sending a user-picked file (SAF [uri]) to the connected controller [sessionId].
     * Only one outgoing transfer runs at a time; progress/result is published on [HostRuntime].
     */
    fun sendFile(sessionId: String, uri: Uri) {
        if (!running) {
            return
        }
        val entry = sessions[sessionId]
        if (entry == null) {
            updateHostState { it.copy(fileSendNotice = "The controller session is no longer active.") }
            return
        }
        if (entry.session.viewOnly) {
            updateHostState { it.copy(fileSendNotice = "File transfer is disabled in view-only sessions.") }
            return
        }
        val busy = synchronized(fileSendLock) {
            fileSendJob != null
        }
        if (busy) {
            updateHostState { it.copy(fileSendNotice = "Another file transfer is already in progress.") }
            return
        }
        val source = ContentUriFileSource(appContext, uri)
        suppressFailedFileSend = false
        entry.session.clearPendingOutgoingCancel()
        activeFileSendSession = entry.session
        val job = scope.launch(start = CoroutineStart.LAZY) {
            val selfJob = currentCoroutineContext()[Job]
            try {
                val fallbackName = "file"
                val fileName = try {
                    source.fileName
                } catch (_: Exception) {
                    fallbackName
                }
                lastFailedFileSend = null
                updateHostState {
                    it.copy(
                        fileSendNotice = null,
                        failedFileSend = null,
                        activeFileSend = HostFileSendUi(
                            sessionId = sessionId,
                            controllerName = entry.session.controllerName,
                            fileName = fileName,
                            sentBytes = 0L,
                            totalBytes = 0L,
                            preparing = true,
                        ),
                    )
                }
                val outcome = try {
                    entry.session.sendFile(source) { progress ->
                        updateHostState { state ->
                            val current = state.activeFileSend
                            if (current == null || current.sessionId != sessionId) {
                                return@updateHostState state
                            }
                            state.copy(
                                activeFileSend = HostFileSendUi(
                                    sessionId = sessionId,
                                    controllerName = entry.session.controllerName,
                                    fileName = progress.fileName,
                                    sentBytes = progress.bytesTransferred,
                                    totalBytes = progress.totalBytes,
                                    preparing = progress.preparing,
                                    resumed = progress.resumed,
                                    paused = entry.session.isOutgoingFilePaused(),
                                ),
                            )
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    FileTransferOutcome.fail("Could not read the file.")
                }
                val canceled = outcome.canceled || outcome.errorMessage == HostSession.CANCELED_MESSAGE
                val notice = when {
                    outcome.success -> buildString {
                        append("File sent: ")
                        append(outcome.savedFileName ?: fileName)
                        if (outcome.resumed) append(" (resumed)")
                    }

                    canceled -> "File transfer canceled."

                    else -> "Could not send $fileName: " +
                        (outcome.errorMessage ?: "The connection was lost.")
                }
                val suppressed = suppressFailedFileSend
                suppressFailedFileSend = false
                synchronized(sessionFileUiLock) {
                    val sessionStillActive = sessions[sessionId] != null
                    if (!outcome.success && !suppressed && sessionStillActive) {
                        lastFailedFileSend = PendingFileRetry(
                            sessionId = sessionId,
                            controllerName = entry.session.controllerName,
                            fileName = fileName,
                            uri = uri,
                        )
                    } else if (lastFailedFileSend?.sessionId == sessionId) {
                        lastFailedFileSend = null
                    }
                    lastFileSendNoticeSessionId = if (sessionStillActive) sessionId else null
                    AppLog.info(
                        "Host",
                        "Outgoing file transfer ended (success=${outcome.success}, canceled=${outcome.canceled}, resumed=${outcome.resumed}).",
                    )
                    updateHostState { state ->
                        state.copy(
                            activeFileSend = null,
                            fileSendNotice = if (suppressed || !sessionStillActive) null else notice,
                            failedFileSend = if (outcome.success || suppressed || !sessionStillActive) {
                                null
                            } else {
                                HostFailedFileSendUi(
                                    sessionId = sessionId,
                                    controllerName = entry.session.controllerName,
                                    fileName = fileName,
                                    message = outcome.errorMessage?.takeIf { it.isNotBlank() }
                                        ?: if (canceled) "Transfer canceled." else "The file was not sent.",
                                )
                            },
                        )
                    }
                }
            } finally {
                synchronized(fileSendLock) {
                    if (fileSendJob === selfJob) {
                        fileSendJob = null
                        activeFileSendSession = null
                    }
                }
            }
        }
        synchronized(fileSendLock) {
            if (fileSendJob != null) {
                job.cancel()
                updateHostState { it.copy(fileSendNotice = "Another file transfer is already in progress.") }
                return
            }
            fileSendJob = job
        }
        job.start()
    }

    /**
     * Cancels the active outgoing file transfer, if any. The session is notified explicitly and
     * the send loop wakes from prepare/pause/accept/complete waits without relying on coroutine
     * cancellation cleanup so a later send can start immediately after the failure is dismissed.
     */
    fun cancelFileSend() {
        val session = synchronized(fileSendLock) { activeFileSendSession } ?: return
        val transferId = try {
            session.requestCancelOutgoingFile()
        } catch (_: Exception) {
            null
        }
        if (transferId != null) {
            scope.launch {
                try {
                    session.notifyOutgoingFileCancel(transferId)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // The session loop reports connection failures.
                }
            }
        }
    }

    /** Pauses or resumes the active outgoing host file transfer between chunks. */
    fun toggleFileSendPause() {
        val session = synchronized(fileSendLock) { activeFileSendSession } ?: return
        val active = HostRuntime.state.value.activeFileSend ?: return
        val pause = !session.isOutgoingFilePaused()
        val changed = if (pause) session.pauseOutgoingFile() else session.resumeOutgoingFile()
        if (!changed) {
            return
        }
        updateHostState { state ->
            val current = state.activeFileSend
            if (current == null || current.sessionId != active.sessionId) {
                state
            } else {
                state.copy(
                    activeFileSend = current.copy(
                        paused = session.isOutgoingFilePaused(),
                    ),
                )
            }
        }
    }

    /** Cancels an active incoming controller-to-host file transfer, if any. */
    fun cancelFileReceive() {
        val session = activeFileReceiveSession ?: return
        scope.launch {
            try {
                session.cancelIncomingFile()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // The session loop reports connection failures.
            }
        }
    }

    /** Disconnects a single active controller session without affecting other connected viewers. */
    fun disconnectSession(sessionId: String): Boolean {
        val entry = sessions[sessionId] ?: return false
        entry.videoQueue.close()
        entry.audioQueue.close()
        entry.micQueue.close()
        entry.senderJob.cancel()
        return try {
            entry.session.abort()
            true
        } catch (_: Exception) {
            false
        }
    }

    private fun notifyViewerCountChanged(excludeSessionId: String? = null, hadMultipleViewers: Boolean = false) {
        val count = sessions.size
        if (count == 0) return
        val notice = when {
            count >= 2 -> "$count viewers are now connected to this host."
            hadMultipleViewers && count == 1 -> "You are now the only viewer connected to this host."
            else -> return
        }
        sessions.forEach { (id, entry) ->
            if (id == excludeSessionId) return@forEach
            scope.launch {
                try {
                    entry.session.sendNotice(notice)
                } catch (_: Exception) {
                    // Best-effort notice.
                }
            }
        }
    }

    /** Retries the most recent failed/canceled host-to-controller file send. */
    fun retryFileSend() {
        val retry = lastFailedFileSend ?: return
        if (sessions[retry.sessionId] == null) {
            lastFailedFileSend = null
            updateHostState {
                it.copy(
                    failedFileSend = null,
                    fileSendNotice = "The controller session is no longer active.",
                )
            }
            return
        }
        sendFile(retry.sessionId, retry.uri)
    }

    /** Dismisses the failed/canceled host file-send retry card. */
    fun dismissFailedFileSend() {
        lastFailedFileSend = null
        val active = synchronized(fileSendLock) { fileSendJob != null }
        if (active) {
            suppressFailedFileSend = true
            cancelFileSend()
        }
        updateHostState { it.copy(failedFileSend = null, fileSendNotice = null) }
    }

    /**
     * Sends an encrypted chat message from the host to [sessionId]. The transcript is kept in
     * memory only in [HostRuntime] and cleared when the session ends.
     */
    fun sendChat(sessionId: String, rawText: String) {
        val entry = sessions[sessionId]
        val normalized = ChatRules.normalize(rawText)
        if (!normalized.isValid) {
            HostRuntime.setChatError(sessionId, normalized.error ?: "Enter a message to send.")
            return
        }
        if (entry == null) {
            HostRuntime.setChatError(sessionId, "The controller session is no longer active.")
            return
        }
        HostRuntime.setChatError(sessionId, null)
        scope.launch {
            val result = entry.session.sendChat(normalized.message)
            if (result.success) {
                HostRuntime.appendChatMessage(
                    sessionId = sessionId,
                    controllerName = entry.session.controllerName,
                    fromController = false,
                    text = normalized.message,
                )
            } else {
                HostRuntime.setChatError(sessionId, result.errorMessage ?: "Message not sent.")
            }
        }
    }

    private fun updateHostState(transform: (HostUiState) -> HostUiState) {
        HostRuntime.update { state ->
            if (state.isRunning) transform(state) else state
        }
    }

    /** Starts capture/server/relay; call from the main thread. Returns false on startup failure. */
    fun start(): Boolean {
        if (running) {
            return false
        }
        running = true
        val code = OneTimeCode.generate()
        currentCode = code
        val initialExpiry = System.currentTimeMillis() + OTP_ROTATION_MS
        HostRuntime.update {
            HostUiState(
                isRunning = true,
                isStarting = false,
                deviceId = config.deviceId,
                hostName = effectiveHostName,
                oneTimeCode = code,
                oneTimeCodeExpiresAtMs = initialExpiry,
                directPort = effectivePort,
                directListening = false,
                relayConfigured = config.relayUrl.isNotBlank(),
                relayConnected = false,
                relayStatus = if (config.relayUrl.isNotBlank()) {
                    "Connecting to relay\u2026"
                } else {
                    "Relay not configured"
                },
                relayCanCheck = false,
                localAddresses = HostRules.localAddresses(effectivePort),
                activeSessions = emptyList(),
                pendingConsent = null,
                statusMessage = "Hosting \u2022 waiting for a controller",
                errorMessage = null,
                streamSummary = "",
            )
        }

        hostRecording.onConnected(effectiveHostName)
        scope.launch {
            hostRecording.state.collect { recording ->
                HostRuntime.update { state ->
                    if (state.isRunning) state.copy(hostRecording = recording) else state
                }
            }
        }
        scope.launch {
            hostRecording.messages.collect { notice ->
                HostRuntime.update { state ->
                    if (state.isRunning) state.copy(hostRecordingNotice = notice) else state
                }
            }
        }
        scope.launch {
            while (running) {
                delay(1_000L)
                hostRecording.refreshIndicator()
            }
        }

        val newCapture = HostScreenCapture(
            context = appContext,
            resultCode = config.resultCode,
            resultData = config.resultData,
            maxCaptureDimension = HostRules.normalizeCaptureMaxDimension(config.captureMaxDimension),
            onFrame = { frame -> broadcastFrame(frame) },
            onStopped = { onCaptureStopped() },
            onDisplayChanged = { display -> scope.launch { broadcastDisplays(listOf(display)) } },
        )
        capture = newCapture
        if (!newCapture.start(scope)) {
            AppLog.warn("Host", "Could not start screen capture for hosting.")
            failStart("Could not start screen capture.")
            return false
        }
        if (config.shareAudio) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startAudioCapture(newCapture)
            } else {
                AppLog.info("Host", "System audio sharing requires Android 10 or newer.")
            }
        }
        if (config.shareMicrophone) {
            startMicrophoneCapture()
        }

        scheduleCodeRotation()
        startDirectServer()
        startRelayIfConfigured()

        if (tcpServer?.isRunning != true && config.relayUrl.isBlank()) {
            failStart("Could not start hosting. Check that port $effectivePort is free.")
            return false
        }
        AppLog.info(
            "Host",
            "Hosting started (direct=$effectivePort, relay=${config.relayUrl.isNotBlank()}).",
        )
        return true
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private fun startAudioCapture(screenCapture: HostScreenCapture) {
        val projection = screenCapture.activeProjection
        if (projection == null) {
            AppLog.warn("Host", "Could not start host system audio sharing: no active projection.")
            return
        }
        val channel = Channel<ByteArray>(
            capacity = AUDIO_QUEUE_CAPACITY,
            onBufferOverflow = BufferOverflow.DROP_OLDEST,
        )
        audioChannel = channel
        audioJob = scope.launch {
            for (pcm in channel) {
                broadcastAudio(pcm)
            }
        }
        val capture = HostAudioCapture(
            context = appContext,
            projection = projection,
            onChunk = { pcm -> channel.trySend(pcm) },
            onFailure = { reason ->
                AppLog.warn("Host", "Host system audio capture stopped: $reason")
                HostRuntime.update { state ->
                    if (state.isRunning) state.copy(audioSharing = false) else state
                }
            },
        )
        val started = try {
            capture.start()
        } catch (e: Exception) {
            AppLog.warn("Host", "Host audio capture start failed (${e.javaClass.simpleName}).")
            false
        }
        if (!started) {
            val detail = capture.lastError?.takeIf { it.isNotBlank() } ?: "unknown error"
            AppLog.warn("Host", "Could not start host system audio sharing: $detail.")
            try {
                capture.stop()
            } catch (_: Exception) {
                // ignored
            }
            audioJob?.cancel()
            audioJob = null
            try {
                channel.close()
            } catch (_: Exception) {
                // ignored
            }
            audioChannel = null
            return
        }
        audioCapture = capture
        HostRuntime.update { if (it.isRunning) it.copy(audioSharing = true) else it }
        AppLog.info("Host", "Host system audio sharing started.")
    }

    private fun startMicrophoneCapture() {
        val channel = Channel<ByteArray>(
            capacity = AUDIO_QUEUE_CAPACITY,
            onBufferOverflow = BufferOverflow.DROP_OLDEST,
        )
        micChannel = channel
        micJob = scope.launch {
            for (pcm in channel) {
                broadcastMicrophoneAudio(pcm)
            }
        }
        val capture = HostMicrophoneCapture(
            context = appContext,
            onChunk = { pcm -> channel.trySend(pcm) },
            onFailure = { reason ->
                AppLog.warn("Host", "Host microphone capture stopped: $reason")
                HostRuntime.update { state ->
                    if (state.isRunning) state.copy(microphoneSharing = false) else state
                }
            },
        )
        val started = try {
            capture.start()
        } catch (e: Exception) {
            AppLog.warn("Host", "Host microphone capture start failed (${e.javaClass.simpleName}).")
            false
        }
        if (!started) {
            try {
                capture.stop()
            } catch (_: Exception) {
                // ignored
            }
            micJob?.cancel()
            micJob = null
            try {
                channel.close()
            } catch (_: Exception) {
                // ignored
            }
            micChannel = null
            return
        }
        micCapture = capture
        HostRuntime.update { if (it.isRunning) it.copy(microphoneSharing = true) else it }
        AppLog.info("Host", "Host microphone sharing started.")
    }

    private fun stopMicrophoneCapture() {
        val active = micCapture
        micCapture = null
        try {
            active?.stop()
        } catch (_: Exception) {
            // ignored
        }
        micJob?.cancel()
        micJob = null
        val channel = micChannel
        micChannel = null
        try {
            channel?.close()
        } catch (_: Exception) {
            // ignored
        }
        HostRuntime.update { if (it.microphoneSharing) it.copy(microphoneSharing = false) else it }
    }

    private fun stopAudioCapture() {
        val capture = audioCapture
        audioCapture = null
        try {
            capture?.stop()
        } catch (_: Exception) {
            // ignored
        }
        val channel = audioChannel
        audioChannel = null
        try {
            channel?.close()
        } catch (_: Exception) {
            // ignored
        }
        audioJob?.cancel()
        audioJob = null
    }

    private fun failStart(message: String) {
        if (!running) {
            return
        }
        running = false
        codeRotateJob?.cancel()
        codeRotateJob = null
        stopAudioCapture()
        stopMicrophoneCapture()
        relayJob?.cancel()
        relayJob = null
        try {
            relayConnection?.close()
        } catch (_: Exception) {
            // ignored
        }
        relayConnection = null
        try {
            tcpServer?.close()
        } catch (_: Exception) {
            // ignored
        }
        tcpServer = null
        try {
            announcer?.close()
        } catch (_: Exception) {
            // ignored
        }
        announcer = null
        releaseMulticastLock()
        try {
            capture?.stop()
        } catch (_: Exception) {
            // ignored
        }
        capture = null
        hostRecording.dispose()
        HostRuntime.resetStopped(config.deviceId, effectiveHostName)
        HostRuntime.update { it.copy(errorMessage = message) }
        scope.cancel()
    }

    private fun startDirectServer() {
        try {
            val server = HostTcpServer(effectivePort, scope) { transport ->
                handleConnection(transport, "Direct")
            }
            server.start()
            tcpServer = server
            HostRuntime.update {
                it.copy(
                    directListening = true,
                    localAddresses = HostRules.localAddresses(effectivePort),
                )
            }
            try {
                val wifi = appContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
                multicastLock = wifi?.createMulticastLock("drishti-host-lan")?.apply {
                    setReferenceCounted(false)
                    acquire()
                }
            } catch (_: Exception) {
                multicastLock = null
            }
            try {
                val discovery = LanDiscoveryAnnouncer(
                    deviceId = config.deviceId,
                    name = effectiveHostName,
                    directPort = effectivePort,
                    platform = "android",
                    version = BuildConfig.VERSION_NAME,
                )
                discovery.start()
                announcer = discovery
            } catch (_: Exception) {
                AppLog.warn("Host", "Could not start LAN discovery announcements.")
            }
        } catch (_: Exception) {
            AppLog.warn("Host", "Could not listen on the direct TCP port.")
            releaseMulticastLock()
            HostRuntime.update {
                it.copy(
                    directListening = false,
                    localAddresses = emptyList(),
                    errorMessage = if (config.relayUrl.isNotBlank()) {
                        "Could not listen on port $effectivePort. Relay hosting is still active."
                    } else {
                        null
                    },
                )
            }
        }
    }

    /** Starts one manual relay connection attempt from the Host tab ("Check relay"). */
    fun checkRelay() {
        if (!running || config.relayUrl.isBlank()) {
            return
        }
        startRelayAttempt()
    }

    private fun startRelayIfConfigured() {
        if (config.relayUrl.isBlank()) {
            return
        }
        startRelayAttempt()
    }

    private fun startRelayAttempt(): Boolean {
        synchronized(relayLock) {
            if (relayJob?.isActive == true) {
                return false
            }
            relayJob = scope.launch { runRelayAttempt() }
        }
        return true
    }

    private suspend fun runRelayAttempt() {
        HostRuntime.update {
            if (it.isRunning) {
                it.copy(
                    relayConnected = false,
                    relayStatus = "Connecting to relay\u2026",
                    relayCanCheck = false,
                )
            } else {
                it
            }
        }
        try {
            if (config.relayUrl.trim().startsWith("ws://", ignoreCase = true) ||
                config.relayUrl.trim().startsWith("http://", ignoreCase = true)
            ) {
                AppLog.warn("Host", "Relay URL uses cleartext ws://; metadata is not TLS-protected.")
            }
            val connection = RelayHostConnection.open(
                relayUrl = config.relayUrl,
                deviceId = config.deviceId,
                name = effectiveHostName,
                platform = "android",
                version = BuildConfig.VERSION_NAME,
                enableP2P = config.enableP2P,
                proxyUrl = config.proxyUrl,
            )
            relayConnection = connection
            HostRuntime.update {
                if (it.isRunning) {
                    it.copy(
                        relayConnected = true,
                        relayStatus = "Relay connected" + (
                            connection.serverName?.takeIf { name -> name.isNotBlank() }?.let { name ->
                                " ($name)"
                            } ?: ""
                            ),
                        relayCanCheck = false,
                    )
                } else {
                    it
                }
            }
            AppLog.info("Host", "Connected to the relay server.")
            try {
                for (transport in connection.incoming) {
                    if (!running) {
                        transport.close()
                        break
                    }
                    scope.launch { handleConnection(transport, "Relay") }
                }
            } finally {
                relayConnection = null
                try {
                    connection.close()
                } catch (_: Exception) {
                    // ignored
                }
                HostRuntime.update {
                    if (it.isRunning) {
                        it.copy(
                            relayConnected = false,
                            relayStatus = "Relay disconnected",
                            relayCanCheck = true,
                        )
                    } else {
                        it
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: RelayException) {
            AppLog.warn("Host", "Relay connection failed (${e.code}).")
            HostRuntime.update {
                if (it.isRunning) {
                    it.copy(
                        relayConnected = false,
                        relayStatus = "Relay unavailable (${e.code})",
                        relayCanCheck = true,
                    )
                } else {
                    it
                }
            }
        } catch (_: Exception) {
            AppLog.warn("Host", "Relay connection failed.")
            HostRuntime.update {
                if (it.isRunning) {
                    it.copy(
                        relayConnected = false,
                        relayStatus = "Relay unavailable",
                        relayCanCheck = true,
                    )
                } else {
                    it
                }
            }
        }
    }

    private suspend fun handleConnection(transport: Transport, transportLabel: String) {
        if (!running) {
            try {
                transport.close()
            } catch (_: Exception) {
                // ignored
            }
            return
        }
        val rateKey = if (transportLabel == "Relay") {
            "relay"
        } else {
            (transport as? TcpTransport)?.remoteEndPoint?.substringBeforeLast(':') ?: "direct"
        }
        if (isAuthLocked(rateKey)) {
            AppLog.warn("Host", "Connection throttled due to repeated failed authentication attempts.")
            try {
                transport.close()
            } catch (_: Exception) {
                // ignored
            }
            return
        }
        if (sessions.size >= MAX_ACTIVE_SESSIONS) {
            AppLog.info("Host", "Rejected incoming controller: maximum active sessions reached.")
            try {
                transport.close()
            } catch (_: Exception) {
                // ignored
            }
            return
        }
        try {
            var activeTransport = transport
            var label = transportLabel
            if (label == "Relay" && config.enableP2P) {
                val upgrade = try {
                    upgradeHostRelayToP2P(transport, HOST_P2P_TIMEOUT_MS)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    null
                }
                if (upgrade != null) {
                    if (upgrade.upgraded) {
                        if (!upgrade.retainsRelay) {
                            try {
                                transport.close()
                            } catch (_: Exception) {
                                // ignored
                            }
                        }
                        label = "Direct P2P"
                    }
                    activeTransport = upgrade.transport
                }
            }
            val code = currentCode
            val handshake: HostHandshakeResult = HostHandshake.accept(
                transport = activeTransport,
                oneTimeCode = code,
                approve = { request ->
                    HostRuntime.askConsent(request, HOST_APPROVAL_TIMEOUT_MS)
                },
                unattendedVerifier = unattendedVerifier,
                approvalTimeoutMs = HOST_APPROVAL_TIMEOUT_MS,
            )
            val secure = handshake.session
            if (!handshake.success || secure == null) {
                if (handshake.errorCode == dev.drishti.core.session.HandshakeErrors.AUTH_FAILED) {
                    recordAuthFailure(rateKey, handshake.authMode)
                }
                AppLog.info(
                    "Host",
                    "Controller connection rejected (${handshake.errorCode ?: "unknown"}).",
                )
                return
            }
            recordAuthSuccess(rateKey)
            if (!running) {
                try {
                    secure.dispose()
                } catch (_: Exception) {
                    // ignored
                }
                return
            }
            AppLog.info(
                "Host",
                "Controller approved (transport=$label, viewOnly=${handshake.viewOnly}, auth=${handshake.authMode}).",
            )
            rotateOneTimeCode()
            val display = capture?.displayInfo ?: defaultDisplayInfo()
            val sessionId = UUID.randomUUID().toString()
            var sessionHolder: HostSession? = null
            val acceptControllerMic = config.acceptControllerMicrophone && !handshake.viewOnly
            val controllerMicPlayback = if (acceptControllerMic) {
                SessionAudioController(
                    playback = AndroidAudioPlayback(),
                    audioFocus = NoOpAudioFocusManager(),
                ).also { it.onConnected(true) }
            } else {
                null
            }
            val session = HostSession(
                secure = secure,
                controllerName = handshake.controllerName,
                viewOnly = handshake.viewOnly,
                hostName = effectiveHostName,
                platform = "android",
                version = BuildConfig.VERSION_NAME,
                displays = listOf(display),
                input = input,
                clipboard = clipboard,
                fileReceiver = fileReceiver,
                onFileOffered = { request ->
                    val activeSession = sessionHolder
                    if (activeSession != null) {
                        if (config.autoAcceptFiles || HostRuntime.isFileOfferAutoAccepted(sessionId)) {
                            scope.launch {
                                activeSession.acceptIncomingFileOffer(request.transferId)
                            }
                        } else {
                            scope.launch {
                                val accepted = HostRuntime.askFileOffer(
                                    sessionId = sessionId,
                                    controllerName = handshake.controllerName,
                                    request = request,
                                    timeoutMs = HostSession.FILE_OFFER_TIMEOUT_MS,
                                )
                                if (accepted) {
                                    activeSession.acceptIncomingFileOffer(request.transferId)
                                } else {
                                    activeSession.declineIncomingFileOffer(
                                        request.transferId,
                                        "The file transfer was declined on the Android host.",
                                    )
                                }
                            }
                        }
                    }
                },
                audioSupported = audioCapture?.isRunning == true,
                audioAdpcmSupported = handshake.supportsAdpcmAudio,
                microphoneSupported = micCapture?.isRunning == true,
                controllerMicrophoneSupported = controllerMicPlayback != null,
                onControllerMicrophone = controllerMicPlayback?.let { player ->
                    { pcm -> player.onAudio(pcm) }
                },
                onChat = { message ->
                    HostRuntime.appendChatMessage(
                        sessionId = sessionId,
                        controllerName = handshake.controllerName,
                        fromController = true,
                        text = message,
                    )
                },
                onStreamChanged = { config ->
                    capture?.updateConfig(config)
                    HostRuntime.update {
                        it.copy(streamSummary = streamSummary(config))
                    }
                },
                onIncomingFileProgress = { progress ->
                    if (progress != null) {
                        activeFileReceiveSession = sessionHolder
                        updateHostState { state ->
                            state.copy(
                                activeFileReceive = HostFileReceiveUi(
                                    sessionId = sessionId,
                                    controllerName = handshake.controllerName,
                                    fileName = progress.fileName,
                                    receivedBytes = progress.bytesTransferred,
                                    totalBytes = progress.totalBytes,
                                    resumed = progress.resumed,
                                ),
                            )
                        }
                    } else {
                        if (activeFileReceiveSession === sessionHolder) {
                            activeFileReceiveSession = null
                        }
                        updateHostState { state ->
                            if (state.activeFileReceive?.sessionId == sessionId) {
                                state.copy(activeFileReceive = null)
                            } else {
                                state
                            }
                        }
                    }
                },
            )
            sessionHolder = session
            val videoQueue = Channel<VideoFramePacket>(Channel.CONFLATED)
            val audioQueue = Channel<ByteArray>(
                capacity = AUDIO_QUEUE_CAPACITY,
                onBufferOverflow = BufferOverflow.DROP_OLDEST,
            )
            val micQueue = Channel<ByteArray>(
                capacity = AUDIO_QUEUE_CAPACITY,
                onBufferOverflow = BufferOverflow.DROP_OLDEST,
            )
            val senderJob = scope.launch {
                val videoSender = launch {
                    for (frame in videoQueue) {
                        try {
                            session.sendVideoFrame(frame)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            break
                        }
                    }
                }
                val audioSender = launch {
                    for (pcm in audioQueue) {
                        try {
                            session.sendAudio(pcm)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            break
                        }
                    }
                }
                val micSender = launch {
                    for (pcm in micQueue) {
                        try {
                            session.sendMicrophoneAudio(pcm)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            break
                        }
                    }
                }
                try {
                    videoSender.join()
                } finally {
                    videoSender.cancel()
                    audioSender.cancel()
                    micSender.cancel()
                }
            }
            val entry = ActiveSessionEntry(
                session = session,
                transportLabel = label,
                connectedAtMs = System.currentTimeMillis(),
                videoQueue = videoQueue,
                audioQueue = audioQueue,
                micQueue = micQueue,
                senderJob = senderJob,
            )
            sessions[sessionId] = entry
            notifyViewerCountChanged()
            (activeTransport as? FailoverAwareTransport)?.onSwitchedToFallback = {
                label = "Relay"
                entry.transportLabel = "Relay"
                publishActiveSessions()
                AppLog.info("Host", "Direct P2P path failed; continuing over relay.")
            }
            publishActiveSessions()
            var endReason: String? = null
            try {
                val end = session.run()
                endReason = end.reason
                AppLog.info(
                    "Host",
                    "Session ended (${end.reason}, durationMs=${end.durationMs}).",
                )
            } catch (e: CancellationException) {
                endReason = "disconnected"
                throw e
            } catch (e: Exception) {
                endReason = "host_error"
                AppLog.warn("Host", "Session failed (${e.javaClass.simpleName}).")
            } finally {
                val hadMultiple = sessions.size >= 2
                sessions.remove(sessionId)
                notifyViewerCountChanged(excludeSessionId = sessionId, hadMultipleViewers = hadMultiple)
                entry.videoQueue.close()
                entry.audioQueue.close()
                entry.micQueue.close()
                entry.senderJob.cancel()
                controllerMicPlayback?.onSessionClosed()
                controllerMicPlayback?.dispose()
                if (activeFileReceiveSession === sessionHolder) {
                    activeFileReceiveSession = null
                }
                synchronized(sessionFileUiLock) {
                    if (lastFailedFileSend?.sessionId == sessionId) {
                        lastFailedFileSend = null
                    }
                    val clearNotice = lastFileSendNoticeSessionId == sessionId
                    if (clearNotice) {
                        lastFileSendNoticeSessionId = null
                    }
                    HostRuntime.clearSessionFileState(sessionId, clearNotice)
                }
                HostRuntime.removeChatThread(sessionId)
                publishActiveSessions()
                HostAccessibilityService.instance?.resetKeyState()
                recordHostSessionHistory(
                    controllerName = handshake.controllerName,
                    transportLabel = label,
                    startedAtMs = entry.connectedAtMs,
                    endedAtMs = System.currentTimeMillis(),
                    viewOnly = handshake.viewOnly,
                    authMode = handshake.authMode,
                    endReason = endReason ?: "connection_lost",
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            AppLog.warn("Host", "Controller connection failed during session setup (${e.javaClass.simpleName}).")
        }
    }

    private suspend fun recordHostSessionHistory(
        controllerName: String,
        transportLabel: String,
        startedAtMs: Long,
        endedAtMs: Long,
        viewOnly: Boolean,
        authMode: String,
        endReason: String,
    ) {
        val isRelayRoute = transportLabel == "Relay" || transportLabel == "Direct P2P"
        val route = if (isRelayRoute) ConnectionRoute.Relay else ConnectionRoute.Direct
        val record = SessionRecord(
            id = UUID.randomUUID().toString(),
            hostName = controllerName.trim().ifBlank { "Controller" },
            route = route,
            startedAt = startedAtMs,
            endedAt = endedAtMs,
            outcome = SessionOutcomes.fromHostEndReason(endReason),
            viewOnly = viewOnly,
            p2p = transportLabel == "Direct P2P",
            direction = SessionDirection.Host,
            authMode = authMode.take(32),
            relayUrl = if (transportLabel == "Relay") config.relayUrl.trim() else "",
        )
        withContext(NonCancellable) {
            try {
                settingsStore.addSessionRecord(record)
                AppLog.info(
                    "Host",
                    "Recorded host session history (outcome=${record.outcome.name.lowercase()}).",
                )
            } catch (_: Exception) {
                // History is best effort.
            }
        }
    }

    /** Starts or stops recording this device's host screen to a local `.drishtirec` file. */
    fun toggleHostRecording() {
        if (!running) {
            return
        }
        hostRecording.toggle()
    }

    private suspend fun broadcastFrame(frame: VideoFramePacket) {
        // Host recording is local and independent of connected controllers.
        hostRecording.recordFrame(frame)
        val active = sessions.values.toList()
        if (active.isEmpty()) {
            return
        }
        for (entry in active) {
            entry.videoQueue.trySend(frame)
        }
    }

    private fun broadcastAudio(pcm: ByteArray) {
        val active = sessions.values.toList()
        if (active.isEmpty()) {
            return
        }
        for (entry in active) {
            entry.audioQueue.trySend(pcm)
        }
    }

    private fun broadcastMicrophoneAudio(pcm: ByteArray) {
        val active = sessions.values.toList()
        if (active.isEmpty()) {
            return
        }
        for (entry in active) {
            entry.micQueue.trySend(pcm)
        }
    }

    private fun broadcastDisplays(displays: List<DisplayInfo>) {
        val active = sessions.values.map { it.session }
        if (active.isEmpty()) {
            return
        }
        for (session in active) {
            scope.launch {
                try {
                    session.updateDisplays(displays)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // A closed session must not affect display updates for other controllers.
                }
            }
        }
    }

    private fun isAuthLocked(key: String): Boolean {
        val now = System.currentTimeMillis()
        return synchronized(authRateLock) {
            val state = authAttempts[key] ?: return@synchronized false
            if (state.lockedUntilMs > now) {
                true
            } else {
                if (state.lockedUntilMs != 0L) {
                    state.lockedUntilMs = 0L
                }
                false
            }
        }
    }

    private fun recordAuthFailure(key: String, authMode: String) {
        val now = System.currentTimeMillis()
        val rotateCode = synchronized(authRateLock) {
            if (authAttempts.size >= MAX_RATE_LIMIT_KEYS && !authAttempts.containsKey(key)) {
                authAttempts.entries.removeIf { it.value.lockedUntilMs in 1..now }
                if (authAttempts.size >= MAX_RATE_LIMIT_KEYS) {
                    authAttempts.clear()
                }
            }
            val state = authAttempts.getOrPut(key) { AuthAttemptState() }
            state.failures += 1
            if (state.failures >= AUTH_LOCKOUT_THRESHOLD) {
                val backoffMs = when {
                    state.failures >= AUTH_LOCKOUT_THRESHOLD * 3 -> 60_000L
                    state.failures >= AUTH_LOCKOUT_THRESHOLD * 2 -> 15_000L
                    else -> 5_000L
                }
                state.lockedUntilMs = now + backoffMs
            }
            if (authMode != dev.drishti.core.protocol.ControlTypes.AUTH_PASSWORD) {
                consecutiveCodeFailures += 1
                if (consecutiveCodeFailures >= AUTH_LOCKOUT_THRESHOLD) {
                    consecutiveCodeFailures = 0
                    true
                } else {
                    false
                }
            } else {
                false
            }
        }
        if (rotateCode) {
            AppLog.info("Host", "Rotating one-time code after repeated failed attempts.")
            rotateOneTimeCode()
        }
    }

    private fun recordAuthSuccess(key: String) {
        synchronized(authRateLock) {
            authAttempts.remove(key)
            consecutiveCodeFailures = 0
        }
    }

    private fun publishActiveSessions() {
        val ui = sessions.entries
            .map { (id, entry) ->
                HostActiveSessionUi(
                    id = id,
                    controllerName = entry.session.controllerName,
                    viewOnly = entry.session.viewOnly,
                    transport = entry.transportLabel,
                    connectedAtMs = entry.connectedAtMs,
                )
            }
            .sortedBy { it.connectedAtMs }
        val text = when {
            ui.isNotEmpty() -> "Hosting \u2022 ${ui.size} connected"
            else -> "Hosting \u2022 waiting for a controller"
        }
        HostRuntime.update {
            if (!it.isRunning) {
                it
            } else {
                it.copy(
                    activeSessions = ui,
                    statusMessage = if (it.pendingConsent != null) it.statusMessage else text,
                )
            }
        }
    }

    private fun onCaptureStopped() {
        if (!running) {
            return
        }
        AppLog.info("Host", "Screen capture stopped.")
        stop()
        onHostStopped()
    }

    private fun scheduleCodeRotation() {
        codeRotateJob?.cancel()
        codeRotateJob = scope.launch {
            delay(OTP_ROTATION_MS)
            if (running) {
                rotateOneTimeCode()
            }
        }
    }

    private fun rotateOneTimeCode() {
        if (!running) {
            return
        }
        val code = OneTimeCode.generate()
        currentCode = code
        val expires = System.currentTimeMillis() + OTP_ROTATION_MS
        HostRuntime.update {
            if (it.isRunning) {
                it.copy(oneTimeCode = code, oneTimeCodeExpiresAtMs = expires)
            } else {
                it
            }
        }
        scheduleCodeRotation()
    }

    /** Stops capture, servers, relay and all active sessions. Idempotent. */
    fun stop() {
        if (!running) {
            HostRuntime.resetStopped(config.deviceId, effectiveHostName)
            return
        }
        running = false
        codeRotateJob?.cancel()
        codeRotateJob = null
        stopAudioCapture()
        stopMicrophoneCapture()
        val sendJob = synchronized(fileSendLock) {
            val active = fileSendJob
            fileSendJob = null
            activeFileSendSession = null
            active
        }
        lastFailedFileSend = null
        activeFileReceiveSession = null
        sendJob?.cancel()
        relayJob?.cancel()
        relayJob = null
        val connection = relayConnection
        relayConnection = null
        try {
            connection?.close()
        } catch (_: Exception) {
            // ignored
        }
        try {
            tcpServer?.close()
        } catch (_: Exception) {
            // ignored
        }
        tcpServer = null
        try {
            announcer?.close()
        } catch (_: Exception) {
            // ignored
        }
        announcer = null
        releaseMulticastLock()
        HostAccessibilityService.instance?.resetKeyState()
        val active = sessions.values.toList()
        sessions.clear()
        active.forEach { entry ->
            entry.videoQueue.close()
            entry.audioQueue.close()
            entry.senderJob.cancel()
            try {
                entry.session.abort()
            } catch (_: Exception) {
                // ignored
            }
        }
        clipboard.clearCache()
        try {
            capture?.stop()
        } catch (_: Exception) {
            // ignored
        }
        capture = null
        hostRecording.dispose()
        HostRuntime.resetStopped(config.deviceId, effectiveHostName)
        scope.cancel()
    }

    private fun releaseMulticastLock() {
        try {
            multicastLock?.release()
        } catch (_: Exception) {
            // ignored
        }
        multicastLock = null
    }

    private fun streamSummary(stream: HostStreamConfig): String =
        "quality ${stream.quality} \u2022 ${stream.maxFps} fps \u2022 ${(stream.scale * 100).toInt()}%" +
            if (stream.paused) " (paused)" else ""

    private fun defaultDisplayInfo(): DisplayInfo {
        val info = HostScreenCapture.computeDisplayInfo(
            appContext,
            HostRules.normalizeCaptureMaxDimension(config.captureMaxDimension),
        )
        return info
    }

    companion object {
        const val OTP_ROTATION_MS = 5L * 60L * 1000L
        const val HOST_APPROVAL_TIMEOUT_MS = 60_000L
        const val HOST_P2P_TIMEOUT_MS = 3_000L
        private const val AUDIO_QUEUE_CAPACITY = 32
        private const val MAX_ACTIVE_SESSIONS = 8
        private const val AUTH_LOCKOUT_THRESHOLD = 5
        private const val MAX_RATE_LIMIT_KEYS = 128

        fun defaultHostName(): String {
            val model = try {
                Build.MODEL?.trim().orEmpty()
            } catch (_: Exception) {
                ""
            }
            return model.ifEmpty { "Android device" }.take(HostRules.MAX_HOST_NAME_LENGTH)
        }
    }
}
