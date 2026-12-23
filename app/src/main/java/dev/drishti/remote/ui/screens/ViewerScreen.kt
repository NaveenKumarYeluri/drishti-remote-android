package dev.drishti.remote.ui.screens

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.foundation.Image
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
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.drishti.core.session.ControllerCloseReasons
import dev.drishti.remote.data.ConnectionRoute
import dev.drishti.remote.ui.SessionUiState
import dev.drishti.remote.ui.SessionViewModel
import dev.drishti.remote.ui.components.InfoRow
import dev.drishti.remote.ui.components.SectionCard
import dev.drishti.remote.viewer.ViewerStatsSnapshot
import java.util.Locale

@Composable
fun ViewerScreen(
    sessionViewModel: SessionViewModel,
    modifier: Modifier = Modifier,
) {
    val state by sessionViewModel.uiState.collectAsStateWithLifecycle()
    val frame by sessionViewModel.frame.collectAsStateWithLifecycle()
    val stats by sessionViewModel.stats.collectAsStateWithLifecycle()
    val latencyMs by sessionViewModel.latencyMs.collectAsStateWithLifecycle()

    ViewerImmersive()

    Surface(
        modifier = modifier.fillMaxSize(),
        color = Color.Black,
        contentColor = Color.White,
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            frame?.let { decoded ->
                Image(
                    bitmap = decoded.image,
                    contentDescription = "Remote PC screen",
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Fit,
                )
            }
            when (val current = state) {
                is SessionUiState.Connected -> ConnectedOverlay(
                    state = current,
                    hasFrame = frame != null,
                    stats = stats,
                    latencyMs = latencyMs,
                    onDisconnect = sessionViewModel::disconnect,
                )

                is SessionUiState.Closed -> ClosedOverlay(
                    state = current,
                    onReconnect = sessionViewModel::reconnect,
                    onDisconnect = sessionViewModel::dismissClosed,
                )

                else -> Unit
            }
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
        controller?.systemBarsBehavior =
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller?.hide(WindowInsetsCompat.Type.systemBars())
        onDispose {
            view.keepScreenOn = false
            controller?.show(WindowInsetsCompat.Type.systemBars())
        }
    }
}

@Composable
private fun ConnectedOverlay(
    state: SessionUiState.Connected,
    hasFrame: Boolean,
    stats: ViewerStatsSnapshot,
    latencyMs: Long?,
    onDisconnect: () -> Unit,
) {
    val info = state.info
    Box(
        modifier = Modifier
            .fillMaxSize()
            .systemBarsPadding()
            .padding(12.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .align(Alignment.TopCenter),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Surface(
                modifier = Modifier.weight(1f),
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
                            text = info.hostName,
                            style = MaterialTheme.typography.titleSmall,
                            maxLines = 1,
                        )
                        Text(
                            text = state.targetLabel,
                            style = MaterialTheme.typography.labelSmall,
                            color = Color(0xFFCBD5E1),
                            maxLines = 1,
                        )
                    }
                    if (info.viewOnly) {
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
                }
            }
            Button(onClick = onDisconnect) {
                Text("Disconnect")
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
            modifier = Modifier.align(Alignment.BottomStart),
        )
    }
}

@Composable
private fun StatsPill(
    stats: ViewerStatsSnapshot,
    latencyMs: Long?,
    modifier: Modifier = Modifier,
) {
    val resolution = if (stats.width > 0 && stats.height > 0) {
        "${stats.width}\u00D7${stats.height}"
    } else {
        "\u2014"
    }
    val fps = String.format(Locale.US, "%.0f fps", stats.fps)
    val kbps = String.format(Locale.US, "%.0f kbps", stats.kbps)
    val ping = latencyMs?.let { "ping $it ms" } ?: "ping \u2014 ms"
    Surface(
        modifier = modifier,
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

@Composable
private fun ClosedOverlay(
    state: SessionUiState.Closed,
    onReconnect: () -> Unit,
    onDisconnect: () -> Unit,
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
                value = when (state.route) {
                    ConnectionRoute.Relay -> "Relay"
                    ConnectionRoute.Direct -> "Direct TCP"
                    ConnectionRoute.Lan -> "Local network"
                },
            )
            Button(
                onClick = onReconnect,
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

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
