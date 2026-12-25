package dev.drishti.remote.update

import android.content.Context
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import dev.drishti.remote.data.UpdatePreferences
import java.util.concurrent.TimeUnit

/** Schedules opt-in periodic update checks, launch-time catch-up checks and auto-downloads. */
object UpdateScheduler {
    private const val WORK_CHECK = "update_check"
    private const val WORK_CHECK_DUE = "update_check_due"
    private const val WORK_DOWNLOAD = "update_download"
    private const val MIN_PERIODIC_MS = 15L * 60L * 1000L

    fun sync(
        context: Context,
        preferences: UpdatePreferences,
        nowMs: Long = System.currentTimeMillis(),
    ) {
        val appContext = context.applicationContext
        val workManager = WorkManager.getInstance(appContext)
        if (!preferences.autoUpdateEnabled) {
            workManager.cancelUniqueWork(WORK_CHECK)
            workManager.cancelUniqueWork(WORK_CHECK_DUE)
            workManager.cancelUniqueWork(WORK_DOWNLOAD)
            return
        }
        val intervalMs = UpdateRules.intervalMs(preferences.frequency, preferences.customDays)
            .coerceAtLeast(MIN_PERIODIC_MS)
        val connected = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .build()
        val periodic = PeriodicWorkRequestBuilder<UpdateCheckWorker>(
            intervalMs,
            TimeUnit.MILLISECONDS,
        )
            .setConstraints(connected)
            .build()
        workManager.enqueueUniquePeriodicWork(
            WORK_CHECK,
            ExistingPeriodicWorkPolicy.UPDATE,
            periodic,
        )
        if (UpdateRules.shouldAutoCheck(preferences, nowMs)) {
            val due = OneTimeWorkRequestBuilder<UpdateCheckWorker>()
                .setConstraints(connected)
                .build()
            workManager.enqueueUniqueWork(WORK_CHECK_DUE, ExistingWorkPolicy.KEEP, due)
        }
    }

    fun enqueueDownload(context: Context, preferences: UpdatePreferences) {
        val networkType = if (preferences.allowMeteredDownloads) {
            NetworkType.CONNECTED
        } else {
            NetworkType.UNMETERED
        }
        val request = OneTimeWorkRequestBuilder<UpdateDownloadWorker>()
            .setConstraints(
                Constraints.Builder()
                    .setRequiredNetworkType(networkType)
                    .build(),
            )
            .build()
        WorkManager.getInstance(context.applicationContext).enqueueUniqueWork(
            WORK_DOWNLOAD,
            ExistingWorkPolicy.REPLACE,
            request,
        )
    }
}
