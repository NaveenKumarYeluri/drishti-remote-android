package dev.drishti.remote.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.List
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.drishti.remote.data.ConnectionRoute
import dev.drishti.remote.data.SessionDirection
import dev.drishti.remote.data.SessionFormat
import dev.drishti.remote.data.SessionOutcome
import dev.drishti.remote.data.SessionRecord
import dev.drishti.remote.ui.SettingsViewModel
import dev.drishti.remote.ui.components.SectionCard
import java.text.DateFormat
import java.util.Date

@Composable
fun SessionsScreen(
    settingsViewModel: SettingsViewModel,
    modifier: Modifier = Modifier,
) {
    val settings by settingsViewModel.settings.collectAsStateWithLifecycle()
    val history = settings.sessionHistory
    var confirmClear by remember { mutableStateOf(false) }
    val dateFormat = remember { DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT) }

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = "Sessions",
                        style = MaterialTheme.typography.headlineMedium,
                        color = MaterialTheme.colorScheme.onBackground,
                        modifier = Modifier.semantics { heading() },
                    )
                    Text(
                        text = "History is stored only on this device.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (history.isNotEmpty()) {
                    TextButton(onClick = { confirmClear = true }) {
                        Text("Clear")
                    }
                }
            }
        }

        if (history.isEmpty()) {
            item {
                SectionCard(title = "No sessions yet", icon = Icons.Filled.List) {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = "Your connection history will appear here after your first remote session.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                        )
                    }
                }
            }
        } else {
            item {
                SectionCard(title = "Recent sessions", icon = Icons.Filled.List) {
                    Text(
                        text = "${history.size} saved on this device",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    history.forEachIndexed { index, record ->
                        if (index > 0) {
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        }
                        SessionHistoryRow(record = record, dateFormat = dateFormat)
                    }
                }
            }
        }
    }

    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text("Clear history?") },
            text = {
                Text("Remove all saved session history from this device? Saved PCs stay saved.")
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmClear = false
                        settingsViewModel.clearSessionHistory()
                    },
                ) {
                    Text("Clear", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmClear = false }) {
                    Text("Cancel")
                }
            },
        )
    }
}

@Composable
private fun SessionHistoryRow(
    record: SessionRecord,
    dateFormat: DateFormat,
) {
    val (container, content) = outcomeColors(record.outcome)
    Column(
        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = record.hostName,
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f),
                maxLines = 1,
            )
            Surface(
                shape = RoundedCornerShape(6.dp),
                color = container,
                contentColor = content,
            ) {
                Text(
                    text = record.outcome.label,
                    style = MaterialTheme.typography.labelSmall,
                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 3.dp),
                )
            }
        }

        val directionLabel = if (record.direction == SessionDirection.Host) {
            "Host session"
        } else {
            "Controller session"
        }
        Text(
            text = "$directionLabel \u2022 ${SessionFormat.routeLabel(record.route, record.p2p)} \u2022 ${dateFormat.format(Date(record.startedAt))}",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        val details = buildString {
            append("Duration ")
            append(SessionFormat.duration(record.durationMs))
            if (record.direction == SessionDirection.Host && record.authMode.isNotBlank()) {
                append(" \u2022 ")
                append(
                    when (record.authMode) {
                        "password" -> "Unattended password"
                        "code" -> "One-time code"
                        else -> record.authMode
                    },
                )
            }
            if (record.framesReceived > 0L) {
                append(" \u2022 ")
                append(record.framesReceived)
                append(" frames")
            }
            if (record.bytesReceived > 0L) {
                append(" \u2022 ")
                append(SessionFormat.bytes(record.bytesReceived))
            }
            if (record.viewOnly) {
                append(" \u2022 View only")
            }
        }
        Text(
            text = details,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        if (record.target.isNotBlank()) {
            val target = if (record.route == ConnectionRoute.Relay && record.relayUrl.isNotBlank()) {
                "${record.target} \u2022 ${record.relayUrl}"
            } else {
                record.target
            }
            Text(
                text = "Target: $target",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun outcomeColors(outcome: SessionOutcome): Pair<Color, Color> = when (outcome) {
    SessionOutcome.Completed -> MaterialTheme.colorScheme.secondaryContainer to
        MaterialTheme.colorScheme.onSecondaryContainer

    SessionOutcome.Disconnected -> MaterialTheme.colorScheme.surfaceVariant to
        MaterialTheme.colorScheme.onSurfaceVariant

    SessionOutcome.HostClosed -> MaterialTheme.colorScheme.tertiaryContainer to
        MaterialTheme.colorScheme.onTertiaryContainer

    SessionOutcome.ConnectionLost,
    SessionOutcome.SecurityError,
    SessionOutcome.Failed -> MaterialTheme.colorScheme.errorContainer to
        MaterialTheme.colorScheme.onErrorContainer
}
