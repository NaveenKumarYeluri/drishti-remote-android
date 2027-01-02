package dev.drishti.core.net

import dev.drishti.core.crypto.OneTimeCode
import dev.drishti.core.transport.RelaySession
import dev.drishti.core.transport.TcpTransport
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.nio.charset.StandardCharsets

/**
 * Parsed or outgoing `drishti-pair://v1?...` pairing link used for QR-code pairing, deep links,
 * and copy-paste sharing. Never carries unattended passwords; the rotating one-time code is opt-in.
 */
data class PairingInfo(
    val deviceId: String? = null,
    val name: String? = null,
    val relayUrl: String? = null,
    val directAddress: String? = null,
    val code: String? = null,
)

/** Builds and validates `drishti-pair://v1` URIs shared across Windows, Linux, and Android. */
object PairingLink {
    const val SCHEME = "drishti-pair"
    const val VERSION_HOST = "v1"
    const val MAX_URI_LENGTH = 512

    fun build(info: PairingInfo, includeCode: Boolean = false): String {
        val id = info.deviceId?.trim()
        val hasId = !id.isNullOrEmpty() && isValidDeviceId(id)

        val direct = info.directAddress?.let { normalizeDirectAddress(it) }
        require(hasId || direct != null) {
            "Pairing link requires a valid 9-digit device ID or direct address."
        }

        val parts = ArrayList<String>(5)
        if (hasId) {
            parts.add("id=" + encodeQueryValue(id!!))
        }

        val name = sanitizeName(info.name)
        if (name.isNotEmpty()) {
            parts.add("name=" + encodeQueryValue(name))
        }

        val relay = info.relayUrl?.let { normalizeRelayBaseUrl(it) }
        if (relay != null) {
            parts.add("relay=" + encodeQueryValue(relay))
        }

        if (direct != null) {
            parts.add("direct=" + encodeQueryValue(direct))
        }

        if (includeCode) {
            val code = OneTimeCode.normalize(info.code)
            if (code.length == OneTimeCode.LENGTH) {
                parts.add("code=" + encodeQueryValue(code))
            }
        }

        return "$SCHEME://$VERSION_HOST?${parts.joinToString("&")}"
    }

    fun tryParse(raw: String?): PairingInfo? {
        if (raw.isNullOrBlank()) {
            return null
        }

        val trimmed = raw.trim()
        if (trimmed.length > MAX_URI_LENGTH) {
            return null
        }

        val uri = try {
            URI(trimmed)
        } catch (_: Exception) {
            return null
        }

        if (!SCHEME.equals(uri.scheme, ignoreCase = true) ||
            !VERSION_HOST.equals(uri.host, ignoreCase = true)
        ) {
            return null
        }

        var deviceId: String? = null
        var name: String? = null
        var relayUrl: String? = null
        var directAddress: String? = null
        var code: String? = null

        val query = uri.rawQuery.orEmpty()
        if (query.isNotEmpty()) {
            for (pair in query.split('&')) {
                if (pair.isEmpty()) continue
                val eq = pair.indexOf('=')
                if (eq <= 0) continue

                val key = pair.substring(0, eq).lowercase()
                val rawValue = pair.substring(eq + 1)
                val value = try {
                    URLDecoder.decode(rawValue, StandardCharsets.UTF_8.name())
                } catch (_: Exception) {
                    return null
                }

                when (key) {
                    "id" -> {
                        val candidateId = value.trim()
                        if (!isValidDeviceId(candidateId)) return null
                        deviceId = candidateId
                    }

                    "name" -> {
                        val sanitized = sanitizeName(value)
                        if (sanitized.isNotEmpty()) {
                            name = sanitized
                        }
                    }

                    "relay" -> {
                        val parsed = normalizeRelayBaseUrl(value) ?: return null
                        relayUrl = parsed
                    }

                    "direct" -> {
                        val parsed = normalizeDirectAddress(value) ?: return null
                        directAddress = parsed
                    }

                    "code" -> {
                        val normalizedCode = OneTimeCode.normalize(value)
                        if (normalizedCode.length != OneTimeCode.LENGTH) return null
                        if (!normalizedCode.all { it in 'A'..'Z' || it in '0'..'9' }) return null
                        code = normalizedCode
                    }

                    "password", "pass", "secret" -> {
                        // Never accept plaintext unattended passwords in pairing URIs.
                        return null
                    }
                }
            }
        }

        if (deviceId == null && directAddress == null) {
            return null
        }

        return PairingInfo(
            deviceId = deviceId,
            name = name,
            relayUrl = relayUrl,
            directAddress = directAddress,
            code = code,
        )
    }

    private fun isValidDeviceId(value: String): Boolean =
        value.length == 9 && value.all { it in '0'..'9' }

    private fun encodeQueryValue(value: String): String =
        URLEncoder.encode(value, StandardCharsets.UTF_8.name()).replace("+", "%20")

    private fun normalizeRelayBaseUrl(raw: String): String? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        val control = try {
            RelaySession.buildControlUrl(trimmed)
        } catch (_: Exception) {
            return null
        }
        val marker = control.indexOf("/ws/control", ignoreCase = true)
        return (if (marker >= 0) control.substring(0, marker) else control).trimEnd('/')
    }

    private fun normalizeDirectAddress(raw: String, defaultPort: Int = TcpTransport.DEFAULT_PORT): String? {
        var value = raw.trim()
        if (value.isEmpty()) return null
        val schemeIndex = value.indexOf("://")
        if (schemeIndex >= 0) {
            val scheme = value.substring(0, schemeIndex).lowercase()
            if (scheme !in setOf("tcp", "drishti", "drishti-direct")) return null
            value = value.substring(schemeIndex + 3)
        }
        if (value.isEmpty() || value.any { it.isWhitespace() }) return null

        val hostPart: String
        var portPart: String? = null
        if (value.startsWith("[")) {
            val close = value.indexOf(']')
            if (close < 2) return null
            hostPart = value.substring(1, close)
            val rest = value.substring(close + 1)
            if (rest.isNotEmpty()) {
                if (!rest.startsWith(":")) return null
                portPart = rest.substring(1)
            }
        } else {
            val firstColon = value.indexOf(':')
            val lastColon = value.lastIndexOf(':')
            if (firstColon >= 0 && firstColon == lastColon) {
                hostPart = value.substring(0, firstColon)
                portPart = value.substring(firstColon + 1)
            } else {
                hostPart = value
            }
        }

        if (hostPart.isEmpty() || hostPart.length > 253) return null
        var port = defaultPort
        if (portPart != null) {
            val parsed = portPart.toIntOrNull() ?: return null
            if (parsed !in 1..65535) return null
            port = parsed
        }
        return if (hostPart.contains(':')) "[$hostPart]:$port" else "$hostPart:$port"
    }

    private fun sanitizeName(value: String?): String {
        if (value.isNullOrBlank()) return ""
        val builder = StringBuilder(minOf(value.length, 64))
        for (ch in value) {
            if (Character.isISOControl(ch) ||
                ch == '\u061C' ||
                ch == '\u200E' ||
                ch == '\u200F' ||
                ch in '\u202A'..'\u202E' ||
                ch in '\u2066'..'\u2069'
            ) {
                continue
            }
            builder.append(ch)
            if (builder.length >= 64) break
        }
        return builder.toString().trim()
    }
}
