package dev.drishti.remote.ui

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.view.WindowManager
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.List
import androidx.compose.material.icons.filled.Place
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.drishti.core.localization.AppStrings
import dev.drishti.remote.data.SessionFormat
import dev.drishti.remote.host.HostConsentUi
import dev.drishti.remote.host.HostFileOfferUi
import dev.drishti.remote.host.HostRuntime
import dev.drishti.remote.ui.screens.ConnectScreen
import dev.drishti.remote.ui.screens.HomeScreen
import dev.drishti.remote.ui.screens.HostScreen
import dev.drishti.remote.ui.screens.SessionsScreen
import dev.drishti.remote.ui.screens.SettingsScreen
import dev.drishti.remote.ui.screens.ViewerScreen

enum class DrishtiDestination(val labelKey: String, val icon: ImageVector) {
    Home("nav.home", Icons.Filled.Home),
    Host("nav.host", Icons.Filled.Place),
    Connect("nav.connect", Icons.Filled.Add),
    Sessions("nav.sessions", Icons.Filled.List),
    Settings("nav.settings", Icons.Filled.Settings),
}

@Composable
fun DrishtiRoot(
    settingsViewModel: SettingsViewModel,
    sessionViewModel: SessionViewModel,
    openUpdatesRequest: Boolean = false,
    onUpdatesRequestHandled: () -> Unit = {},
    pendingPairingLink: String? = null,
    onPairingLinkHandled: () -> Unit = {},
) {
    val sessionState by sessionViewModel.uiState.collectAsStateWithLifecycle()
    val settingsState by settingsViewModel.settings.collectAsStateWithLifecycle()
    val hostState by HostRuntime.state.collectAsStateWithLifecycle()
    val languageCode = settingsState.language.code
    // Keep the screen awake while a remote session is connected or this device is hosting.
    // Hosting also holds a partial wake lock in AndroidHostService so background/off-screen
    // sessions keep their CPU and network alive.
    val view = LocalView.current
    val keepScreenOn = KeepAwakeRules.shouldKeepScreenOn(
        sessionConnected = sessionState is SessionUiState.Connected,
        hosting = hostState.isRunning,
    )
    DisposableEffect(view, keepScreenOn) {
        val window = view.context.findActivity()?.window
        if (keepScreenOn) {
            window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        onDispose {
            if (keepScreenOn) {
                window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            }
        }
    }
    // Keep the selected destination above the viewer branch so closing the viewer returns to
    // Connect (where the session was started) instead of resetting to Home.
    var selectedName by rememberSaveable { mutableStateOf(DrishtiDestination.Home.name) }
    LaunchedEffect(openUpdatesRequest) {
        if (openUpdatesRequest) {
            selectedName = DrishtiDestination.Settings.name
            onUpdatesRequestHandled()
        }
    }
    LaunchedEffect(pendingPairingLink) {
        if (pendingPairingLink != null) {
            selectedName = DrishtiDestination.Connect.name
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        if (sessionState is SessionUiState.Connected || sessionState is SessionUiState.Closed) {
            ViewerScreen(
                sessionViewModel = sessionViewModel,
                settingsViewModel = settingsViewModel,
            )
        } else {
            val selected = DrishtiDestination.valueOf(selectedName)
            val select: (DrishtiDestination) -> Unit = { selectedName = it.name }

            BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
                val compact = maxWidth < 600.dp

                if (compact) {
                    Scaffold(
                        bottomBar = {
                            NavigationBar {
                                DrishtiDestination.entries.forEach { destination ->
                                    NavigationBarItem(
                                        selected = destination == selected,
                                        onClick = { select(destination) },
                                        icon = { Icon(destination.icon, contentDescription = null) },
                                        label = { Text(AppStrings.get(destination.labelKey, languageCode)) },
                                    )
                                }
                            }
                        },
                    ) { innerPadding ->
                        DestinationContent(
                            destination = selected,
                            modifier = Modifier.padding(innerPadding),
                            onOpenConnect = { select(DrishtiDestination.Connect) },
                            settingsViewModel = settingsViewModel,
                            sessionViewModel = sessionViewModel,
                            pendingPairingLink = pendingPairingLink,
                            onPairingLinkHandled = onPairingLinkHandled,
                        )
                    }
                } else {
                    Row(modifier = Modifier.fillMaxSize().systemBarsPadding()) {
                        NavigationRail {
                            DrishtiDestination.entries.forEach { destination ->
                                NavigationRailItem(
                                    selected = destination == selected,
                                    onClick = { select(destination) },
                                    icon = { Icon(destination.icon, contentDescription = null) },
                                    label = { Text(AppStrings.get(destination.labelKey, languageCode)) },
                                )
                            }
                        }
                        // Keep phone/tablet list content readable instead of stretching across wide screens.
                        Box(
                            modifier = Modifier.weight(1f).fillMaxSize(),
                            contentAlignment = Alignment.TopCenter,
                        ) {
                            DestinationContent(
                                destination = selected,
                                modifier = Modifier.widthIn(max = 840.dp).fillMaxSize(),
                                onOpenConnect = { select(DrishtiDestination.Connect) },
                                settingsViewModel = settingsViewModel,
                                sessionViewModel = sessionViewModel,
                                pendingPairingLink = pendingPairingLink,
                                onPairingLinkHandled = onPairingLinkHandled,
                            )
                        }
                    }
                }
            }
        }
        HostConsentDialog(hostState.pendingConsent)
        HostFileOfferDialog(hostState.pendingFileOffer)
    }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

@Composable
private fun HostConsentDialog(consent: HostConsentUi?) {
    if (consent == null) {
        return
    }
    AlertDialog(
        onDismissRequest = { HostRuntime.respondConsent(consent.id, false) },
        title = {
            Text(
                if (consent.viewOnly) {
                    "Connection request \u2014 view only"
                } else {
                    "Connection request"
                },
            )
        },
        text = {
            Text(
                buildString {
                    append(consent.controllerName)
                    append(" wants to ")
                    append(if (consent.viewOnly) "view" else "view and control")
                    append(" this device.\n")
                    append(consent.transport)
                    append(" \u2022 one-time code")
                },
            )
        },
        confirmButton = {
            TextButton(onClick = { HostRuntime.respondConsent(consent.id, true) }) {
                Text("Allow")
            }
        },
        dismissButton = {
            TextButton(onClick = { HostRuntime.respondConsent(consent.id, false) }) {
                Text("Deny")
            }
        },
    )
}

@Composable
private fun HostFileOfferDialog(offer: HostFileOfferUi?) {
    if (offer == null) {
        return
    }
    var autoAccept by rememberSaveable(offer.id) { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = { HostRuntime.respondFileOffer(offer.id, false) },
        title = { Text("Incoming file") },
        text = {
            androidx.compose.foundation.layout.Column(
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    buildString {
                        append(offer.controllerName)
                        append(" wants to send a file to this device.\n\n")
                        append(offer.fileName)
                        append("\n")
                        append(SessionFormat.bytes(offer.fileSize))
                        append("\n\nSave to Downloads/DrishtiRemote?")
                    },
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = "Auto-accept files from this controller for the rest of this session",
                        style = androidx.compose.material3.MaterialTheme.typography.bodySmall,
                        modifier = Modifier.weight(1f),
                    )
                    Switch(checked = autoAccept, onCheckedChange = { autoAccept = it })
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { HostRuntime.respondFileOffer(offer.id, true, autoAccept) }) {
                Text("Accept")
            }
        },
        dismissButton = {
            TextButton(onClick = { HostRuntime.respondFileOffer(offer.id, false) }) {
                Text("Decline")
            }
        },
    )
}

@Composable
private fun DestinationContent(
    destination: DrishtiDestination,
    modifier: Modifier = Modifier,
    onOpenConnect: () -> Unit,
    settingsViewModel: SettingsViewModel,
    sessionViewModel: SessionViewModel,
    pendingPairingLink: String? = null,
    onPairingLinkHandled: () -> Unit = {},
) {
    when (destination) {
        DrishtiDestination.Home -> HomeScreen(modifier = modifier, onOpenConnect = onOpenConnect)
        DrishtiDestination.Host -> HostScreen(
            settingsViewModel = settingsViewModel,
            modifier = modifier,
        )

        DrishtiDestination.Connect -> ConnectScreen(
            sessionViewModel = sessionViewModel,
            settingsViewModel = settingsViewModel,
            modifier = modifier,
            pendingPairingLink = pendingPairingLink,
            onPairingLinkConsumed = onPairingLinkHandled,
        )

        DrishtiDestination.Sessions -> SessionsScreen(
            settingsViewModel = settingsViewModel,
            modifier = modifier,
        )
        DrishtiDestination.Settings -> SettingsScreen(modifier = modifier, viewModel = settingsViewModel)
    }
}
