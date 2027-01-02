package dev.drishti.remote.ui.screens

import android.Manifest
import android.app.Activity
import android.content.ClipboardManager
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.view.KeyEvent
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.foundation.focusable
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.drishti.core.input.InputControls
import dev.drishti.core.input.RemoteKey
import dev.drishti.core.protocol.ChatRules
import dev.drishti.core.protocol.ClipboardRules
import dev.drishti.core.protocol.ControlMessage
import dev.drishti.core.protocol.MouseButtons
import dev.drishti.core.session.ConnectionQualityRules
import dev.drishti.core.session.ControllerCloseReasons
import dev.drishti.core.transfer.FileTransferDirection
import dev.drishti.core.transfer.FileTransferOffer
import dev.drishti.core.transfer.FileTransferProgress
import dev.drishti.core.transport.TransportKind
import dev.drishti.remote.audio.AudioUiState
import dev.drishti.remote.data.ConnectionRoute
import dev.drishti.remote.data.SessionFormat
import dev.drishti.remote.data.StreamDefaults
import dev.drishti.remote.data.StreamPreset
import dev.drishti.remote.recording.RecordingUiState
import dev.drishti.remote.ui.ChatTranscriptState
import dev.drishti.remote.ui.DecodedFrame
import dev.drishti.remote.ui.FailedFileSendUi
import dev.drishti.remote.ui.SessionUiState
import dev.drishti.remote.ui.SessionViewModel
import dev.drishti.remote.ui.SettingsViewModel
import dev.drishti.remote.ui.components.InfoRow
import dev.drishti.remote.ui.components.SectionCard
import dev.drishti.remote.ui.input.AndroidClipboard
import dev.drishti.remote.ui.input.AndroidKeyMap
import dev.drishti.remote.ui.input.ClipboardText
import dev.drishti.remote.ui.input.InputMode
import dev.drishti.remote.ui.input.KeyboardPanel
import dev.drishti.remote.ui.input.TouchSurface
import dev.drishti.remote.ui.input.VirtualCursor
import dev.drishti.remote.viewer.ViewerStatsSnapshot
import java.text.DateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun ViewerScreen(
    sessionViewModel: SessionViewModel,
    settingsViewModel: SettingsViewModel,
    modifier: Modifier = Modifier,
) {
    val state by sessionViewModel.uiState.collectAsStateWithLifecycle()
    val reconnectNeedsSecret by sessionViewModel.reconnectNeedsSecret.collectAsStateWithLifecycle()
    val reconnectError by sessionViewModel.reconnectError.collectAsStateWithLifecycle()
    val reconnectUsesPassword by sessionViewModel.reconnectUsesPassword.collectAsStateWithLifecycle()
    val frameState = sessionViewModel.frame.collectAsStateWithLifecycle()
    val hasFrame by remember { derivedStateOf { frameState.value != null } }
    val stats by sessionViewModel.stats.collectAsStateWithLifecycle()
    val latencyMs by sessionViewModel.latencyMs.collectAsStateWithLifecycle()
    val selectedDisplay by sessionViewModel.selectedDisplay.collectAsStateWithLifecycle()
    val settings by settingsViewModel.settings.collectAsStateWithLifecycle()
    var inputModeName by rememberSaveable { mutableStateOf(InputMode.Direct.name) }
    val inputMode = InputMode.valueOf(inputModeName)
    val virtualCursor = remember { VirtualCursor() }
    var stickyModifiers by remember { mutableStateOf(emptySet<RemoteKey>()) }
    var keyboardOpen by rememberSaveable { mutableStateOf(false) }
    var imeFocused by remember { mutableStateOf(false) }
    val viewerFocus = remember { FocusRequester() }
    val remoteClipboard by sessionViewModel.remoteClipboard.collectAsStateWithLifecycle()
    val remoteClipboardImage by sessionViewModel.remoteClipboardImage.collectAsStateWithLifecycle()
    val remoteClipboardFiles by sessionViewModel.remoteClipboardFiles.collectAsStateWithLifecycle()
    val appContext = LocalContext.current.applicationContext
    val clipboardScope = rememberCoroutineScope()
    val clipboardManager = remember(appContext) {
        appContext.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
    }
    val clipboardSync = remember { ClipboardSyncState() }
    val activeTransfers by sessionViewModel.activeTransfers.collectAsStateWithLifecycle()
    val failedSend by sessionViewModel.failedSend.collectAsStateWithLifecycle()
    val pendingOffer by sessionViewModel.pendingOffer.collectAsStateWithLifecycle()
    val recordingState by sessionViewModel.recordingState.collectAsStateWithLifecycle()
    val audioState by sessionViewModel.audioState.collectAsStateWithLifecycle()
    val microphoneState by sessionViewModel.microphoneState.collectAsStateWithLifecycle()
    val controllerMicActive by sessionViewModel.controllerMicActive.collectAsStateWithLifecycle()
    val micPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (granted) {
            sessionViewModel.toggleControllerMicrophone()
        } else {
            Toast.makeText(appContext, "Microphone permission is required to talk.", Toast.LENGTH_SHORT).show()
        }
    }
    val chat by sessionViewModel.chat.collectAsStateWithLifecycle()
    val chatError by sessionViewModel.chatError.collectAsStateWithLifecycle()
    var chatInputFocused by remember { mutableStateOf(false) }
    var pendingNotificationPick by remember { mutableStateOf(false) }
    var pendingNotificationAcceptId by remember { mutableStateOf<UUID?>(null) }
    var pendingNotificationAcceptAutoAccept by remember { mutableStateOf(false) }
    var pendingStorageAcceptId by remember { mutableStateOf<UUID?>(null) }
    var pendingStorageAcceptAutoAccept by remember { mutableStateOf(false) }

    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) {
            sessionViewModel.queueFileSend(uris)
        }
    }
    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) {
        if (pendingNotificationPick) {
            pendingNotificationPick = false
            filePicker.launch(arrayOf("*/*"))
        }
        val acceptId = pendingNotificationAcceptId
        pendingNotificationAcceptId = null
        val autoAccept = pendingNotificationAcceptAutoAccept
        pendingNotificationAcceptAutoAccept = false
        if (acceptId != null) {
            sessionViewModel.acceptTransferOffer(acceptId, autoAccept)
        }
    }
    val storagePermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        val acceptId = pendingStorageAcceptId
        pendingStorageAcceptId = null
        val autoAccept = pendingStorageAcceptAutoAccept
        pendingStorageAcceptAutoAccept = false
        if (acceptId != null) {
            if (granted) {
                sessionViewModel.acceptTransferOffer(acceptId, autoAccept)
            } else {
                Toast.makeText(
                    appContext,
                    "Storage permission is required to save files to Downloads",
                    Toast.LENGTH_LONG,
                ).show()
            }
        }
    }
    val connected = state as? SessionUiState.Connected
    val interactive = connected != null && !connected.info.viewOnly
    val clipboardSupported = connected != null &&
        !connected.info.viewOnly &&
        connected.info.supportsClipboard
    val latestAutoSync by rememberUpdatedState(settings.clipboardAutoSync)
    val latestInteractive by rememberUpdatedState(interactive)
    val latestClipboardSupported by rememberUpdatedState(clipboardSupported)

    fun tapKey(key: RemoteKey) {
        sessionViewModel.sendInput(InputControls.key(key, down = true))
        sessionViewModel.sendInput(InputControls.key(key, down = false))
    }

    fun toggleSticky(key: RemoteKey) {
        if (key in stickyModifiers) {
            stickyModifiers = stickyModifiers - key
            sessionViewModel.sendInput(InputControls.key(key, down = false))
        } else {
            stickyModifiers = stickyModifiers + key
            sessionViewModel.sendInput(InputControls.key(key, down = true))
        }
    }

    fun releaseStickyModifiers() {
        stickyModifiers.forEach { key ->
            sessionViewModel.sendInput(InputControls.key(key, down = false))
        }
        stickyModifiers = emptySet()
    }

    fun toggleKeyboard() {
        if (keyboardOpen) {
            releaseStickyModifiers()
            keyboardOpen = false
        } else {
            keyboardOpen = true
        }
    }

    fun launchFilePicker() {
        val needsNotificationPermission = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(
                appContext,
                Manifest.permission.POST_NOTIFICATIONS,
            ) != PackageManager.PERMISSION_GRANTED
        if (needsNotificationPermission) {
            pendingNotificationPick = true
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            filePicker.launch(arrayOf("*/*"))
        }
    }

    fun acceptOfferWithPermissions(transferId: UUID, autoAcceptForSession: Boolean = false) {
        val needsLegacyStorage = Build.VERSION.SDK_INT < Build.VERSION_CODES.Q &&
            ContextCompat.checkSelfPermission(
                appContext,
                Manifest.permission.WRITE_EXTERNAL_STORAGE,
            ) != PackageManager.PERMISSION_GRANTED
        if (needsLegacyStorage) {
            pendingStorageAcceptId = transferId
            pendingStorageAcceptAutoAccept = autoAcceptForSession
            storagePermissionLauncher.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
            return
        }
        val needsNotificationPermission = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(
                appContext,
                Manifest.permission.POST_NOTIFICATIONS,
            ) != PackageManager.PERMISSION_GRANTED
        if (needsNotificationPermission) {
            pendingNotificationAcceptId = transferId
            pendingNotificationAcceptAutoAccept = autoAcceptForSession
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            sessionViewModel.acceptTransferOffer(transferId, autoAcceptForSession)
        }
    }

    LaunchedEffect(interactive) {
        if (!interactive) {
            keyboardOpen = false
            imeFocused = false
            stickyModifiers = emptySet()
        }
    }

    LaunchedEffect(interactive, imeFocused) {
        if (interactive && !imeFocused) {
            runCatching { viewerFocus.requestFocus() }
        }
    }

    LaunchedEffect(sessionViewModel) {
        sessionViewModel.clipboardEvents.collect { text ->
            if (latestInteractive && latestClipboardSupported && latestAutoSync) {
                clipboardSync.lastAppliedSignature = ClipboardRules.textSignature(text)
                AndroidClipboard.write(appContext, text)
            }
        }
    }

    LaunchedEffect(sessionViewModel) {
        sessionViewModel.clipboardImageEvents.collect { png ->
            if (latestInteractive && latestClipboardSupported && latestAutoSync) {
                clipboardSync.lastAppliedSignature = ClipboardRules.imageSignature(png)
                AndroidClipboard.writeImagePng(appContext, png)
            }
        }
    }

    LaunchedEffect(sessionViewModel) {
        sessionViewModel.clipboardFilesEvents.collect { locations ->
            if (latestInteractive && latestClipboardSupported && latestAutoSync) {
                val uris = locations.mapNotNull { runCatching { Uri.parse(it) }.getOrNull() }
                if (uris.isNotEmpty()) {
                    clipboardSync.lastAppliedSignature = ClipboardRules.filesSignature(locations)
                    val written = AndroidClipboard.writeUris(appContext, uris)
                    if (written) {
                        val message = if (locations.size == 1) {
                            val name = withContext(Dispatchers.IO) {
                                AndroidClipboard.fileDisplayName(appContext, uris.first())
                            }
                            "Clipboard file received: $name"
                        } else {
                            "Clipboard files received: ${locations.size}"
                        }
                        Toast.makeText(appContext, message, Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }
    }

    LaunchedEffect(sessionViewModel) {
        sessionViewModel.transferMessages.collect { message ->
            Toast.makeText(appContext, message, Toast.LENGTH_SHORT).show()
        }
    }

    LaunchedEffect(sessionViewModel) {
        sessionViewModel.recordingMessages.collect { message ->
            Toast.makeText(appContext, message, Toast.LENGTH_LONG).show()
        }
    }

    LaunchedEffect(sessionViewModel) {
        sessionViewModel.audioMessages.collect { message ->
            Toast.makeText(appContext, message, Toast.LENGTH_LONG).show()
        }
    }

    LaunchedEffect(sessionViewModel) {
        sessionViewModel.microphoneMessages.collect { message ->
            Toast.makeText(appContext, message, Toast.LENGTH_LONG).show()
        }
    }

    DisposableEffect(clipboardManager, interactive, settings.clipboardAutoSync, clipboardSupported) {
        val enabled = interactive && settings.clipboardAutoSync && clipboardSupported
        val listener = ClipboardManager.OnPrimaryClipChangedListener {
            if (enabled) {
                clipboardScope.launch {
                    val files = withContext(Dispatchers.IO) {
                        AndroidClipboard.readFileBatch(appContext)
                    }
                    if (files != null) {
                        val signature = files.signature
                        if (signature != clipboardSync.lastAppliedSignature &&
                            signature != clipboardSync.lastSentSignature
                        ) {
                            clipboardSync.lastSentSignature = signature
                            sessionViewModel.setClipboardFiles(files.uris)
                        }
                        return@launch
                    }
                    val image = withContext(Dispatchers.IO) {
                        AndroidClipboard.readImagePng(appContext)
                    }
                    if (image != null) {
                        val signature = ClipboardRules.imageSignature(image)
                        if (signature != clipboardSync.lastAppliedSignature &&
                            signature != clipboardSync.lastSentSignature
                        ) {
                            clipboardSync.lastSentSignature = signature
                            sessionViewModel.setClipboardImage(image)
                        }
                        return@launch
                    }
                    val text = withContext(Dispatchers.IO) { AndroidClipboard.read(appContext) }
                    if (text != null) {
                        val signature = ClipboardRules.textSignature(text)
                        if (signature != clipboardSync.lastAppliedSignature &&
                            signature != clipboardSync.lastSentSignature
                        ) {
                            clipboardSync.lastSentSignature = signature
                            sessionViewModel.setClipboard(text)
                        }
                    }
                }
            }
        }
        if (enabled) {
            clipboardManager?.addPrimaryClipChangedListener(listener)
        }
        onDispose {
            clipboardManager?.removePrimaryClipChangedListener(listener)
        }
    }

    ViewerImmersive()

    Surface(
        modifier = modifier.fillMaxSize(),
        color = Color.Black,
        contentColor = Color.White,
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .focusRequester(viewerFocus)
                .focusable()
                .onPreviewKeyEvent { event ->
                    if (!interactive) {
                        return@onPreviewKeyEvent false
                    }
                    if (chatInputFocused) {
                        return@onPreviewKeyEvent false
                    }
                    val native = event.nativeKeyEvent
                    val action = native.action
                    if (action != KeyEvent.ACTION_DOWN && action != KeyEvent.ACTION_UP) {
                        return@onPreviewKeyEvent false
                    }
                    val remoteKey = AndroidKeyMap.toRemoteKey(native.keyCode)
                        ?: return@onPreviewKeyEvent false
                    val shortcutHeld = native.isCtrlPressed || native.isAltPressed ||
                        native.isMetaPressed ||
                        stickyModifiers.any { it.isControlKey || it.isAltKey || it.isWindowsKey }
                    val fieldHandled = imeFocused && !shortcutHeld && (
                        remoteKey.isTextKey ||
                            remoteKey == RemoteKey.Backspace ||
                            remoteKey == RemoteKey.Delete ||
                            remoteKey == RemoteKey.Enter
                        )
                    if (fieldHandled) {
                        return@onPreviewKeyEvent false
                    }
                    sessionViewModel.sendInput(
                        InputControls.key(remoteKey, down = action == KeyEvent.ACTION_DOWN),
                    )
                    true
                },
        ) {
            RemoteVideoSurface(
                frameState = frameState,
                interactive = interactive,
                inputMode = inputMode,
                virtualCursor = virtualCursor,
                onInput = sessionViewModel::sendInput,
            )
            when (val current = state) {
                is SessionUiState.Connected -> ConnectedOverlay(
                    state = current,
                    recording = recordingState,
                    onToggleRecording = sessionViewModel::toggleRecording,
                    audio = audioState,
                    onToggleAudioMute = sessionViewModel::toggleAudioMute,
                    microphone = microphoneState,
                    onToggleMicrophoneMute = sessionViewModel::toggleMicrophoneMute,
                    controllerMicActive = controllerMicActive,
                    onToggleControllerMicrophone = {
                        if (controllerMicActive) {
                            sessionViewModel.toggleControllerMicrophone()
                        } else if (ContextCompat.checkSelfPermission(
                                appContext,
                                Manifest.permission.RECORD_AUDIO,
                            ) == PackageManager.PERMISSION_GRANTED
                        ) {
                            sessionViewModel.toggleControllerMicrophone()
                        } else {
                            micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                        }
                    },
                    hasFrame = hasFrame,
                    stats = stats,
                    latencyMs = latencyMs,
                    streamDefaults = settings.stream,
                    selectedDisplay = selectedDisplay,
                    inputMode = inputMode,
                    onInputModeChange = { selected ->
                        if (selected != inputMode) {
                            virtualCursor.reset()
                            inputModeName = selected.name
                        }
                    },
                    keyboardOpen = keyboardOpen,
                    stickyModifiers = stickyModifiers,
                    onToggleKeyboard = { toggleKeyboard() },
                    onToggleSticky = { key -> toggleSticky(key) },
                    onKeyTap = { key -> tapKey(key) },
                    onSendMessages = { messages ->
                        messages.forEach(sessionViewModel::sendInput)
                    },
                    onTextFieldFocusChanged = { imeFocused = it },
                    clipboardAutoSync = settings.clipboardAutoSync,
                    remoteClipboard = remoteClipboard,
                    remoteClipboardImage = remoteClipboardImage,
                    remoteClipboardFiles = remoteClipboardFiles,
                    clipboardSupported = clipboardSupported,
                    onAutoSyncChange = settingsViewModel::setClipboardAutoSync,
                    onRequestClipboard = sessionViewModel::requestClipboard,
                    onCopyFilesToPhone = {
                        val locations = remoteClipboardFiles
                        if (!locations.isNullOrEmpty()) {
                            val uris = locations.mapNotNull { runCatching { Uri.parse(it) }.getOrNull() }
                            if (uris.isNotEmpty()) {
                                clipboardSync.lastAppliedSignature =
                                    ClipboardRules.filesSignature(locations)
                                val written = AndroidClipboard.writeUris(appContext, uris)
                                Toast.makeText(
                                    appContext,
                                    if (written) {
                                        "Copied PC clipboard files to phone"
                                    } else {
                                        "Could not copy files to phone"
                                    },
                                    Toast.LENGTH_SHORT,
                                ).show()
                            }
                        }
                    },
                    onSendPhoneClipboard = {
                        clipboardScope.launch {
                            val files = withContext(Dispatchers.IO) {
                                AndroidClipboard.readFileBatch(appContext)
                            }
                            if (files != null) {
                                clipboardSync.lastSentSignature = files.signature
                                sessionViewModel.setClipboardFiles(files.uris)
                                Toast.makeText(
                                    appContext,
                                    "Sending clipboard files to PC",
                                    Toast.LENGTH_SHORT,
                                ).show()
                                return@launch
                            }
                            val text = withContext(Dispatchers.IO) { AndroidClipboard.read(appContext) }
                            if (text.isNullOrEmpty()) {
                                Toast.makeText(appContext, "Phone clipboard is empty", Toast.LENGTH_SHORT).show()
                            } else {
                                clipboardSync.lastSentSignature = ClipboardRules.textSignature(text)
                                sessionViewModel.setClipboard(text)
                                Toast.makeText(appContext, "Sent to PC clipboard", Toast.LENGTH_SHORT).show()
                            }
                        }
                    },
                    onSendPhoneImage = {
                        clipboardScope.launch {
                            val image = withContext(Dispatchers.IO) {
                                AndroidClipboard.readImagePng(appContext)
                            }
                            if (image == null) {
                                Toast.makeText(
                                    appContext,
                                    "Phone clipboard has no image",
                                    Toast.LENGTH_SHORT,
                                ).show()
                            } else {
                                clipboardSync.lastSentSignature = ClipboardRules.imageSignature(image)
                                sessionViewModel.setClipboardImage(image)
                                Toast.makeText(appContext, "Sent image to PC clipboard", Toast.LENGTH_SHORT).show()
                            }
                        }
                    },
                    onCopyClipboardToPhone = {
                        val text = remoteClipboard
                        if (!text.isNullOrEmpty()) {
                            clipboardSync.lastAppliedSignature = ClipboardRules.textSignature(text)
                            AndroidClipboard.write(appContext, text)
                            Toast.makeText(appContext, "Copied PC clipboard to phone", Toast.LENGTH_SHORT).show()
                        }
                    },
                    onCopyImageToPhone = {
                        val image = remoteClipboardImage
                        if (image != null) {
                            clipboardSync.lastAppliedSignature = ClipboardRules.imageSignature(image)
                            val written = AndroidClipboard.writeImagePng(appContext, image)
                            Toast.makeText(
                                appContext,
                                if (written) {
                                    "Copied PC clipboard image to phone"
                                } else {
                                    "Could not copy image to phone"
                                },
                                Toast.LENGTH_SHORT,
                            ).show()
                        }
                    },
                    onSelectDisplay = sessionViewModel::selectDisplay,
                    onCopyDiagnostics = {
                        val text = sessionViewModel.buildDiagnostics().toText()
                        clipboardSync.lastAppliedSignature = ClipboardRules.textSignature(text)
                        AndroidClipboard.write(appContext, text)
                        Toast.makeText(
                            appContext,
                            "Diagnostics copied to clipboard.",
                            Toast.LENGTH_SHORT,
                        ).show()
                    },
                    onApplyPreset = { preset ->
                        sessionViewModel.applyStreamDefaults(preset.defaults)
                    },
                    onRightClick = {
                        val point = virtualCursor.point
                        sessionViewModel.sendInput(
                            InputControls.mouseButton(MouseButtons.RIGHT, down = true, point.x, point.y),
                        )
                        sessionViewModel.sendInput(
                            InputControls.mouseButton(MouseButtons.RIGHT, down = false, point.x, point.y),
                        )
                    },
                    activeTransfers = activeTransfers,
                    failedSend = failedSend,
                    pendingOffer = pendingOffer,
                    onAcceptOffer = { transferId, autoAccept -> acceptOfferWithPermissions(transferId, autoAccept) },
                    onDeclineOffer = sessionViewModel::declineTransferOffer,
                    onSendFiles = { launchFilePicker() },
                    onCancelSend = sessionViewModel::cancelSendTransfer,
                    onCancelReceive = sessionViewModel::cancelReceiveTransfer,
                    onTogglePauseSend = sessionViewModel::toggleSendPause,
                    onRetryFailedSend = sessionViewModel::retryFailedSend,
                    onDismissFailedSend = sessionViewModel::dismissFailedSend,
                    chat = chat,
                    chatError = chatError,
                    onSendChat = sessionViewModel::sendChat,
                    onChatOpenChanged = sessionViewModel::setChatOpen,
                    onClearChatError = sessionViewModel::clearChatError,
                    onChatInputFocusChanged = { focused -> chatInputFocused = focused },
                    onDisconnect = sessionViewModel::disconnect,
                )

                is SessionUiState.Closed -> ClosedOverlay(
                    state = current,
                    reconnectNeedsSecret = reconnectNeedsSecret,
                    reconnectError = reconnectError,
                    reconnectUsesPassword = reconnectUsesPassword,
                    onReconnect = { secret -> sessionViewModel.reconnect(secret) },
                    onDisconnect = sessionViewModel::dismissClosed,
                )

                else -> Unit
            }
        }
    }
}

@Composable
private fun RemoteVideoSurface(
    frameState: State<DecodedFrame?>,
    interactive: Boolean,
    inputMode: InputMode,
    virtualCursor: VirtualCursor,
    onInput: (ControlMessage) -> Unit,
) {
    val frame by frameState
    frame?.let { decoded ->
        Image(
            bitmap = decoded.image,
            contentDescription = "Remote PC screen",
            modifier = Modifier.fillMaxSize(),
            contentScale = ContentScale.Fit,
        )
        if (interactive) {
            TouchSurface(
                interactive = true,
                mode = inputMode,
                frameWidth = decoded.width,
                frameHeight = decoded.height,
                cursor = virtualCursor,
                onInput = onInput,
            )
        }
    }
}

@Composable
private fun ViewerImmersive() {
    val context = LocalContext.current
    val view = LocalView.current
    val window = remember(context) { context.findActivity()?.window }

    DisposableEffect(view, window) {
        view.keepScreenOn = true
        val controller = window?.let { WindowCompat.getInsetsController(it, view) }
        val previousLightStatusBars = controller?.isAppearanceLightStatusBars ?: false
        // Keep the status bar (clock, battery, connectivity) visible over the black viewer
        // background; hide only the navigation bar to preserve screen space.
        controller?.isAppearanceLightStatusBars = false
        controller?.systemBarsBehavior =
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller?.show(WindowInsetsCompat.Type.statusBars())
        controller?.hide(WindowInsetsCompat.Type.navigationBars())
        onDispose {
            view.keepScreenOn = false
            controller?.isAppearanceLightStatusBars = previousLightStatusBars
            controller?.show(WindowInsetsCompat.Type.systemBars())
        }
    }
}

@Composable
private fun ConnectedOverlay(
    state: SessionUiState.Connected,
    recording: RecordingUiState,
    onToggleRecording: () -> Unit,
    audio: AudioUiState,
    onToggleAudioMute: () -> Unit,
    microphone: AudioUiState,
    onToggleMicrophoneMute: () -> Unit,
    controllerMicActive: Boolean,
    onToggleControllerMicrophone: () -> Unit,
    hasFrame: Boolean,
    stats: ViewerStatsSnapshot,
    latencyMs: Long?,
    streamDefaults: StreamDefaults,
    selectedDisplay: Int,
    inputMode: InputMode,
    onInputModeChange: (InputMode) -> Unit,
    keyboardOpen: Boolean,
    stickyModifiers: Set<RemoteKey>,
    onToggleKeyboard: () -> Unit,
    onToggleSticky: (RemoteKey) -> Unit,
    onKeyTap: (RemoteKey) -> Unit,
    onSendMessages: (List<dev.drishti.core.protocol.ControlMessage>) -> Unit,
    onTextFieldFocusChanged: (Boolean) -> Unit,
    clipboardAutoSync: Boolean,
    remoteClipboard: String?,
    remoteClipboardImage: ByteArray?,
    remoteClipboardFiles: List<String>?,
    clipboardSupported: Boolean,
    onAutoSyncChange: (Boolean) -> Unit,
    onRequestClipboard: () -> Unit,
    onCopyFilesToPhone: () -> Unit,
    onSendPhoneClipboard: () -> Unit,
    onSendPhoneImage: () -> Unit,
    onCopyClipboardToPhone: () -> Unit,
    onCopyImageToPhone: () -> Unit,
    onSelectDisplay: (Int) -> Unit,
    onCopyDiagnostics: () -> Unit,
    onApplyPreset: (StreamPreset) -> Unit,
    onRightClick: () -> Unit,
    activeTransfers: List<FileTransferProgress>,
    failedSend: FailedFileSendUi?,
    pendingOffer: FileTransferOffer?,
    onAcceptOffer: (UUID, Boolean) -> Unit,
    onDeclineOffer: (UUID) -> Unit,
    onSendFiles: () -> Unit,
    onCancelSend: () -> Unit,
    onCancelReceive: () -> Unit,
    onTogglePauseSend: () -> Unit,
    onRetryFailedSend: () -> Unit,
    onDismissFailedSend: () -> Unit,
    chat: ChatTranscriptState,
    chatError: String?,
    onSendChat: (String) -> Unit,
    onChatOpenChanged: (Boolean) -> Unit,
    onClearChatError: () -> Unit,
    onChatInputFocusChanged: (Boolean) -> Unit,
    onDisconnect: () -> Unit,
) {
    val info = state.info
    val normalizedStream = streamDefaults.normalized()
    var controlsOpen by rememberSaveable { mutableStateOf(false) }
    var chatOpen by rememberSaveable { mutableStateOf(false) }
    val latestChatOpenChanged by rememberUpdatedState(onChatOpenChanged)
    val latestChatFocusChanged by rememberUpdatedState(onChatInputFocusChanged)

    LaunchedEffect(chatOpen) {
        latestChatOpenChanged(chatOpen)
        if (chatOpen) {
            controlsOpen = false
            if (keyboardOpen) {
                onToggleKeyboard()
            }
        } else {
            latestChatFocusChanged(false)
        }
    }
    DisposableEffect(Unit) {
        onDispose {
            latestChatOpenChanged(false)
            latestChatFocusChanged(false)
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .systemBarsPadding()
            .imePadding()
            .padding(12.dp),
    ) {
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxWidth()
                .align(Alignment.TopCenter)
                .consumeTouches(),
        ) {
            val compactTopBar = maxWidth < 480.dp
            val actions: @Composable () -> Unit = {
                if (recording.isRecording || recording.canRecord) {
                    FilledTonalButton(
                        onClick = onToggleRecording,
                        modifier = Modifier.semantics {
                            contentDescription = if (recording.isRecording) {
                                "Stop recording the remote screen"
                            } else {
                                "Record the remote screen locally to a .drishtirec file"
                            }
                        },
                    ) {
                        Text(recording.buttonText)
                    }
                }
                if (!info.viewOnly) {
                    FilledTonalButton(
                        onClick = {
                            controlsOpen = false
                            chatOpen = false
                            onToggleKeyboard()
                        },
                    ) {
                        Text(if (keyboardOpen) "Hide keys" else "Keys")
                    }
                }
                FilledTonalButton(
                    onClick = {
                        chatOpen = !chatOpen
                    },
                ) {
                    Text(if (!chatOpen && chat.unread > 0) "Chat (${chat.unread})" else "Chat")
                }
                if (audio.isSupported) {
                    FilledTonalButton(
                        onClick = onToggleAudioMute,
                        modifier = Modifier.semantics {
                            contentDescription = audio.buttonDescription
                        },
                    ) {
                        Text(audio.buttonText)
                    }
                }
                if (microphone.isSupported) {
                    val micLabel = if (microphone.isMuted) "Mic muted" else "Mic live"
                    val micDescription = if (microphone.isMuted) {
                        "Unmute the remote PC's microphone audio"
                    } else {
                        "Mute the remote PC's microphone audio"
                    }
                    FilledTonalButton(
                        onClick = onToggleMicrophoneMute,
                        modifier = Modifier.semantics {
                            contentDescription = micDescription
                        },
                    ) {
                        Text(micLabel)
                    }
                }
                if (info.supportsControllerMicrophone && !info.viewOnly) {
                    val talkLabel = if (controllerMicActive) "Mic off" else "Talk"
                    val talkDescription = if (controllerMicActive) {
                        "Stop sending your microphone audio to the remote PC"
                    } else {
                        "Send your microphone audio to the remote PC"
                    }
                    FilledTonalButton(
                        onClick = onToggleControllerMicrophone,
                        modifier = Modifier.semantics {
                            contentDescription = talkDescription
                        },
                    ) {
                        Text(talkLabel)
                    }
                }
                Button(onClick = onDisconnect) {
                    Text("Disconnect")
                }
            }
            if (compactTopBar) {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    HostHeader(
                        hostName = info.hostName,
                        targetLabel = state.targetLabel,
                        viewOnly = info.viewOnly,
                        recordingIndicator = recording.indicatorText,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                    ) {
                        actions()
                    }
                }
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    HostHeader(
                        hostName = info.hostName,
                        targetLabel = state.targetLabel,
                        viewOnly = info.viewOnly,
                        recordingIndicator = recording.indicatorText,
                        modifier = Modifier.weight(1f),
                    )
                    actions()
                }
            }
        }

        if (activeTransfers.isNotEmpty() || failedSend != null) {
            Column(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 108.dp)
                    .consumeTouches(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                if (activeTransfers.isNotEmpty()) {
                    TransferProgressCard(
                        transfers = activeTransfers,
                        onCancelSend = onCancelSend,
                        onCancelReceive = onCancelReceive,
                        onTogglePauseSend = onTogglePauseSend,
                    )
                }
                if (failedSend != null) {
                    FailedSendCard(
                        failed = failedSend,
                        onRetry = onRetryFailedSend,
                        onDismiss = onDismissFailedSend,
                    )
                }
            }
        }

        if (!hasFrame) {
            Column(
                modifier = Modifier
                    .align(Alignment.Center)
                    .padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = Icons.Filled.Lock,
                    contentDescription = null,
                    tint = Color(0xFF93C5FD),
                    modifier = Modifier.size(40.dp),
                )
                Text(
                    text = "Connected securely",
                    style = MaterialTheme.typography.titleMedium,
                    color = Color.White,
                )
                Text(
                    text = "Waiting for the host's first video frame\u2026",
                    style = MaterialTheme.typography.bodyMedium,
                    color = Color(0xFFCBD5E1),
                    textAlign = TextAlign.Center,
                )
            }
        }

        StatsPill(
            stats = stats,
            latencyMs = latencyMs,
            onClick = onCopyDiagnostics,
            modifier = Modifier
                .align(Alignment.BottomStart)
                .consumeTouches(),
        )

        FilledTonalIconButton(
            onClick = {
                if (keyboardOpen) {
                    onToggleKeyboard()
                }
                chatOpen = false
                controlsOpen = !controlsOpen
            },
            modifier = Modifier.align(Alignment.BottomEnd),
        ) {
            Icon(
                imageVector = Icons.Filled.Settings,
                contentDescription = if (controlsOpen) {
                    "Hide stream controls"
                } else {
                    "Show stream controls"
                },
            )
        }

        if (chatOpen) {
            ChatPanel(
                hostName = info.hostName,
                chat = chat,
                chatError = chatError,
                onSend = onSendChat,
                onDraftChanged = onClearChatError,
                onFocusChanged = onChatInputFocusChanged,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 56.dp)
                    .widthIn(max = 640.dp)
                    .consumeTouches(),
            )
        } else if (keyboardOpen) {
            KeyboardPanel(
                stickyModifiers = stickyModifiers,
                onToggleSticky = onToggleSticky,
                onKeyTap = onKeyTap,
                onSendMessages = onSendMessages,
                onTextFieldFocusChanged = onTextFieldFocusChanged,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 56.dp)
                    .widthIn(max = 720.dp)
                    .consumeTouches(),
            )
        } else if (controlsOpen) {
            StreamControlsPanel(
                displays = info.displays,
                viewOnly = info.viewOnly,
                selectedStream = normalizedStream,
                selectedDisplay = selectedDisplay,
                inputMode = inputMode,
                onInputModeChange = onInputModeChange,
                onRightClick = onRightClick,
                clipboardAutoSync = clipboardAutoSync,
                remoteClipboard = remoteClipboard,
                remoteClipboardImage = remoteClipboardImage,
                remoteClipboardFiles = remoteClipboardFiles,
                clipboardSupported = clipboardSupported,
                onAutoSyncChange = onAutoSyncChange,
                onRequestClipboard = onRequestClipboard,
                onCopyFilesToPhone = onCopyFilesToPhone,
                onSendPhoneClipboard = onSendPhoneClipboard,
                onSendPhoneImage = onSendPhoneImage,
                onCopyClipboardToPhone = onCopyClipboardToPhone,
                onCopyImageToPhone = onCopyImageToPhone,
                onSelectDisplay = onSelectDisplay,
                onCopyDiagnostics = onCopyDiagnostics,
                onApplyPreset = onApplyPreset,
                fileTransferSupported = info.supportsFileTransfer,
                onSendFiles = onSendFiles,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 56.dp)
                    .widthIn(max = 640.dp)
                    .consumeTouches(),
            )
        }

        pendingOffer?.let { offer ->
            IncomingFileDialog(
                offer = offer,
                onAccept = { autoAccept -> onAcceptOffer(offer.transferId, autoAccept) },
                onDecline = { onDeclineOffer(offer.transferId) },
            )
        }
    }
}

