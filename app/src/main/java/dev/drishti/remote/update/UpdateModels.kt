package dev.drishti.remote.update

import java.io.File
import kotlinx.serialization.Serializable

/** A GitHub release that carries a verified Android APK and `.sha256` asset. */
@Serializable
data class UpdateRelease(
    val version: UpdateVersion,
    val versionName: String,
    val versionCode: Int,
    val tagName: String,
    val title: String,
    val notes: String,
    val isPrerelease: Boolean,
    val sizeBytes: Long,
    val apkUrl: String,
    val checksumUrl: String,
    val publishedAtMs: Long? = null,
) {
    fun displayTitle(): String = title.ifBlank { "Version $versionName" }
}

sealed interface UpdateCheckResult {
    data class Available(val release: UpdateRelease, val message: String) : UpdateCheckResult
    data class UpToDate(val message: String) : UpdateCheckResult
    data class Failed(val message: String) : UpdateCheckResult
}

/** A downloaded and verified APK waiting to be installed. */
@Serializable
data class StagedUpdate(
    val versionCode: Int,
    val versionName: String,
    val path: String,
) {
    fun file(): File = File(path)
}

sealed interface UpdateDownloadResult {
    data class Ready(val file: File, val release: UpdateRelease) : UpdateDownloadResult
    data class Failed(val message: String) : UpdateDownloadResult
}

sealed interface UpdateInstallResult {
    data object Started : UpdateInstallResult
    data object PermissionRequired : UpdateInstallResult
    data class Failed(val message: String) : UpdateInstallResult
}
