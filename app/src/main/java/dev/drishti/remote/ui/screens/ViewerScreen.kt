package dev.drishti.remote.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.drishti.core.session.ControllerCloseReasons
import dev.drishti.remote.data.ConnectionRoute
import dev.drishti.remote.ui.SessionUiState
import dev.drishti.remote.ui.SessionViewModel
import dev.drishti.remote.ui.components.InfoRow
import dev.drishti.remote.ui.components.SectionCard

@Composable
fun ViewerScreen(
    sessionViewModel: SessionViewModel,
    modifier: Modifier = Modifier,
) {
    val state by sessionViewModel.uiState.collectAsStateWithLifecycle()

    Surface(
        modifier = modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.background,
    ) {
        when (val current = state) {
            is SessionUiState.Connected -> ConnectedViewer(
                state = current,
                onDisconnect = sessionViewModel::disconnect,
            )

            is SessionUiState.Closed -> ClosedViewer(
                state = current,
                onDismiss = sessionViewModel::dismissClosed,
            )

            else -> Unit
        }
    }
}

@Composable
private fun ConnectedViewer(
    state: SessionUiState.Connected,
    onDisconnect: () -> Unit,
) {
    val info = state.info
    Column(
        modifier = Modifier
            .fillMaxSize()
            .systemBarsPadding()
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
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
                    text = info.hostName,
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.onBackground,
                )
                Text(
                    text = state.targetLabel,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (info.viewOnly) {
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = MaterialTheme.colorScheme.tertiaryContainer,
                    contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
                ) {
                    Text(
                        text = "View only",
                        style = MaterialTheme.typography.labelMedium,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                    )
                }
            }
            OutlinedButton(onClick = onDisconnect) {
                Text("Disconnect")
            }
        }

        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .background(Color.Black, RoundedCornerShape(20.dp)),
            contentAlignment = Alignment.Center,
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.padding(24.dp),
            ) {
                Icon(
                    imageVector = Icons.Filled.Lock,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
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

        SectionCard(title = "Session", icon = Icons.Filled.Lock) {
            InfoRow(
                label = "Route",
                value = when (state.route) {
                    ConnectionRoute.Relay -> "Relay"
                    ConnectionRoute.Direct -> "Direct TCP"
                    ConnectionRoute.Lan -> "Local network"
                },
            )
            InfoRow(
                label = "Host",
                value = buildString {
                    append(info.platform?.takeIf { it.isNotBlank() } ?: "remote host")
                    info.version?.takeIf { it.isNotBlank() }?.let { append(" \u2022 v$it") }
                    if (info.protocolVersion != null) append(" \u2022 protocol ${info.protocolVersion}")
                },
            )
            InfoRow(
                label = "Displays",
                value = info.displays.joinToString(separator = "\n") { display -> display.label },
            )
            if (info.viewOnly) {
                InfoRow(
                    label = "Input",
                    value = "View only \u2014 mouse, keyboard, clipboard and file actions are disabled.",
                )
            }
        }
    }
}

@Composable
private fun ClosedViewer(
    state: SessionUiState.Closed,
    onDismiss: () -> Unit,
) {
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
            Button(
                onClick = onDismiss,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("Back to Connect")
            }
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("Close")
            }
        }
    }
}
