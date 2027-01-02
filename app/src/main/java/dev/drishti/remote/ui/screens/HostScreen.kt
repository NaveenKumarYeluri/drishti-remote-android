package dev.drishti.remote.ui.screens

import android.Manifest
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Place
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.drishti.core.localization.AppStrings
import dev.drishti.core.net.PairingInfo
import dev.drishti.core.net.PairingLink
import dev.drishti.core.net.QrCodeEncoder
import dev.drishti.core.net.QrCodeMatrix
import dev.drishti.core.protocol.ChatRules
import dev.drishti.remote.data.HostRules
import dev.drishti.remote.data.SessionFormat
import dev.drishti.remote.host.AndroidHostService
import dev.drishti.remote.host.HostAccessibilityService
import dev.drishti.remote.host.HostChatThreadUi
import dev.drishti.remote.host.HostEngine
import dev.drishti.remote.host.HostKeepAwakeOverlay
import dev.drishti.remote.host.HostRuntime
import dev.drishti.remote.host.HostUnattended
import dev.drishti.remote.ui.SettingsViewModel
import dev.drishti.remote.ui.components.InfoRow
import dev.drishti.remote.ui.components.SectionCard
import dev.drishti.remote.ui.components.ToggleRow
import java.text.DateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.delay

private data class HostStartRequest(
    val deviceId: String,
    val hostName: String,
    val port: Int,
    val relayUrl: String,
    val unattendedSalt: String,
    val unattendedVerifier: String,
    val shareAudio: Boolean,
    val shareMicrophone: Boolean,
    val acceptControllerMicrophone: Boolean,
    val enableP2P: Boolean,
    val captureMaxDimension: Int,
    val autoAcceptFiles: Boolean,
    val proxyUrl: String,
)

