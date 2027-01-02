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
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.channels.Channel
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
 * Controller-side relay transport. One WebSocket to `<relay>/ws/control` carries a single
 * relayed session:
 *
 * - open: send `connect {targetId, requestId, controllerName}`, await `session_created`.
 * - text frames: `{"type":"relay","sessionId":"<32hex>","data":"<base64 of UTF-8 text>"}`.
 * - binary frames: `[16-byte .NET GUID session id][sealed packet]`.
 * - close: send `close_session`, then close the WebSocket.
 *
 * The relay only ever sees SRP messages and AES-GCM ciphertext.
 */
class RelaySession private constructor(
    private val webSocket: WebSocket,
    val sessionId: UUID,
    val hostName: String,
    private val listener: ControllerListener,
    override val supportsP2P: Boolean,
    override val udpReflectorPort: Int?,
    override val relayHost: String,
) : Transport, P2PRelayEndpoint {
    companion object {
        const val DEFAULT_CONNECT_TIMEOUT_MS = 20_000L
        private const val MAX_INCOMING_FRAMES = 256
        private const val MAX_INCOMING_BYTES = 32L * 1024 * 1024

        private val defaultClient: OkHttpClient by lazy {
            OkHttpClient.Builder()
                .pingInterval(20, TimeUnit.SECONDS)
                .connectTimeout(15, TimeUnit.SECONDS)
                .readTimeout(0, TimeUnit.MILLISECONDS)
                .build()
        }

        /**
         * Relay URLs are configured as the server base (ws://host:47800); controllers always use
         * `/ws/control`. A trailing `/ws/host` or `/ws/control` is stripped first, and
         * `http(s)://` is mapped to `ws(s)://`.
         */
        fun buildControlUrl(relayUrl: String): String {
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
            for (suffix in listOf("/ws/host", "/ws/control")) {
                if (path.endsWith(suffix, ignoreCase = true)) {
                    path = path.dropLast(suffix.length)
                    break
                }
            }
            val query = uri.rawQuery?.let { "?$it" } ?: ""
            return "$scheme://$authority$path/ws/control$query"
        }

        /**
         * Opens a relayed session to [targetId] (the host's 9-digit device ID).
         * Throws [RelayException] with a stable code such as `offline`, `host_busy`,
         * `rate_limited`, `timeout`, `relay_unreachable` or `protocol_error`.
         */
        suspend fun open(
            relayUrl: String,
            targetId: String,
            controllerName: String,
            client: OkHttpClient = defaultClient,
            connectTimeoutMs: Long = DEFAULT_CONNECT_TIMEOUT_MS,
            enableP2P: Boolean = true,
            proxyUrl: String? = null,
        ): RelaySession {
            val activeClient = ProxyRules.clientWithProxy(client, proxyUrl)
            val target = targetId.trim()
            require(target.isNotEmpty()) { "Target device ID is required." }
            val controlUrl = buildControlUrl(relayUrl)
            val relayHost = try {
                URI(controlUrl).host
            } catch (_: Exception) {
                null
            } ?: throw RelayException("relay_unreachable", "Could not determine the relay host.")
            val name = controllerName.trim().ifEmpty { "Controller" }
            val requestId = UUID.randomUUID().toString().replace("-", "")
            val listener = ControllerListener()
            val webSocket = activeClient.newWebSocket(
                Request.Builder().url(webSocketHttpUrl(controlUrl)).build(),
                listener,
            )
            try {
                val openSocket = withTimeout(connectTimeoutMs) { listener.opened.await() }
                val connectJson = SignalMessageCodec.serialize(
                    SignalMessage(
                        type = SignalTypes.CONNECT,
                        requestId = requestId,
                        targetId = target,
                        controllerName = name,
                        supportsP2P = if (enableP2P) true else null,
                    ),
                )
                if (!openSocket.send(connectJson)) {
                    throw RelayException("relay_unreachable", "Could not send the connection request to the relay server.")
                }
                val response = withTimeout(connectTimeoutMs) { listener.connectResult.await() }
                return when (response.type) {
                    SignalTypes.SESSION_CREATED -> {
                        val sessionHex = response.sessionId?.trim()
                            ?: throw RelayException("protocol_error", "The relay server returned an invalid session ID.")
                        val sessionId = try {
                            UuidWire.fromHex32(sessionHex)
                        } catch (_: IllegalArgumentException) {
                            throw RelayException("protocol_error", "The relay server returned an invalid session ID.")
                        }
                        listener.expectedSessionIdHex = UuidWire.toHex32(sessionId)
                        val udpPort = response.udpPort?.takeIf { it in 1..65535 }
                        RelaySession(
                            webSocket = openSocket,
                            sessionId = sessionId,
                            hostName = response.hostName?.takeIf { it.isNotBlank() } ?: "Remote PC",
                            listener = listener,
                            supportsP2P = enableP2P && response.p2p == true && udpPort != null,
                            udpReflectorPort = udpPort,
                            relayHost = relayHost,
                        )
                    }

                    SignalTypes.CONNECT_FAILED -> throw RelayException(
                        response.code ?: "connect_failed",
                        response.message ?: "The connection request failed.",
                    )

                    else -> throw RelayException("protocol_error", "The relay server returned an unexpected response.")
                }
            } catch (e: TimeoutCancellationException) {
                webSocket.cancel()
                listener.incoming.close()
                if (!currentCoroutineContext().isActive) {
                    throw e
                }
                throw RelayException("timeout", "The relay server did not respond to the connection request.")
            } catch (e: Throwable) {
                webSocket.cancel()
                listener.incoming.close()
                throw e
            }
        }
    }

    override val kind: TransportKind = TransportKind.Relay

    private val sendMutex = Mutex()
    private val closed = AtomicBoolean(false)
    private val sessionIdHex: String = UuidWire.toHex32(sessionId)

    override suspend fun sendText(text: String) {
        val encoded = Base64.getEncoder().encodeToString(text.toByteArray(Charsets.UTF_8))
        val json = SignalMessageCodec.serialize(
            SignalMessage(
                type = SignalTypes.RELAY,
                sessionId = sessionIdHex,
                data = encoded,
            ),
        )
        sendWithLock { webSocket.send(json) }
    }

    override suspend fun sendBinary(data: ByteArray) {
        val frame = RelayFraming.wrap(sessionId, data)
        sendWithLock { webSocket.send(frame.toByteString()) }
    }

    private suspend fun sendWithLock(send: () -> Boolean) {
        if (closed.get()) {
            throw RelayException("connection_closed", "Relay connection is closed.")
        }
        sendMutex.withLock {
            if (closed.get()) {
                throw RelayException("connection_closed", "Relay connection is closed.")
            }
            val sent = try {
                send()
            } catch (e: Exception) {
                throw RelayException("connection_closed", "Relay connection failed: ${e.message}")
            }
            if (!sent) {
                throw RelayException("connection_closed", "Relay connection is closed.")
            }
        }
    }

    override suspend fun receive(): TransportFrame? {
        val frame = listener.incoming.receiveCatching().getOrNull() ?: return null
        listener.releaseBytes(frame)
        return frame
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) {
            return
        }
        try {
            val json = SignalMessageCodec.serialize(
                SignalMessage(
                    type = SignalTypes.CLOSE_SESSION,
                    sessionId = sessionIdHex,
                    reason = "disconnect",
                ),
            )
            webSocket.send(json)
        } catch (_: Exception) {
            // Best effort: the server also cleans up sessions when the WebSocket closes.
        }
        try {
            webSocket.close(1000, "closed")
        } catch (_: Exception) {
            // ignored
        }
        listener.incoming.close()
    }

    internal class ControllerListener : WebSocketListener() {
        val opened = CompletableDeferred<WebSocket>()
        val connectResult = CompletableDeferred<SignalMessage>()
        val incoming = Channel<TransportFrame>(MAX_INCOMING_FRAMES)
        private val incomingBytes = AtomicLong(0L)

        @Volatile
        var expectedSessionIdHex: String? = null

        fun releaseBytes(frame: TransportFrame) {
            val updated = incomingBytes.addAndGet(-frameSize(frame))
            if (updated < 0L) {
                incomingBytes.set(0L)
            }
        }

        private fun enqueue(webSocket: WebSocket, frame: TransportFrame) {
            val size = frameSize(frame)
            if (incomingBytes.addAndGet(size) > MAX_INCOMING_BYTES || !incoming.trySend(frame).isSuccess) {
                incomingBytes.addAndGet(-size)
                incoming.close()
                try {
                    webSocket.close(1008, "buffer overflow")
                } catch (_: Exception) {
                    // ignored
                }
            }
        }

        private fun frameSize(frame: TransportFrame): Long = when (frame) {
            is TransportFrame.Binary -> frame.data.size.toLong()
            is TransportFrame.Text -> frame.value.length.toLong() * 2L
        }

        override fun onOpen(webSocket: WebSocket, response: Response) {
            opened.complete(webSocket)
        }

        override fun onMessage(webSocket: WebSocket, text: String) {
            val message = SignalMessageCodec.deserialize(text) ?: return
            when (message.type) {
                SignalTypes.SESSION_CREATED -> {
                    // Remember the session id before resuming open() so early frames are routed.
                    message.sessionId?.let { raw ->
                        try {
                            expectedSessionIdHex = UuidWire.toHex32(UuidWire.fromHex32(raw))
                        } catch (_: IllegalArgumentException) {
                            // Invalid id is reported by open() as protocol_error.
                        }
                    }
                    connectResult.complete(message)
                }

                SignalTypes.CONNECT_FAILED -> connectResult.complete(message)

                SignalTypes.RELAY -> {
                    val expected = expectedSessionIdHex ?: return
                    val sid = message.sessionId ?: return
                    if (!sid.replace("-", "").equals(expected, ignoreCase = true)) return
                    val data = message.data
                    if (data.isNullOrEmpty()) return
                    val raw = try {
                        Base64.getDecoder().decode(data)
                    } catch (_: IllegalArgumentException) {
                        return
                    }
                    enqueue(webSocket, TransportFrame.Text(String(raw, Charsets.UTF_8)))
                }

                SignalTypes.PEER_LEFT -> {
                    val expected = expectedSessionIdHex
                    val sid = message.sessionId
                    if (expected == null || sid == null || sid.replace("-", "").equals(expected, ignoreCase = true)) {
                        incoming.close()
                    }
                }

                SignalTypes.ERROR -> {
                    if (!connectResult.isCompleted) {
                        connectResult.complete(
                            SignalMessage(
                                type = SignalTypes.CONNECT_FAILED,
                                code = message.code,
                                message = message.message,
                            ),
                        )
                    }
                }

                else -> Unit
            }
        }

        override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
            val expected = expectedSessionIdHex ?: return
            val frame = RelayFraming.tryUnwrap(bytes.toByteArray()) ?: return
            if (!UuidWire.toHex32(frame.sessionId).equals(expected, ignoreCase = true)) return
            enqueue(webSocket, TransportFrame.Binary(frame.payload))
        }

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            try {
                webSocket.close(1000, null)
            } catch (_: Exception) {
                // ignored
            }
            incoming.close()
            if (!connectResult.isCompleted) {
                connectResult.completeExceptionally(
                    RelayException("connection_closed", "The relay connection was closed."),
                )
            }
        }

        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
            incoming.close()
            if (!connectResult.isCompleted) {
                connectResult.completeExceptionally(
                    RelayException("connection_closed", "The relay connection was closed."),
                )
            }
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            val error = RelayException(
                "relay_unreachable",
                "Could not reach the relay server" + (t.message?.let { ": $it" } ?: "."),
            )
            if (!opened.isCompleted) {
                opened.completeExceptionally(error)
            }
            if (!connectResult.isCompleted) {
                connectResult.completeExceptionally(error)
            }
            incoming.close()
        }
    }
}
