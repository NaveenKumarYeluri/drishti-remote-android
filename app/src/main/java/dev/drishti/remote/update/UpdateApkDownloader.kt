package dev.drishti.remote.update

import android.content.Context
import dev.drishti.remote.BuildConfig
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request

/** Streams an update APK, verifies its SHA-256 checksum and APK metadata before staging it. */
class UpdateApkDownloader(
    private val context: Context,
    private val service: GitHubUpdateService,
    private val client: OkHttpClient = UpdateHttp.client(),
) {
    suspend fun downloadAndVerify(
        release: UpdateRelease,
        onProgress: (Int) -> Unit = {},
    ): UpdateDownloadResult = withContext(Dispatchers.IO) {
        if (!UpdateRules.isAllowedAssetUrl(release.apkUrl) ||
            !UpdateRules.isAllowedAssetUrl(release.checksumUrl)
        ) {
            return@withContext UpdateDownloadResult.Failed("The update download URL is not allowed.")
        }
        if (release.sizeBytes <= 0L || release.sizeBytes > UpdateRules.MAX_APK_BYTES) {
            return@withContext UpdateDownloadResult.Failed("The update package size is not valid.")
        }
        val expectedHash = when (val checksum = service.fetchChecksum(release.checksumUrl)) {
            is ChecksumFetchResult.Failed -> return@withContext UpdateDownloadResult.Failed(checksum.message)
            is ChecksumFetchResult.Ok -> UpdateRules.parseChecksum(checksum.text)
                ?: return@withContext UpdateDownloadResult.Failed(
                    "The update checksum file is not valid.",
                )
        }

        val dir = UpdateStagingStore.updatesDir(context)
        val target = File(dir, "${release.versionCode}.apk")
        val part = File(dir, "${release.versionCode}.apk.part")

        if (target.isFile && target.length() in 1..UpdateRules.MAX_APK_BYTES) {
            val existingHash = try {
                UpdateRules.sha256Hex(target)
            } catch (_: IOException) {
                null
            }
            if (existingHash == expectedHash) {
                val verifyError = UpdateApkVerifier.verify(context, target, release.versionCode)
                if (verifyError == null) {
                    UpdateStagingStore.saveStaged(
                        context,
                        StagedUpdate(release.versionCode, release.versionName, target.absolutePath),
                    )
                    onProgress(100)
                    return@withContext UpdateDownloadResult.Ready(target, release)
                }
                target.delete()
            } else {
                target.delete()
            }
        }
        part.delete()

        try {
            val request = Request.Builder()
                .url(release.apkUrl)
                .header("Accept", "application/octet-stream")
                .header("User-Agent", "DrishtiRemote-Android/${BuildConfig.VERSION_NAME}")
                .build()
            val call = client.newCall(request)
            call.execute().use { response ->
                if (!response.isSuccessful) {
                    return@withContext UpdateDownloadResult.Failed(
                        "GitHub returned HTTP ${response.code} while downloading the update.",
                    )
                }
                val body = response.body
                val totalBytes = body.contentLength().takeIf { it > 0L } ?: release.sizeBytes
                val buffer = ByteArray(64 * 1024)
                var written = 0L
                var lastPercent = -1
                try {
                    body.byteStream().use { input ->
                        FileOutputStream(part).use { output ->
                            while (true) {
                                ensureActive()
                                val read = input.read(buffer)
                                if (read < 0) break
                                written += read
                                if (written > UpdateRules.MAX_APK_BYTES || written > totalBytes) {
                                    throw IOException("Update package exceeded expected size")
                                }
                                output.write(buffer, 0, read)
                                val percent = ((written * 100L) / totalBytes)
                                    .toInt()
                                    .coerceIn(0, 100)
                                if (percent != lastPercent) {
                                    lastPercent = percent
                                    onProgress(percent)
                                }
                            }
                            output.flush()
                        }
                    }
                } catch (error: CancellationException) {
                    runCatching { part.delete() }
                    throw error
                }
                if (written <= 0L) {
                    part.delete()
                    return@withContext UpdateDownloadResult.Failed("The update download was empty.")
                }
                val actualHash = UpdateRules.sha256Hex(part)
                if (actualHash != expectedHash) {
                    part.delete()
                    return@withContext UpdateDownloadResult.Failed(
                        "The downloaded update failed checksum verification and was discarded.",
                    )
                }
            }
        } catch (error: CancellationException) {
            runCatching { part.delete() }
            throw error
        } catch (_: IOException) {
            part.delete()
            return@withContext UpdateDownloadResult.Failed(
                "Could not download the update. Check your internet connection.",
            )
        } catch (_: Exception) {
            part.delete()
            return@withContext UpdateDownloadResult.Failed(
                "Could not download the update right now.",
            )
        }

        if (target.exists()) target.delete()
        if (!part.renameTo(target)) {
            part.delete()
            return@withContext UpdateDownloadResult.Failed("Could not store the downloaded update.")
        }
        val verifyError = UpdateApkVerifier.verify(context, target, release.versionCode)
        if (verifyError != null) {
            target.delete()
            return@withContext UpdateDownloadResult.Failed(verifyError)
        }
        UpdateStagingStore.saveStaged(
            context,
            StagedUpdate(release.versionCode, release.versionName, target.absolutePath),
        )
        onProgress(100)
        UpdateDownloadResult.Ready(target, release)
    }
}
