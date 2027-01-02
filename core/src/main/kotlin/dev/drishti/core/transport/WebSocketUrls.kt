package dev.drishti.core.transport

import java.net.URI
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl

/**
 * OkHttp's [HttpUrl] parser accepts only http/https schemes, while relay URLs are configured as
 * ws/wss. Map the scheme before handing a WebSocket URL to OkHttp's WebSocket client (which
 * upgrades http/https requests).
 */
internal fun webSocketHttpUrl(webSocketUrl: String): HttpUrl {
    val httpUrl = when {
        webSocketUrl.startsWith("ws://", ignoreCase = true) -> "http://" + webSocketUrl.substring(5)
        webSocketUrl.startsWith("wss://", ignoreCase = true) -> "https://" + webSocketUrl.substring(6)
        else -> webSocketUrl
    }
    return httpUrl.toHttpUrl()
}

/**
 * Chooses the default WebSocket scheme for a scheme-less relay address: public hostnames and
 * public IPs default to `wss://`, while loopback, `.local`, and private/link-local LAN addresses
 * default to `ws://` so local self-hosted relays keep working without extra setup.
 */
internal fun defaultRelayScheme(rawWithoutScheme: String): String {
    val host = try {
        URI("wss://$rawWithoutScheme").host
    } catch (_: Exception) {
        null
    }?.removePrefix("[")?.removeSuffix("]")?.lowercase() ?: return "wss"
    return if (isLocalRelayHost(host)) "ws" else "wss"
}

private fun isLocalRelayHost(host: String): Boolean {
    if (host == "localhost" || host.endsWith(".local")) {
        return true
    }
    if (host.contains(':')) {
        val normalized = host.substringBefore('%')
        if (normalized == "::1" || normalized == "0:0:0:0:0:0:0:1") {
            return true
        }
        val firstHex = normalized.substringBefore(':').toIntOrNull(16) ?: return false
        // Unique-local fc00::/7 or link-local fe80::/10.
        return (firstHex and 0xFE00) == 0xFC00 || (firstHex and 0xFFC0) == 0xFE80
    }
    val parts = host.split('.')
    if (parts.size != 4) {
        return false
    }
    val octets = IntArray(4)
    for (i in 0..3) {
        val value = parts[i].toIntOrNull() ?: return false
        if (value !in 0..255) return false
        octets[i] = value
    }
    return octets[0] == 127 ||
        octets[0] == 10 ||
        (octets[0] == 172 && octets[1] in 16..31) ||
        (octets[0] == 192 && octets[1] == 168) ||
        (octets[0] == 169 && octets[1] == 254)
}
