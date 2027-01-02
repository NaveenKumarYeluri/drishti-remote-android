package dev.drishti.core.protocol

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

/** Well-known values for [ControlMessage.type]. */
object ControlTypes {
    // Controller -> Host
    const val HELLO = "hello"
    const val SELECT_DISPLAY = "select_display"
    const val SET_STREAM = "set_stream"
    const val MOUSE_MOVE = "mouse_move"
    const val MOUSE_BUTTON = "mouse_button"
    const val MOUSE_WHEEL = "mouse_wheel"
    const val KEY = "key"
    const val TEXT = "text"
    const val CLIPBOARD_GET = "clipboard_get"
    const val CLIPBOARD_SET = "clipboard_set"
    const val PING = "ping"
    const val DISCONNECT = "disconnect"
    const val FILE_START = "file_start"
    const val FILE_COMPLETE = "file_complete"
    const val FILE_CANCEL = "file_cancel"

    // Controller <-> Host: encrypted in-session chat
    const val CHAT = "chat"

    // Host -> Controller
    const val ACCEPTED = "accepted"
    const val REJECTED = "rejected"
    const val SESSION_INFO = "session_info"
    const val PONG = "pong"
    const val CLIPBOARD = "clipboard"
    const val NOTICE = "notice"
    const val ERROR = "error"
    const val FILE_ACCEPT = "file_accept"
    const val FILE_DONE = "file_done"
    const val FILE_ERROR = "file_error"

    // Host -> Controller: host-initiated file transfer
    const val HOST_FILE_START = "host_file_start"
    const val HOST_FILE_COMPLETE = "host_file_complete"
    const val HOST_FILE_CANCEL = "host_file_cancel"

    // Controller -> Host: responses to a host-initiated file transfer
    const val HOST_FILE_ACCEPT = "host_file_accept"
    const val HOST_FILE_REJECT = "host_file_reject"
    const val HOST_FILE_DONE = "host_file_done"
    const val HOST_FILE_ERROR = "host_file_error"

    const val AUTH_CODE = "code"
    const val AUTH_PASSWORD = "password"
}

object MouseButtons {
    const val LEFT = "left"
    const val RIGHT = "right"
    const val MIDDLE = "middle"
}

@Serializable
data class DisplayInfo(
    val index: Int = 0,
    val name: String = "",
    val x: Int = 0,
    val y: Int = 0,
    val width: Int = 0,
    val height: Int = 0,
    val primary: Boolean = false,
) {
    val label: String
        get() = "${if (primary) "Primary" else "Display ${index + 1}"} \u2014 ${width}\u00D7${height}"
}

/**
 * Flat, nullable-field control DTO used for every JSON control message. Keeping one tolerant
 * shape makes the wire format resilient to additive fields across protocol versions.
 */
@Serializable
data class ControlMessage(
    val type: String = "",

    // hello / session_info / generic identity
    val name: String? = null,
    val version: String? = null,
    val hostName: String? = null,
    val platform: String? = null,
    val auth: String? = null,

    // session_info
    val displays: List<DisplayInfo>? = null,
    val viewOnly: Boolean? = null,
    val supportsClipboard: Boolean? = null,
    val supportsFileTransfer: Boolean? = null,
    val supportsAudio: Boolean? = null,
    val supportsMicrophone: Boolean? = null,
    val supportsControllerMicrophone: Boolean? = null,
    val audioCodec: String? = null,
    val protocolVersion: Int? = null,

    // display + stream control
    val display: Int? = null,
    val maxFps: Int? = null,
    val quality: Int? = null,
    val scale: Double? = null,
    val paused: Boolean? = null,

    // input
    val nx: Double? = null,
    val ny: Double? = null,
    val button: String? = null,
    val down: Boolean? = null,
    val vk: Int? = null,
    val extended: Boolean? = null,
    val text: String? = null,
    val delta: Int? = null,

    // ping / pong
    val id: Int? = null,
    val timestampMs: Long? = null,
    val hostTimeMs: Long? = null,

    // clipboard / notice / error / rejection
    val reason: String? = null,
    val message: String? = null,
    val level: String? = null,

    // file transfer
    val transferId: String? = null,
    val fileName: String? = null,
    val fileSize: Long? = null,
    val resumeKey: String? = null,
    val resumeOffset: Long? = null,

    // clipboard file sync (file_start / host_file_start): files of one copy batch share a group
    val clipboardGroup: String? = null,
    val clipboardLast: Boolean? = null,

    // in-session chat (chat)
    val chatText: String? = null,
)

object ControlMessageCodec {
    private val json = Json {
        encodeDefaults = false
        ignoreUnknownKeys = true
    }

    // Canonical camelCase field names; lookup is lowercase so "ID", "hostName" and "HostName" all decode.
    private val canonicalFields: Map<String, String> = listOf(
        "type", "name", "version", "hostName", "platform", "auth",
        "displays", "viewOnly", "supportsClipboard", "supportsFileTransfer", "supportsAudio",
        "supportsMicrophone", "supportsControllerMicrophone", "audioCodec", "protocolVersion",
        "display", "maxFps", "quality", "scale", "paused",
        "nx", "ny", "button", "down", "vk", "extended", "text", "delta",
        "id", "timestampMs", "hostTimeMs",
        "reason", "message", "level",
        "transferId", "fileName", "fileSize", "resumeKey", "resumeOffset",
        "clipboardGroup", "clipboardLast", "chatText",
    ).associateBy { it.lowercase() }

    fun serialize(message: ControlMessage): String =
        json.encodeToString(ControlMessage.serializer(), message)

    fun serializeToUtf8(message: ControlMessage): ByteArray =
        serialize(message).toByteArray(Charsets.UTF_8)

    fun deserialize(utf8: ByteArray): ControlMessage? =
        deserialize(utf8.toString(Charsets.UTF_8))

    fun deserialize(jsonText: String): ControlMessage? {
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
            json.decodeFromJsonElement(ControlMessage.serializer(), normalized)
        } catch (_: Exception) {
            null
        }
    }
}
