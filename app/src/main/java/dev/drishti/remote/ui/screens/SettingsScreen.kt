package dev.drishti.remote.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.drishti.remote.BuildConfig
import dev.drishti.remote.ui.components.InfoRow
import dev.drishti.remote.ui.components.SectionCard

@Composable
fun SettingsScreen(modifier: Modifier = Modifier) {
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
                InfoRow(
                    label = "Theme",
                    value = "Follows the system dark/light setting and uses dynamic color on Android 12+.",
                )
            }
        }

        item {
            SectionCard(title = "Updates", icon = Icons.Filled.Refresh) {
                InfoRow(
                    label = "Default schedule",
                    value = "Check GitHub Releases weekly and ask before installing. You will be able to choose daily, weekly, monthly, or custom intervals, and toggle automatic updates.",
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