@Composable
private fun TransferProgressCard(
    transfers: List<FileTransferProgress>,
    onCancelSend: () -> Unit,
    onCancelReceive: () -> Unit,
    onTogglePauseSend: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier.widthIn(max = 420.dp),
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surface,
        contentColor = MaterialTheme.colorScheme.onSurface,
        tonalElevation = 6.dp,
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            transfers.forEach { transfer ->
                val sending = transfer.direction == FileTransferDirection.Send
                val verb = when {
                    transfer.paused -> "Paused"
                    transfer.preparing -> "Preparing"
                    transfer.finalizing -> "Finishing"
                    transfer.resumed -> "Resuming"
                    sending -> "Sending"
                    else -> "Receiving"
                }
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = transfer.fileName,
                                style = MaterialTheme.typography.titleSmall,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = "$verb ${transfer.percent}%  \u2022  " +
                                    "${SessionFormat.bytes(transfer.bytesTransferred)} / " +
                                    SessionFormat.bytes(transfer.totalBytes),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        if (sending && !transfer.preparing && !transfer.finalizing) {
                            TextButton(
                                onClick = onTogglePauseSend,
                                modifier = Modifier.semantics {
                                    contentDescription = if (transfer.paused) {
                                        "Resume sending ${transfer.fileName}"
                                    } else {
                                        "Pause sending ${transfer.fileName}"
                                    }
                                },
                            ) {
                                Text(if (transfer.paused) "Resume" else "Pause")
                            }
                        }
                        TextButton(
                            onClick = {
                                if (sending) onCancelSend() else onCancelReceive()
                            },
                            modifier = Modifier.semantics {
                                val action = when {
                                    transfer.preparing -> "preparing"
                                    transfer.finalizing -> "finishing"
                                    sending -> "sending"
                                    else -> "receiving"
                                }
                                contentDescription = "Cancel $action ${transfer.fileName}"
                            },
                        ) {
                            Text("Cancel")
                        }
                    }
                    LinearProgressIndicator(
                        progress = { transfer.percent / 100f },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }
    }
}

