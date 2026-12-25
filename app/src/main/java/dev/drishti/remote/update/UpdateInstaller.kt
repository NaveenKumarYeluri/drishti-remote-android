package dev.drishti.remote.update

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import java.io.File
import java.io.IOException

/** Installs a verified APK over the current app through PackageInstaller. */
object UpdateInstaller {
    fun canInstallPackages(context: Context): Boolean =
        context.applicationContext.packageManager.canRequestPackageInstalls()

    fun install(context: Context, apkFile: File): UpdateInstallResult {
        val appContext = context.applicationContext
        if (!apkFile.isFile || apkFile.length() <= 0L) {
            return UpdateInstallResult.Failed("The downloaded update file is missing. Download it again.")
        }
        if (!canInstallPackages(appContext)) {
            return UpdateInstallResult.PermissionRequired
        }
        val packageManager = appContext.packageManager
        val installer = packageManager.packageInstaller
        var sessionId = -1
        return try {
            val params = PackageInstaller.SessionParams(
                PackageInstaller.SessionParams.MODE_FULL_INSTALL,
            )
            params.setSize(apkFile.length())
            sessionId = installer.createSession(params)
            val session = installer.openSession(sessionId)
            var committed = false
            try {
                apkFile.inputStream().use { input ->
                    session.openWrite("base.apk", 0L, apkFile.length()).use { output ->
                        val buffer = ByteArray(64 * 1024)
                        while (true) {
                            val read = input.read(buffer)
                            if (read < 0) break
                            output.write(buffer, 0, read)
                        }
                        output.flush()
                        session.fsync(output)
                    }
                }
                val statusIntent = Intent(appContext, UpdateInstallReceiver::class.java)
                    .setAction(UpdateInstallReceiver.ACTION_INSTALL_STATUS)
                val pendingFlags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
                } else {
                    PendingIntent.FLAG_UPDATE_CURRENT
                }
                val pendingIntent = PendingIntent.getBroadcast(
                    appContext,
                    sessionId,
                    statusIntent,
                    pendingFlags,
                )
                session.commit(pendingIntent.intentSender)
                committed = true
                UpdateInstallResult.Started
            } finally {
                if (!committed && sessionId >= 0) {
                    runCatching { installer.abandonSession(sessionId) }
                }
                runCatching { session.close() }
            }
        } catch (_: SecurityException) {
            abandon(installer, sessionId)
            UpdateInstallResult.Failed(
                "Android did not allow the update to be installed. Check the install-permission setting and try again.",
            )
        } catch (_: IOException) {
            abandon(installer, sessionId)
            UpdateInstallResult.Failed("The update could not be installed. Download it again and retry.")
        } catch (_: Exception) {
            abandon(installer, sessionId)
            UpdateInstallResult.Failed("The update could not be installed.")
        }
    }

    private fun abandon(installer: PackageInstaller, sessionId: Int) {
        if (sessionId >= 0) {
            runCatching { installer.abandonSession(sessionId) }
        }
    }
}
