package dev.drishti.remote.host

import dev.drishti.core.protocol.ChatRules
import dev.drishti.core.session.HostConsentRequest
import dev.drishti.core.session.HostFileOfferRequest
import dev.drishti.remote.data.HostRules
import dev.drishti.remote.recording.RecordingUiState
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withTimeoutOrNull

/** One active controller connected to this Android host. */
data class HostActiveSessionUi(
    val id: String,
    val controllerName: String,
    val viewOnly: Boolean,
    val transport: String,
    val connectedAtMs: Long,
)

/** Progress/state of an outgoing file transfer started from the Host tab. */
data class HostFileSendUi(
    val sessionId: String,
    val controllerName: String,
    val fileName: String,
    val sentBytes: Long,
    val totalBytes: Long,
    val preparing: Boolean = false,
    val resumed: Boolean = false,
    val paused: Boolean = false,
) {
    val percent: Int
        get() = if (totalBytes <= 0L) {
            0
        } else {
            ((sentBytes.coerceAtLeast(0L) * 100L) / totalBytes).coerceIn(0L, 100L).toInt()
        }
}

/** Progress/state of an incoming controller-to-host file transfer. */
data class HostFileReceiveUi(
    val sessionId: String,
    val controllerName: String,
    val fileName: String,
    val receivedBytes: Long,
    val totalBytes: Long,
    val resumed: Boolean = false,
) {
    val percent: Int
        get() = if (totalBytes <= 0L) {
            0
        } else {
            ((receivedBytes.coerceAtLeast(0L) * 100L) / totalBytes).coerceIn(0L, 100L).toInt()
        }
}

/** Failed or canceled host-to-controller file send retained for quick retry. */
data class HostFailedFileSendUi(
    val sessionId: String,
    val controllerName: String,
    val fileName: String,
    val message: String,
)

/** Pending controller consent prompt shown while the host is waiting for Allow/Deny. */
data class HostConsentUi(
    val id: String,
    val controllerName: String,
    val viewOnly: Boolean,
    val authMode: String,
    val transport: String,
    val expiresAtMs: Long,
)

/** Controller file offer waiting for the host user to accept or decline it. */
data class HostFileOfferUi(
    val id: String,
    val sessionId: String,
    val transferId: UUID,
    val controllerName: String,
    val fileName: String,
    val fileSize: Long,
    val expiresAtMs: Long,
)

/** One line in a host session's ephemeral encrypted chat transcript. */
data class HostChatMessageUi(
    val id: Long,
    val fromController: Boolean,
    val text: String,
    val timestampMs: Long,
)

/** Ephemeral chat transcript for one active controller session. */
data class HostChatThreadUi(
    val sessionId: String,
    val controllerName: String,
    val lines: List<HostChatMessageUi> = emptyList(),
    val unread: Int = 0,
    val error: String? = null,
)

/** UI/notification state for the Android host foreground service. */
data class HostUiState(
    val isRunning: Boolean = false,
    val isStarting: Boolean = false,
    val deviceId: String = "",
    val hostName: String = "",
    val oneTimeCode: String = "",
    val oneTimeCodeExpiresAtMs: Long = 0L,
    val directPort: Int = HostRules.DEFAULT_PORT,
    val directListening: Boolean = false,
    val relayConfigured: Boolean = false,
    val relayConnected: Boolean = false,
    val relayStatus: String = "Relay not configured",
    val relayCanCheck: Boolean = false,
    val localAddresses: List<String> = emptyList(),
    val activeSessions: List<HostActiveSessionUi> = emptyList(),
    val pendingConsent: HostConsentUi? = null,
    val pendingFileOffer: HostFileOfferUi? = null,
    val statusMessage: String = "Hosting is stopped.",
    val errorMessage: String? = null,
    val streamSummary: String = "",
    val activeFileSend: HostFileSendUi? = null,
    val activeFileReceive: HostFileReceiveUi? = null,
    val failedFileSend: HostFailedFileSendUi? = null,
    val fileSendNotice: String? = null,
    val audioSharing: Boolean = false,
    val microphoneSharing: Boolean = false,
    val chatThreads: Map<String, HostChatThreadUi> = emptyMap(),
    val chatNotice: String? = null,
    val hostRecording: RecordingUiState = RecordingUiState(),
    val hostRecordingNotice: String? = null,
) {
    val activeSessionCount: Int
        get() = activeSessions.size

    val unreadChatCount: Int
        get() = chatThreads.values.sumOf { it.unread }
}

