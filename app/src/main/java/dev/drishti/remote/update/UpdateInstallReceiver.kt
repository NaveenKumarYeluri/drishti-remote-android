package dev.drishti.remote.update

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build

/** Receives PackageInstaller status callbacks for in-place app updates. */
class UpdateInstallReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context?, intent: Intent?) {
        if (context == null || intent == null) return
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        val message = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)
        when (status) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                val confirm = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra(Intent.EXTRA_INTENT)
                }
                if (confirm != null) {
                    confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    runCatching { context.startActivity(confirm) }.onFailure {
                        UpdateNotifications.installFailed(
                            context,
                            "The system installer could not be opened.",
                        )
                    }
                } else {
                    UpdateNotifications.installFailed(context, "The system installer could not be opened.")
                }
            }

            PackageInstaller.STATUS_SUCCESS -> {
                UpdateStagingStore.clearStaged(context)
                UpdateStagingStore.clearCachedApks(context)
                UpdateStagingStore.clearPendingRelease(context)
                UpdateNotifications.installSuccess(context)
            }

            else -> {
                UpdateNotifications.installFailed(context, mapInstallError(status, message))
            }
        }
    }

    private fun mapInstallError(status: Int, message: String?): String {
        val normalized = message.orEmpty()
        if (status == PackageInstaller.STATUS_FAILURE_CONFLICT ||
            normalized.contains("INSTALL_FAILED_UPDATE_INCOMPATIBLE") ||
            normalized.contains("UPDATE_INCOMPATIBLE") ||
            normalized.contains("signatures do not match", ignoreCase = true)
        ) {
            return "This build was signed with a different key (for example a debug build). Uninstall it once, then install the official release APK."
        }
        return when (status) {
            PackageInstaller.STATUS_FAILURE_INVALID ->
                "The downloaded update package is invalid. Download it again."
            PackageInstaller.STATUS_FAILURE_STORAGE ->
                "Not enough storage space to install the update."
            PackageInstaller.STATUS_FAILURE_INCOMPATIBLE ->
                "This update is not compatible with the installed app."
            PackageInstaller.STATUS_FAILURE_ABORTED, PackageInstaller.STATUS_FAILURE_BLOCKED ->
                "The update installation was cancelled or blocked."
            else -> "The update could not be installed."
        }
    }

    companion object {
        const val ACTION_INSTALL_STATUS = "dev.drishti.remote.action.UPDATE_INSTALL_STATUS"
    }
}
