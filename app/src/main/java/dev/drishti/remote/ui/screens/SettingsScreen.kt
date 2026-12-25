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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.drishti.remote.BuildConfig
import dev.drishti.remote.data.AppSettings
import dev.drishti.remote.data.SessionFormat
import dev.drishti.remote.data.ThemeMode
import dev.drishti.remote.data.UpdateFrequency
import dev.drishti.remote.logging.AppLog
import dev.drishti.remote.ui.SettingsViewModel
import dev.drishti.remote.ui.components.InfoRow
import dev.drishti.remote.ui.components.SectionCard
import dev.drishti.remote.update.UpdateRules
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
    val updates = settings.updates
    val updateState by viewModel.updateState.collectAsStateWithLifecycle()
    val logState by viewModel.logState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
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
            )
        }

        item {
            SectionCard(title = "Appearance", icon = Icons.Filled.Settings) {
                Text(
                    text = "Theme",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ThemeMode.entries.forEach { mode ->
                        FilterChip(
                            selected = settings.theme == mode,
                            onClick = { viewModel.setTheme(mode) },
                            label = { Text(mode.label) },
                        )
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Text(
                            text = "Dynamic color",
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Text(
                            text = "Use wallpaper colors on Android 12+.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(
                        checked = settings.dynamicColor,
                        onCheckedChange = viewModel::setDynamicColor,
                        enabled = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S,
                    )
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
            SectionCard(title = "Updates", icon = Icons.Filled.Refresh) {
                InfoRow(
                    label = "Installed version",
                    value = updateState.currentVersionName.ifBlank { BuildConfig.VERSION_NAME },
                )
                InfoRow(
                    label = "Last check",
                    value = UpdateRules.formatLastChecked(updates.lastCheckedAt),
                )
                SettingsSwitchRow(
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
                SettingsSwitchRow(
                    title = "Download updates automatically",
                    description = "Downloads and verifies in the background; you still choose when to install.",
                    checked = updates.autoDownload,
                    onCheckedChange = viewModel::setUpdateAutoDownload,
                )
                SettingsSwitchRow(
                    title = "Beta channel (pre-releases)",
                    description = "Include preview and release-candidate builds.",
                    checked = updates.includePrereleases,
                    onCheckedChange = viewModel::setUpdateIncludePrereleases,
                )
                SettingsSwitchRow(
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
}

private val LOG_EXPORT_NAME_FORMAT = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss")

/** Default suggested filename for exported logs, matching the Windows export dialog. */
fun suggestedLogExportName(now: LocalDateTime = LocalDateTime.now()): String =
    "drishti-logs-${LOG_EXPORT_NAME_FORMAT.format(now)}.txt"

@Composable
private fun SettingsSwitchRow(
    title: String,
    description: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    enabled: Boolean = true,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            enabled = enabled,
        )
    }
}
