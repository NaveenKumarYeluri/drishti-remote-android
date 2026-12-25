package dev.drishti.remote.update

import android.Manifest
import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import dev.drishti.remote.MainActivity
import dev.drishti.remote.R

/** Update notifications shown on the low-importance `updates` channel. */
object UpdateNotifications {
    const val CHANNEL_ID = "updates"
    const val EXTRA_OPEN_UPDATES = "open_updates"
    private const val NOTIFICATION_AVAILABLE = 4201
    private const val NOTIFICATION_READY = 4202
    private const val NOTIFICATION_SUCCESS = 4203
    private const val NOTIFICATION_FAILURE = 4204

    @SuppressLint("MissingPermission")
    fun notifyAvailable(context: Context, release: UpdateRelease) {
        show(
            context = context,
            id = NOTIFICATION_AVAILABLE,
            title = "Drishti Remote update available",
            text = "Version ${release.versionName} is ready to download.",
        )
    }

    @SuppressLint("MissingPermission")
    fun notifyReady(context: Context, release: UpdateRelease) {
        show(
            context = context,
            id = NOTIFICATION_READY,
            title = "Update ready to install",
            text = "Version ${release.versionName} downloaded and verified. Tap to install.",
        )
    }

    @SuppressLint("MissingPermission")
    fun notifyDownloadFailed(context: Context, message: String) {
        show(
            context = context,
            id = NOTIFICATION_READY,
            title = "Update download failed",
            text = message,
        )
    }

    @SuppressLint("MissingPermission")
    fun installSuccess(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        ensureChannel(manager)
        manager.cancel(NOTIFICATION_AVAILABLE)
        manager.cancel(NOTIFICATION_READY)
        if (!canNotify(context)) return
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification_transfer)
            .setContentTitle("Drishti Remote updated")
            .setContentText("The update was installed. Your settings were kept.")
            .setAutoCancel(true)
            .setContentIntent(openAppIntent(context, 0))
            .build()
        post(context, NOTIFICATION_SUCCESS, notification)
    }

    @SuppressLint("MissingPermission")
    fun installFailed(context: Context, message: String) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        ensureChannel(manager)
        if (!canNotify(context)) return
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification_transfer)
            .setContentTitle("Update not installed")
            .setContentText(message)
            .setStyle(NotificationCompat.BigTextStyle().bigText(message))
            .setAutoCancel(true)
            .setContentIntent(openAppIntent(context, 1))
            .build()
        post(context, NOTIFICATION_FAILURE, notification)
    }

    private fun show(context: Context, id: Int, title: String, text: String) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        ensureChannel(manager)
        if (!canNotify(context)) return
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification_transfer)
            .setContentTitle(title)
            .setContentText(text)
            .setAutoCancel(true)
            .setContentIntent(openAppIntent(context, id))
            .build()
        post(context, id, notification)
    }

    private fun openAppIntent(context: Context, requestCode: Int): PendingIntent {
        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(EXTRA_OPEN_UPDATES, true)
        }
        return PendingIntent.getActivity(
            context,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    @SuppressLint("MissingPermission")
    private fun post(context: Context, id: Int, notification: android.app.Notification) {
        try {
            NotificationManagerCompat.from(context).notify(id, notification)
        } catch (_: SecurityException) {
            // Notification permission can be revoked at any time.
        }
    }

    private fun canNotify(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return true
        return ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED
    }

    private fun ensureChannel(manager: NotificationManager) {
        val channel = NotificationChannel(
            CHANNEL_ID,
            "App updates",
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = "New Drishti Remote versions, verified downloads and install results"
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)
    }
}
