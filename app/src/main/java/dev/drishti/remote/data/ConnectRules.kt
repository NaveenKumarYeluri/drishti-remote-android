package dev.drishti.remote.data

import dev.drishti.core.crypto.OneTimeCode
import dev.drishti.core.session.HandshakeErrors
import dev.drishti.core.transport.RelayException
import dev.drishti.core.transport.RelaySession
import dev.drishti.core.transport.TcpTransport
import java.io.IOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

/** A parsed direct/LAN TCP endpoint. */
data class DirectAddress(val host: String, val port: Int) {
    val label: String
        get() = if (host.contains(':')) "[$host]:$port" else "$host:$port"
}

/** A user-facing connection failure with a stable code for diagnostics/history. */
data class ConnectFailure(val code: String?, val message: String)

/**
 * Pure validation and user-message rules for the Connect screen. Ported from the Windows
 * controller's `EndpointParser`/`ControllerErrors` so both apps accept the same inputs.
 */
object ConnectRules {
    const val DEFAULT_DIRECT_PORT: Int = TcpTransport.DEFAULT_PORT
    const val DEVICE_ID_LENGTH: Int = 9

    fun isValidDeviceId(input: String?): Boolean {
        val value = input?.trim().orEmpty()
        return value.length == DEVICE_ID_LENGTH && value.all { it in '0'..'9' }
    }

    /**
     * Parses `host`, `host:port`, `[ipv6]:port`, `tcp://host:port` or `drishti://host:port`.
     * A bare IPv6 address or bare host uses [defaultPort]. Returns null for invalid input.
     */
    fun parseDirectAddress(input: String?, defaultPort: Int = DEFAULT_DIRECT_PORT): DirectAddress? {
        if (input.isNullOrBlank()) {
            return null
        }
        var value = input.trim()
        val schemeIndex = value.indexOf("://")
        if (schemeIndex >= 0) {
            val scheme = value.substring(0, schemeIndex).lowercase()
            if (scheme !in setOf("tcp", "drishti", "drishti-direct")) {
                return null
            }
            value = value.substring(schemeIndex + 3)
        }
        if (value.isEmpty() || value.any { it.isWhitespace() }) {
            return null
        }

        val hostPart: String
        var portPart: String? = null
        if (value.startsWith("[")) {
            val close = value.indexOf(']')
            if (close < 2) {
                return null
            }
            hostPart = value.substring(1, close)
            val rest = value.substring(close + 1)
            if (rest.isNotEmpty()) {
                if (!rest.startsWith(":")) {
                    return null
                }
                portPart = rest.substring(1)
            }
        } else {
            val firstColon = value.indexOf(':')
            val lastColon = value.lastIndexOf(':')
            if (firstColon >= 0 && firstColon == lastColon) {
                hostPart = value.substring(0, firstColon)
                portPart = value.substring(firstColon + 1)
            } else {
                // A bare IPv6 address (multiple colons) uses the default port.
                hostPart = value
            }
        }

        if (hostPart.isEmpty() || hostPart.length > 253) {
            return null
        }
        var port = defaultPort
        if (portPart != null) {
            val parsed = portPart.toIntOrNull() ?: return null
            if (parsed !in 1..65535) {
                return null
            }
            port = parsed
        }
        return DirectAddress(hostPart, port)
    }

    /** Returns the normalized `/ws/control` URL, or null when the relay URL is invalid. */
    fun normalizeRelayUrl(input: String?): String? {
        if (input.isNullOrBlank()) {
            return null
        }
        return try {
            RelaySession.buildControlUrl(input)
        } catch (_: Exception) {
            null
        }
    }

    fun relayUrlError(input: String?): String? =
        if (normalizeRelayUrl(input) == null) {
            "Enter a valid relay URL, for example wss://relay.example.com."
        } else {
            null
        }

    /** Client-side credential check; the host still verifies the secret itself. */
    fun normalizeRelayBaseUrl(input: String?): String? {
        val control = normalizeRelayUrl(input) ?: return null
        val marker = control.indexOf("/ws/control", ignoreCase = true)
        return if (marker >= 0) {
            control.substring(0, marker).trimEnd('/')
        } else {
            control.trimEnd('/')
        }
    }

    fun validateSecret(authMode: String, secret: String): String? {
        if (authMode == dev.drishti.core.protocol.ControlTypes.AUTH_CODE) {
            return if (OneTimeCode.normalize(secret).length == OneTimeCode.LENGTH) {
                null
            } else {
                "Enter the complete 8-character security code shown on the remote device."
            }
        }
        return if (secret.isBlank()) "Enter the unattended password." else null
    }

