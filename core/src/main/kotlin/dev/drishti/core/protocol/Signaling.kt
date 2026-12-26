package dev.drishti.core.protocol

import java.util.UUID
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

/** Message type names used on the relay WebSocket control channel (JSON text frames). */
object SignalTypes {
    // Host <-> server
    const val REGISTER = "register"
    const val REGISTERED = "registered"
    const val REGISTER_FAILED = "register_failed"
    const val INCOMING = "incoming"
    const val PEER_LEFT = "peer_left"

    // Controller <-> server
    const val CONNECT = "connect"
    const val SESSION_CREATED = "session_created"
    const val CONNECT_FAILED = "connect_failed"

    // Session <-> server
    const val RELAY = "relay"
    const val CLOSE_SESSION = "close_session"

    // Common
    const val ERROR = "error"
    const val INFO = "info"

    // Roles / failure codes
    const val FROM_CONTROLLER = "controller"
    const val FROM_HOST = "host"
    const val ERR_OFFLINE = "offline"
    const val ERR_ID_TAKEN = "id_taken"
    const val ERR_HOST_BUSY = "host_busy"
    const val ERR_HOST_UNREACHABLE = "host_unreachable"
    const val ERR_FORBIDDEN = "forbidden"
    const val ERR_INVALID_REQUEST = "invalid_request"
    const val ERR_SESSION_NOT_FOUND = "session_not_found"
    const val ERR_RATE_LIMITED = "rate_limited"
    const val ERR_SERVER_BUSY = "server_busy"
    const val ERR_INVALID_MESSAGE = "invalid_message"
    const val ERR_MESSAGE_TOO_LARGE = "message_too_large"
}

/** Flat signaling envelope shared by the relay server and the controller relay transport. */
@Serializable
data class SignalMessage(
    val type: String = "",
    val deviceId: String? = null,
    val name: String? = null,
    val platform: String? = null,
    val version: String? = null,
    val targetId: String? = null,
    val requestId: String? = null,
    val controllerName: String? = null,
    val sessionId: String? = null,
    val hostName: String? = null,
    val data: String? = null,
    val from: String? = null,
    val reason: String? = null,
    val code: String? = null,
    val message: String? = null,
    val serverName: String? = null,
    val protocolVersion: Int? = null,
    val onlineHosts: Int? = null,
    val activeSessions: Int? = null,
    val supportsP2P: Boolean? = null,
    val p2p: Boolean? = null,
    val udpPort: Int? = null,
)

object SignalMessageCodec {
    private val json = Json {
        encodeDefaults = false
        ignoreUnknownKeys = true
    }

    private val canonicalFields: Map<String, String> = listOf(
        "type", "deviceId", "name", "platform", "version", "targetId", "requestId",
        "controllerName", "sessionId", "hostName", "data", "from", "reason", "code",
        "message", "serverName", "protocolVersion", "onlineHosts", "activeSessions",
        "supportsP2P", "p2p", "udpPort",
    ).associateBy { it.lowercase() }

    fun serialize(message: SignalMessage): String =
        json.encodeToString(SignalMessage.serializer(), message)

    fun deserialize(jsonText: String): SignalMessage? {
        return try {
            val element = json.parseToJsonElement(jsonText)
            if (element !is JsonObject) {
                return null
            }
            val normalized = JsonObject(
                element.entries.associate { (key, value) ->
                    (canonicalFields[key.lowercase()] ?: key) to value
                },
            )
            json.decodeFromJsonElement(SignalMessage.serializer(), normalized)
        } catch (_: Exception) {
            null
        }
    }
}

/** Binary relay framing helpers: [16-byte .NET session GUID][opaque encrypted payload]. */
object RelayFraming {
    const val SESSION_ID_LENGTH = 16

    fun wrap(sessionId: UUID, payload: ByteArray): ByteArray {
        val output = ByteArray(SESSION_ID_LENGTH + payload.size)
        UuidWire.toDotNetBytes(sessionId).copyInto(output, 0)
        payload.copyInto(output, SESSION_ID_LENGTH)
        return output
    }

    fun tryUnwrap(frame: ByteArray): Unwrapped? {
        if (frame.size < SESSION_ID_LENGTH) {
            return null
        }
        val sessionId = UuidWire.fromDotNetBytes(frame, 0)
        val payload = frame.copyOfRange(SESSION_ID_LENGTH, frame.size)
        return Unwrapped(sessionId, payload)
    }

    data class Unwrapped(val sessionId: UUID, val payload: ByteArray)
}