@Composable
fun HostScreen(
    settingsViewModel: SettingsViewModel,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val settings by settingsViewModel.settings.collectAsStateWithLifecycle()
    val hostState by HostRuntime.state.collectAsStateWithLifecycle()
    var openChatSessionId by remember { mutableStateOf<String?>(null) }
    var showQrDialog by remember { mutableStateOf(false) }
    LaunchedEffect(hostState.activeSessions, hostState.isRunning) {
        val openId = openChatSessionId
        if (!hostState.isRunning || (openId != null && hostState.activeSessions.none { it.id == openId })) {
            openChatSessionId = null
            HostRuntime.closeChat(openId)
        }
    }
    var accessibilityEnabled by remember { mutableStateOf(HostAccessibilityService.isEnabled(context)) }
    var canWriteSettings by remember { mutableStateOf(HostKeepAwakeOverlay.canDrawOverlays(context)) }
    val needsLegacyStoragePermission = Build.VERSION.SDK_INT <= Build.VERSION_CODES.P
    var storagePermissionGranted by remember {
        mutableStateOf(
            !needsLegacyStoragePermission ||
                ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.WRITE_EXTERNAL_STORAGE,
                ) == PackageManager.PERMISSION_GRANTED,
        )
    }
    val storagePermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted -> storagePermissionGranted = granted }
    var pendingStart by remember { mutableStateOf<HostStartRequest?>(null) }

    LaunchedEffect(settings.hostDeviceId) {
        if (!HostRules.isValidDeviceId(settings.hostDeviceId)) {
            settingsViewModel.ensureHostDeviceId()
        }
    }
    LaunchedEffect(Unit) {
        while (true) {
            accessibilityEnabled = HostAccessibilityService.isEnabled(context)
            canWriteSettings = HostKeepAwakeOverlay.canDrawOverlays(context)
            if (needsLegacyStoragePermission) {
                storagePermissionGranted = ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.WRITE_EXTERNAL_STORAGE,
                ) == PackageManager.PERMISSION_GRANTED
            }
            delay(1_000L)
        }
    }

    val captureLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        val request = pendingStart
        pendingStart = null
        val data = result.data
        if (result.resultCode == Activity.RESULT_OK && data != null && request != null) {
            AndroidHostService.start(
                context = context,
                resultCode = result.resultCode,
                resultData = data,
                deviceId = request.deviceId,
                hostName = request.hostName,
                port = request.port,
                relayUrl = request.relayUrl,
                unattendedSalt = request.unattendedSalt,
                unattendedVerifier = request.unattendedVerifier,
                shareAudio = request.shareAudio,
                shareMicrophone = request.shareMicrophone,
                acceptControllerMicrophone = request.acceptControllerMicrophone,
                enableP2P = request.enableP2P,
                captureMaxDimension = request.captureMaxDimension,
                autoAcceptFiles = request.autoAcceptFiles,
                proxyUrl = request.proxyUrl,
            )
        }
    }
    var sendTargetSessionId by remember { mutableStateOf<String?>(null) }
    val sendFileLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        val sessionId = sendTargetSessionId
        sendTargetSessionId = null
        if (uri != null && sessionId != null) {
            AndroidHostService.sendFile(context, sessionId, uri)
        }
    }

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        item {
            Text(
                text = "Host this device",
                style = MaterialTheme.typography.headlineMedium,
                color = MaterialTheme.colorScheme.onBackground,
                modifier = Modifier.semantics { heading() },
            )
        }

        if (hostState.isRunning || hostState.isStarting) {
            item {
                SectionCard(title = "Hosting", icon = Icons.Filled.PlayArrow) {
                    Text(
                        text = hostState.statusMessage,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    val chatNotice = hostState.chatNotice
                    if (!chatNotice.isNullOrBlank()) {
                        Text(
                            text = chatNotice,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                    val error = hostState.errorMessage
                    if (!error.isNullOrBlank()) {
                        Text(
                            text = error,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                    if (hostState.isRunning) {
                        InfoRow(
                            label = "DEVICE ID",
                            value = HostRules.formatDeviceId(hostState.deviceId),
                        )
                        Text(
                            text = "ONE-TIME CODE",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.primary,
                        )
                        Text(
                            text = hostState.oneTimeCode.ifBlank { "\u2014" },
                            style = MaterialTheme.typography.headlineMedium,
                            fontFamily = FontFamily.Monospace,
                        )
                        val now by produceState(
                            initialValue = System.currentTimeMillis(),
                            key1 = hostState.oneTimeCodeExpiresAtMs,
                        ) {
                            while (true) {
                                value = System.currentTimeMillis()
                                delay(1_000L)
                            }
                        }
                        val remainingSeconds = ((hostState.oneTimeCodeExpiresAtMs - now) / 1000L)
                            .coerceAtLeast(0L)
                        val minutes = remainingSeconds / 60L
                        val seconds = remainingSeconds % 60L
                        Text(
                            text = "Code expires in " + String.format(Locale.US, "%d:%02d", minutes, seconds),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        if (HostRules.isValidDeviceId(hostState.deviceId) || hostState.localAddresses.isNotEmpty()) {
                            OutlinedButton(
                                onClick = { showQrDialog = true },
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text(AppStrings.get("action.show_qr", settings.language.code))
                            }
                        }
                        InfoRow(
                            label = "Direct TCP",
                            value = if (hostState.directListening) {
                                "Listening on port ${hostState.directPort}"
                            } else {
                                "Not listening"
                            },
                        )
                        if (hostState.localAddresses.isNotEmpty()) {
                            InfoRow(
                                label = "DIRECT ADDRESSES",
                                value = hostState.localAddresses.joinToString("\n"),
                            )
                        }
                        InfoRow(
                            label = "Relay",
                            value = hostState.relayStatus,
                        )
                        if (hostState.relayCanCheck) {
                            OutlinedButton(
                                onClick = { AndroidHostService.checkRelay(context) },
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text("Check relay")
                            }
                        }
                        InfoRow(
                            label = "Input control",
                            value = if (accessibilityEnabled) {
                                "Accessibility input enabled"
                            } else {
                                "Enable Accessibility for touch/key input"
                            },
                        )
                        if (!accessibilityEnabled) {
                            OutlinedButton(
                                onClick = { HostAccessibilityService.openAccessibilitySettings(context) },
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text("Open Accessibility settings")
                            }
                        }
                        if (hostState.streamSummary.isNotBlank()) {
                            InfoRow(label = "Stream", value = hostState.streamSummary)
                        }
                        if (hostState.audioSharing) {
                            InfoRow(label = "Audio", value = "Sharing system audio")
                        } else if (settings.hostShareAudio && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                            Text(
                                text = "System audio sharing is not active for this hosting run. Allow audio capture and restart hosting to share system audio.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error,
                            )
                        }
                        if (hostState.microphoneSharing) {
                            InfoRow(label = "Microphone", value = "Sharing microphone live")
                        } else if (settings.hostShareMicrophone) {
                            Text(
                                text = "Microphone sharing is not active for this hosting run. Allow microphone permission and restart hosting.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error,
                            )
                        }
                        val hostRecording = hostState.hostRecording
                        InfoRow(
                            label = "HOST RECORDING",
                            value = if (hostRecording.isRecording) {
                                "Recording host screen \u2022 ${hostRecording.indicatorText}"
                            } else {
                                "Not recording"
                            },
                        )
                        OutlinedButton(
                            onClick = { AndroidHostService.toggleHostRecording(context) },
                            enabled = hostState.isRunning && hostRecording.canRecord,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(if (hostRecording.isRecording) "Stop recording" else "Record host screen")
                        }
                        Text(
                            text = "Host recordings are saved locally in Settings \u2192 Recordings in the same .drishtirec format (video-only; export MP4 from there).",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        hostState.hostRecordingNotice?.takeIf { it.isNotBlank() }?.let { notice ->
                            Text(
                                text = notice,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        if (hostState.activeSessions.isNotEmpty()) {
                            Text(
                                text = "ACTIVE SESSIONS",
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.primary,
                            )
                            hostState.activeSessions.forEach { session ->
                                val details = buildString {
                                    append(session.controllerName)
                                    if (session.viewOnly) append(" \u2022 view only")
                                    append(" \u2022 ${session.transport}")
                                }
                                Text(
                                    text = details,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurface,
                                )
                                val unread = hostState.chatThreads[session.id]?.unread ?: 0
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    OutlinedButton(
                                        onClick = {
                                            openChatSessionId = session.id
                                            HostRuntime.openChat(session.id, session.controllerName)
                                        },
                                        modifier = Modifier.weight(1f),
                                    ) {
                                        Text(if (unread > 0) "Chat ($unread)" else "Chat")
                                    }
                                    if (!session.viewOnly) {
                                        OutlinedButton(
                                            onClick = {
                                                sendTargetSessionId = session.id
                                                sendFileLauncher.launch(arrayOf("*/*"))
                                            },
                                            modifier = Modifier.weight(1f),
                                        ) {
                                            Text("Send file")
                                        }
                                    }
                                }
                                OutlinedButton(
                                    onClick = { AndroidHostService.disconnectSession(context, session.id) },
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Text("${AppStrings.get("action.disconnect", settings.language.code)} ${session.controllerName}")
                                }
                            }
                            val activeReceive = hostState.activeFileReceive
                            if (activeReceive != null) {
                                InfoRow(
                                    label = "RECEIVING FILE",
                                    value = "${activeReceive.fileName} \u2022 ${activeReceive.percent}% \u2022 " +
                                        "${SessionFormat.bytes(activeReceive.receivedBytes)} / " +
                                        SessionFormat.bytes(activeReceive.totalBytes),
                                )
                                LinearProgressIndicator(
                                    progress = { activeReceive.percent / 100f },
                                    modifier = Modifier.fillMaxWidth(),
                                )
                                OutlinedButton(
                                    onClick = { AndroidHostService.cancelFileReceive(context) },
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Text("Cancel receive")
                                }
                            }
                            val activeSend = hostState.activeFileSend
                            if (activeSend != null) {
                                val progressText = when {
                                    activeSend.totalBytes <= 0L ->
                                        if (activeSend.paused) {
                                            "Paused ${activeSend.fileName}"
                                        } else if (activeSend.preparing) {
                                            "Preparing ${activeSend.fileName}\u2026"
                                        } else {
                                            "Sending ${activeSend.fileName}\u2026"
                                        }

                                    activeSend.preparing ->
                                        "Preparing ${activeSend.fileName}\u2026 ${activeSend.percent}% \u2022 " +
                                            "${SessionFormat.bytes(activeSend.sentBytes)} / " +
                                            SessionFormat.bytes(activeSend.totalBytes)

                                    else -> buildString {
                                        append(if (activeSend.paused) "Paused" else if (activeSend.resumed) "Resuming" else "Sending")
                                        append(" ${activeSend.fileName} \u2022 ${activeSend.percent}% \u2022 ")
                                        append(SessionFormat.bytes(activeSend.sentBytes))
                                        append(" / ")
                                        append(SessionFormat.bytes(activeSend.totalBytes))
                                    }
                                }
                                InfoRow(label = "SENDING FILE", value = progressText)
                                if (!activeSend.preparing) {
                                    LinearProgressIndicator(
                                        progress = { activeSend.percent / 100f },
                                        modifier = Modifier.fillMaxWidth(),
                                    )
                                }
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    if (!activeSend.preparing) {
                                        OutlinedButton(
                                            onClick = { AndroidHostService.toggleFileSendPause(context) },
                                            modifier = Modifier.weight(1f),
                                        ) {
                                            Text(if (activeSend.paused) "Resume" else "Pause")
                                        }
                                    }
                                    OutlinedButton(
                                        onClick = { AndroidHostService.cancelFileSend(context) },
                                        modifier = Modifier.weight(1f),
                                    ) {
                                        Text("Cancel")
                                    }
                                }
                            }
                            val failedSend = hostState.failedFileSend
                            if (failedSend != null) {
                                Text(
                                    text = "File not sent: ${failedSend.fileName}\n${failedSend.message}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.error,
                                )
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Button(
                                        onClick = { AndroidHostService.retryFileSend(context) },
                                        modifier = Modifier.weight(1f),
                                    ) {
                                        Text("Retry")
                                    }
                                    OutlinedButton(
                                        onClick = { AndroidHostService.dismissFailedFileSend(context) },
                                        modifier = Modifier.weight(1f),
                                    ) {
                                        Text("Dismiss")
                                    }
                                }
                            }
                            val sendNotice = hostState.fileSendNotice
                            if (!sendNotice.isNullOrBlank()) {
                                Text(
                                    text = sendNotice,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                    Button(
                        onClick = { AndroidHostService.stop(context) },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("Stop hosting")
                    }
                }
            }
        } else {
            item {
                SectionCard(title = "Share this screen", icon = Icons.Filled.PlayArrow) {
                    Text(
                        text = "Hosting shares this device's screen with an approved controller using end-to-end encryption. Enable Accessibility below so the controller can tap, swipe and type; view-only controllers never send input.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        text = "Keep this screen open and the phone unlocked while hosting. On Android 15 and newer, locking the phone or pressing the power button makes Android stop screen sharing immediately; background and battery settings cannot prevent that.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    val error = hostState.errorMessage
                    if (!error.isNullOrBlank()) {
                        Text(
                            text = error,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }
            }

            item {
                HostSettingsCard(
                    settingsViewModel = settingsViewModel,
                    defaultHostName = HostEngine.defaultHostName(),
                )
            }

            item {
                HostAudioCard(settingsViewModel = settingsViewModel, settings = settings)
            }

            item {
                HostUnattendedCard(
                    settingsViewModel = settingsViewModel,
                    settings = settings,
                )
            }

            item {
                SectionCard(title = "This device as host", icon = Icons.Filled.Place) {
                    InfoRow(
                        label = "DEVICE ID",
                        value = if (HostRules.isValidDeviceId(settings.hostDeviceId)) {
                            HostRules.formatDeviceId(settings.hostDeviceId)
                        } else {
                            "Generating\u2026"
                        },
                    )
                    InfoRow(
                        label = "Input control",
                        value = if (accessibilityEnabled) {
                            "Accessibility input enabled"
                        } else {
                            "Not enabled (view-only works)"
                        },
                    )
                    if (!accessibilityEnabled) {
                        OutlinedButton(
                            onClick = { HostAccessibilityService.openAccessibilitySettings(context) },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text("Open Accessibility settings")
                        }
                    }
                    InfoRow(
                        label = "Background keep-awake",
                        value = if (canWriteSettings) {
                            "Enabled: a tiny invisible overlay keeps the screen on while hosting, even when Drishti is minimized"
                        } else {
                            "Optional: allow Display over other apps so the screen stays on when Drishti is minimized"
                        },
                    )
                    if (!canWriteSettings) {
                        OutlinedButton(
                            onClick = { HostKeepAwakeOverlay.openPermissionSettings(context) },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text("Allow background keep-awake")
                        }
                    }
                    InfoRow(
                        label = "Receive files",
                        value = if (storagePermissionGranted) {
                            "Receives controller files into Downloads/DrishtiRemote"
                        } else {
                            "Allow storage access to save controller files on Android 8-9"
                        },
                    )
                    if (!storagePermissionGranted) {
                        OutlinedButton(
                            onClick = {
                                storagePermissionLauncher.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
                            },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text("Allow storage access")
                        }
                    }
                    val deviceId = settings.hostDeviceId
                    val canStart = HostRules.isValidDeviceId(deviceId) && !hostState.isStarting
                    Button(
                        onClick = {
                            if (!canStart) return@Button
                            val hostName = HostRules.normalizeHostName(
                                settings.hostName,
                                HostEngine.defaultHostName(),
                            )
                            val port = HostRules.normalizePort(settings.hostPort)
                            val relayUrl = HostRules.normalizeRelayUrl(settings.hostRelayUrl).orEmpty()
                            val request = HostStartRequest(
                                deviceId = deviceId,
                                hostName = hostName,
                                port = port,
                                relayUrl = relayUrl,
                                unattendedSalt = settings.hostUnattendedSalt,
                                unattendedVerifier = settings.hostUnattendedVerifier,
                                shareAudio = settings.hostShareAudio && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q,
                                shareMicrophone = settings.hostShareMicrophone,
                                acceptControllerMicrophone = settings.hostAcceptControllerMicrophone,
                                enableP2P = settings.hostEnableP2P,
                                captureMaxDimension = HostRules.normalizeCaptureMaxDimension(settings.hostCaptureMaxDimension),
                                autoAcceptFiles = settings.hostAutoAcceptFiles,
                                proxyUrl = settings.proxyUrl,
                            )
                            val manager = context.getSystemService(Context.MEDIA_PROJECTION_SERVICE)
                                as? MediaProjectionManager
                            if (manager != null) {
                                pendingStart = request
                                try {
                                    captureLauncher.launch(manager.createScreenCaptureIntent())
                                } catch (_: Exception) {
                                    pendingStart = null
                                    HostRuntime.update {
                                        it.copy(errorMessage = "Could not open screen capture permission.")
                                    }
                                }
                            }
                        },
                        enabled = canStart,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(if (hostState.isStarting) "Starting\u2026" else "Start hosting")
                    }
                    Text(
                        text = "Android will ask for screen sharing permission. Starting hosting keeps a foreground notification visible until you stop. Keep the phone unlocked and Drishti Remote open; locking the screen or pressing the power button ends screen sharing on Android 15 and newer. With Display over other apps allowed, Drishti shows a tiny invisible keep-awake overlay while hosting so minimizing it to use another app does not let the phone sleep.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        item { Text("") }
    }

    val activeChatId = openChatSessionId
    if (activeChatId != null) {
        val chatSession = hostState.activeSessions.firstOrNull { it.id == activeChatId }
        if (chatSession != null) {
            HostChatDialog(
                sessionId = activeChatId,
                controllerName = chatSession.controllerName,
                thread = hostState.chatThreads[activeChatId],
                onDismiss = {
                    openChatSessionId = null
                    HostRuntime.closeChat(activeChatId)
                },
                onSend = { text -> AndroidHostService.sendChat(context, activeChatId, text) },
                onDraftChanged = { HostRuntime.clearChatError(activeChatId) },
            )
        }
    }

    if (showQrDialog && hostState.isRunning) {
        val relayUrl = HostRules.normalizeRelayUrl(settings.hostRelayUrl)?.takeIf { it.isNotBlank() }
        val hostName = HostRules.normalizeHostName(settings.hostName, HostEngine.defaultHostName())
        HostQrPairingDialog(
            deviceId = hostState.deviceId.takeIf { HostRules.isValidDeviceId(it) },
            hostName = hostName,
            relayUrl = relayUrl,
            directAddress = hostState.localAddresses.firstOrNull(),
            oneTimeCode = hostState.oneTimeCode,
            onDismiss = { showQrDialog = false },
        )
    }
}

@Composable
private fun HostQrPairingDialog(
    deviceId: String?,
    hostName: String,
    relayUrl: String?,
    directAddress: String?,
    oneTimeCode: String,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    var includeCode by rememberSaveable { mutableStateOf(false) }
    var copyStatus by remember { mutableStateOf<String?>(null) }

    val pairingLink = remember(deviceId, hostName, relayUrl, directAddress, oneTimeCode, includeCode) {
        try {
            PairingLink.build(
                PairingInfo(
                    deviceId = deviceId,
                    name = hostName,
                    relayUrl = relayUrl,
                    directAddress = directAddress,
                    code = if (includeCode) oneTimeCode else null,
                ),
                includeCode = includeCode,
            )
        } catch (_: Exception) {
            null
        }
    }
    val matrix = remember(pairingLink) {
        pairingLink?.let {
            try {
                QrCodeEncoder.encode(it)
            } catch (_: Exception) {
                null
            }
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Pairing QR code") },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    text = "Scan with Drishti Remote on another device to fill in connection details.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (matrix != null) {
                    Box(
                        modifier = Modifier
                            .size(220.dp)
                            .background(Color.White, RoundedCornerShape(12.dp))
                            .padding(8.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        QrCodeCanvas(matrix = matrix, modifier = Modifier.fillMaxSize().aspectRatio(1f))
                    }
                } else {
                    Text(
                        text = "No valid device ID or direct address is ready yet.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = deviceId?.let { "Device ID: ${HostRules.formatDeviceId(it)}" } ?: "Direct LAN only",
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace,
                    )
                    Text(
                        text = relayUrl?.let { "Relay: $it" } ?: "Relay: off",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        text = directAddress?.let { "Direct: $it" } ?: "Direct: off",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                ToggleRow(
                    title = "Include one-time code",
                    description = "Off by default. Unattended passwords are never included.",
                    checked = includeCode,
                    onCheckedChange = {
                        includeCode = it
                        copyStatus = null
                    },
                )
                copyStatus?.let { status ->
                    Text(
                        text = status,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            }
        },
        dismissButton = {
            TextButton(
                enabled = pairingLink != null,
                onClick = {
                    val link = pairingLink ?: return@TextButton
                    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                    if (clipboard != null) {
                        clipboard.setPrimaryClip(ClipData.newPlainText("Drishti pairing link", link))
                        copyStatus = if (includeCode) {
                            "Pairing link (with one-time code) copied."
                        } else {
                            "Pairing link copied."
                        }
                    } else {
                        copyStatus = "Could not access the clipboard."
                    }
                },
            ) {
                Text("Copy link")
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("Close")
            }
        },
    )
}

@Composable
private fun QrCodeCanvas(matrix: QrCodeMatrix, modifier: Modifier = Modifier) {
    Canvas(modifier = modifier) {
        drawRect(color = Color.White)
        val quietZone = 4
        val totalModules = matrix.size + quietZone * 2
        val side = minOf(size.width, size.height)
        val moduleSize = side / totalModules
        val offsetX = (size.width - moduleSize * totalModules) / 2f
        val offsetY = (size.height - moduleSize * totalModules) / 2f
        for (y in 0 until matrix.size) {
            for (x in 0 until matrix.size) {
                if (!matrix[x, y]) continue
                drawRect(
                    color = Color.Black,
                    topLeft = Offset(offsetX + (x + quietZone) * moduleSize, offsetY + (y + quietZone) * moduleSize),
                    size = Size(moduleSize + 0.35f, moduleSize + 0.35f),
                )
            }
        }
    }
}

@Composable
private fun HostChatDialog(
    sessionId: String,
    controllerName: String,
    thread: HostChatThreadUi?,
    onDismiss: () -> Unit,
    onSend: (String) -> Unit,
    onDraftChanged: () -> Unit,
) {
    var draft by rememberSaveable(sessionId) { mutableStateOf("") }
    val scrollState = rememberScrollState()
    val timeFormat = remember { DateFormat.getTimeInstance(DateFormat.SHORT) }
    val lines = thread?.lines.orEmpty()

    LaunchedEffect(lines.size) {
        if (lines.isNotEmpty()) {
            scrollState.scrollTo(scrollState.maxValue)
        }
    }

    fun send() {
        val normalized = ChatRules.normalize(draft)
        if (normalized.isValid) {
            draft = ""
            onSend(normalized.message)
        } else {
            onSend(draft)
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Chat with $controllerName") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (lines.isEmpty()) {
                    Text(
                        text = "No messages yet. Chat is end-to-end encrypted and never saved.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 80.dp, max = 280.dp)
                            .verticalScroll(scrollState),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        lines.forEach { line ->
                            val mine = !line.fromController
                            Box(
                                modifier = Modifier.fillMaxWidth(),
                                contentAlignment = if (mine) Alignment.TopEnd else Alignment.TopStart,
                            ) {
                                Column(
                                    modifier = Modifier.widthIn(max = 280.dp),
                                    horizontalAlignment = if (mine) Alignment.End else Alignment.Start,
                                    verticalArrangement = Arrangement.spacedBy(2.dp),
                                ) {
                                    Text(
                                        text = "${if (line.fromController) controllerName else "You"}  \u2022  " +
                                            timeFormat.format(Date(line.timestampMs)),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    Surface(
                                        shape = RoundedCornerShape(10.dp),
                                        color = if (line.fromController) {
                                            MaterialTheme.colorScheme.secondaryContainer
                                        } else {
                                            MaterialTheme.colorScheme.primaryContainer
                                        },
                                        contentColor = if (line.fromController) {
                                            MaterialTheme.colorScheme.onSecondaryContainer
                                        } else {
                                            MaterialTheme.colorScheme.onPrimaryContainer
                                        },
                                    ) {
                                        Text(
                                            text = line.text,
                                            style = MaterialTheme.typography.bodyMedium,
                                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
                val error = thread?.error
                if (!error.isNullOrBlank()) {
                    Text(
                        text = error,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                OutlinedTextField(
                    value = draft,
                    onValueChange = { value ->
                        draft = value.take(ChatRules.MAX_MESSAGE_CHARS)
                        onDraftChanged()
                    },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("Message") },
                    maxLines = 3,
                    keyboardOptions = KeyboardOptions(
                        capitalization = KeyboardCapitalization.Sentences,
                        imeAction = ImeAction.Send,
                    ),
                    keyboardActions = KeyboardActions(onSend = { send() }),
                )
            }
        },
        confirmButton = {
            Button(onClick = { send() }, enabled = draft.isNotBlank()) {
                Text("Send")
            }
        },
        dismissButton = {
            OutlinedButton(onClick = onDismiss) {
                Text("Close")
            }
        },
    )
}

@Composable
private fun HostAudioCard(
    settingsViewModel: SettingsViewModel,
    settings: dev.drishti.remote.data.AppSettings,
) {
    val context = LocalContext.current
    val supported = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
    var permissionGranted by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
                PackageManager.PERMISSION_GRANTED,
        )
    }
    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted -> permissionGranted = granted }
    LaunchedEffect(settings.hostShareAudio, supported) {
        if (supported) {
            permissionGranted = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.RECORD_AUDIO,
            ) == PackageManager.PERMISSION_GRANTED
        }
    }
    SectionCard(title = "Share system audio", icon = Icons.Filled.PlayArrow) {
        ToggleRow(
            title = "Share system audio",
            description = "Stream this device's media and game audio to controllers (off by default). Uses Android's playback capture; never recorded or logged. Changes apply the next time hosting starts.",
            checked = settings.hostShareAudio && supported,
            enabled = supported,
            onCheckedChange = { enabled ->
                if (enabled && !permissionGranted) {
                    permissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                }
                settingsViewModel.setHostShareAudio(enabled)
            },
        )
        if (!supported) {
            Text(
                text = "System audio sharing requires Android 10 or newer.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else if (settings.hostShareAudio && !permissionGranted) {
            Text(
                text = "Audio capture permission is needed for playback capture (Drishti does not use the microphone). Controllers hear audio after permission is granted and hosting is restarted.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
            OutlinedButton(
                onClick = { permissionLauncher.launch(Manifest.permission.RECORD_AUDIO) },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("Allow audio capture")
            }
        }
        ToggleRow(
            title = "Share microphone (opt-in)",
            description = "Stream this device's microphone to controllers separately from system audio (off by default). Requires explicit microphone permission; never recorded or logged. Changes apply next hosting start.",
            checked = settings.hostShareMicrophone,
            onCheckedChange = { enabled ->
                if (enabled && !permissionGranted) {
                    permissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                }
                settingsViewModel.setHostShareMicrophone(enabled)
            },
        )
        if (settings.hostShareMicrophone && !permissionGranted) {
            Text(
                text = "Microphone permission is required to share microphone audio.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        }
        ToggleRow(
            title = "Allow controller microphone (opt-in)",
            description = "Let full-control viewers send live microphone audio to this device's speakers (off by default; blocked in view-only sessions). Never recorded or logged. Changes apply next hosting start.",
            checked = settings.hostAcceptControllerMicrophone,
            onCheckedChange = { enabled ->
                settingsViewModel.setHostAcceptControllerMicrophone(enabled)
            },
        )
    }
}

@Composable
private fun HostUnattendedCard(
    settingsViewModel: SettingsViewModel,
    settings: dev.drishti.remote.data.AppSettings,
) {
    val enabled = HostUnattended.parse(settings.hostUnattendedSalt, settings.hostUnattendedVerifier) != null
    // Passwords are kept in memory only and never saved into instance state.
    var password by remember { mutableStateOf("") }
    var confirm by remember { mutableStateOf("") }
    var status by remember { mutableStateOf<String?>(null) }
    var statusIsError by remember { mutableStateOf(false) }

    SectionCard(title = "Unattended access", icon = Icons.Filled.Lock) {
        if (enabled) {
            Text(
                text = "Unattended access is enabled. Controllers using the unattended password skip the Allow prompt. Only a salted SRP verifier is stored on this device, never the password.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            OutlinedButton(
                onClick = {
                    settingsViewModel.clearHostUnattendedPassword()
                    password = ""
                    confirm = ""
                    statusIsError = false
                    status = "Unattended access disabled. Approval is required again."
                },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("Remove unattended password")
            }
        } else {
            Text(
                text = "Optional: set a password of at least 8 characters so controllers can connect without the Allow prompt. Only a salted verifier is stored; the one-time code still works for attended access.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            OutlinedTextField(
                value = password,
                onValueChange = { value ->
                    if (value.length <= 256) {
                        password = value
                        status = null
                    }
                },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("Unattended password") },
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            )
            OutlinedTextField(
                value = confirm,
                onValueChange = { value ->
                    if (value.length <= 256) {
                        confirm = value
                        status = null
                    }
                },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("Confirm password") },
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            )
            Button(
                onClick = {
                    val error = settingsViewModel.saveHostUnattendedPassword(password, confirm)
                    if (error != null) {
                        status = error
                        statusIsError = true
                    } else {
                        password = ""
                        confirm = ""
                        statusIsError = false
                        status = "Unattended access enabled. Only a salted verifier is stored on this device."
                    }
                },
                enabled = password.isNotEmpty() && confirm.isNotEmpty(),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("Set unattended password")
            }
        }
        val message = status
        if (message != null) {
            Text(
                text = message,
                style = MaterialTheme.typography.bodySmall,
                color = if (statusIsError) {
                    MaterialTheme.colorScheme.error
                } else {
                    MaterialTheme.colorScheme.primary
                },
            )
        }
        Text(
            text = "Unattended connections skip the approval prompt. Changes apply the next time hosting starts.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun HostSettingsCard(
    settingsViewModel: SettingsViewModel,
    defaultHostName: String,
) {
    val settings by settingsViewModel.settings.collectAsStateWithLifecycle()
    var nameInput by rememberSaveable(settings.hostName) {
        mutableStateOf(settings.hostName.ifBlank { defaultHostName })
    }
    var portInput by rememberSaveable(settings.hostPort) {
        mutableStateOf(settings.hostPort.toString())
    }
    var relayInput by rememberSaveable(settings.hostRelayUrl) {
        mutableStateOf(settings.hostRelayUrl)
    }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var savedMessage by remember { mutableStateOf<String?>(null) }

    SectionCard(title = "Hosting settings", icon = Icons.Filled.Refresh) {
        OutlinedTextField(
            value = nameInput,
            onValueChange = { value ->
                if (value.length <= HostRules.MAX_HOST_NAME_LENGTH) {
                    nameInput = value
                    savedMessage = null
                }
            },
            modifier = Modifier.fillMaxWidth(),
            label = { Text("Host display name") },
            supportingText = { Text("Shown to controllers on the approval prompt.") },
            singleLine = true,
        )
        OutlinedTextField(
            value = portInput,
            onValueChange = { value ->
                portInput = value.filter { it.isDigit() }.take(5)
                savedMessage = null
            },
            modifier = Modifier.fillMaxWidth(),
            label = { Text("Direct TCP port") },
            supportingText = { Text("Default ${HostRules.DEFAULT_PORT}; ${HostRules.MIN_PORT}-${HostRules.MAX_PORT}") },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        )
        OutlinedTextField(
            value = relayInput,
            onValueChange = { value ->
                if (value.length <= HostRules.MAX_RELAY_URL_LENGTH) {
                    relayInput = value
                    savedMessage = null
                }
            },
            modifier = Modifier.fillMaxWidth(),
            label = { Text("Relay URL (optional)") },
            supportingText = { Text("Leave blank for LAN/direct only, or enter ws:// or wss:// self-hosted relay URL.") },
            singleLine = true,
        )
        ToggleRow(
            title = "Direct P2P (UDP hole punching)",
            description = "Try a direct peer-to-peer UDP path (IPv4 or IPv6) when the self-hosted relay supports it, falling back to the relay if hole punching fails. Changes apply the next time hosting starts.",
            checked = settings.hostEnableP2P,
            onCheckedChange = { enabled -> settingsViewModel.setHostEnableP2P(enabled) },
        )
        ToggleRow(
            title = "Auto-accept files from controllers",
            description = "When off, each regular file sent by a controller asks Accept/Decline. Clipboard copied-file batches always sync automatically. Changes apply the next time hosting starts.",
            checked = settings.hostAutoAcceptFiles,
            onCheckedChange = { enabled -> settingsViewModel.setHostAutoAcceptFiles(enabled) },
        )
        Text(
            text = "Capture resolution",
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurface,
        )
        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            HostRules.CAPTURE_MAX_DIMENSION_OPTIONS.forEach { option ->
                FilterChip(
                    selected = settings.hostCaptureMaxDimension == option,
                    onClick = { settingsViewModel.setHostCaptureMaxDimension(option) },
                    label = { Text("${option} px") },
                )
            }
        }
        Text(
            text = "Longest side of the shared screen (default ${HostRules.DEFAULT_CAPTURE_MAX_DIMENSION} px). Rotation is handled automatically; changes apply the next time hosting starts.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (!errorMessage.isNullOrBlank()) {
            Text(
                text = errorMessage!!,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        }
        if (!savedMessage.isNullOrBlank()) {
            Text(
                text = savedMessage!!,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                onClick = {
                    val portErrorValue = HostRules.portError(portInput)
                    val relayErrorValue = HostRules.relayUrlError(relayInput)
                    val normalizedRelay = HostRules.normalizeRelayUrl(relayInput)
                    when {
                        portErrorValue != null -> errorMessage = portErrorValue
                        relayErrorValue != null || normalizedRelay == null -> errorMessage = relayErrorValue
                        else -> {
                            val port = HostRules.parsePort(portInput) ?: HostRules.DEFAULT_PORT
                            val name = HostRules.normalizeHostName(nameInput, defaultHostName)
                            settingsViewModel.saveHostSettings(name, port, normalizedRelay)
                            errorMessage = null
                            savedMessage = "Host settings saved."
                        }
                    }
                },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("Save host settings")
            }
        }
    }
}
