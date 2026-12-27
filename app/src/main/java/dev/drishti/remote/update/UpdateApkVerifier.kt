package dev.drishti.remote.update

import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.Signature
import android.os.Build
import java.io.File
import java.security.MessageDigest

/** Verifies a downloaded APK is for this package, newer versionCode and same signing key. */
object UpdateApkVerifier {
    fun verify(context: Context, apkFile: File, expectedVersionCode: Int): String? {
        val packageManager = context.packageManager
        val flags = signatureFlags()
        val archive = try {
            @Suppress("DEPRECATION")
            packageManager.getPackageArchiveInfo(apkFile.absolutePath, flags)
        } catch (_: Exception) {
            null
        } ?: return "The downloaded file is not a valid Android app."
        if (archive.packageName != context.packageName) {
            return "The downloaded update is for a different app."
        }
        val archiveCode = versionCode(archive)
        if (archiveCode < expectedVersionCode.toLong()) {
            return "The downloaded update has an unexpected version."
        }
        val installed = try {
            @Suppress("DEPRECATION")
            packageManager.getPackageInfo(context.packageName, flags)
        } catch (_: Exception) {
            null
        } ?: return "Could not verify the installed app signature."
        if (archiveCode <= versionCode(installed)) {
            return "The downloaded update is not newer than the installed version."
        }
        val archiveSigners = signerHashes(archive)
        val installedSigners = signerHashes(installed)
        if (archiveSigners.isEmpty() || installedSigners.isEmpty()) {
            return "The update signature could not be verified."
        }
        if (archiveSigners != installedSigners) {
            return "This build was signed with a different key (for example a debug build). Uninstall it once, then install the official release APK."
        }
        return null
    }

    fun versionCode(info: PackageInfo): Long = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
        info.longVersionCode
    } else {
        @Suppress("DEPRECATION")
        info.versionCode.toLong()
    }

    private fun signatureFlags(): Int = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
        PackageManager.GET_SIGNING_CERTIFICATES
    } else {
        @Suppress("DEPRECATION")
        PackageManager.GET_SIGNATURES
    }

    private fun signerHashes(info: PackageInfo): Set<String> {
        val signatures: Array<Signature>? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val signingInfo = info.signingInfo ?: return emptySet()
            signingInfo.apkContentsSigners ?: signingInfo.signingCertificateHistory
        } else {
            @Suppress("DEPRECATION")
            info.signatures
        }
        if (signatures == null || signatures.isEmpty()) return emptySet()
        return signatures.mapTo(HashSet()) { signatureHash(it.toByteArray()) }
    }

    private fun signatureHash(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { byte -> byte.toInt().and(0xFF).toString(16).padStart(2, '0') }
}
