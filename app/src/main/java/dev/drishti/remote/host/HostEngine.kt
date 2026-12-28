package dev.drishti.remote.host

import android.content.Context
import android.content.Intent
import android.net.wifi.WifiManager
import android.os.Build
import dev.drishti.core.crypto.OneTimeCode
import dev.drishti.core.protocol.DisplayInfo
import dev.drishti.core.protocol.VideoFramePacket
import dev.drishti.core.session.HostConsentRequest
import dev.drishti.core.session.HostHandshake
import dev.drishti.core.session.HostSession
import dev.drishti.core.session.HostHandshakeResult
import dev.drishti.core.session.HostStreamConfig
import dev.drishti.core.transport.LanDiscoveryAnnouncer
import dev.drishti.core.transport.HostTcpServer
import dev.drishti.core.transport.RelayException
import dev.drishti.core.transport.RelayHostConnection
import dev.drishti.core.transport.Transport
import dev.drishti.remote.BuildConfig
import dev.drishti.remote.data.HostRules
import dev.drishti.remote.logging.AppLog
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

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
    )

    private data class ActiveSessionEntry(
        val session: HostSession,
        val transportLabel: String,
        val connectedAtMs: Long,
    )

    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val input = AndroidHostInput()
    private val clipboard = AndroidHostClipboard(appContext)
    private val fileReceiver = AndroidHostFileReceive(appContext)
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
    private var tcpServer: HostTcpServer? = null
    private var announcer: LanDiscoveryAnnouncer? = null
    private var multicastLock: WifiManager.MulticastLock? = null
    private var relayJob: Job? = null
    private var codeRotateJob: Job? = null

    @Volatile
    private var relayConnection: RelayHostConnection? = null

    val isRunning: Boolean
        get() = running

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
                localAddresses = HostRules.localAddresses(effectivePort),
                activeSessions = emptyList(),
                pendingConsent = null,
                statusMessage = "Hosting \u2022 waiting for a controller",
                errorMessage = null,
                streamSummary = "",
            )
        }

        val newCapture = HostScreenCapture(
            context = appContext,
            resultCode = config.resultCode,
            resultData = config.resultData,
            onFrame = { frame -> broadcastFrame(frame) },
            onStopped = { onCaptureStopped() },
        )
        capture = newCapture
        if (!newCapture.start(scope)) {
            AppLog.warn("Host", "Could not start screen capture for hosting.")
            failStart("Could not start screen capture.")
            return false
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

    private fun failStart(message: String) {
        if (!running) {
            return
        }
        running = false
        codeRotateJob?.cancel()
        codeRotateJob = null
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

    private fun startRelayIfConfigured() {
        if (config.relayUrl.isBlank()) {
            return
        }
        relayJob = scope.launch {
            while (isActive && running) {
                HostRuntime.update {
                    if (it.isRunning) it.copy(relayConnected = false, relayStatus = "Connecting to relay\u2026") else it
                }
                try {
                    val connection = RelayHostConnection.open(
                        relayUrl = config.relayUrl,
                        deviceId = config.deviceId,
                        name = effectiveHostName,
                        platform = "android",
                        version = BuildConfig.VERSION_NAME,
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
                                it.copy(relayConnected = false, relayStatus = "Relay disconnected")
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
                            )
                        } else {
                            it
                        }
                    }
                } catch (_: Exception) {
                    AppLog.warn("Host", "Relay connection failed.")
                    HostRuntime.update {
                        if (it.isRunning) {
                            it.copy(relayConnected = false, relayStatus = "Relay unavailable")
                        } else {
                            it
                        }
                    }
                }
                delay(5_000L)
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
        try {
            val code = currentCode
            val handshake: HostHandshakeResult = HostHandshake.accept(
                transport = transport,
                oneTimeCode = code,
                approve = { request ->
                    HostRuntime.askConsent(request, HOST_APPROVAL_TIMEOUT_MS)
                },
                unattendedVerifier = unattendedVerifier,
                approvalTimeoutMs = HOST_APPROVAL_TIMEOUT_MS,
            )
            val secure = handshake.session
            if (!handshake.success || secure == null) {
                AppLog.info(
                    "Host",
                    "Controller connection rejected (${handshake.errorCode ?: "unknown"}).",
                )
                return
            }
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
                "Controller approved (transport=$transportLabel, viewOnly=${handshake.viewOnly}, auth=${handshake.authMode}).",
            )
            rotateOneTimeCode()
            val display = capture?.displayInfo ?: defaultDisplayInfo()
            val sessionId = UUID.randomUUID().toString()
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
                onChat = { message ->
                    HostRuntime.update {
                        it.copy(statusMessage = "Chat from ${handshake.controllerName}: ${message.take(80)}")
                    }
                },
                onStreamChanged = { config ->
                    capture?.updateConfig(config)
                    HostRuntime.update {
                        it.copy(streamSummary = streamSummary(config))
                    }
                },
            )
            val entry = ActiveSessionEntry(
                session = session,
                transportLabel = transportLabel,
                connectedAtMs = System.currentTimeMillis(),
            )
            sessions[sessionId] = entry
            publishActiveSessions()
            try {
                val end = session.run()
                AppLog.info(
                    "Host",
                    "Session ended (${end.reason}, durationMs=${end.durationMs}).",
                )
            } finally {
                sessions.remove(sessionId)
                publishActiveSessions()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            AppLog.warn("Host", "Controller connection failed during session setup.")
        }
    }

    private suspend fun broadcastFrame(frame: VideoFramePacket) {
        val active = sessions.values.map { it.session }
        if (active.isEmpty()) {
            return
        }
        for (session in active) {
            try {
                session.sendVideoFrame(frame)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // A closed session must not affect capture for other controllers.
            }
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
        val active = sessions.values.toList()
        sessions.clear()
        active.forEach { entry ->
            try {
                entry.session.abort()
            } catch (_: Exception) {
                // ignored
            }
        }
        try {
            capture?.stop()
        } catch (_: Exception) {
            // ignored
        }
        capture = null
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
        val info = HostScreenCapture.computeDisplayInfo(appContext)
        return info
    }

    companion object {
        const val OTP_ROTATION_MS = 5L * 60L * 1000L
        const val HOST_APPROVAL_TIMEOUT_MS = 60_000L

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