/** Process-wide host state shared by the foreground service, notification and Compose UI. */
object HostRuntime {
    private val _state = MutableStateFlow(HostUiState())
    val state: StateFlow<HostUiState> = _state.asStateFlow()

    private val decisions = ConcurrentHashMap<String, CompletableDeferred<Boolean>>()
    private val consentLock = Any()
    private var pendingConsentId: String? = null
    private val fileOfferLock = Any()
    private var pendingFileOfferId: String? = null
    private var pendingFileOfferSessionId: String? = null
    private var fileOfferDecision: CompletableDeferred<Boolean>? = null
    private val autoAcceptFileOfferSessions = ConcurrentHashMap.newKeySet<String>()
    private val chatLineIds = AtomicLong(0L)

    @Volatile
    private var openChatSessionId: String? = null

    @Volatile
    private var chatNoticeSessionId: String? = null

    fun update(transform: (HostUiState) -> HostUiState) {
        _state.update(transform)
    }

    /** Appends an encrypted chat line to the host session transcript (max 200 lines, memory only). */
    fun appendChatMessage(
        sessionId: String,
        controllerName: String,
        fromController: Boolean,
        text: String,
    ) {
        val line = HostChatMessageUi(
            id = chatLineIds.incrementAndGet(),
            fromController = fromController,
            text = text,
            timestampMs = System.currentTimeMillis(),
        )
        val chatOpen = openChatSessionId == sessionId
        _state.update { current ->
            val existing = current.chatThreads[sessionId]
            val lines = ((existing?.lines ?: emptyList()) + line)
                .takeLast(ChatRules.MAX_HISTORY_ENTRIES)
            val unread = if (fromController && !chatOpen) {
                ((existing?.unread ?: 0) + 1).coerceAtMost(ChatRules.MAX_HISTORY_ENTRIES)
            } else {
                existing?.unread ?: 0
            }
            val thread = HostChatThreadUi(
                sessionId = sessionId,
                controllerName = existing?.controllerName?.takeIf { it.isNotBlank() } ?: controllerName,
                lines = lines,
                unread = if (chatOpen) 0 else unread,
                error = existing?.error,
            )
            if (fromController && !chatOpen) {
                chatNoticeSessionId = sessionId
            }
            current.copy(
                chatThreads = current.chatThreads + (sessionId to thread),
                chatNotice = if (fromController && !chatOpen) {
                    "New chat message from ${thread.controllerName}"
                } else {
                    current.chatNotice
                },
            )
        }
    }

    fun openChat(sessionId: String, controllerName: String) {
        openChatSessionId = sessionId
        chatNoticeSessionId = null
        _state.update { current ->
            val existing = current.chatThreads[sessionId]
            val thread = (existing ?: HostChatThreadUi(
                sessionId = sessionId,
                controllerName = controllerName,
            )).copy(unread = 0, error = null)
            current.copy(
                chatThreads = current.chatThreads + (sessionId to thread),
                chatNotice = null,
            )
        }
    }

    fun closeChat(sessionId: String? = null) {
        if (sessionId == null || openChatSessionId == sessionId) {
            openChatSessionId = null
        }
    }

    fun clearChatError(sessionId: String) {
        _state.update { current ->
            val thread = current.chatThreads[sessionId] ?: return@update current
            if (thread.error == null) {
                current
            } else {
                current.copy(chatThreads = current.chatThreads + (sessionId to thread.copy(error = null)))
            }
        }
    }

    fun setChatError(sessionId: String, message: String?) {
        _state.update { current ->
            val thread = current.chatThreads[sessionId] ?: return@update current
            current.copy(chatThreads = current.chatThreads + (sessionId to thread.copy(error = message)))
        }
    }