@Composable
private fun FailedSendCard(
    failed: FailedFileSendUi,
    onRetry: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier.widthIn(max = 420.dp),
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.errorContainer,
        contentColor = MaterialTheme.colorScheme.onErrorContainer,
        tonalElevation = 6.dp,
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                text = "File not sent: ${failed.fileName}",
                style = MaterialTheme.typography.titleSmall,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = failed.message,
                style = MaterialTheme.typography.bodySmall,
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Button(onClick = onRetry) {
                    Text("Retry")
                }
                TextButton(onClick = onDismiss) {
                    Text("Dismiss")
                }
            }
        }
    }
}

@Composable
private fun IncomingFileDialog(
    offer: FileTransferOffer,
    onAccept: (Boolean) -> Unit,
    onDecline: () -> Unit,
) {
    var autoAccept by rememberSaveable(offer.transferId) { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDecline,
        title = { Text("Incoming file") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = offer.fileName,
                    style = MaterialTheme.typography.titleMedium,
                )
                Text(
                    text = SessionFormat.bytes(offer.fileSize),
                    style = MaterialTheme.typography.bodyMedium,
                )
                if (offer.resumed) {
                    Text(
                        text = "Resuming at ${offer.resumePercent}% " +
                            "(${SessionFormat.bytes(offer.resumeOffset)} already received)",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Text(
                    text = "Save to Downloads/DrishtiRemote?",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = "Auto-accept files from this PC for the rest of this session",
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.weight(1f),
                    )
                    Switch(checked = autoAccept, onCheckedChange = { autoAccept = it })
                }
            }
        },
        confirmButton = {
            Button(onClick = { onAccept(autoAccept) }) {
                Text("Accept")
            }
        },
        dismissButton = {
            OutlinedButton(onClick = onDecline) {
                Text("Decline")
            }
        },
    )
}

