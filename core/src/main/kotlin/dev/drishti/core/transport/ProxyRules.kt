package dev.drishti.core.transport

import java.net.InetSocketAddress
import java.net.Proxy
import java.net.URI
import okhttp3.OkHttpClient

/**
 * Validation and normalization for the optional HTTP proxy used by relay WebSocket connections.
 * Only unauthenticated HTTP/HTTPS proxies are supported; an empty value means a direct connection.
 */
object ProxyRules {
    const val MAX_PROXY_URL_LENGTH = 512

    /**
     * Accepts an empty value (direct connection) or an http:// / https:// proxy URL with an optional
     * port. A bare host[:port] defaults to http://. Credentials, paths, queries and fragments are
     * rejected. Returns "" for blank input and null for invalid input.
     */
    fun normalizeProxyUrl(raw: String?): String? {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isEmpty()) {
            return ""
        }
        if (trimmed.length > MAX_PROXY_URL_LENGTH) {
            return null
        }
        val value = if (!trimmed.contains("://")) "http://$trimmed" else trimmed
        val uri = try {
            URI(value)
        } catch (_: Exception) {
            return null
        }
        val scheme = uri.scheme?.lowercase() ?: return null
        if (scheme != "http" && scheme != "https") {
            return null
        }
        if (!uri.rawUserInfo.isNullOrEmpty()) {
            return null
        }
        val rawHost = uri.host?.takeIf { it.isNotBlank() } ?: return null
        val path = uri.rawPath.orEmpty()
        if (path.isNotEmpty() && path != "/") {
            return null
        }
        if (uri.rawQuery != null || uri.rawFragment != null) {
            return null
        }
        val port = uri.port
        if (port != -1 && port !in 1..65535) {
            return null
        }
        val host = rawHost.removePrefix("[").removeSuffix("]")
        val hostPart = if (host.contains(':')) "[$host]" else host
        return buildString {
            append(scheme)
            append("://")
            append(hostPart)
            if (port != -1) {
                append(':')
                append(port)
            }
        }
    }

    fun proxyUrlError(raw: String?): String? =
        if (normalizeProxyUrl(raw) == null) {
            "Enter a valid http:// or https:// proxy URL without credentials, a path, or a query, or leave blank."
        } else {
            null
        }

    /** Returns [client] configured to tunnel relay WebSockets through the normalized HTTP proxy. */
    fun clientWithProxy(client: OkHttpClient, rawProxyUrl: String?): OkHttpClient {
        val normalized = normalizeProxyUrl(rawProxyUrl)
            ?: throw IllegalArgumentException("Invalid proxy URL.")
        if (normalized.isEmpty()) {
            return client
        }
        val uri = URI(normalized)
        val port = if (uri.port != -1) uri.port else if (uri.scheme.equals("https", ignoreCase = true)) 443 else 80
        val host = uri.host.removePrefix("[").removeSuffix("]")
        val proxy = Proxy(Proxy.Type.HTTP, InetSocketAddress.createUnresolved(host, port))
        return client.newBuilder().proxy(proxy).build()
    }
}
