package dev.drishti.remote.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Place
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.drishti.remote.ui.components.InfoRow
import dev.drishti.remote.ui.components.SectionCard

private enum class ConnectRoute(val label: String) {
    Relay("Relay"),
    Direct("Direct TCP"),
    Lan("LAN"),
}

@Composable
fun ConnectScreen(modifier: Modifier = Modifier) {
    var routeName by rememberSaveable { mutableStateOf(ConnectRoute.Relay.name) }
    val route = ConnectRoute.valueOf(routeName)

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        item {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = "Connect",
                    style = MaterialTheme.typography.headlineMedium,
                    color = MaterialTheme.colorScheme.onBackground,
                )
                Text(
                    text = "Choose how to reach your PC.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        item {
            SectionCard(title = "Route", icon = Icons.Filled.Place) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ConnectRoute.entries.forEach { option ->
                        FilterChip(
                            selected = option == route,
                            onClick = { routeName = option.name },
                            label = { Text(option.label) },
                        )
                    }
                }

                when (route) {
                    ConnectRoute.Relay -> {
                        OutlinedTextField(
                            value = "",
                            onValueChange = {},
                            enabled = false,
                            modifier = Modifier.fillMaxWidth(),
                            label = { Text("9-digit device ID") },
                            placeholder = { Text("123456789") },
                            singleLine = true,
                        )
                        OutlinedTextField(
                            value = "",
                            onValueChange = {},
                            enabled = false,
                            modifier = Modifier.fillMaxWidth(),
                            label = { Text("Relay server (optional)") },
                            placeholder = { Text("wss://relay.example.com") },
                            singleLine = true,
                        )
                    }

                    ConnectRoute.Direct -> {
                        OutlinedTextField(
                            value = "",
                            onValueChange = {},
                            enabled = false,
                            modifier = Modifier.fillMaxWidth(),
                            label = { Text("Host or host:port") },
                            placeholder = { Text("192.168.1.20:47821") },
                            singleLine = true,
                        )
                    }

                    ConnectRoute.Lan -> {
                        InfoRow(
                            label = "Nearby PCs",
                            value = "Discovered hosts will appear here when LAN discovery is wired up in the next milestone.",
                        )
                    }
                }
            }
        }

        item {
            SectionCard(title = "Sign in", icon = Icons.Filled.Lock) {
                OutlinedTextField(
                    value = "",
                    onValueChange = {},
                    enabled = false,
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("Security code or password") },
                    singleLine = true,
                )
                Text(
                    text = "Connecting, approval prompts, and view-only mode arrive in Milestone 1.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        item {
            SectionCard(title = "Ready for the next step", icon = Icons.Filled.Add) {
                Text(
                    text = "The protocol core in this repository already implements the SRP-6a handshake, AES-GCM secure channel, session packet codecs, relay framing, and LAN discovery packet handling with unit tests.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}
