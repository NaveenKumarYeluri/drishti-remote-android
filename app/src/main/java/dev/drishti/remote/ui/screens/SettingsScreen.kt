package dev.drishti.remote.ui.screens

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings as AndroidSettings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.FileProvider
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.drishti.core.transport.ProxyRules
import dev.drishti.remote.BuildConfig
import dev.drishti.remote.data.AppSettings
import dev.drishti.remote.data.SessionFormat
import dev.drishti.core.localization.AppStrings
import dev.drishti.remote.data.AccentColor
import dev.drishti.remote.data.AppLanguage
import dev.drishti.remote.data.ThemeMode
import dev.drishti.remote.data.UpdateFrequency
import dev.drishti.remote.logging.AppLog
import dev.drishti.remote.recording.RecordingExportQuality
import dev.drishti.remote.recording.RecordingMp4ExportOptions
import dev.drishti.remote.recording.RecordingMp4Rules
import dev.drishti.remote.recording.RecordingPlayerController
import dev.drishti.remote.recording.RecordingRow
import dev.drishti.remote.ui.SettingsViewModel
import dev.drishti.remote.ui.components.InfoRow
import dev.drishti.remote.ui.components.SectionCard
import dev.drishti.remote.ui.components.ToggleRow
import dev.drishti.remote.update.UpdateRules
import java.io.File
import java.text.DateFormat
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Date
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun SettingsScreen(
    viewModel: SettingsViewModel,
    modifier: Modifier = Modifier,
) {
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    var nameInput by rememberSaveable(settings.controllerName) {
        mutableStateOf(settings.controllerName)
    }
    var proxyInput by rememberSaveable(settings.proxyUrl) {
        mutableStateOf(settings.proxyUrl)
    }
    var proxyError by remember { mutableStateOf<String?>(null) }
    var proxySaved by remember { mutableStateOf(false) }
    val normalizedProxy = ProxyRules.normalizeProxyUrl(proxyInput)
    val updates = settings.updates
    val updateState by viewModel.updateState.collectAsStateWithLifecycle()
    val logState by viewModel.logState.collectAsStateWithLifecycle()
    val recordingsState by viewModel.recordingsState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var playerController by androidx.compose.runtime.remember {
        androidx.compose.runtime.mutableStateOf<RecordingPlayerController?>(null)
    }
    var playerPath by remember { mutableStateOf<String?>(null) }
    var pendingMp4ExportPath by remember { mutableStateOf<String?>(null) }
    var pendingMp4ExportOptions by remember { mutableStateOf(RecordingMp4ExportOptions()) }
    var exportVariableFrameRate by rememberSaveable { mutableStateOf(true) }
    var exportMaxDimension by rememberSaveable { mutableStateOf(RecordingMp4Rules.MAX_DIMENSION) }
    var exportQualityName by rememberSaveable { mutableStateOf(RecordingExportQuality.Balanced.name) }
    val exportQuality = RecordingExportQuality.valueOf(exportQualityName)
    var deleteCandidate by remember { mutableStateOf<RecordingRow?>(null) }
    var logDeleteRequest by remember { mutableStateOf<LogDeleteRequest?>(null) }
    LaunchedEffect(Unit) {
        viewModel.refreshRecordings()
        viewModel.refreshLogs(context)
    }
    val canSaveName = nameInput.isNotBlank() && nameInput.trim() != settings.controllerName
    val exportLogsLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("text/plain"),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val stream = context.contentResolver.openOutputStream(uri)
                        ?: throw IllegalStateException("Could not open the selected file.")
                    AppLog.writeReport(context, stream, BuildConfig.VERSION_NAME)
                }
            }
            result.onSuccess {
                AppLog.info("Logs", "Logs exported to a user-selected file.")
                viewModel.reportLogExported(uri.lastPathSegment ?: "exported file")
            }.onFailure { error ->
                AppLog.error("Logs", "Log export failed", error)
                viewModel.reportLogExportError(error.message ?: error.javaClass.simpleName)
            }
        }
    }

    val exportMp4Launcher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("video/mp4"),
    ) { uri ->
        val path = pendingMp4ExportPath
        val options = pendingMp4ExportOptions
        pendingMp4ExportPath = null
        if (uri != null && path != null) {
            viewModel.exportRecordingMp4ToUri(context, path, uri, options)
        }
    }

    LaunchedEffect(updateState.installPermissionRequired) {
        if (updateState.installPermissionRequired) {
            viewModel.onInstallPermissionHandled()
            val intent = Intent(
                AndroidSettings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:${context.packageName}"),
            ).apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
            runCatching { context.startActivity(intent) }
        }
    }

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        item {
            Text(
                text = "Settings",
                style = MaterialTheme.typography.headlineMedium,
                color = MaterialTheme.colorScheme.onBackground,
                modifier = Modifier.semantics { heading() },
            )
        }

        item {
            SectionCard(title = "Appearance", icon = Icons.Filled.Settings) {
                Text(
                    text = AppStrings.get("settings.theme", settings.language.code),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary,
                )
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    ThemeMode.entries.forEach { mode ->
                        FilterChip(
                            selected = settings.theme == mode,
                            onClick = { viewModel.setTheme(mode) },
                            label = { Text(mode.label) },
                        )
                    }
                }
                ToggleRow(
                    title = "Dynamic color",
                    description = "Use wallpaper colors on Android 12+.",
                    checked = settings.dynamicColor,
                    onCheckedChange = viewModel::setDynamicColor,
                    enabled = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S,
                )
                Text(
                    text = AppStrings.get("settings.accent_color", settings.language.code),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary,
                )
                Text(
                    text = "Used when Dynamic color is off or on Android 11 and older.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    AccentColor.entries.forEach { accent ->
                        FilterChip(
                            selected = settings.accentColor == accent,
                            onClick = { viewModel.setAccentColor(accent) },
                            label = { Text(accent.label) },
                        )
                    }
                }
                Text(
                    text = AppStrings.get("settings.language", settings.language.code),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary,
                )
                Text(
                    text = AppStrings.get("settings.language_hint", settings.language.code),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    AppLanguage.entries.forEach { language ->
                        FilterChip(
                            selected = settings.language == language,
                            onClick = { viewModel.setLanguage(language) },
                            label = { Text(language.label) },
                        )
                    }
                }
            }
        }

        item {
            SectionCard(title = "This device", icon = Icons.Filled.Lock) {
                OutlinedTextField(
                    value = nameInput,
                    onValueChange = { value ->
                        if (value.length <= AppSettings.MAX_CONTROLLER_NAME_LENGTH) {
                            nameInput = value
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("Controller name") },
                    supportingText = { Text("Shown on the PC approval prompt.") },
                    singleLine = true,
                )
                Button(
                    onClick = { viewModel.setControllerName(nameInput) },
                    enabled = canSaveName,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("Save name")
                }
            }
        }

        item {
            SectionCard(title = "Network", icon = Icons.Filled.Settings) {
                OutlinedTextField(
                    value = proxyInput,
                    onValueChange = { value ->
                        if (value.length <= ProxyRules.MAX_PROXY_URL_LENGTH) {
                            proxyInput = value
                            proxyError = null
                            proxySaved = false
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("HTTP proxy URL (optional)") },
                    supportingText = {
                        Text(
                            proxyError
                                ?: "HTTP/HTTPS proxy for relay connections on this device (hosting and connecting). Leave blank to connect directly.",
                        )
                    },
                    isError = proxyError != null,
                    singleLine = true,
                )
                Button(
                    onClick = {
                        val normalized = ProxyRules.normalizeProxyUrl(proxyInput)
                        if (normalized == null) {
                            proxyError = ProxyRules.proxyUrlError(proxyInput)
                        } else {
                            viewModel.setProxyUrl(normalized)
                            proxyInput = normalized
                            proxyError = null
                            proxySaved = true
                        }
                    },
                    enabled = normalizedProxy != null && normalizedProxy != settings.proxyUrl,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("Save proxy")
                }
                if (proxySaved) {
                    Text(
                        text = "Proxy saved.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            }
        }

        item {
            SectionCard(title = "Updates", icon = Icons.Filled.Refresh) {
                InfoRow(
                    label = "Installed version",
                    value = updateState.currentVersionName.ifBlank { BuildConfig.VERSION_NAME },
                )
                InfoRow(
                    label = "Last check",
                    value = UpdateRules.formatLastChecked(updates.lastCheckedAt),
                )
                ToggleRow(
                    title = "Check for updates automatically",
                    description = "Off by default. Checks public GitHub Releases on your chosen schedule; no account or device ID is sent.",
                    checked = updates.autoUpdateEnabled,
                    onCheckedChange = viewModel::setAutoUpdateEnabled,
                )
                Text(
                    text = "Schedule",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary,
                )
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    UpdateFrequency.entries.forEach { frequency ->
                        FilterChip(
                            selected = updates.frequency == frequency,
                            onClick = { viewModel.setUpdateFrequency(frequency) },
                            label = { Text(frequency.label) },
                        )
                    }
                }
                if (updates.frequency == UpdateFrequency.CustomDays) {
                    var customDaysInput by rememberSaveable {
                        mutableStateOf(updates.customDays.toString())
                    }
                    OutlinedTextField(
                        value = customDaysInput,
                        onValueChange = { raw ->
                            val digits = raw.filter { it.isDigit() }.take(3)
                            customDaysInput = digits
                            val days = digits.toIntOrNull()
                            if (days != null &&
                                days in UpdateFrequency.MIN_CUSTOM_DAYS..UpdateFrequency.MAX_CUSTOM_DAYS
                            ) {
                                viewModel.setUpdateCustomDays(days)
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("Custom interval (days)") },
                        supportingText = { Text("1 to 365 days") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    )
                }
                ToggleRow(
                    title = "Download updates automatically",
                    description = "Downloads and verifies in the background; you still choose when to install.",
                    checked = updates.autoDownload,
                    onCheckedChange = viewModel::setUpdateAutoDownload,
                )
                ToggleRow(
                    title = "Beta channel (pre-releases)",
                    description = "Include preview and release-candidate builds.",
                    checked = updates.includePrereleases,
                    onCheckedChange = viewModel::setUpdateIncludePrereleases,
                )
                ToggleRow(
                    title = "Download over metered networks",
                    description = "Off to wait for an unmetered connection before downloading.",
                    checked = updates.allowMeteredDownloads,
                    onCheckedChange = viewModel::setUpdateAllowMetered,
                )
                Button(
                    onClick = viewModel::checkForUpdatesNow,
                    enabled = !updateState.isChecking && !updateState.isDownloading,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(if (updateState.isChecking) "Checking\u2026" else "Check now")
                }
                if (updateState.isChecking) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                } else if (updateState.isDownloading) {
                    LinearProgressIndicator(
                        progress = { updateState.downloadPercent / 100f },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                val status = updateState.statusMessage
                if (status != null) {
                    Text(
                        text = status,
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (updateState.statusIsError) {
                            MaterialTheme.colorScheme.error
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    )
                }
                val release = updateState.availableRelease
                val staged = updateState.stagedUpdate
                if (release != null) {
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            text = release.displayTitle(),
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        val channel = if (release.isPrerelease) " (pre-release)" else ""
                        val published = release.publishedAtMs?.let { millis ->
                            val date = DateFormat.getDateInstance().format(Date(millis))
                            " \u2022 $date"
                        }.orEmpty()
                        Text(
                            text = "Version ${release.versionName}$channel \u2022 ${SessionFormat.bytes(release.sizeBytes)}$published",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        if (release.notes.isNotBlank()) {
                            Text(
                                text = release.notes,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 12,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (staged != null && (release == null || staged.versionCode == release.versionCode)) {
                        Button(
                            onClick = viewModel::installDownloaded,
                            enabled = !updateState.isChecking && !updateState.isDownloading,
                            modifier = Modifier.weight(1f),
                        ) {
                            Text("Install ${staged.versionName}")
                        }
                    } else if (release != null && !updateState.isDownloading) {
                        Button(
                            onClick = viewModel::downloadUpdate,
                            enabled = !updateState.isChecking,
                            modifier = Modifier.weight(1f),
                        ) {
                            Text("Download update")
                        }
                    }
                    if (updateState.isDownloading) {
                        OutlinedButton(
                            onClick = viewModel::cancelDownload,
                            modifier = Modifier.weight(1f),
                        ) {
                            Text("Cancel download")
                        }
                    }
                }
                if (release != null && staged?.versionCode != release.versionCode) {
                    TextButton(onClick = viewModel::skipAvailableUpdate) {
                        Text("Skip this version")
                    }
                }
                Text(
                    text = "Updates install over the current version using the same package and signing key, so settings and saved devices are kept.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        item {
            SectionCard(title = "Recordings", icon = Icons.Filled.PlayArrow) {
                Text(
                    text = "Session recordings are saved locally as .drishtirec files. They capture the remote video stream only (not chat, clipboard, or files) and stay on this device. Export a recording to MP4 (H.264) from the list below to share it with other video players.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                InfoRow(
                    label = "RECORDINGS FOLDER",
                    value = recordingsState.directoryPath.ifBlank { "Unavailable" },
                )
                Text(
                    text = "Show latest recordings",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary,
                )
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    listOf(5, 10, 25).forEach { option ->
                        FilterChip(
                            selected = settings.recordingListLimit == option,
                            onClick = { viewModel.setRecordingListLimit(option) },
                            label = { Text("Latest $option") },
                        )
                    }
                }
                var customRecordingLimit by rememberSaveable(settings.recordingListLimit) {
                    mutableStateOf(settings.recordingListLimit.toString())
                }
                OutlinedTextField(
                    value = customRecordingLimit,
                    onValueChange = { raw ->
                        val digits = raw.filter { it.isDigit() }.take(3)
                        customRecordingLimit = digits
                        val limit = digits.toIntOrNull()
                        if (limit != null &&
                            limit in AppSettings.MIN_RECORDING_LIST_LIMIT..AppSettings.MAX_RECORDING_LIST_LIMIT &&
                            limit != settings.recordingListLimit
                        ) {
                            viewModel.setRecordingListLimit(limit)
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("Custom limit (1-500)") },
                    supportingText = { Text("Older recordings stay in the folder and are not listed here.") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                )
                Text(
                    text = "MP4 export timing",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary,
                )
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    FilterChip(
                        selected = exportVariableFrameRate,
                        onClick = { exportVariableFrameRate = true },
                        label = { Text("Original timing (VFR)") },
                    )
                    FilterChip(
                        selected = !exportVariableFrameRate,
                        onClick = { exportVariableFrameRate = false },
                        label = { Text("Constant rate") },
                    )
                }
                Text(
                    text = "MP4 export resolution",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary,
                )
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    RecordingMp4Rules.RESOLUTION_OPTIONS.forEach { option ->
                        FilterChip(
                            selected = exportMaxDimension == option,
                            onClick = { exportMaxDimension = option },
                            label = { Text("${option} px") },
                        )
                    }
                }
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    RecordingExportQuality.entries.forEach { quality ->
                        FilterChip(
                            selected = exportQuality == quality,
                            onClick = { exportQualityName = quality.name },
                            label = { Text(quality.label) },
                        )
                    }
                }
                Text(
                    text = "Exports re-encode frames with H.264; Original timing keeps the recording's frame spacing, while Constant rate averages frames evenly.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (recordingsState.hasItems) {
                    Text(
                        text = recordingsState.summaryText,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedButton(onClick = viewModel::refreshRecordings) {
                        Text("Refresh")
                    }
                }
                if (recordingsState.hasStatus) {
                    Text(
                        text = recordingsState.statusMessage,
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (recordingsState.isStatusError) {
                            MaterialTheme.colorScheme.error
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    )
                }
                if (recordingsState.isExporting) {
                    LinearProgressIndicator(
                        progress = { recordingsState.exportProgressPercent / 100f },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = "Exporting MP4\u2026 ${recordingsState.exportProgressPercent}%",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.weight(1f),
                        )
                        OutlinedButton(onClick = viewModel::cancelRecordingExport) {
                            Text("Cancel export")
                        }
                    }
                }
                if (recordingsState.items.isEmpty()) {
                    Text(
                        text = "No recordings yet. Start a recording from the viewer toolbar while connected to a remote PC.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    recordingsState.items.forEach { row ->
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Text(
                                text = row.fileName,
                                style = MaterialTheme.typography.bodyLarge,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = row.detailText,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Row(
                                modifier = Modifier.horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Button(
                                    onClick = {
                                        val recording = viewModel.openRecording(row.filePath)
                                        if (recording != null) {
                                            playerController?.close()
                                            playerController = RecordingPlayerController(recording)
                                            playerPath = row.filePath
                                        }
                                    },
                                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.PlayArrow,
                                        contentDescription = null,
                                    )
                                    Text(
                                        text = "Play ${row.fileName}",
                                        modifier = Modifier.padding(start = 6.dp),
                                    )
                                }
                                OutlinedButton(
                                    onClick = {
                                        pendingMp4ExportPath = row.filePath
                                        pendingMp4ExportOptions = RecordingMp4ExportOptions(
                                            variableFrameRate = exportVariableFrameRate,
                                            maxDimension = exportMaxDimension,
                                            quality = exportQuality,
                                        )
                                        exportMp4Launcher.launch(RecordingMp4Rules.mp4FileName(row.fileName))
                                    },
                                    enabled = !recordingsState.isExporting,
                                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                                ) {
                                    Text("Export MP4 ${row.fileName}")
                                }
                                OutlinedButton(
                                    onClick = {
                                        val file = File(row.filePath)
                                        val uri = runCatching {
                                            FileProvider.getUriForFile(
                                                context,
                                                "${context.packageName}.fileprovider",
                                                file,
                                            )
                                        }.getOrNull()
                                        if (uri != null) {
                                            val share = Intent(Intent.ACTION_SEND).apply {
                                                type = "application/octet-stream"
                                                putExtra(Intent.EXTRA_STREAM, uri)
                                                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                            }
                                            val chooser = Intent.createChooser(share, "Share recording")
                                            chooser.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                            runCatching { context.startActivity(chooser) }.onFailure {
                                                viewModel.reportFolderError("Could not open the recordings folder.")
                                            }
                                        } else {
                                            viewModel.reportFolderError("Could not open the recordings folder.")
                                        }
                                    },
                                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                                ) {
                                    Text("Share ${row.fileName}")
                                }
                                OutlinedButton(
                                    onClick = { deleteCandidate = row },
                                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                                ) {
                                    Text("Delete ${row.fileName}")
                                }
                            }
                        }
                    }
                }
            }
        }

        item {
            SectionCard(title = "Diagnostics & logs", icon = Icons.Filled.Settings) {
                Text(
                    text = "Connection events and errors are written to a rotating log (up to 5 files, 512 KB each). Passwords, one-time codes, clipboard text, and screen contents are never written.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                InfoRow(
                    label = "Log folder",
                    value = AppLog.directory(context).absolutePath,
                )
                InfoRow(
                    label = "Stored logs",
                    value = "${logState.fileCount} file${if (logState.fileCount == 1) "" else "s"} \u2022 " +
                        SessionFormat.bytes(logState.totalBytes),
                )
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedButton(
                        onClick = {
                            exportLogsLauncher.launch(suggestedLogExportName())
                        },
                    ) {
                        Text("Export logs")
                    }
                    OutlinedButton(onClick = { viewModel.refreshLogs(context) }) {
                        Text("Refresh")
                    }
                }
                Text(
                    text = "Delete logs by age or file count",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary,
                )
                var logDeleteDaysInput by rememberSaveable(settings.logDeleteDays) {
                    mutableStateOf(settings.logDeleteDays.toString())
                }
                OutlinedTextField(
                    value = logDeleteDaysInput,
                    onValueChange = { raw ->
                        val digits = raw.filter { it.isDigit() }.take(3)
                        logDeleteDaysInput = digits
                        digits.toIntOrNull()
                            ?.takeIf { it in 1..365 }
                            ?.let { viewModel.setLogRetentionValues(it, settings.logKeepFiles) }
                    },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("Delete logs older than (days)") },
                    supportingText = { Text("Rotated files older than this are deleted and older active lines are trimmed.") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                )
                OutlinedButton(
                    onClick = {
                        val days = (logDeleteDaysInput.toIntOrNull() ?: settings.logDeleteDays).coerceIn(1, 365)
                        logDeleteRequest = LogDeleteRequest.Older(days)
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("Delete older logs")
                }
                var logKeepFilesInput by rememberSaveable(settings.logKeepFiles) {
                    mutableStateOf(settings.logKeepFiles.toString())
                }
                OutlinedTextField(
                    value = logKeepFilesInput,
                    onValueChange = { raw ->
                        val digits = raw.filter { it.isDigit() }.take(1)
                        logKeepFilesInput = digits
                        digits.toIntOrNull()
                            ?.takeIf { it in 1..AppSettings.MAX_LOG_KEEP_FILES }
                            ?.let { viewModel.setLogRetentionValues(settings.logDeleteDays, it) }
                    },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("Keep latest log files (1-5)") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                )
                OutlinedButton(
                    onClick = {
                        val keep = (logKeepFilesInput.toIntOrNull() ?: settings.logKeepFiles)
                            .coerceIn(1, AppSettings.MAX_LOG_KEEP_FILES)
                        logDeleteRequest = LogDeleteRequest.Keep(keep)
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("Delete extra log files")
                }
                OutlinedButton(
                    onClick = { logDeleteRequest = LogDeleteRequest.All },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("Delete all logs")
                }
                val logStatus = logState.message
                if (logStatus != null) {
                    Text(
                        text = logStatus,
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (logState.isError) {
                            MaterialTheme.colorScheme.error
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    )
                }
            }
        }

        item {
            SectionCard(title = "About", icon = Icons.Filled.Star) {
                InfoRow(label = "Application", value = "Drishti Remote for Android")
                InfoRow(label = "Package", value = "dev.drishti.remote")
                InfoRow(label = "Version", value = BuildConfig.VERSION_NAME)
                InfoRow(label = "License", value = "AGPL-3.0-or-later")
            }
        }
    }

    playerController?.let { controller ->
        RecordingPlayerDialog(
            controller = controller,
            onDismiss = {
                playerController?.close()
                playerController = null
                playerPath = null
            },
        )
    }

    deleteCandidate?.let { row ->
        AlertDialog(
            onDismissRequest = { deleteCandidate = null },
            title = { Text("Delete recording?") },
            text = { Text("${row.fileName} will be permanently deleted from this device.") },
            confirmButton = {
                TextButton(
                    onClick = {
                        deleteCandidate = null
                        if (playerPath == row.filePath) {
                            playerController?.close()
                            playerController = null
                            playerPath = null
                        }
                        viewModel.deleteRecording(row.filePath)
                    },
                ) {
                    Text("Delete")
                }
            },
            dismissButton = {
                TextButton(onClick = { deleteCandidate = null }) {
                    Text("Cancel")
                }
            },
        )
    }

    logDeleteRequest?.let { request ->
        val (title, message, action) = when (request) {
            is LogDeleteRequest.Older -> Triple(
                "Delete older logs?",
                "Rotated log files older than ${request.days} day${if (request.days == 1) "" else "s"} will be deleted and older lines will be removed from the active log.",
                { viewModel.deleteLogsOlderThan(context, request.days) },
            )

            is LogDeleteRequest.Keep -> Triple(
                "Delete extra log files?",
                "Only the latest ${request.keep} log file${if (request.keep == 1) "" else "s"} will be kept; older rotated files will be deleted.",
                { viewModel.keepLatestLogFiles(context, request.keep) },
            )

            LogDeleteRequest.All -> Triple(
                "Delete all logs?",
                "All retained diagnostic log files will be permanently deleted from this device.",
                { viewModel.deleteAllLogs(context) },
            )
        }
        AlertDialog(
            onDismissRequest = { logDeleteRequest = null },
            title = { Text(title) },
            text = { Text(message) },
            confirmButton = {
                TextButton(
                    onClick = {
                        logDeleteRequest = null
                        action()
                    },
                ) {
                    Text("Delete")
                }
            },
            dismissButton = {
                TextButton(onClick = { logDeleteRequest = null }) {
                    Text("Cancel")
                }
            },
        )
    }
}

private sealed interface LogDeleteRequest {
    data class Older(val days: Int) : LogDeleteRequest
    data class Keep(val keep: Int) : LogDeleteRequest
    data object All : LogDeleteRequest
}

private val LOG_EXPORT_NAME_FORMAT = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss")

/** Default suggested filename for exported logs, matching the Windows export dialog. */
fun suggestedLogExportName(now: LocalDateTime = LocalDateTime.now()): String =
    "drishti-logs-${LOG_EXPORT_NAME_FORMAT.format(now)}.txt"
