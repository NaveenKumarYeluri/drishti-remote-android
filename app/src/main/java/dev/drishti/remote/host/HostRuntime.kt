package dev.drishti.remote.host

import dev.drishti.core.session.HostConsentRequest
import dev.drishti.remote.data.HostRules
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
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
) {
    val percent: Int
        get() = if (totalBytes <= 0L) {
            0
        } else {
            ((sentBytes.coerceAtLeast(0L) * 100L) / totalBytes).coerceIn(0L, 100L).toInt()
        }
}

/** Pending controller consent prompt shown while the host is waiting for Allow/Deny. */
data class HostConsentUi(
    val id: String,
    val controllerName: String,
    val viewOnly: Boolean,
    val authMode: String,
    val transport: String,
    val expiresAtMs: Long,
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
    val localAddresses: List<String> = emptyList(),
    val activeSessions: List<HostActiveSessionUi> = emptyList(),
    val pendingConsent: HostConsentUi? = null,
    val statusMessage: String = "Hosting is stopped.",
    val errorMessage: String? = null,
    val streamSummary: String = "",
    val activeFileSend: HostFileSendUi? = null,
    val fileSendNotice: String? = null,
    val audioSharing: Boolean = false,
) {
    val activeSessionCount: Int
        get() = activeSessions.size
}

/** Process-wide host state shared by the foreground service, notification and Compose UI. */
object HostRuntime {
    private val _state = MutableStateFlow(HostUiState())
    val state: StateFlow<HostUiState> = _state.asStateFlow()

    private val decisions = ConcurrentHashMap<String, CompletableDeferred<Boolean>>()
    private val consentLock = Any()

    fun update(transform: (HostUiState) -> HostUiState) {
        _state.update(transform)
    }

    fun markStarting(
        deviceId: String,
        hostName: String,
        directPort: Int,
        relayUrl: String,
    ) {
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

    fun resetStopped(deviceId: String, hostName: String) {
        denyPendingConsent()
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
        synchronized(consentLock) {
            decisions[id] = deferred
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
            decisions.remove(id)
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
        decisions.remove(id)?.complete(allow)
    }

    private fun denyPendingConsent() {
        val pending = synchronized(consentLock) {
            val entries = decisions.entries.toList()
            decisions.clear()
            entries
        }
        pending.forEach { (_, deferred) -> deferred.complete(false) }
        _state.update { current ->
            if (current.pendingConsent != null) current.copy(pendingConsent = null) else current
        }
    }
}
