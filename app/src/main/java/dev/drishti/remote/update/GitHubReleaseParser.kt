package dev.drishti.remote.update

import java.time.Instant
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** Parses the public GitHub releases JSON and selects the best verified Android update. */
object GitHubReleaseParser {
    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        coerceInputValues = true
    }

    @Serializable
    private data class AssetDto(
        val name: String = "",
        @SerialName("browser_download_url") val url: String = "",
        val size: Long = 0L,
    )

    @Serializable
    private data class ReleaseDto(
        @SerialName("tag_name") val tagName: String = "",
        val name: String = "",
        val body: String = "",
        val draft: Boolean = false,
        val prerelease: Boolean = false,
        @SerialName("published_at") val publishedAt: String? = null,
        val assets: List<AssetDto> = emptyList(),
    )

    fun selectUpdate(
        releasesJson: String,
        currentVersionCode: Int,
        currentVersionName: String,
        includePrereleases: Boolean,
        skippedVersionCode: Int,
    ): UpdateCheckResult {
        val releases = try {
            json.decodeFromString<List<ReleaseDto>>(releasesJson)
        } catch (_: Exception) {
            return UpdateCheckResult.Failed("GitHub returned an unexpected update response.")
        }

        var best: UpdateRelease? = null
        var sawNewerRelease = false
        var sawSkippedRelease = false

        for (release in releases) {
            if (release.draft) continue
            if (release.prerelease && !includePrereleases) continue
            val version = UpdateVersion.parse(release.tagName) ?: continue
            val versionCode = version.toVersionCode() ?: continue
            if (versionCode <= currentVersionCode) continue

            sawNewerRelease = true
            if (skippedVersionCode > 0 && versionCode <= skippedVersionCode) {
                sawSkippedRelease = true
                continue
            }

            val assets = release.assets
            val expectedApk = "DrishtiRemote-android-${version.normalized}.apk"
            val apkAsset = assets.firstOrNull { it.name.equals(expectedApk, ignoreCase = true) }
                ?: assets.firstOrNull { asset ->
                    asset.name.endsWith(".apk", ignoreCase = true) &&
                        assets.any { checksum ->
                            checksum.name.equals(asset.name + ".sha256", ignoreCase = true)
                        }
                }
            if (apkAsset == null) continue
            val checksumAsset = assets.firstOrNull {
                it.name.equals(apkAsset.name + ".sha256", ignoreCase = true)
            } ?: continue
            if (apkAsset.size <= 0L || apkAsset.size > UpdateRules.MAX_APK_BYTES) continue
            if (!UpdateRules.isAllowedAssetUrl(apkAsset.url)) continue
            if (!UpdateRules.isAllowedAssetUrl(checksumAsset.url)) continue
            if (best != null && versionCode <= best.versionCode) continue

            var notes = release.body.trim()
            if (notes.length > UpdateRules.MAX_RELEASE_NOTES_CHARS) {
                notes = notes.take(UpdateRules.MAX_RELEASE_NOTES_CHARS).trimEnd() + "\u2026"
            }
            val publishedAtMs = release.publishedAt?.let { raw ->
                try {
                    Instant.parse(raw).toEpochMilli()
                } catch (_: Exception) {
                    null
                }
            }
            best = UpdateRelease(
                version = version,
                versionName = version.normalized,
                versionCode = versionCode,
                tagName = release.tagName.trim(),
                title = release.name.trim(),
                notes = notes,
                isPrerelease = release.prerelease,
                sizeBytes = apkAsset.size,
                apkUrl = apkAsset.url.trim(),
                checksumUrl = checksumAsset.url.trim(),
                publishedAtMs = publishedAtMs,
            )
        }

        val update = best
        if (update != null) {
            return UpdateCheckResult.Available(
                release = update,
                message = "Version ${update.versionName} is available.",
            )
        }
        val message = when {
            sawNewerRelease && sawSkippedRelease && skippedVersionCode > 0 ->
                "The available update was skipped. Check again when a newer version is released."
            sawNewerRelease -> "No verified Android update package is available yet."
            else -> "Drishti Remote $currentVersionName is up to date."
        }
        return UpdateCheckResult.UpToDate(message)
    }

    fun encodeRelease(release: UpdateRelease): String = json.encodeToString(release)

    fun decodeRelease(text: String?): UpdateRelease? {
        if (text.isNullOrBlank()) return null
        return try {
            json.decodeFromString<UpdateRelease>(text)
        } catch (_: Exception) {
            null
        }
    }
}