    fun removeChatThread(sessionId: String) {
        if (openChatSessionId == sessionId) {
            openChatSessionId = null
        }
        val clearNotice = chatNoticeSessionId == sessionId
        if (clearNotice) {
            chatNoticeSessionId = null
        }
        _state.update { current ->
            val threads = if (current.chatThreads.containsKey(sessionId)) {
                current.chatThreads - sessionId
            } else {
                current.chatThreads
            }
            if (threads === current.chatThreads && (!clearNotice || current.chatNotice == null)) {
                current
            } else {
                current.copy(
                    chatThreads = threads,
                    chatNotice = if (clearNotice) null else current.chatNotice,
                )
            }
        }
    }

    fun clearChatNotice() {
        chatNoticeSessionId = null
        _state.update { current ->
            if (current.chatNotice == null) current else current.copy(chatNotice = null)
        }
    }

    fun markStarting(
        deviceId: String,
        hostName: String,
        directPort: Int,
        relayUrl: String,
    ) {
        openChatSessionId = null
        chatNoticeSessionId = null
        autoAcceptFileOfferSessions.clear()
        _state.update {
            HostUiState(
                isRunning = false,
                isStarting = true,
                deviceId = deviceId,
                hostName = hostName,
                directPort = directPort,
                relayConfigured = relayUrl.isNotBlank(),
                relayStatus = if (relayUrl.isNotBlank()) "Connecting to relay\u2026" else "Relay not configured",
                statusMessage = "Starting host\u2026",
            )
        }
    }

    /** Clears stale per-session file-transfer UI when a controller session ends. */
    fun clearSessionFileState(sessionId: String, clearNotice: Boolean = true) {
        _state.update { state ->
            var updated = state
            if (updated.activeFileReceive?.sessionId == sessionId) {
                updated = updated.copy(activeFileReceive = null)
            }
            if (updated.activeFileSend?.sessionId == sessionId) {
                updated = updated.copy(activeFileSend = null)
            }
            if (updated.failedFileSend?.sessionId == sessionId) {
                updated = updated.copy(failedFileSend = null)
            }
            if (clearNotice) {
                updated = updated.copy(fileSendNotice = null)
            }
            updated
        }
    }

    fun resetStopped(deviceId: String, hostName: String) {
        denyPendingConsent()
        denyPendingFileOffer()
        openChatSessionId = null
        chatNoticeSessionId = null
        autoAcceptFileOfferSessions.clear()
        _state.update {
            HostUiState(
                isRunning = false,
                isStarting = false,
                deviceId = deviceId,
                hostName = hostName,
                statusMessage = "Hosting is stopped.",
            )
        }
    }

    /**
     * Shows a consent request and suspends until the user responds or [timeoutMs] elapses.
     * Returns false on timeout or when hosting stops.
     */
    suspend fun askConsent(request: HostConsentRequest, timeoutMs: Long): Boolean {
        val id = UUID.randomUUID().toString()
        val deferred = CompletableDeferred<Boolean>()
        val accepted = synchronized(consentLock) {
            if (pendingConsentId != null) {
                false
            } else {
                pendingConsentId = id
                decisions[id] = deferred
                true
            }
        }
        if (!accepted) {
            return false
        }
        val expiresAt = System.currentTimeMillis() + timeoutMs
        _state.update { current ->
            if (!current.isRunning) {
                current
            } else {
                current.copy(
                    pendingConsent = HostConsentUi(
                        id = id,
                        controllerName = request.controllerName,
                        viewOnly = request.viewOnly,
                        authMode = request.authMode,
                        transport = when (request.transportKind.name) {
                            "Relay" -> "Relay"
                            "DirectUdp" -> "Direct P2P"
                            else -> "Direct"
                        },
                        expiresAtMs = expiresAt,
                    ),
                    statusMessage = "Connection request from ${request.controllerName}",
                )
            }
        }
        val result = try {
            if (_state.value.isRunning && _state.value.pendingConsent?.id == id) {
                withTimeoutOrNull(timeoutMs.coerceAtLeast(1L)) { deferred.await() } ?: false
            } else {
                false
            }
        } finally {
            synchronized(consentLock) {
                if (pendingConsentId == id) {
                    pendingConsentId = null
                }
                decisions.remove(id)
            }
            _state.update { current ->
                if (current.pendingConsent?.id == id) {
                    current.copy(
                        pendingConsent = null,
                        statusMessage = if (current.isRunning) {
                            "Hosting \u2022 waiting for a controller"
                        } else {
                            current.statusMessage
                        },
                    )
                } else {
                    current
                }
            }
        }
        return result
    }