    /** Stable id used to replace an existing saved device when reconnecting to the same target. */
    fun savedDeviceId(
        route: ConnectionRoute,
        address: DirectAddress?,
        deviceId: String,
        relayUrl: String,
    ): String = when (route) {
        ConnectionRoute.Relay ->
            "relay:${deviceId.trim()}@${relayUrl.trim().lowercase()}"
        ConnectionRoute.Direct, ConnectionRoute.Lan -> {
            val target = address ?: DirectAddress("", DEFAULT_DIRECT_PORT)
            "direct:${target.host.lowercase()}:${target.port}"
        }
    }
}

/** Maps relay, socket and handshake failures to short user-facing messages. */
object ConnectErrors {
    const val INVALID_REQUEST = "invalid_request"
    const val CONNECT_FAILED = "connect_failed"
    const val RELAY_UNREACHABLE = "relay_unreachable"
    const val TIMEOUT = "timeout"
    const val OFFLINE = "offline"
    const val HOST_BUSY = "host_busy"
    const val HOST_UNREACHABLE = "host_unreachable"
    const val RATE_LIMITED = "rate_limited"
    const val SERVER_BUSY = "server_busy"
    const val MESSAGE_TOO_LARGE = "message_too_large"
    const val RELAY_PAUSED = "relay_paused"
    const val CONNECTION_CLOSED = "connection_closed"
    const val CONNECT_FAILED_MESSAGE =
        "Could not reach that device. Make sure Drishti Remote is open on the host and the address or port is correct."

    fun toUserMessage(code: String?, detail: String? = null): String {
        val extra = detail?.takeIf { it.isNotBlank() }
        return when (code) {
            INVALID_REQUEST -> extra ?: "Check the remote ID or address and try again."
            CONNECT_FAILED -> extra ?: CONNECT_FAILED_MESSAGE
            RELAY_UNREACHABLE -> extra
                ?: "Could not reach the relay server. Check the relay URL and your internet connection."
            TIMEOUT -> extra ?: "The connection timed out. Check the address and network, then try again."
            OFFLINE -> "That device is offline or does not exist on this relay. Check the 9-digit ID and make sure the host is online."
            HOST_BUSY -> "That device already has the maximum number of active sessions. Try again in a moment."
            HOST_UNREACHABLE -> extra
                ?: "The host could not be reached through the relay. Make sure it is still online."
            RATE_LIMITED -> "Too many connection attempts. Wait a moment, then try again."
            SERVER_BUSY -> "The relay server is busy. Try again in a moment."
            MESSAGE_TOO_LARGE -> "The connection request was too large for the relay server."
            RELAY_PAUSED -> "The relay server is paused. Try again later or ask the host to resume it."
            else -> extra ?: HandshakeErrors.toUserMessage(code)
        }
    }

    fun fromThrowable(error: Throwable, target: String? = null): ConnectFailure {
        val targetLabel = target?.takeIf { it.isNotBlank() } ?: "the host"
        return when (error) {
            is RelayException -> {
                val code = error.code
                ConnectFailure(code, toUserMessage(code, error.message))
            }

            is UnknownHostException -> ConnectFailure(
                CONNECT_FAILED,
                "Could not find $targetLabel. Check the address and network.",
            )

            is SocketTimeoutException -> ConnectFailure(
                TIMEOUT,
                "Timed out connecting to $targetLabel. Check the address, port, and that the host is accepting connections.",
            )

            is ConnectException -> ConnectFailure(
                CONNECT_FAILED,
                "Could not reach $targetLabel. Make sure Drishti Remote is open on the host and accepting connections.",
            )

            is NoRouteToHostException -> ConnectFailure(
                CONNECT_FAILED,
                "No route to $targetLabel. Check that this device is on the same network.",
            )

            is IllegalArgumentException -> ConnectFailure(
                INVALID_REQUEST,
                error.message?.takeIf { it.isNotBlank() } ?: "Check the remote ID or address and try again.",
            )

            is IOException -> ConnectFailure(
                CONNECT_FAILED,
                "Could not reach $targetLabel. " +
                    (error.message?.takeIf { it.isNotBlank() } ?: "Check the address and network."),
            )

            else -> ConnectFailure(
                CONNECT_FAILED,
                error.message?.takeIf { it.isNotBlank() } ?: CONNECT_FAILED_MESSAGE,
            )
        }
    }
}
