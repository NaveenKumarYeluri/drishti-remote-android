package dev.drishti.remote.ui.screens

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import dev.drishti.remote.R
import dev.drishti.remote.ui.components.FeatureRow
import dev.drishti.remote.ui.components.SectionCard

@Composable
fun HomeScreen(
    modifier: Modifier = Modifier,
    onOpenConnect: () -> Unit,
) {
    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        item {
            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Image(
                    painter = painterResource(R.drawable.ic_brand_mark),
                    contentDescription = null,
                    colorFilter = ColorFilter.tint(MaterialTheme.colorScheme.primary),
                    modifier = Modifier.size(72.dp),
                )
                Text(
                    text = "Drishti Remote",
                    style = MaterialTheme.typography.headlineMedium,
                    color = MaterialTheme.colorScheme.onBackground,
                    modifier = Modifier.semantics { heading() },
                )
                Text(
                    text = "Connect to your PC from your phone or tablet, end-to-end encrypted.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
            }
        }

        item {
            SectionCard(title = "Get started", icon = Icons.Filled.Add) {
                Text(
                    text = "Connect to a Windows or Linux PC over your local network, a direct address, or a 9-digit relay ID.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Button(
                    onClick = onOpenConnect,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("Open Connect")
                }
            }
        }

        item {
            SectionCard(title = "Built for your network", icon = Icons.Filled.Refresh) {
                FeatureRow("LAN discovery finds nearby PCs automatically.")
                FeatureRow("Direct TCP works on the same network without a server.")
                FeatureRow("Relay reaches PCs behind routers using a 9-digit device ID.")
                FeatureRow("SRP-6a sign-in with AES-256-GCM for every session.")
            }
        }

        item {
            SectionCard(title = "Private by design", icon = Icons.Filled.Lock) {
                FeatureRow("No accounts, no analytics, no telemetry.")
                FeatureRow("Saved devices and session history stay on this device.")
                FeatureRow("Updates are optional and verified from GitHub Releases.")
            }
        }

        item {
            SectionCard(title = "Foundation preview", icon = Icons.Filled.Star) {
                Text(
                    text = "This build contains the protocol core, theme, and navigation shell. The live viewer, input controls, file transfer, and in-app updater are on the way.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Filled.Star,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.size(8.dp))
                    Text(
                        text = "Version ${dev.drishti.remote.BuildConfig.VERSION_NAME}",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        item { Spacer(modifier = Modifier.height(8.dp)) }
    }
}
