package dev.drishti.remote.ui.screens

import android.os.Build
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.drishti.remote.BuildConfig
import dev.drishti.remote.data.AppSettings
import dev.drishti.remote.data.ThemeMode
import dev.drishti.remote.data.UpdateFrequency
import dev.drishti.remote.ui.SettingsViewModel
import dev.drishti.remote.ui.components.InfoRow
import dev.drishti.remote.ui.components.SectionCard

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
    val schedule = when (updates.frequency) {
        UpdateFrequency.Daily -> "Daily"
        UpdateFrequency.Weekly -> "Weekly"
        UpdateFrequency.Monthly -> "Monthly"
        UpdateFrequency.CustomDays -> "Every ${updates.customDays} days"
    }
    val canSaveName = nameInput.isNotBlank() && nameInput.trim() != settings.controllerName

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
                    label = "Default schedule",
                    value = if (updates.autoUpdateEnabled) {
                        "Check GitHub Releases $schedule and ask before installing. Full update controls arrive with the in-app updater."
                    } else {
                        "Automatic update checks are off. You can still check manually once the in-app updater is available."
                    },
                )
                InfoRow(
                    label = "Installation",
                    value = "Updates install over the current app using the same package and signing key, so settings and saved devices are kept.",
                )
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
