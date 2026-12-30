package dev.drishti.remote.data

import java.net.Inet4Address
import java.net.NetworkInterface
import java.security.SecureRandom
import java.util.Locale

/** Pure rules for the Android host: device ID, host name, port, relay URL and local addresses. */
object HostRules {
    const val DEFAULT_PORT = 47821
    const val MIN_PORT = 1024
    const val MAX_PORT = 65535
    const val DEVICE_ID_LENGTH = 9
    const val MAX_HOST_NAME_LENGTH = 64
    const val MAX_RELAY_URL_LENGTH = 512

    /** Longest-side capture caps offered in the Host tab (pixels). */
    val CAPTURE_MAX_DIMENSION_OPTIONS = listOf(1280, 1920, 2560)
    const val DEFAULT_CAPTURE_MAX_DIMENSION = 1920

    fun normalizeCaptureMaxDimension(value: Int?): Int {
        val raw = value ?: DEFAULT_CAPTURE_MAX_DIMENSION
        return CAPTURE_MAX_DIMENSION_OPTIONS.minByOrNull { kotlin.math.abs(it - raw) }
            ?: DEFAULT_CAPTURE_MAX_DIMENSION
    }

    private val random = SecureRandom()

    fun generateDeviceId(): String =
        (100_000_000 + random.nextInt(900_000_000)).toString()

    fun isValidDeviceId(raw: String?): Boolean {
        val value = raw?.trim().orEmpty()
        return value.length == DEVICE_ID_LENGTH && value.all { it in '0'..'9' }
    }

    fun formatDeviceId(raw: String?): String {
        val value = raw?.trim().orEmpty()
        return if (value.length == DEVICE_ID_LENGTH) {
            "${value.substring(0, 3)} ${value.substring(3, 6)} ${value.substring(6)}"
        } else {
            value
        }
    }

    fun normalizeHostName(raw: String?, fallback: String = "Android device"): String {
        val trimmed = raw?.trim().orEmpty()
        val safeFallback = fallback.trim().ifEmpty { "Android device" }
        return (trimmed.ifEmpty { safeFallback }).take(MAX_HOST_NAME_LENGTH)
    }

    fun normalizePort(port: Int?): Int =
        if (port != null && port in MIN_PORT..MAX_PORT) port else DEFAULT_PORT

    fun parsePort(raw: String?): Int? {
        val value = raw?.trim()?.toIntOrNull() ?: return null
        return value.takeIf { it in MIN_PORT..MAX_PORT }
    }

    fun portError(raw: String?): String? =
        if (parsePort(raw) == null) {
            "Enter a port between $MIN_PORT and $MAX_PORT (default $DEFAULT_PORT)."
        } else {
            null
        }

    /**
     * Empty input means "do not connect to a relay" and returns "". Otherwise normalizes to a
     * ws:// or wss:// base URL, matching the controller relay URL rules.
     */
    fun normalizeRelayUrl(raw: String?): String? {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isEmpty()) {
            return ""
        }
        val normalized = ConnectRules.normalizeRelayBaseUrl(trimmed) ?: return null
        return normalized.take(MAX_RELAY_URL_LENGTH)
    }

    fun relayUrlError(raw: String?): String? =
        if (normalizeRelayUrl(raw) == null) {
            "Enter a valid relay URL such as wss://relay.example.com, or leave blank for LAN/direct only."
        } else {
            null
        }

    /**
     * Local direct-address candidates in bracket notation for IPv6, private IPv4 ranges first,
     * then public IPv4, IPv6 unique-local and IPv6 global/other unicast. Link-local and loopback
     * addresses are excluded.
     */
    fun localAddresses(port: Int = DEFAULT_PORT): List<String> {
        val safePort = normalizePort(port)
        val entries = LinkedHashSet<Pair<String, Int>>()
        try {
            val interfaces = NetworkInterface.getNetworkInterfaces() ?: return emptyList()
            while (interfaces.hasMoreElements()) {
                val networkInterface = interfaces.nextElement()
                if (!networkInterface.isUp || networkInterface.isLoopback) {
                    continue
                }
                val addresses = networkInterface.inetAddresses
                while (addresses.hasMoreElements()) {
                    val address = addresses.nextElement()
                    if (address.isLoopbackAddress || address.isLinkLocalAddress || address.isAnyLocalAddress ||
                        address.isMulticastAddress
                    ) {
                        continue
                    }
                    if (address is Inet4Address) {
                        val host = address.hostAddress ?: continue
                        entries += host to (if (address.isSiteLocalAddress) 0 else 1)
                    } else {
                        val host = address.hostAddress?.substringBefore('%') ?: continue
                        if (host.isEmpty()) continue
                        val priority = if (isUniqueLocalIpv6(address.address)) 2 else 3
                        entries += "[$host]:$safePort" to priority
                    }
                }
            }
        } catch (_: Exception) {
            return emptyList()
        }
        return entries
            .map { (endpoint, priority) ->
                if (endpoint.contains(']')) endpoint to priority else "$endpoint:$safePort" to priority
            }
            .sortedWith(compareBy<Pair<String, Int>> { it.second }.thenBy { it.first })
            .map { (endpoint, _) -> endpoint }
            .distinct()
    }

    private fun isUniqueLocalIpv6(bytes: ByteArray): Boolean =
        bytes.isNotEmpty() && (bytes[0].toInt() and 0xFE) == 0xFC

    fun normalizeDeviceId(raw: String?): String {
        val value = raw?.trim().orEmpty()
        return value.filter { it in '0'..'9' }.take(DEVICE_ID_LENGTH)
    }

    fun displayName(raw: String?, fallback: String): String =
        normalizeHostName(raw, fallback).ifBlank { "Android device" }

    fun platformLabel(platform: String?): String =
        platform?.trim()?.lowercase(Locale.ROOT).orEmpty().ifEmpty { "android" }
}
