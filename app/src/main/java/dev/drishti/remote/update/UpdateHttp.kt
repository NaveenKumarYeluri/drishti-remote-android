package dev.drishti.remote.update

import java.util.concurrent.TimeUnit
import okhttp3.OkHttpClient

/** Shared HTTP client for public GitHub update checks, checksum fetches and APK downloads. */
object UpdateHttp {
    private val shared: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .writeTimeout(20, TimeUnit.SECONDS)
            .followSslRedirects(false)
            .retryOnConnectionFailure(true)
            .build()
    }

    fun client(): OkHttpClient = shared
}