    fun respondConsent(id: String, allow: Boolean) {
        val deferred = synchronized(consentLock) {
            if (pendingConsentId == id) {
                pendingConsentId = null
            }
            decisions.remove(id)
        }
        deferred?.complete(allow)
    }

    /**
     * Shows an incoming controller file offer and suspends until the user accepts/declines or
     * [timeoutMs] elapses. Returns false on timeout, when hosting stops, or when another file
     * offer is already pending. Only regular controller-to-host file offers use this prompt;
     * clipboard copied-file batches still sync automatically.
     */
    suspend fun askFileOffer(
        sessionId: String,
        controllerName: String,
        request: HostFileOfferRequest,
        timeoutMs: Long,
    ): Boolean {
        val id = UUID.randomUUID().toString()
        val deferred = CompletableDeferred<Boolean>()
        synchronized(fileOfferLock) {
            if (pendingFileOfferId != null) {
                return false
            }
            pendingFileOfferId = id
            pendingFileOfferSessionId = sessionId
            fileOfferDecision = deferred
        }
        val expiresAt = System.currentTimeMillis() + timeoutMs.coerceAtLeast(1L)
        _state.update { current ->
            if (!current.isRunning) {
                current
            } else {
                current.copy(
                    pendingFileOffer = HostFileOfferUi(
                        id = id,
                        sessionId = sessionId,
                        transferId = request.transferId,
                        controllerName = controllerName,
                        fileName = request.fileName,
                        fileSize = request.fileSize,
                        expiresAtMs = expiresAt,
                    ),
                )
            }
        }
        val result = try {
            if (_state.value.isRunning && _state.value.pendingFileOffer?.id == id) {
                withTimeoutOrNull(timeoutMs.coerceAtLeast(1L)) { deferred.await() } ?: false
            } else {
                false
            }
        } finally {
            synchronized(fileOfferLock) {
                if (pendingFileOfferId == id) {
                    pendingFileOfferId = null
                    pendingFileOfferSessionId = null
                    fileOfferDecision = null
                }
            }
            _state.update { current ->
                if (current.pendingFileOffer?.id == id) {
                    current.copy(pendingFileOffer = null)
                } else {
                    current
                }
            }
        }
        return result
    }

    fun respondFileOffer(id: String, accept: Boolean, autoAcceptForSession: Boolean = false) {
        val decision = synchronized(fileOfferLock) {
            if (pendingFileOfferId == id) {
                if (accept && autoAcceptForSession) {
                    pendingFileOfferSessionId?.let { autoAcceptFileOfferSessions.add(it) }
                }
                fileOfferDecision
            } else {
                null
            }
        }
        decision?.complete(accept)
    }

    /** True when the host user chose to auto-accept this session's future file offers. */
    fun isFileOfferAutoAccepted(sessionId: String): Boolean =
        autoAcceptFileOfferSessions.contains(sessionId)

    private fun denyPendingConsent() {
        val pending = synchronized(consentLock) {
            pendingConsentId = null
            val entries = decisions.entries.toList()
            decisions.clear()
            entries
        }
        pending.forEach { (_, deferred) -> deferred.complete(false) }
        _state.update { current ->
            if (current.pendingConsent != null) current.copy(pendingConsent = null) else current
        }
    }

    private fun denyPendingFileOffer() {
        val decision = synchronized(fileOfferLock) {
            val current = fileOfferDecision
            pendingFileOfferId = null
            pendingFileOfferSessionId = null
            fileOfferDecision = null
            current
        }
        decision?.complete(false)
        _state.update { current ->
            if (current.pendingFileOffer != null) current.copy(pendingFileOffer = null) else current
        }
    }
}
