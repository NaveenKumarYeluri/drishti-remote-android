package dev.drishti.core.transport

import dev.drishti.core.protocol.RelayFraming
import dev.drishti.core.protocol.SignalMessage
import dev.drishti.core.protocol.SignalMessageCodec
import dev.drishti.core.protocol.SignalTypes
import dev.drishti.core.protocol.UuidWire
import java.io.IOException
import java.net.URI
import java.util.Base64
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import okio.ByteString.Companion.toByteString

/**
 * Host-side relay connection. One persistent WebSocket to `/ws/host` registers the 9-digit
 * device ID and receives `incoming` controller sessions. Each paired session gets a
 * [RelayHostSessionTransport] delivered through [incoming]; relay text frames and binary frames
 * are routed by session ID. The relay only forwards SRP text and AES-GCM ciphertext.
 */
class RelayHostConnection private constructor(
    private val webSocket: WebSocket,
    val deviceId: String,
    val enableP2P: Boolean,
    val relayHost: String,
) : AutoCloseable {
    companion object {
        const val DEFAULT_CONNECT_TIMEOUT_MS = 20_000L
        const val MAX_ACTIVE_SESSIONS = 32
        internal const val MAX_INCOMING_FRAMES = 256
        internal const val MAX_INCOMING_BYTES = 32L * 1024 * 1024

        private val defaultClient: OkHttpClient by lazy {
            OkHttpClient.Builder()
                .pingInterval(20, TimeUnit.SECONDS)
                .connectTimeout(15, TimeUnit.SECONDS)
                .readTimeout(0, TimeUnit.MILLISECONDS)
                .build()
        }

        /** Builds `ws(s)://<relay>/ws/host`, stripping `/ws/host` or `/ws/control` suffixes. */
        fun buildHostUrl(relayUrl: String): String {
            val trimmed = relayUrl.trim()
            require(trimmed.isNotEmpty()) { "Relay URL is required." }
            val withScheme = if (trimmed.contains("://")) trimmed else "${defaultRelayScheme(trimmed)}://$trimmed"
            val uri = try {
                URI(withScheme)
            } catch (e: Exception) {
                throw IllegalArgumentException("Invalid relay URL.", e)
            }
            val scheme = when (uri.scheme?.lowercase()) {
                "ws", "http" -> "ws"
                "wss", "https" -> "wss"
                else -> throw IllegalArgumentException("Relay URL must use ws:// or wss://.")
            }
            val authority = uri.rawAuthority?.takeIf { it.isNotBlank() }
                ?: throw IllegalArgumentException("Relay URL must include a host.")
            var path = (uri.rawPath ?: "").trimEnd('/')
            for (suffix in listOf("/ws/control", "/ws/host")) {
                if (path.endsWith(suffix, ignoreCase = true)) {
                    path = path.dropLast(suffix.length)
                    break
                }
            }
            val query = uri.rawQuery?.let { "?$it" } ?: ""
            return "$scheme://$authority$path/ws/host$query"
        }

        suspend fun open(
            relayUrl: String,
            deviceId: String,
            name: String,
            platform: String = "android",
            version: String = "0.1.0",
            client: OkHttpClient = defaultClient,
            connectTimeoutMs: Long = DEFAULT_CONNECT_TIMEOUT_MS,
            enableP2P: Boolean = true,
            proxyUrl: String? = null,
        ): RelayHostConnection {
            val activeClient = ProxyRules.clientWithProxy(client, proxyUrl)
            val hostUrl = buildHostUrl(relayUrl)
            val relayHost = try {
                URI(hostUrl).host
            } catch (_: Exception) {
                null
            } ?: ""
            val listener = HostListener()
            val webSocket = activeClient.newWebSocket(
                Request.Builder().url(webSocketHttpUrl(hostUrl)).build(),
                listener,
            )
            var connection: RelayHostConnection? = null
            try {
                val opened = withTimeout(connectTimeoutMs) { listener.opened.await() }
                connection = RelayHostConnection(
                    webSocket = opened,
                    deviceId = deviceId.trim(),
                    enableP2P = enableP2P,
                    relayHost = relayHost,
                )
                listener.connection = connection
                val register = SignalMessageCodec.serialize(
                    SignalMessage(
                        type = SignalTypes.REGISTER,
                        deviceId = deviceId.trim(),
                        name = name.trim().ifEmpty { "Android device" }.take(64),
                        platform = platform,
                        version = version,
                        supportsP2P = if (enableP2P) true else null,
                    ),
                )
                if (!opened.send(register)) {
                    throw RelayException("relay_unreachable", "Could not send the host registration to the relay.")
                }
                val response = withTimeout(connectTimeoutMs) { listener.registered.await() }
                connection.serverName = response.serverName
                connection.protocolVersion = response.protocolVersion
                return connection
            } catch (e: TimeoutCancellationException) {
                connection?.close()
                webSocket.cancel()
                if (!currentCoroutineContext().isActive) {
                    throw e
                }
                throw RelayException("timeout", "The relay server did not confirm the host registration.")
            } catch (e: Throwable) {
                connection?.close()
                webSocket.cancel()
                throw e
            }
        }

        internal fun normalizeSessionHex(raw: String?): String? {
            val trimmed = raw?.trim().orEmpty()
            if (trimmed.isEmpty()) {
                return null
            }
            return try {
                UuidWire.toHex32(UuidWire.fromHex32(trimmed))
            } catch (_: Exception) {
                null
            }
        }
    }

    @Volatile
    var serverName: String? = null
        internal set

    @Volatile
    var protocolVersion: Int? = null
        internal set

    private val sendMutex = Mutex()
    private val closed = AtomicBoolean(false)
    private val sessions = ConcurrentHashMap<String, RelayHostSessionTransport>()
    private val incomingChannel = Channel<RelayHostSessionTransport>(MAX_ACTIVE_SESSIONS)

    /** Newly paired controller sessions, ready for the host handshake. */
    val incoming: ReceiveChannel<RelayHostSessionTransport> = incomingChannel

    val isClosed: Boolean
        get() = closed.get()

    internal fun onText(message: SignalMessage) {
        when (message.type) {
            SignalTypes.RELAY -> {
                val sessionHex = normalizeSessionHex(message.sessionId) ?: return
                val transport = sessions[sessionHex] ?: return
                val data = message.data
                if (data.isNullOrEmpty()) {
                    return
                }
                val decoded = try {
                    Base64.getDecoder().decode(data)
                } catch (_: IllegalArgumentException) {
                    return
                }
                transport.deliver(TransportFrame.Text(String(decoded, Charsets.UTF_8)))
            }

            SignalTypes.PEER_LEFT,
            SignalTypes.CLOSE_SESSION,
            -> {
                val sessionHex = normalizeSessionHex(message.sessionId) ?: return
                sessions.remove(sessionHex)?.closeFromPeer()
            }
        }
    }

    internal fun onBinary(bytes: ByteArray) {
        val frame = RelayFraming.tryUnwrap(bytes) ?: return
        val sessionHex = UuidWire.toHex32(frame.sessionId)
        sessions[sessionHex]?.deliver(TransportFrame.Binary(frame.payload))
    }

    internal fun onIncoming(message: SignalMessage) {
        val sessionId = try {
            UuidWire.fromHex32(message.sessionId?.trim().orEmpty())
        } catch (_: Exception) {
            return
        }
        val sessionHex = UuidWire.toHex32(sessionId)
        if (sessions.size >= MAX_ACTIVE_SESSIONS || sessions.containsKey(sessionHex)) {
            sendSignalBestEffort(
                SignalMessage(
                    type = SignalTypes.CLOSE_SESSION,
                    sessionId = sessionHex,
                    reason = "host_busy",
                ),
            )
            return
        }
        val udpPort = message.udpPort?.takeIf { it in 1..65535 }
        val useP2P = enableP2P && message.p2p == true && udpPort != null && relayHost.isNotBlank()
        val transport = RelayHostSessionTransport(
            connection = this,
            sessionId = sessionId,
            controllerName = message.controllerName?.trim().orEmpty().ifEmpty { "Controller" },
            supportsP2P = useP2P,
            udpReflectorPort = if (useP2P) udpPort else null,
            relayHost = if (useP2P) relayHost else "",
        )
        if (sessions.putIfAbsent(sessionHex, transport) != null) {
            return
        }
        if (!incomingChannel.trySend(transport).isSuccess) {
            sessions.remove(sessionHex, transport)
            transport.close()
        }
    }

    internal fun removeSession(transport: RelayHostSessionTransport) {
        sessions.remove(transport.sessionHex, transport)
    }

    internal suspend fun sendSignal(message: SignalMessage) {
        if (closed.get()) {
            throw RelayException("connection_closed", "Relay connection is closed.")
        }
        val json = SignalMessageCodec.serialize(message)
        sendMutex.withLock {
            if (closed.get()) {
                throw RelayException("connection_closed", "Relay connection is closed.")
            }
            val sent = try {
                webSocket.send(json)
            } catch (e: Exception) {
                throw RelayException("connection_closed", "Relay connection failed: ${e.message}")
            }
            if (!sent) {
                throw RelayException("connection_closed", "Relay connection is closed.")
            }
        }
    }

    internal suspend fun sendBinary(frame: ByteArray) {
        if (closed.get()) {
            throw RelayException("connection_closed", "Relay connection is closed.")
        }
        val bytes = frame.toByteString()
        sendMutex.withLock {
            if (closed.get()) {
                throw RelayException("connection_closed", "Relay connection is closed.")
            }
            val sent = try {
                webSocket.send(bytes)
            } catch (e: Exception) {
                throw RelayException("connection_closed", "Relay connection failed: ${e.message}")
            }
            if (!sent) {
                throw RelayException("connection_closed", "Relay connection is closed.")
            }
        }
    }

    internal fun sendSignalBestEffort(message: SignalMessage) {
        if (closed.get()) {
            return
        }
        try {
            webSocket.send(SignalMessageCodec.serialize(message))
        } catch (_: Exception) {
            // Best effort close notice; the WebSocket close also cleans up the session.
        }
    }

    internal fun onSocketClosed() {
        if (!closed.compareAndSet(false, true)) {
            return
        }
        val active = sessions.values.toList()
        sessions.clear()
        active.forEach { it.closeFromPeer() }
        incomingChannel.close()
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) {
            return
        }
        val active = sessions.values.toList()
        sessions.clear()
        active.forEach { it.closeFromPeer() }
        incomingChannel.close()
        try {
            webSocket.close(1000, "closed")
        } catch (_: Exception) {
            // ignored
        }
    }

    private class HostListener : WebSocketListener() {
        val opened = CompletableDeferred<WebSocket>()
        val registered = CompletableDeferred<SignalMessage>()

        @Volatile
        var connection: RelayHostConnection? = null

        override fun onOpen(webSocket: WebSocket, response: Response) {
            opened.complete(webSocket)
        }

        override fun onMessage(webSocket: WebSocket, text: String) {
            val message = SignalMessageCodec.deserialize(text) ?: return
            if (!registered.isCompleted) {
                when (message.type) {
                    SignalTypes.REGISTERED -> {
                        registered.complete(message)
                        return
                    }

                    SignalTypes.REGISTER_FAILED, SignalTypes.ERROR -> {
                        registered.completeExceptionally(
                            RelayException(
                                message.code?.takeIf { it.isNotBlank() } ?: "register_failed",
                                message.message?.takeIf { it.isNotBlank() } ?: "The relay rejected host registration.",
                            ),
                        )
                        return
                    }
                }
            }
            val active = connection ?: return
            if (message.type == SignalTypes.INCOMING) {
                active.onIncoming(message)
            } else {
                active.onText(message)
            }
        }

        override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
            connection?.onBinary(bytes.toByteArray())
        }

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            try {
                webSocket.close(1000, null)
            } catch (_: Exception) {
                // ignored
            }
            handleClosed()
        }

        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
            handleClosed()
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            val error = RelayException(
                "relay_unreachable",
                "Could not reach the relay server" + (t.message?.let { ": $it" } ?: "."),
            )
            if (!opened.isCompleted) {
                opened.completeExceptionally(error)
            }
            if (!registered.isCompleted) {
                registered.completeExceptionally(error)
            }
            connection?.onSocketClosed()
        }

        private fun handleClosed() {
            if (!registered.isCompleted) {
                registered.completeExceptionally(
                    RelayException("connection_closed", "The relay connection was closed."),
                )
            }
            connection?.onSocketClosed()
        }
    }
}

