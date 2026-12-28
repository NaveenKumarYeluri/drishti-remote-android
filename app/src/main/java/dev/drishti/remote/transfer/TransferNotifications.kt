package dev.drishti.remote.transfer

import android.Manifest
import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import dev.drishti.core.transfer.FileTransferDirection
import dev.drishti.core.transfer.FileTransferProgress
import dev.drishti.remote.MainActivity
import dev.drishti.remote.R
import dev.drishti.remote.data.SessionFormat

/** Ongoing progress notification for active file transfers, with a Cancel action. */
object TransferNotifications {
    private const val CHANNEL_ID = "file_transfers"
    private const val NOTIFICATION_ID = 4102
    const val ACTION_CANCEL_TRANSFER = "dev.drishti.remote.action.CANCEL_TRANSFER"
    const val EXTRA_DIRECTION = "direction"

    @SuppressLint("MissingPermission")
    fun update(context: Context, active: List<FileTransferProgress>) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        ensureChannel(manager)
        if (active.isEmpty()) {
            manager.cancel(NOTIFICATION_ID)
            return
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            return
        }

        val primary = active.first()
        val title = when {
            primary.paused -> "Sending paused"
            primary.preparing -> "Preparing to send"
            primary.finalizing -> "Finishing download"
            primary.direction == FileTransferDirection.Send -> "Sending to PC"
            else -> "Receiving from PC"
        }
        val detail = if (active.size > 1) {
            "${primary.fileName} (+${active.size - 1} more)"
        } else {
            primary.fileName
        }
        val cancelIntent = Intent(context, TransferCancelReceiver::class.java).apply {
            action = ACTION_CANCEL_TRANSFER
            putExtra(EXTRA_DIRECTION, primary.direction.name)
        }
        val cancelPending = PendingIntent.getBroadcast(
            context,
            0,
            cancelIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val openIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val openPending = PendingIntent.getActivity(
            context,
            1,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val progressBytes = "${SessionFormat.bytes(primary.bytesTransferred)} / " +
            SessionFormat.bytes(primary.totalBytes)
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification_transfer)
            .setContentTitle(title)
            .setContentText("${primary.percent}%  \u2022  $progressBytes  \u2022  $detail")
            .setProgress(100, primary.percent, false)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setContentIntent(openPending)
            .addAction(0, "Cancel", cancelPending)
            .build()
        try {
            NotificationManagerCompat.from(context).notify(NOTIFICATION_ID, notification)
        } catch (_: SecurityException) {
            // Notification permission can be revoked while a transfer is running.
        }
    }

    private fun ensureChannel(manager: NotificationManager) {
        val channel = NotificationChannel(
            CHANNEL_ID,
            "File transfers",
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = "Progress for files sent to and received from a remote PC"
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)
    }
}

/** Lets the notification Cancel action reach the active transfer engine without opening the UI. */
object TransferCancelBus {
    @Volatile
    var cancelSend: (() -> Unit)? = null

    @Volatile
    var cancelReceive: (() -> Unit)? = null

    fun cancel(direction: FileTransferDirection) {
        when (direction) {
            FileTransferDirection.Send -> cancelSend?.invoke()
            FileTransferDirection.Receive -> cancelReceive?.invoke()
        }
    }
}

/** Receives the Cancel action from [TransferNotifications]. */
class TransferCancelReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context?, intent: Intent?) {
        if (intent?.action != TransferNotifications.ACTION_CANCEL_TRANSFER) {
            return
        }
        val direction = intent.getStringExtra(TransferNotifications.EXTRA_DIRECTION)
            ?.let { raw -> runCatching { FileTransferDirection.valueOf(raw) }.getOrNull() }
            ?: return
        TransferCancelBus.cancel(direction)
    }
}
