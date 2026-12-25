package dev.drishti.remote.update

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import dev.drishti.remote.data.SettingsStore
import kotlinx.coroutines.flow.first

/** Opt-in background update check; never runs when the user has not enabled automatic checks. */
class UpdateCheckWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {
    override suspend fun doWork(): Result {
        val context = applicationContext
        val store = SettingsStore.from(context)
        val preferences = store.settings.first().updates
        if (!preferences.autoUpdateEnabled) return Result.success()
        val now = System.currentTimeMillis()
        if (!UpdateRules.shouldAutoCheck(preferences, now)) return Result.success()

        val service = GitHubUpdateService()
        val result = service.checkForUpdates(
            includePrereleases = preferences.includePrereleases,
            skippedVersionCode = preferences.skippedVersionCode,
        )
        store.updateUpdatePreferences { current ->
            current.copy(lastCheckedAt = System.currentTimeMillis())
        }
        if (result is UpdateCheckResult.Available) {
            val release = result.release
            if (preferences.autoDownload) {
                UpdateStagingStore.savePendingRelease(context, release)
                UpdateScheduler.enqueueDownload(context, preferences)
            } else if (preferences.lastNotifiedVersionCode != release.versionCode) {
                UpdateNotifications.notifyAvailable(context, release)
                store.updateUpdatePreferences { current ->
                    current.copy(lastNotifiedVersionCode = release.versionCode)
                }
            }
        }
        return Result.success()
    }
}

/** Downloads and verifies a pending automatic update on an allowed network. */
class UpdateDownloadWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {
    override suspend fun doWork(): Result {
        val context = applicationContext
        val release = UpdateStagingStore.loadPendingRelease(context) ?: return Result.success()
        val store = SettingsStore.from(context)
        val preferences = store.settings.first().updates
        if (!preferences.autoUpdateEnabled || !preferences.autoDownload) {
            UpdateStagingStore.clearPendingRelease(context)
            return Result.success()
        }
        val downloader = UpdateApkDownloader(context, GitHubUpdateService())
        return when (val result = downloader.downloadAndVerify(release)) {
            is UpdateDownloadResult.Ready -> {
                UpdateStagingStore.clearPendingRelease(context)
                UpdateNotifications.notifyReady(context, release)
                Result.success()
            }

            is UpdateDownloadResult.Failed -> {
                UpdateStagingStore.clearPendingRelease(context)
                UpdateNotifications.notifyDownloadFailed(context, result.message)
                Result.success()
            }
        }
    }
}
