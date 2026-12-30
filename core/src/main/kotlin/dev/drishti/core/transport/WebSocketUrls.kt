package dev.drishti.core.transport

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
