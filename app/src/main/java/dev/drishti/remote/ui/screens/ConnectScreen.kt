package dev.drishti.remote.ui.screens

import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.ui.platform.LocalContext
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Place
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.drishti.core.crypto.OneTimeCode
import dev.drishti.core.localization.AppStrings
import dev.drishti.core.net.PairingLink
import dev.drishti.core.protocol.ControlTypes
import dev.drishti.remote.data.AddressBookRules
import dev.drishti.remote.data.ConnectRules
import dev.drishti.remote.data.ConnectionRoute
import dev.drishti.remote.data.SavedDevice
import dev.drishti.remote.data.SessionDirection
import dev.drishti.remote.data.SessionRecord
import dev.drishti.remote.network.LanDiscovery
import dev.drishti.remote.ui.ConnectRequest
import dev.drishti.remote.ui.SessionUiState
import dev.drishti.remote.ui.SessionViewModel
import dev.drishti.remote.ui.SettingsViewModel
import dev.drishti.remote.ui.components.InfoRow
import dev.drishti.remote.ui.components.SectionCard
import dev.drishti.remote.ui.components.ToggleRow
import java.text.DateFormat
import java.util.Date

@Composable
fun ConnectScreen(
    sessionViewModel: SessionViewModel,
    settingsViewModel: SettingsViewModel,
    modifier: Modifier = Modifier,
    pendingPairingLink: String? = null,
    onPairingLinkConsumed: () -> Unit = {},
) {
    val sessionState by sessionViewModel.uiState.collectAsStateWithLifecycle()
    val settings by settingsViewModel.settings.collectAsStateWithLifecycle()
    val connecting = sessionState as? SessionUiState.Connecting
    val failure = sessionState as? SessionUiState.Failed

    var routeName by rememberSaveable { mutableStateOf(ConnectionRoute.Relay.name) }
    val route = ConnectionRoute.valueOf(routeName)
    var deviceId by rememberSaveable { mutableStateOf("") }
    var relayUrl by rememberSaveable { mutableStateOf("") }
    var directAddress by rememberSaveable { mutableStateOf("") }
    var authMode by rememberSaveable { mutableStateOf(ControlTypes.AUTH_CODE) }
    // Never save secrets into the saved-instance-state bundle; keep them in memory only.
    var secret by remember { mutableStateOf("") }
    // TextFieldValue keeps the cursor at the end when formatInput inserts the automatic hyphen.
    var codeSecret by remember { mutableStateOf(TextFieldValue("")) }
    var viewOnly by rememberSaveable { mutableStateOf(false) }
    var saveDevice by rememberSaveable { mutableStateOf(true) }
    var validationError by remember { mutableStateOf<String?>(null) }
    var pairingNotice by remember { mutableStateOf<String?>(null) }
    var savedSearch by rememberSaveable { mutableStateOf("") }
    var groupFilter by rememberSaveable { mutableStateOf(AddressBookRules.ALL) }
    var editingDevice by remember { mutableStateOf<SavedDevice?>(null) }
    var editName by remember { mutableStateOf("") }
    var editGroup by remember { mutableStateOf("") }
    var editRelayUrl by remember { mutableStateOf("") }
    var editFavorite by remember { mutableStateOf(false) }
    var editError by remember { mutableStateOf<String?>(null) }
    val dateFormat = remember { DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT) }

    val context = LocalContext.current
    val discovery = remember(context) { LanDiscovery(context) }
    DisposableEffect(discovery) {
        onDispose { discovery.close() }
    }
    val discoveryEnabled = route == ConnectionRoute.Lan && connecting == null
    LifecycleStartEffect(discoveryEnabled) {
        if (discoveryEnabled) {
            discovery.start()
        }
        onStopOrDispose { discovery.stop() }
    }
    val discoveredPcs by discovery.devices.collectAsStateWithLifecycle()
    val discoveryRunning by discovery.running.collectAsStateWithLifecycle()
    val discoveryError by discovery.error.collectAsStateWithLifecycle()

    fun applyPairingLink(raw: String?): Boolean {
        val info = PairingLink.tryParse(raw)
        if (info == null) {
            pairingNotice = null
            validationError = "No valid drishti-pair://v1 pairing link found."
            return false
        }
        if (!info.deviceId.isNullOrEmpty()) {
            routeName = ConnectionRoute.Relay.name
            deviceId = info.deviceId!!
            if (!info.relayUrl.isNullOrBlank()) {
                relayUrl = info.relayUrl!!
            }
        } else if (!info.directAddress.isNullOrEmpty()) {
            routeName = ConnectionRoute.Direct.name
            directAddress = info.directAddress!!
        }
        if (!info.code.isNullOrEmpty()) {
            authMode = ControlTypes.AUTH_CODE
            secret = ""
            val formatted = OneTimeCode.format(info.code!!)
            codeSecret = TextFieldValue(text = formatted, selection = TextRange(formatted.length))
        } else {
            secret = ""
            codeSecret = TextFieldValue("")
        }
        validationError = null
        val label = info.name?.takeIf { it.isNotBlank() } ?: info.deviceId ?: info.directAddress.orEmpty()
        pairingNotice = if (!info.code.isNullOrEmpty()) {
            "Pairing link loaded for $label (one-time code filled)."
        } else {
            "Pairing link loaded for $label. Enter the one-time code or password to connect."
        }
        return true
    }

    LaunchedEffect(pendingPairingLink) {
        val raw = pendingPairingLink ?: return@LaunchedEffect
        applyPairingLink(raw)
        onPairingLinkConsumed()
    }

    fun useSaved(device: SavedDevice) {
        routeName = device.route.name
        when (device.route) {
            ConnectionRoute.Relay -> {
                deviceId = device.deviceId.filter { it.isDigit() }.take(ConnectRules.DEVICE_ID_LENGTH)
                if (device.relayUrl.isNotBlank()) {
                    relayUrl = device.relayUrl
                }
            }

            ConnectionRoute.Direct, ConnectionRoute.Lan -> directAddress = device.address
        }
        validationError = null
    }

    fun beginEdit(device: SavedDevice) {
        editingDevice = device
        editName = device.name
        editGroup = device.groupLabel
        editRelayUrl = device.relayUrl
        editFavorite = device.favorite
        editError = null
    }

    fun useRecent(record: SessionRecord) {
        routeName = record.route.name
        when (record.route) {
            ConnectionRoute.Relay -> {
                deviceId = record.target.filter { it.isDigit() }.take(ConnectRules.DEVICE_ID_LENGTH)
                relayUrl = record.relayUrl
            }

            ConnectionRoute.Direct, ConnectionRoute.Lan -> directAddress = record.target
        }
        validationError = null
    }

    fun submit() {
        validationError = null
        val secretValue = if (authMode == ControlTypes.AUTH_CODE) codeSecret.text else secret
        val error = when (route) {
            ConnectionRoute.Relay -> when {
                !ConnectRules.isValidDeviceId(deviceId) ->
                    "Enter the remote device's 9-digit ID."

                ConnectRules.relayUrlError(relayUrl) != null -> ConnectRules.relayUrlError(relayUrl)
                else -> ConnectRules.validateSecret(authMode, secretValue)
            }

            ConnectionRoute.Direct -> if (ConnectRules.parseDirectAddress(directAddress) == null) {
                "Enter a valid address, for example 192.168.1.20:47821."
            } else {
                ConnectRules.validateSecret(authMode, secretValue)
            }

            ConnectionRoute.Lan -> if (ConnectRules.parseDirectAddress(directAddress) == null) {
                "Enter a valid address for the local PC, for example 192.168.1.20:47821."
            } else {
                ConnectRules.validateSecret(authMode, secretValue)
            }
        }
        if (error != null) {
            validationError = error
            return
        }
        val address = if (route == ConnectionRoute.Relay) {
            null
        } else {
            ConnectRules.parseDirectAddress(directAddress)
        }
        val targetId = deviceId.trim()
        sessionViewModel.connect(
            ConnectRequest(
                route = route,
                directAddress = address,
                deviceId = targetId,
                relayUrl = relayUrl.trim(),
                authMode = authMode,
                secret = secretValue,
                viewOnly = viewOnly,
                saveDevice = saveDevice,
                fallbackHostName = when (route) {
                    ConnectionRoute.Relay -> if (targetId.isNotEmpty()) "PC $targetId" else "Remote PC"
                    ConnectionRoute.Direct, ConnectionRoute.Lan -> address?.host ?: "Remote PC"
                },
            ),
        )
    }

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        item {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "Connect",
                    style = MaterialTheme.typography.headlineMedium,
                    color = MaterialTheme.colorScheme.onBackground,
                    modifier = Modifier.semantics { heading() },
                )
                Text(
                    text = "Choose how to reach your PC.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedButton(
                    onClick = {
                        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                        val text = clipboard?.primaryClip?.takeIf { it.itemCount > 0 }
                            ?.getItemAt(0)?.coerceToText(context)?.toString()
                        applyPairingLink(text)
                    },
                ) {
                    Text(AppStrings.get("action.paste_pairing_link", settings.language.code))
                }
                pairingNotice?.let { notice ->
                    Text(
                        text = notice,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            }
        }

        if (connecting != null) {
            item {
                SectionCard(title = "Connecting", icon = Icons.Filled.Refresh) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(28.dp))
                        Column(
                            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Text(
                                text = connecting.phase.label,
                                style = MaterialTheme.typography.bodyLarge,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            Text(
                                text = connecting.targetLabel,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    if (connecting.phase == dev.drishti.remote.ui.ConnectPhase.WaitingForApproval) {
                        Text(
                            text = "Accept the connection request on the PC screen to continue.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    OutlinedButton(
                        onClick = sessionViewModel::cancelConnect,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("Cancel")
                    }
                }
            }
            return@LazyColumn
        }

        item {
            SectionCard(title = "Route", icon = Icons.Filled.Place) {
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    ConnectionRoute.entries.forEach { option ->
                        FilterChip(
                            selected = option == route,
                            onClick = {
                                routeName = option.name
                                validationError = null
                            },
                            label = { Text(option.label) },
                        )
                    }
                }

                when (route) {
                    ConnectionRoute.Relay -> {
                        OutlinedTextField(
                            value = deviceId,
                            onValueChange = { value ->
                                deviceId = value.filter { it.isDigit() }.take(ConnectRules.DEVICE_ID_LENGTH)
                            },
                            modifier = Modifier.fillMaxWidth(),
                            label = { Text("9-digit device ID") },
                            placeholder = { Text("123456789") },
                            supportingText = { Text("Shown on the host's Drishti Remote window.") },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        )
                        OutlinedTextField(
                            value = relayUrl,
                            onValueChange = { value -> if (value.length <= 512) relayUrl = value },
                            modifier = Modifier.fillMaxWidth(),
                            label = { Text("Relay server") },
                            placeholder = { Text("wss://relay.example.com") },
                            supportingText = { Text("Self-hosted relay base URL (ws:// or wss://).") },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                        )
                    }

                    ConnectionRoute.Direct -> {
                        OutlinedTextField(
                            value = directAddress,
                            onValueChange = { directAddress = it },
                            modifier = Modifier.fillMaxWidth(),
                            label = { Text("Host or host:port") },
                            placeholder = { Text("192.168.1.20:47821") },
                            supportingText = { Text("Default port is 47821.") },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                        )
                    }

                    ConnectionRoute.Lan -> {
                        InfoRow(
                            label = "Nearby PCs",
                            value = "Devices on this Wi-Fi network running Drishti Remote.",
                        )
                        when {
                            discoveryError != null -> {
                                Surface(
                                    modifier = Modifier.fillMaxWidth(),
                                    shape = RoundedCornerShape(12.dp),
                                    color = MaterialTheme.colorScheme.errorContainer,
                                    contentColor = MaterialTheme.colorScheme.onErrorContainer,
                                ) {
                                    Row(
                                        modifier = Modifier.padding(12.dp),
                                        verticalAlignment = Alignment.Top,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        Icon(
                                            imageVector = Icons.Filled.Warning,
                                            contentDescription = null,
                                            modifier = Modifier.size(20.dp),
                                        )
                                        Text(
                                            text = discoveryError.orEmpty(),
                                            style = MaterialTheme.typography.bodyMedium,
                                        )
                                    }
                                }
                                OutlinedButton(
                                    onClick = discovery::restart,
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Text("Try again")
                                }
                            }

                            discoveredPcs.isEmpty() -> {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                ) {
                                    if (discoveryRunning) {
                                        CircularProgressIndicator(modifier = Modifier.size(22.dp))
                                    }
                                    Text(
                                        text = if (discoveryRunning) {
                                            "Looking for nearby PCs\u2026"
                                        } else {
                                            "Starting discovery\u2026"
                                        },
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                Text(
                                    text = "Make sure Drishti Remote is open on the PC and both devices are on the same Wi-Fi network.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                OutlinedButton(
                                    onClick = discovery::restart,
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Text("Refresh")
                                }
                            }

                            else -> {
                                discoveredPcs.forEach { device ->
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        Column(
                                            modifier = Modifier.weight(1f),
                                            verticalArrangement = Arrangement.spacedBy(2.dp),
                                        ) {
                                            Text(
                                                text = device.name,
                                                style = MaterialTheme.typography.bodyLarge,
                                                color = MaterialTheme.colorScheme.onSurface,
                                            )
                                            Text(
                                                text = "${device.endpointText} \u2022 ${device.platform}",
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                        }
                                        TextButton(
                                            onClick = {
                                                directAddress = device.endpointText
                                                validationError = null
                                            },
                                            modifier = Modifier.semantics {
                                                contentDescription =
                                                    "Use ${device.name} at ${device.endpointText}"
                                            },
                                        ) {
                                            Text("Use")
                                        }
                                    }
                                }
                                OutlinedButton(
                                    onClick = discovery::restart,
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Text("Refresh")
                                }
                            }
                        }
                        OutlinedTextField(
                            value = directAddress,
                            onValueChange = { directAddress = it },
                            modifier = Modifier.fillMaxWidth(),
                            label = { Text("PC address") },
                            placeholder = { Text("192.168.1.20:47821") },
                            supportingText = { Text("Pick a nearby PC above or enter its address.") },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                        )
                    }
                }
            }
        }

        item {
            SectionCard(title = "Sign in", icon = Icons.Filled.Lock) {
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    FilterChip(
                        selected = authMode == ControlTypes.AUTH_CODE,
                        onClick = {
                            if (authMode != ControlTypes.AUTH_CODE) {
                                authMode = ControlTypes.AUTH_CODE
                                secret = ""
                                codeSecret = TextFieldValue("")
                                validationError = null
                            }
                        },
                        label = { Text("One-time code") },
                    )
                    FilterChip(
                        selected = authMode == ControlTypes.AUTH_PASSWORD,
                        onClick = {
                            if (authMode != ControlTypes.AUTH_PASSWORD) {
                                authMode = ControlTypes.AUTH_PASSWORD
                                secret = ""
                                codeSecret = TextFieldValue("")
                                validationError = null
                            }
                        },
                        label = { Text("Unattended password") },
                    )
                }

                if (authMode == ControlTypes.AUTH_CODE) {
                    OutlinedTextField(
                        value = codeSecret,
                        onValueChange = { value ->
                            val formatted = OneTimeCode.formatInput(value.text)
                            codeSecret = TextFieldValue(
                                text = formatted,
                                selection = TextRange(formatted.length),
                            )
                        },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("Security code") },
                        placeholder = { Text("ABCD-2345") },
                        supportingText = { Text("8 characters shown on the other device; the hyphen is added for you.") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters),
                    )
                } else {
                    OutlinedTextField(
                        value = secret,
                        onValueChange = { value -> if (value.length <= 256) secret = value },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("Password") },
                        supportingText = { Text("The unattended access password set on the PC.") },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    )
                }
            }
        }

        item {
            SectionCard(title = "Start session", icon = Icons.Filled.PlayArrow) {
                ToggleRow(
                    title = "View only",
                    description = "Do not send mouse, keyboard, clipboard or file actions.",
                    checked = viewOnly,
                    onCheckedChange = { viewOnly = it },
                )
                ToggleRow(
                    title = "Save this PC",
                    description = "Remember its name and address on this device. Codes and passwords are never saved.",
                    checked = saveDevice,
                    onCheckedChange = { saveDevice = it },
                )

                val errorMessage = validationError ?: failure?.message
                if (errorMessage != null) {
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.errorContainer,
                        contentColor = MaterialTheme.colorScheme.onErrorContainer,
                    ) {
                        Row(
                            modifier = Modifier.padding(12.dp),
                            verticalAlignment = Alignment.Top,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Warning,
                                contentDescription = null,
                                modifier = Modifier.size(20.dp),
                            )
                            Text(
                                text = errorMessage,
                                style = MaterialTheme.typography.bodyMedium,
                            )
                        }
                    }
                }

                Button(
                    onClick = ::submit,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("Connect")
                }
            }
        }

        val savedDevices = settings.savedDevices
        if (savedDevices.isNotEmpty()) {
            val groupFilters = AddressBookRules.groupFilters(savedDevices)
            val effectiveFilter = AddressBookRules.selectedGroupFilter(groupFilters, groupFilter)
            val visibleDevices = AddressBookRules.visible(savedDevices, savedSearch, effectiveFilter)
            item {
                LaunchedEffect(groupFilters, groupFilter) {
                    if (groupFilter != effectiveFilter) {
                        groupFilter = effectiveFilter
                    }
                }
                SectionCard(title = "Saved PCs", icon = Icons.Filled.Star) {
                    OutlinedTextField(
                        value = savedSearch,
                        onValueChange = { savedSearch = it },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("Search saved PCs") },
                        placeholder = { Text("Name, ID, address, group or relay") },
                        singleLine = true,
                    )
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        groupFilters.forEach { filter ->
                            FilterChip(
                                selected = filter.equals(effectiveFilter, ignoreCase = true),
                                onClick = { groupFilter = filter },
                                label = { Text(filter) },
                            )
                        }
                    }
                    if (visibleDevices.isEmpty()) {
                        Text(
                            text = "No saved devices match your search or filter.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    visibleDevices.forEach { device ->
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Column(
                                    modifier = Modifier
                                        .weight(1f)
                                        .padding(vertical = 4.dp),
                                    verticalArrangement = Arrangement.spacedBy(2.dp),
                                ) {
                                    Text(
                                        text = device.displayName,
                                        style = MaterialTheme.typography.bodyLarge,
                                        color = MaterialTheme.colorScheme.onSurface,
                                    )
                                    Text(
                                        text = device.summary,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    val meta = buildList {
                                        if (device.groupLabel.isNotEmpty()) add("Group: ${device.groupLabel}")
                                        if (device.route == ConnectionRoute.Relay && device.relayUrl.isNotBlank()) {
                                            add("Relay: ${device.relayUrl}")
                                        }
                                    }
                                    if (meta.isNotEmpty()) {
                                        Text(
                                            text = meta.joinToString(" \u2022 "),
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                }
                                IconButton(
                                    onClick = {
                                        settingsViewModel.setDeviceFavorite(device.id, !device.favorite)
                                    },
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.Star,
                                        contentDescription = if (device.favorite) {
                                            "Remove ${device.displayName} from favorites"
                                        } else {
                                            "Add ${device.displayName} to favorites"
                                        },
                                        tint = if (device.favorite) {
                                            MaterialTheme.colorScheme.primary
                                        } else {
                                            MaterialTheme.colorScheme.onSurfaceVariant
                                        },
                                    )
                                }
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.End,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                TextButton(
                                    onClick = { beginEdit(device) },
                                    modifier = Modifier.semantics {
                                        contentDescription = "Edit ${device.displayName}"
                                    },
                                ) {
                                    Text("Edit")
                                }
                                TextButton(
                                    onClick = { useSaved(device) },
                                    modifier = Modifier.semantics {
                                        contentDescription = "Use ${device.displayName}"
                                    },
                                ) {
                                    Text("Use")
                                }
                                IconButton(onClick = { settingsViewModel.removeDevice(device.id) }) {
                                    Icon(
                                        imageVector = Icons.Filled.Delete,
                                        contentDescription = "Remove ${device.displayName}",
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        val recent = settings.sessionHistory
            .filter { it.direction == SessionDirection.Controller }
            .take(5)
        if (recent.isNotEmpty()) {
            item {
                SectionCard(title = "Recent", icon = Icons.Filled.Refresh) {
                    recent.forEach { record ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                Text(
                                    text = record.hostName,
                                    style = MaterialTheme.typography.bodyLarge,
                                    color = MaterialTheme.colorScheme.onSurface,
                                )
                                Text(
                                    text = buildString {
                                        append(record.outcome.label)
                                        append(" \u2022 ")
                                        append(record.route.label)
                                        append(" \u2022 ")
                                        append(formatDuration(record.durationMs))
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                Text(
                                    text = dateFormat.format(Date(record.startedAt)),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            TextButton(
                                onClick = { useRecent(record) },
                                enabled = record.target.isNotBlank(),
                                modifier = Modifier.semantics {
                                    contentDescription = "Use ${record.hostName} again"
                                },
                            ) {
                                Text("Use")
                            }
                        }
                    }
                }
            }
        }

        item {
            InfoRow(
                label = "Secure by design",
                value = "Every session uses SRP-6a sign-in and end-to-end AES-256-GCM encryption.",
            )
        }
        item { Spacer(modifier = Modifier.height(8.dp)) }
    }

    val editing = editingDevice
    if (editing != null) {
        AlertDialog(
            onDismissRequest = { editingDevice = null },
            title = { Text("Edit saved PC") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = editName,
                        onValueChange = {
                            editName = it
                            editError = null
                        },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("Name") },
                        placeholder = { Text(editing.targetLabel) },
                        singleLine = true,
                    )
                    OutlinedTextField(
                        value = editGroup,
                        onValueChange = {
                            editGroup = it
                            editError = null
                        },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("Group") },
                        supportingText = { Text("Optional, for example Office or Home.") },
                        singleLine = true,
                    )
                    ToggleRow(
                        title = "Favorite",
                        description = "Show this PC first in the address book.",
                        checked = editFavorite,
                        onCheckedChange = { editFavorite = it },
                    )
                    if (editing.route == ConnectionRoute.Relay) {
                        OutlinedTextField(
                            value = editRelayUrl,
                            onValueChange = {
                                editRelayUrl = it
                                editError = null
                            },
                            modifier = Modifier.fillMaxWidth(),
                            label = { Text("Relay server") },
                            supportingText = {
                                Text("Optional per-device relay. Leave empty to use the relay entered above.")
                            },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                        )
                    }
                    if (editError != null) {
                        Text(
                            text = editError.orEmpty(),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        val result = AddressBookRules.validateEdit(
                            route = editing.route,
                            rawName = editName,
                            rawGroup = editGroup,
                            rawRelayUrl = editRelayUrl,
                            favorite = editFavorite,
                        )
                        val edit = result.edit
                        if (edit != null && result.error == null) {
                            settingsViewModel.updateDevice(
                                editing.copy(
                                    name = edit.name,
                                    group = edit.group,
                                    relayUrl = edit.relayUrl,
                                    favorite = edit.favorite,
                                ),
                            )
                            editingDevice = null
                        } else {
                            editError = result.error ?: "Check the saved PC details."
                        }
                    },
                ) {
                    Text("Save")
                }
            },
            dismissButton = {
                OutlinedButton(onClick = { editingDevice = null }) {
                    Text("Cancel")
                }
            },
        )
    }
}

private fun formatDuration(durationMs: Long): String {
    val totalSeconds = (durationMs / 1000L).coerceAtLeast(0L)
    val minutes = totalSeconds / 60L
    val seconds = totalSeconds % 60L
    return if (minutes > 0L) "${minutes}m ${seconds}s" else "${seconds}s"
}