/** Host-side transport for one paired controller session over the persistent host WebSocket. */
class RelayHostSessionTransport internal constructor(
    private val connection: RelayHostConnection,
    val sessionId: UUID,
    val controllerName: String,
    override val supportsP2P: Boolean = false,
    override val udpReflectorPort: Int? = null,
    override val relayHost: String = "",
) : Transport, P2PRelayEndpoint {
    internal val sessionHex: String = UuidWire.toHex32(sessionId)
    private val incoming = Channel<TransportFrame>(RelayHostConnection.MAX_INCOMING_FRAMES)
    private val incomingBytes = AtomicLong(0L)
    private val closed = AtomicBoolean(false)

    override val kind: TransportKind = TransportKind.Relay

    internal fun deliver(frame: TransportFrame) {
        if (closed.get()) {
            return
        }
        val size = frameSize(frame)
        if (incomingBytes.addAndGet(size) > RelayHostConnection.MAX_INCOMING_BYTES ||
            !incoming.trySend(frame).isSuccess
        ) {
            incomingBytes.addAndGet(-size)
            close()
        }
    }

    private fun frameSize(frame: TransportFrame): Long = when (frame) {
        is TransportFrame.Binary -> frame.data.size.toLong()
        is TransportFrame.Text -> frame.value.length.toLong() * 2L
    }

    internal fun closeFromPeer() {
        if (closed.compareAndSet(false, true)) {
            incoming.close()
        }
    }

    override suspend fun sendText(text: String) {
        if (closed.get()) {
            throw RelayException("connection_closed", "Relay session is closed.")
        }
        val encoded = Base64.getEncoder().encodeToString(text.toByteArray(Charsets.UTF_8))
        connection.sendSignal(
            SignalMessage(
                type = SignalTypes.RELAY,
                sessionId = sessionHex,
                data = encoded,
            ),
        )
    }

    override suspend fun sendBinary(data: ByteArray) {
        if (closed.get()) {
            throw RelayException("connection_closed", "Relay session is closed.")
        }
        connection.sendBinary(RelayFraming.wrap(sessionId, data))
    }

    override suspend fun receive(): TransportFrame? {
        val frame = incoming.receiveCatching().getOrNull() ?: return null
        if (incomingBytes.addAndGet(-frameSize(frame)) < 0L) {
            incomingBytes.set(0L)
        }
        return frame
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) {
            return
        }
        incoming.close()
        connection.removeSession(this)
        connection.sendSignalBestEffort(
            SignalMessage(
                type = SignalTypes.CLOSE_SESSION,
                sessionId = sessionHex,
                reason = "disconnect",
            ),
        )
    }
}