@Composable
private fun ChatPanel(
    hostName: String,
    chat: ChatTranscriptState,
    chatError: String?,
    onSend: (String) -> Unit,
    onDraftChanged: () -> Unit,
    onFocusChanged: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    var draft by rememberSaveable { mutableStateOf("") }
    val scrollState = rememberScrollState()
    val timeFormat = remember { DateFormat.getTimeInstance(DateFormat.SHORT) }

    LaunchedEffect(chat.lines.size) {
        if (chat.lines.isNotEmpty()) {
            scrollState.scrollTo(scrollState.maxValue)
        }
    }

    fun send() {
        val normalized = ChatRules.normalize(draft)
        if (normalized.isValid) {
            draft = ""
        }
        onSend(if (normalized.isValid) normalized.message else draft)
    }

    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surface,
        contentColor = MaterialTheme.colorScheme.onSurface,
        tonalElevation = 6.dp,
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = "Chat with $hostName",
                style = MaterialTheme.typography.titleSmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (chat.lines.isEmpty()) {
                Text(
                    text = "No messages yet. Chat is end-to-end encrypted and never saved.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 80.dp, max = 220.dp)
                        .verticalScroll(scrollState),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    chat.lines.forEach { line ->
                        val mine = !line.fromHost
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
                                    text = "${if (line.fromHost) hostName else "You"}  \u2022  " +
                                        timeFormat.format(Date(line.timestampMs)),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                Surface(
                                    shape = RoundedCornerShape(10.dp),
                                    color = if (line.fromHost) {
                                        MaterialTheme.colorScheme.secondaryContainer
                                    } else {
                                        MaterialTheme.colorScheme.primaryContainer
                                    },
                                    contentColor = if (line.fromHost) {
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
            if (!chatError.isNullOrEmpty()) {
                Text(
                    text = chatError,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.Bottom,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedTextField(
                    value = draft,
                    onValueChange = { value ->
                        draft = value.take(ChatRules.MAX_MESSAGE_CHARS)
                        onDraftChanged()
                    },
                    modifier = Modifier
                        .weight(1f)
                        .onFocusChanged { state -> onFocusChanged(state.isFocused) },
                    label = { Text("Message") },
                    maxLines = 3,
                    keyboardOptions = KeyboardOptions(
                        capitalization = KeyboardCapitalization.Sentences,
                        imeAction = ImeAction.Send,
                    ),
                    keyboardActions = KeyboardActions(onSend = { send() }),
                )
                Button(
                    onClick = { send() },
                    enabled = draft.isNotBlank(),
                ) {
                    Text("Send")
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun StreamControlsPanel(
    displays: List<dev.drishti.core.protocol.DisplayInfo>,
    viewOnly: Boolean,
    selectedStream: StreamDefaults,
    selectedDisplay: Int,
    inputMode: InputMode,
    onInputModeChange: (InputMode) -> Unit,
    onRightClick: () -> Unit,
    clipboardAutoSync: Boolean,
    remoteClipboard: String?,
    remoteClipboardImage: ByteArray?,
    remoteClipboardFiles: List<String>?,
    clipboardSupported: Boolean,
    onAutoSyncChange: (Boolean) -> Unit,
    onRequestClipboard: () -> Unit,
    onCopyFilesToPhone: () -> Unit,
    onSendPhoneClipboard: () -> Unit,
    onSendPhoneImage: () -> Unit,
    onCopyClipboardToPhone: () -> Unit,
    onCopyImageToPhone: () -> Unit,
    onSelectDisplay: (Int) -> Unit,
    onCopyDiagnostics: () -> Unit,
    onApplyPreset: (StreamPreset) -> Unit,
    fileTransferSupported: Boolean,
    onSendFiles: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surface,
        contentColor = MaterialTheme.colorScheme.onSurface,
        tonalElevation = 6.dp,
    ) {
        Column(
            modifier = Modifier
                .heightIn(max = 360.dp)
                .verticalScroll(rememberScrollState())
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = "Stream preset",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurface,
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                StreamPreset.entries.forEach { preset ->
                    FilterChip(
                        selected = normalizedEquals(selectedStream, preset.defaults),
                        onClick = { onApplyPreset(preset) },
                        label = { Text(preset.label) },
                    )
                }
            }

            if (displays.size > 1) {
                Text(
                    text = "Display",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    displays.forEach { display ->
                        FilterChip(
                            selected = display.index == selectedDisplay,
                            onClick = { onSelectDisplay(display.index) },
                            label = { Text(display.label) },
                        )
                    }
                }
            }

            if (!viewOnly) {
                Text(
                    text = "Input mode",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    InputMode.entries.forEach { mode ->
                        FilterChip(
                            selected = inputMode == mode,
                            onClick = { onInputModeChange(mode) },
                            label = { Text(mode.label) },
                        )
                    }
                }
                Text(
                    text = inputMode.hint,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (inputMode == InputMode.Trackpad) {
                    OutlinedButton(onClick = onRightClick) {
                        Text("Right click")
                    }
                }
            }

            if (!viewOnly && clipboardSupported) {
                Text(
                    text = "Clipboard",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = "Auto-sync clipboard",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.weight(1f),
                    )
                    Switch(
                        checked = clipboardAutoSync,
                        onCheckedChange = onAutoSyncChange,
                    )
                }
                Text(
                    text = when {
                        !remoteClipboardFiles.isNullOrEmpty() ->
                            "PC clipboard: Files (${remoteClipboardFiles.size})"
                        remoteClipboardImage != null ->
                            "PC clipboard: Image (${SessionFormat.bytes(remoteClipboardImage.size.toLong())})"
                        remoteClipboard.isNullOrEmpty() -> "PC clipboard not fetched yet"
                        else -> "PC clipboard: ${ClipboardText.preview(remoteClipboard)}"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    OutlinedButton(onClick = onRequestClipboard) {
                        Text("Get from PC")
                    }
                    if (!remoteClipboard.isNullOrEmpty()) {
                        OutlinedButton(onClick = onCopyClipboardToPhone) {
                            Text("Copy to phone")
                        }
                    }
                    if (remoteClipboardImage != null) {
                        OutlinedButton(onClick = onCopyImageToPhone) {
                            Text("Copy image to phone")
                        }
                    }
                    if (!remoteClipboardFiles.isNullOrEmpty()) {
                        OutlinedButton(onClick = onCopyFilesToPhone) {
                            Text("Copy files to phone")
                        }
                    }
                    OutlinedButton(onClick = onSendPhoneClipboard) {
                        Text("Send phone clipboard")
                    }
                    OutlinedButton(onClick = onSendPhoneImage) {
                        Text("Send phone image")
                    }
                }
            }

            if (!viewOnly && fileTransferSupported) {
                Text(
                    text = "Files",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    OutlinedButton(onClick = { onSendFiles() }) {
                        Text("Send files to PC")
                    }
                }
                Text(
                    text = "Files offered by the PC appear here for you to accept. Received files are saved to Downloads/DrishtiRemote.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else if (!viewOnly) {
                Text(
                    text = "File transfer is not supported by this host.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            if (viewOnly) {
                Text(
                    text = "View only is active. Input, clipboard and file controls stay disabled on both sides.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            Text(
                text = "Diagnostics",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurface,
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                OutlinedButton(onClick = onCopyDiagnostics) {
                    Text("Copy diagnostics")
                }
            }
            Text(
                text = "Copies app version, host, route, latency, stream and session stats to the phone clipboard without syncing to the PC.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

private fun normalizedEquals(a: StreamDefaults, b: StreamDefaults): Boolean =
    a.normalized() == b.normalized()

@Composable
private fun HostHeader(
    hostName: String,
    targetLabel: String,
    viewOnly: Boolean,
    recordingIndicator: String,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(12.dp),
        color = Color.Black.copy(alpha = 0.6f),
        contentColor = Color.White,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = hostName,
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = targetLabel,
                    style = MaterialTheme.typography.labelSmall,
                    color = Color(0xFFCBD5E1),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (viewOnly) {
                Surface(
                    shape = RoundedCornerShape(6.dp),
                    color = MaterialTheme.colorScheme.tertiary,
                    contentColor = MaterialTheme.colorScheme.onTertiary,
                ) {
                    Text(
                        text = "View only",
                        style = MaterialTheme.typography.labelSmall,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 3.dp),
                    )
                }
            }
            if (recordingIndicator.isNotBlank()) {
                Surface(
                    shape = RoundedCornerShape(6.dp),
                    color = MaterialTheme.colorScheme.error,
                    contentColor = MaterialTheme.colorScheme.onError,
                    modifier = Modifier.semantics {
                        contentDescription =
                            "Recording the remote screen locally to a .drishtirec file"
                    },
                ) {
                    Text(
                        text = recordingIndicator,
                        style = MaterialTheme.typography.labelSmall,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 3.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun StatsPill(
    stats: ViewerStatsSnapshot,
    latencyMs: Long?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val resolution = if (stats.width > 0 && stats.height > 0) {
        "${stats.width}\u00D7${stats.height}"
    } else {
        "\u2014"
    }
    val fps = String.format(Locale.US, "%.0f fps", stats.fps)
    val kbps = String.format(Locale.US, "%.0f kbps", stats.kbps)
    val quality = ConnectionQualityRules.label(
        ConnectionQualityRules.classify(latencyMs?.toInt() ?: 0),
    )
    val ping = latencyMs?.let { "$quality \u00B7 $it ms" } ?: "$quality \u00B7 \u2014 ms"
    Box(
        modifier = modifier
            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
            .clickable(
                onClickLabel = "Copy diagnostics",
                role = Role.Button,
                onClick = onClick,
            ),
        contentAlignment = Alignment.CenterStart,
    ) {
        Surface(
            shape = RoundedCornerShape(12.dp),
            color = Color.Black.copy(alpha = 0.6f),
            contentColor = Color.White,
        ) {
            Text(
                text = "$resolution  \u2022  $fps  \u2022  $kbps  \u2022  $ping",
                style = MaterialTheme.typography.labelSmall,
                fontFamily = FontFamily.Monospace,
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
            )
        }
    }
}

@Composable
private fun ClosedOverlay(
    state: SessionUiState.Closed,
    reconnectNeedsSecret: Boolean,
    reconnectError: String?,
    reconnectUsesPassword: Boolean,
    onReconnect: (String?) -> Unit,
    onDisconnect: () -> Unit,
) {
    var reconnectSecret by rememberSaveable { mutableStateOf("") }
    val title: String
    val detail: String
    when (state.reason) {
        ControllerCloseReasons.CONNECTION_LOST -> {
            title = "Connection lost"
            detail = "The connection to the PC was interrupted. Check your network, then connect again."
        }

        ControllerCloseReasons.SECURITY_ERROR -> {
            title = "Security check failed"
            detail = "The session could not be verified and was closed."
        }

        else -> {
            title = "The PC ended the session"
            detail = "The remote host closed the connection."
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.65f))
            .systemBarsPadding()
            .padding(24.dp),
        contentAlignment = Alignment.Center,
    ) {
        SectionCard(title = "Session ended", icon = Icons.Filled.Warning) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = detail,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            InfoRow(
                label = "Host",
                value = "${state.info.hostName} \u2022 ${state.targetLabel}",
            )
            InfoRow(
                label = "Route",
                value = connectionRouteLabel(state.route, state.transportKind),
            )
            val error = reconnectError
            if (!error.isNullOrBlank()) {
                Text(
                    text = error,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
            if (reconnectNeedsSecret) {
                OutlinedTextField(
                    value = reconnectSecret,
                    onValueChange = { value ->
                        reconnectSecret = if (reconnectUsesPassword) {
                            value.take(256)
                        } else {
                            dev.drishti.core.crypto.OneTimeCode.formatInput(value).take(9)
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                    label = {
                        Text(if (reconnectUsesPassword) "Current unattended password" else "Current one-time code")
                    },
                    singleLine = true,
                    visualTransformation = if (reconnectUsesPassword) {
                        PasswordVisualTransformation()
                    } else {
                        androidx.compose.ui.text.input.VisualTransformation.None
                    },
                    keyboardOptions = KeyboardOptions(
                        keyboardType = if (reconnectUsesPassword) {
                            KeyboardType.Password
                        } else {
                            KeyboardType.Text
                        },
                        imeAction = ImeAction.Done,
                    ),
                )
            }
            Button(
                onClick = {
                    onReconnect(if (reconnectNeedsSecret) reconnectSecret else null)
                },
                enabled = !reconnectNeedsSecret || reconnectSecret.isNotBlank(),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("Reconnect")
            }
            OutlinedButton(
                onClick = onDisconnect,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("Disconnect")
            }
        }
    }
}

private fun connectionRouteLabel(route: ConnectionRoute, transportKind: TransportKind): String = when {
    transportKind == TransportKind.DirectUdp -> "Direct P2P"
    route == ConnectionRoute.Relay -> "Relay"
    route == ConnectionRoute.Direct -> "Direct TCP"
    route == ConnectionRoute.Lan -> "Local network"
    else -> route.label
}

private class ClipboardSyncState {
    var lastAppliedSignature: String? = null
    var lastSentSignature: String? = null
}

private fun Modifier.consumeTouches(): Modifier = pointerInput(Unit) {
    awaitPointerEventScope {
        while (true) {
            awaitPointerEvent().changes.forEach { it.consume() }
        }
    }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
