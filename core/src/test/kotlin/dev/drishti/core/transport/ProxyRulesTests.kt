package dev.drishti.core.transport

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import okhttp3.OkHttpClient

class ProxyRulesTests {
    @Test
    fun acceptsEmptyAndValidHttpProxyUrls() {
        assertEquals("", ProxyRules.normalizeProxyUrl(null))
        assertEquals("", ProxyRules.normalizeProxyUrl("   "))
        assertEquals("http://127.0.0.1:8080", ProxyRules.normalizeProxyUrl("127.0.0.1:8080"))
        assertEquals("http://127.0.0.1:8080", ProxyRules.normalizeProxyUrl("http://127.0.0.1:8080"))
        assertEquals("https://proxy.example.com:8443", ProxyRules.normalizeProxyUrl(" https://proxy.example.com:8443/ "))
        assertEquals("http://[::1]:3128", ProxyRules.normalizeProxyUrl("http://[::1]:3128"))
    }

    @Test
    fun rejectsUnsupportedOrMalformedProxyUrls() {
        val invalid = listOf(
            "socks5://127.0.0.1:1080",
            "ftp://proxy.example.com",
            "http://user:pass@proxy.example.com:8080",
            "http://proxy.example.com:8080/path",
            "http://proxy.example.com:8080?x=1",
            "http://proxy.example.com:8080#frag",
            "http://proxy.example.com:70000",
            "http://",
            "http://proxy.example.com\u0000bad",
        )
        invalid.forEach { value ->
            assertNull(ProxyRules.normalizeProxyUrl(value), "Expected invalid: $value")
            assertNotNull(ProxyRules.proxyUrlError(value))
        }
        assertNull(ProxyRules.proxyUrlError(""))
        assertNull(ProxyRules.proxyUrlError("http://127.0.0.1:8080"))
        assertNull(ProxyRules.normalizeProxyUrl("http://" + "a".repeat(ProxyRules.MAX_PROXY_URL_LENGTH) + ".com"))
    }

    @Test
    fun clientWithProxyConfiguresHttpProxy() {
        val base = OkHttpClient()
        assertEquals(base, ProxyRules.clientWithProxy(base, ""))
        val proxied = ProxyRules.clientWithProxy(base, "http://127.0.0.1:8080")
        val proxy = assertNotNull(proxied.proxy)
        val address = proxy.address() as java.net.InetSocketAddress
        assertEquals("127.0.0.1", address.hostString)
        assertEquals(8080, address.port)
        assertFailsWith<IllegalArgumentException> {
            ProxyRules.clientWithProxy(base, "ftp://bad")
        }
    }
}
