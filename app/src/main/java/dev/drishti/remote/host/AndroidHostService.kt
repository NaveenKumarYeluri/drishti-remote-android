package dev.drishti.remote.host

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import dev.drishti.core.transport.ProxyRules
import dev.drishti.remote.MainActivity
import dev.drishti.remote.R
import dev.drishti.remote.data.HostRules
import dev.drishti.remote.data.SessionFormat
import dev.drishti.remote.logging.AppLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch

/**
 * Foreground service for Android hosting. Keeps MediaProjection screen capture alive, runs the
 * host engine, shows the ongoing notification with a Stop action and mirrors [HostRuntime] state.
 */
class AndroidHostService : Service() {
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var engine: HostEngine? = null
    private var notificationJob: Job? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var keepAwakeOverlay: HostKeepAwakeOverlay? = null

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent == null) {
            stopHosting()
            return START_NOT_STICKY
        }
        when (intent.action) {
            ACTION_START -> Unit
            ACTION_SEND_FILE -> {
                val activeEngine = engine
                val sessionId = intent.getStringExtra(EXTRA_SESSION_ID)
                val uri = intent.getStringExtra(EXTRA_FILE_URI)?.let { raw ->
                    try {
                        Uri.parse(raw)
                    } catch (_: Exception) {
                        null
                    }
                }
                if (activeEngine != null && !sessionId.isNullOrBlank() && uri != null) {
                    activeEngine.sendFile(sessionId, uri)
                } else if (activeEngine == null) {
                    stopHosting()
                }
                return START_NOT_STICKY
            }
            ACTION_CANCEL_FILE -> {
                val activeEngine = engine
                if (activeEngine == null) {
                    stopHosting()
                } else {
                    activeEngine.cancelFileSend()
                }
                return START_NOT_STICKY
            }
            ACTION_CANCEL_FILE_RECEIVE -> {
                val activeEngine = engine
                if (activeEngine == null) {
                    stopHosting()
                } else {
                    activeEngine.cancelFileReceive()
                }
                return START_NOT_STICKY
            }
            ACTION_PAUSE_RESUME_FILE -> {
                engine?.toggleFileSendPause()
                return START_NOT_STICKY
            }
            ACTION_RETRY_FILE -> {
                engine?.retryFileSend()
                return START_NOT_STICKY
            }
            ACTION_DISMISS_FAILED_FILE -> {
                engine?.dismissFailedFileSend()
                return START_NOT_STICKY
            }
            ACTION_CHECK_RELAY -> {
                val activeEngine = engine
                if (activeEngine == null) {
                    stopHosting()
                } else {
                    activeEngine.checkRelay()
                }
                return START_NOT_STICKY
            }
            ACTION_TOGGLE_RECORDING -> {
                val activeEngine = engine
                if (activeEngine == null) {
                    stopHosting()
                } else {
                    activeEngine.toggleHostRecording()
                }
                return START_NOT_STICKY
            }
            ACTION_DISCONNECT_SESSION -> {
                val activeEngine = engine
                val sessionId = intent.getStringExtra(EXTRA_SESSION_ID)
                if (activeEngine != null && !sessionId.isNullOrBlank()) {
                    activeEngine.disconnectSession(sessionId)
                } else if (activeEngine == null) {
                    stopHosting()
                }
                return START_NOT_STICKY
            }
            ACTION_SEND_CHAT -> {
                val activeEngine = engine
                val sessionId = intent.getStringExtra(EXTRA_SESSION_ID)
                val text = intent.getStringExtra(EXTRA_CHAT_TEXT)
                if (activeEngine != null && !sessionId.isNullOrBlank() && text != null) {
                    activeEngine.sendChat(sessionId, text)
                } else if (activeEngine == null) {
                    stopHosting()
                }
                return START_NOT_STICKY
            }
            else -> {
                stopHosting()
                return START_NOT_STICKY
            }
        }
        @Suppress("DEPRECATION")
        val resultData = intent.getParcelableExtra<Intent>(EXTRA_RESULT_DATA)
        val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, 0)
        val deviceId = HostRules.normalizeDeviceId(intent.getStringExtra(EXTRA_DEVICE_ID))
            .takeIf { HostRules.isValidDeviceId(it) } ?: HostRules.generateDeviceId()
        val hostName = HostRules.normalizeHostName(
            intent.getStringExtra(EXTRA_HOST_NAME),
            HostEngine.defaultHostName(),
        )
        val port = HostRules.normalizePort(intent.getIntExtra(EXTRA_PORT, HostRules.DEFAULT_PORT))
        val relayUrl = HostRules.normalizeRelayUrl(intent.getStringExtra(EXTRA_RELAY_URL)) ?: ""
        val proxyUrl = ProxyRules.normalizeProxyUrl(intent.getStringExtra(EXTRA_PROXY_URL)).orEmpty()
        val unattendedSalt = HostUnattended.sanitizeStored(intent.getStringExtra(EXTRA_UNATTENDED_SALT))
        val unattendedVerifier = HostUnattended.sanitizeStored(intent.getStringExtra(EXTRA_UNATTENDED_VERIFIER))
        val shareAudio = intent.getBooleanExtra(EXTRA_SHARE_AUDIO, false)
        val shareMicrophone = intent.getBooleanExtra(EXTRA_SHARE_MICROPHONE, false)
        val acceptControllerMicrophone = intent.getBooleanExtra(EXTRA_ACCEPT_CONTROLLER_MICROPHONE, false)
        val hasMicPermission = ContextCompat.checkSelfPermission(
            this,
            android.Manifest.permission.RECORD_AUDIO,
        ) == android.content.pm.PackageManager.PERMISSION_GRANTED
        val enableP2P = intent.getBooleanExtra(EXTRA_ENABLE_P2P, true)
        val captureMaxDimension = HostRules.normalizeCaptureMaxDimension(
            intent.getIntExtra(EXTRA_CAPTURE_MAX_DIMENSION, HostRules.DEFAULT_CAPTURE_MAX_DIMENSION),
        )
        val autoAcceptFiles = intent.getBooleanExtra(EXTRA_AUTO_ACCEPT_FILES, false)
        HostRuntime.markStarting(deviceId, hostName, port, relayUrl)
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                var serviceTypes = ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
                if (shareMicrophone && hasMicPermission && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    serviceTypes = serviceTypes or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
                }
                startForeground(
                    NOTIFICATION_ID,
                    buildNotification("Starting host\u2026"),
                    serviceTypes,
                )
            } else {
                startForeground(NOTIFICATION_ID, buildNotification("Starting host\u2026"))
            }
        } catch (_: Exception) {
            AppLog.warn("Host", "Could not start host foreground notification.")
            HostRuntime.resetStopped(deviceId, hostName)
            stopSelf()
            return START_NOT_STICKY
        }
        if (resultData == null) {
            HostRuntime.resetStopped(deviceId, hostName)
            stopHosting()
            return START_NOT_STICKY
        }
        acquireWakeLock()
        enableKeepAwakeOverlay()
        stopEngineOnly()
        val newEngine = HostEngine(
            context = applicationContext,
            config = HostEngine.HostLaunchConfig(
                deviceId = deviceId,
                hostName = hostName,
                directPort = port,
                relayUrl = relayUrl,
                resultCode = resultCode,
                resultData = resultData,
                unattendedSalt = unattendedSalt,
                unattendedVerifier = unattendedVerifier,
                shareAudio = shareAudio,
                shareMicrophone = shareMicrophone,
                acceptControllerMicrophone = acceptControllerMicrophone,
                enableP2P = enableP2P,
                captureMaxDimension = captureMaxDimension,
                autoAcceptFiles = autoAcceptFiles,
                proxyUrl = proxyUrl,
            ),
            onHostStopped = { stopHosting() },
        )
        engine = newEngine
        val started = try {
            newEngine.start()
        } catch (e: Exception) {
            AppLog.warn("Host", "Host engine failed to start: ${e.javaClass.simpleName}")
            false
        }
        if (!started) {
            HostRuntime.resetStopped(deviceId, hostName)
            stopHosting()
            return START_NOT_STICKY
        }
        startNotificationObserver()
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        stopHosting()
        serviceScope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun startNotificationObserver() {
        notificationJob?.cancel()
        notificationJob = serviceScope.launch {
            HostRuntime.state.collect { state ->
                val text = when {
                    state.pendingFileOffer != null && state.isRunning -> {
                        val offer = state.pendingFileOffer
                        "Incoming file from ${offer.controllerName} \u2014 open Drishti Remote to accept"
                    }

                    state.pendingConsent != null && state.isRunning -> {
                        val consent = state.pendingConsent
                        "Connection request from ${consent.controllerName} \u2014 open Drishti Remote to approve"
                    }

                    state.activeFileReceive != null && state.isRunning -> {
                        val receive = state.activeFileReceive
                        "Receiving ${receive.fileName} \u2022 ${receive.percent}% \u2022 " +
                            "${SessionFormat.bytes(receive.receivedBytes)} / ${SessionFormat.bytes(receive.totalBytes)}"
                    }

                    state.activeFileSend != null && state.isRunning -> {
                        val send = state.activeFileSend
                        val verb = when {
                            send.paused -> "Sending paused"
                            send.preparing -> "Preparing"
                            else -> "Sending"
                        }
                        "$verb ${send.fileName} \u2022 ${send.percent}% \u2022 " +
                            "${SessionFormat.bytes(send.sentBytes)} / ${SessionFormat.bytes(send.totalBytes)}"
                    }

                    state.activeSessions.isNotEmpty() && state.unreadChatCount > 0 -> {
                        "Hosting \u2022 ${state.unreadChatCount} unread chat \u2014 open Drishti Remote"
                    }

                    state.hostRecording.isRecording && state.isRunning -> {
                        "Hosting \u2022 ${state.hostRecording.indicatorText} \u2022 recording host screen"
                    }

                    state.activeSessions.isNotEmpty() -> {
                        val micSuffix = if (state.microphoneSharing) " \u2022 Microphone active" else ""
                        "Hosting \u2022 ${state.activeSessions.size} controller(s) connected$micSuffix"
                    }

                    state.relayConnected -> "Hosting \u2022 waiting for a controller (relay connected)"
                    state.isRunning -> "Hosting \u2022 waiting for a controller"
                    else -> state.statusMessage
                }
                try {
                    NotificationManagerCompat.from(this@AndroidHostService)
                        .notify(NOTIFICATION_ID, buildNotification(text))
                } catch (_: SecurityException) {
                    // Notification permission can be missing; hosting continues.
                }
            }
        }
    }

    private fun stopEngineOnly() {
        notificationJob?.cancel()
        notificationJob = null
        val current = engine
        engine = null
        try {
            current?.stop()
        } catch (_: Exception) {
            // ignored
        }
    }

    private fun acquireWakeLock() {
        if (wakeLock?.isHeld == true) {
            return
        }
        try {
            val power = getSystemService(PowerManager::class.java) ?: return
            val lock = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "DrishtiRemote:host")
            lock.setReferenceCounted(false)
            lock.acquire()
            wakeLock = lock
        } catch (_: Exception) {
            AppLog.warn("Host", "Could not acquire host wake lock.")
        }
    }

    private fun releaseWakeLock() {
        val lock = wakeLock
        wakeLock = null
        if (lock != null) {
            try {
                if (lock.isHeld) {
                    lock.release()
                }
            } catch (_: Exception) {
                // ignored
            }
        }
    }

    private fun enableKeepAwakeOverlay() {
        if (keepAwakeOverlay?.enable() == true) {
            return
        }
        val overlay = HostKeepAwakeOverlay(applicationContext)
        keepAwakeOverlay = overlay
        overlay.enable()
    }

    private fun disableKeepAwakeOverlay() {
        val overlay = keepAwakeOverlay
        keepAwakeOverlay = null
        overlay?.disable()
    }

    private fun stopHosting() {
        releaseWakeLock()
        disableKeepAwakeOverlay()
        stopEngineOnly()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } else {
            @Suppress("DEPRECATION")
            stopForeground(true)
        }
        stopSelf()
    }

    private fun createNotificationChannel() {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        val channel = NotificationChannel(
            CHANNEL_ID,
            "Host mode",
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = "Shown while this device shares its screen with a controller"
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)
    }

    private fun buildNotification(text: String): Notification {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val openPending = PendingIntent.getActivity(
            this,
            1,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val stopIntent = Intent(this, HostStopReceiver::class.java).apply {
            action = ACTION_STOP
        }
        val stopPending = PendingIntent.getBroadcast(
            this,
            2,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification_transfer)
            .setContentTitle("Drishti Remote host")
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setContentIntent(openPending)
            .addAction(0, "Stop", stopPending)
            .build()
    }

    companion object {
        const val ACTION_START = "dev.drishti.remote.action.HOST_START"
        const val ACTION_STOP = "dev.drishti.remote.action.HOST_STOP"
        const val ACTION_SEND_FILE = "dev.drishti.remote.action.HOST_SEND_FILE"
        const val ACTION_CANCEL_FILE = "dev.drishti.remote.action.HOST_CANCEL_FILE"
        const val ACTION_CANCEL_FILE_RECEIVE = "dev.drishti.remote.action.HOST_CANCEL_FILE_RECEIVE"
        const val ACTION_PAUSE_RESUME_FILE = "dev.drishti.remote.action.HOST_PAUSE_RESUME_FILE"
        const val ACTION_RETRY_FILE = "dev.drishti.remote.action.HOST_RETRY_FILE"
        const val ACTION_DISMISS_FAILED_FILE = "dev.drishti.remote.action.HOST_DISMISS_FAILED_FILE"
        const val ACTION_CHECK_RELAY = "dev.drishti.remote.action.HOST_CHECK_RELAY"
        const val ACTION_TOGGLE_RECORDING = "dev.drishti.remote.action.HOST_TOGGLE_RECORDING"
        const val ACTION_SEND_CHAT = "dev.drishti.remote.action.HOST_SEND_CHAT"
        const val ACTION_DISCONNECT_SESSION = "dev.drishti.remote.action.HOST_DISCONNECT_SESSION"
        const val EXTRA_RESULT_CODE = "host_result_code"
        const val EXTRA_RESULT_DATA = "host_result_data"
        const val EXTRA_DEVICE_ID = "host_device_id"
        const val EXTRA_HOST_NAME = "host_name"
        const val EXTRA_PORT = "host_port"
        const val EXTRA_RELAY_URL = "host_relay_url"
        const val EXTRA_PROXY_URL = "host_proxy_url"
        const val EXTRA_UNATTENDED_SALT = "host_unattended_salt"
        const val EXTRA_UNATTENDED_VERIFIER = "host_unattended_verifier"
        const val EXTRA_SHARE_AUDIO = "host_share_audio"
        const val EXTRA_SHARE_MICROPHONE = "host_share_microphone"
        const val EXTRA_ACCEPT_CONTROLLER_MICROPHONE = "host_accept_controller_microphone"
        const val EXTRA_ENABLE_P2P = "host_enable_p2p"
        const val EXTRA_CAPTURE_MAX_DIMENSION = "host_capture_max_dimension"
        const val EXTRA_AUTO_ACCEPT_FILES = "host_auto_accept_files"
        const val EXTRA_SESSION_ID = "host_session_id"
        const val EXTRA_FILE_URI = "host_file_uri"
        const val EXTRA_CHAT_TEXT = "host_chat_text"
        private const val CHANNEL_ID = "host_mode"
        private const val NOTIFICATION_ID = 4201

        fun start(
            context: Context,
            resultCode: Int,
            resultData: Intent,
            deviceId: String,
            hostName: String,
            port: Int,
            relayUrl: String,
            unattendedSalt: String = "",
            unattendedVerifier: String = "",
            shareAudio: Boolean = false,
            shareMicrophone: Boolean = false,
            acceptControllerMicrophone: Boolean = false,
            enableP2P: Boolean = true,
            captureMaxDimension: Int = HostRules.DEFAULT_CAPTURE_MAX_DIMENSION,
            autoAcceptFiles: Boolean = false,
            proxyUrl: String = "",
        ) {
            val intent = Intent(context, AndroidHostService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_RESULT_CODE, resultCode)
                putExtra(EXTRA_RESULT_DATA, resultData)
                putExtra(EXTRA_DEVICE_ID, deviceId)
                putExtra(EXTRA_HOST_NAME, hostName)
                putExtra(EXTRA_PORT, port)
                putExtra(EXTRA_RELAY_URL, relayUrl)
                putExtra(EXTRA_PROXY_URL, proxyUrl)
                putExtra(EXTRA_UNATTENDED_SALT, unattendedSalt)
                putExtra(EXTRA_UNATTENDED_VERIFIER, unattendedVerifier)
                putExtra(EXTRA_SHARE_AUDIO, shareAudio)
                putExtra(EXTRA_SHARE_MICROPHONE, shareMicrophone)
                putExtra(EXTRA_ACCEPT_CONTROLLER_MICROPHONE, acceptControllerMicrophone)
                putExtra(EXTRA_ENABLE_P2P, enableP2P)
                putExtra(EXTRA_CAPTURE_MAX_DIMENSION, HostRules.normalizeCaptureMaxDimension(captureMaxDimension))
                putExtra(EXTRA_AUTO_ACCEPT_FILES, autoAcceptFiles)
            }
            ContextCompat.startForegroundService(context, intent)
        }

        fun stop(context: Context) {
            try {
                context.stopService(Intent(context, AndroidHostService::class.java))
            } catch (_: Exception) {
                // Best effort.
            }
        }

        /** Disconnects a single active controller session while keeping hosting alive. */
        fun disconnectSession(context: Context, sessionId: String) {
            try {
                context.startService(
                    Intent(context, AndroidHostService::class.java).apply {
                        action = ACTION_DISCONNECT_SESSION
                        putExtra(EXTRA_SESSION_ID, sessionId)
                    },
                )
            } catch (_: Exception) {
                // Best effort.
            }
        }

        /** Starts one manual relay connection attempt for the running host. */
        fun checkRelay(context: Context) {
            try {
                context.startService(
                    Intent(context, AndroidHostService::class.java).apply {
                        action = ACTION_CHECK_RELAY
                    },
                )
            } catch (_: Exception) {
                // Best effort.
            }
        }

        /** Starts or stops local recording of the host screen while hosting. */
        fun toggleHostRecording(context: Context) {
            try {
                context.startService(
                    Intent(context, AndroidHostService::class.java).apply {
                        action = ACTION_TOGGLE_RECORDING
                    },
                )
            } catch (_: Exception) {
                // Best effort.
            }
        }

        /** Queues a user-picked file for sending to an active controller session. */
        fun sendFile(context: Context, sessionId: String, uri: Uri) {
            try {
                val intent = Intent(context, AndroidHostService::class.java).apply {
                    action = ACTION_SEND_FILE
                    putExtra(EXTRA_SESSION_ID, sessionId)
                    putExtra(EXTRA_FILE_URI, uri.toString())
                }
                context.startService(intent)
            } catch (_: Exception) {
                // Best effort; the Host tab shows a failure notice if the service is gone.
            }
        }

        /** Cancels the active outgoing file transfer, if any. */
        fun cancelFileSend(context: Context) {
            try {
                val intent = Intent(context, AndroidHostService::class.java).apply {
                    action = ACTION_CANCEL_FILE
                }
                context.startService(intent)
            } catch (_: Exception) {
                // Best effort.
            }
        }

        /** Cancels an active incoming controller-to-host file transfer, if any. */
        fun cancelFileReceive(context: Context) {
            try {
                val intent = Intent(context, AndroidHostService::class.java).apply {
                    action = ACTION_CANCEL_FILE_RECEIVE
                }
                context.startService(intent)
            } catch (_: Exception) {
                // Best effort.
            }
        }

        /** Pauses or resumes the active outgoing host file transfer. */
        fun toggleFileSendPause(context: Context) {
            try {
                context.startService(
                    Intent(context, AndroidHostService::class.java).apply {
                        action = ACTION_PAUSE_RESUME_FILE
                    },
                )
            } catch (_: Exception) {
                // Best effort.
            }
        }

        /** Retries the most recent failed/canceled outgoing host file transfer. */
        fun retryFileSend(context: Context) {
            try {
                context.startService(
                    Intent(context, AndroidHostService::class.java).apply {
                        action = ACTION_RETRY_FILE
                    },
                )
            } catch (_: Exception) {
                // Best effort.
            }
        }

        /** Dismisses the failed host file-send retry card. */
        fun dismissFailedFileSend(context: Context) {
            try {
                context.startService(
                    Intent(context, AndroidHostService::class.java).apply {
                        action = ACTION_DISMISS_FAILED_FILE
                    },
                )
            } catch (_: Exception) {
                // Best effort.
            }
        }

        /** Queues an encrypted chat message to an active controller session. */
        fun sendChat(context: Context, sessionId: String, text: String) {
            try {
                val intent = Intent(context, AndroidHostService::class.java).apply {
                    action = ACTION_SEND_CHAT
                    putExtra(EXTRA_SESSION_ID, sessionId)
                    putExtra(EXTRA_CHAT_TEXT, text)
                }
                context.startService(intent)
            } catch (_: Exception) {
                // Best effort; HostRuntime shows an error if the session is gone.
                HostRuntime.setChatError(sessionId, "The controller session is no longer active.")
            }
        }
    }
}

/** Handles the notification Stop action without opening the app. */
class HostStopReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context?, intent: Intent?) {
        if (intent?.action != AndroidHostService.ACTION_STOP) {
            return
        }
        context?.let { AndroidHostService.stop(it) }
    }
}
