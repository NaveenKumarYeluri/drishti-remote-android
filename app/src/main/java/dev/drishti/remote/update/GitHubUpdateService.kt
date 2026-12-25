package dev.drishti.remote.update

import dev.drishti.remote.BuildConfig
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InterruptedIOException
import java.net.SocketTimeoutException
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

sealed interface ChecksumFetchResult {
    data class Ok(val text: String) : ChecksumFetchResult
    data class Failed(val message: String) : ChecksumFetchResult
}

/** Checks the public GitHub Releases API and never sends credentials or device identifiers. */
class GitHubUpdateService(
    private val client: OkHttpClient = UpdateHttp.client(),
    private val currentVersionName: String = BuildConfig.VERSION_NAME,
    private val currentVersionCode: Int = BuildConfig.VERSION_CODE,
) {
    suspend fun checkForUpdates(
        includePrereleases: Boolean,
        skippedVersionCode: Int,
    ): UpdateCheckResult = withContext(Dispatchers.IO) {
        try {
            val request = Request.Builder()
                .url(RELEASES_API_URL)
                .header("Accept", "application/vnd.github+json")
                .header("User-Agent", "DrishtiRemote-Android/$currentVersionName")
                .build()
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    return@withContext UpdateCheckResult.Failed(checkErrorMessage(response))
                }
                val body = response.body.string()
                if (body.length > MAX_RELEASES_RESPONSE_CHARS) {
                    return@withContext UpdateCheckResult.Failed(UNEXPECTED_RESPONSE)
                }
                GitHubReleaseParser.selectUpdate(
                    releasesJson = body,
                    currentVersionCode = currentVersionCode,
                    currentVersionName = currentVersionName,
                    includePrereleases = includePrereleases,
                    skippedVersionCode = skippedVersionCode,
                )
            }
        } catch (error: CancellationException) {
            throw error
        } catch (_: SocketTimeoutException) {
            UpdateCheckResult.Failed("The update check timed out. Try again later.")
        } catch (_: InterruptedIOException) {
            UpdateCheckResult.Failed("The update check timed out. Try again later.")
        } catch (_: IOException) {
            UpdateCheckResult.Failed(
                "Could not reach GitHub to check for updates. Check your internet connection.",
            )
        } catch (_: Exception) {
            UpdateCheckResult.Failed("Could not check for updates right now.")
        }
    }

    suspend fun fetchChecksum(url: String): ChecksumFetchResult = withContext(Dispatchers.IO) {
        if (!UpdateRules.isAllowedAssetUrl(url)) {
            return@withContext ChecksumFetchResult.Failed("The update checksum URL is not allowed.")
        }
        try {
            val request = Request.Builder()
                .url(url.trim())
                .header("Accept", "application/octet-stream")
                .header("User-Agent", "DrishtiRemote-Android/$currentVersionName")
                .build()
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    val status = response.code
                    return@withContext ChecksumFetchResult.Failed(
                        "GitHub returned HTTP $status while downloading the update checksum.",
                    )
                }
                val body = response.body
                val bytes = body.byteStream().use { input ->
                    readLimited(input, UpdateRules.maxChecksumBytes())
                } ?: return@withContext ChecksumFetchResult.Failed(
                    "The update checksum file is not valid.",
                )
                ChecksumFetchResult.Ok(bytes.toString(Charsets.UTF_8))
            }
        } catch (error: CancellationException) {
            throw error
        } catch (_: IOException) {
            ChecksumFetchResult.Failed(
                "Could not download the update checksum. Check your internet connection.",
            )
        } catch (_: Exception) {
            ChecksumFetchResult.Failed("Could not download the update checksum right now.")
        }
    }

    private fun checkErrorMessage(response: Response): String {
        val status = response.code
        if (status == 403 || status == 429) {
            val remaining = response.header("X-RateLimit-Remaining")
            val retryAfter = response.header("Retry-After")
            return if (remaining == "0" || retryAfter != null) {
                "GitHub is rate-limiting update checks. Try again later."
            } else {
                "GitHub refused the update check. Try again later."
            }
        }
        return "GitHub returned HTTP $status while checking for updates."
    }

    private fun readLimited(input: java.io.InputStream, maxBytes: Int): ByteArray? {
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(1024)
        var total = 0
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            total += read
            if (total > maxBytes) return null
            output.write(buffer, 0, read)
        }
        return output.toByteArray()
    }

    companion object {
        const val RELEASES_API_URL =
            "https://api.github.com/repos/NaveenKumarYeluri/drishti-remote-android/releases?per_page=20"
        private const val MAX_RELEASES_RESPONSE_CHARS = 2_000_000
        private const val UNEXPECTED_RESPONSE = "GitHub returned an unexpected update response."
    }
}
