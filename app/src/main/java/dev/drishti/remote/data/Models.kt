package dev.drishti.remote.data

import dev.drishti.core.localization.AppStrings
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** Theme selection stored in settings. */
enum class ThemeMode(val label: String) {
    System("System"),
    Light("Light"),
    Dark("Dark");

    companion object {
        fun fromName(value: String?): ThemeMode =
            entries.firstOrNull { it.name.equals(value, ignoreCase = true) } ?: System
    }
}

/** Display language selection stored in settings. */
enum class AppLanguage(val label: String, val code: String) {
    System("System", AppStrings.LANGUAGE_SYSTEM),
    English("English", AppStrings.LANGUAGE_ENGLISH),
    Hindi("हिन्दी (Hindi)", AppStrings.LANGUAGE_HINDI);

    companion object {
        fun fromName(value: String?): AppLanguage =
            entries.firstOrNull { it.name.equals(value, ignoreCase = true) || it.code.equals(value, ignoreCase = true) }
                ?: System
    }
}

/** Accent color preset (Bharatiya names) used when Android dynamic color is unavailable or turned off. */
enum class AccentColor(val label: String) {
    Neel("Neel"),
    Aasmani("Aasmani"),
    Firozi("Firozi"),
    Panna("Panna"),
    Gulab("Gulab"),
    Kesari("Kesari");

    companion object {
        fun fromName(value: String?): AccentColor {
            val normalized = value?.trim().orEmpty()
            entries.firstOrNull { it.name.equals(normalized, ignoreCase = true) }?.let { return it }
            return when (normalized.lowercase()) {
                "indigo" -> Neel
                "blue" -> Aasmani
                "teal" -> Firozi
                "emerald" -> Panna
                "rose" -> Gulab
                "amber" -> Kesari
                else -> Neel
            }
        }
    }
}

/** How a connection reaches the host. */
@Serializable
enum class ConnectionRoute(val label: String) {
    Relay("Relay"),
    Direct("Direct TCP"),
    Lan("LAN"),
}

/** Which side of the session this device was on. */
@Serializable
enum class SessionDirection(val label: String) {
    Controller("Controller"),
    Host("Host"),
}

/** Final outcome of a recorded session. */
@Serializable
enum class SessionOutcome(val label: String) {
    Completed("Completed"),
    Disconnected("Disconnected"),
    HostClosed("Host closed"),
    ConnectionLost("Connection lost"),
    SecurityError("Security error"),
    Failed("Failed"),
}

object SessionOutcomes {
    /**
     * Maps a [dev.drishti.core.session.ControllerCloseReasons] value (or a host-supplied
     * disconnect reason) to a history outcome. A null reason means the session ended normally.
     */
    fun fromCloseReason(reason: String?): SessionOutcome = when (reason) {
        null -> SessionOutcome.Completed
        "disconnected" -> SessionOutcome.Disconnected
        "connection_lost" -> SessionOutcome.ConnectionLost
        "security_error" -> SessionOutcome.SecurityError
        else -> SessionOutcome.HostClosed
    }

    /** Maps a host-session end reason (from core `HostSessionEnd.reason`) to a history outcome. */
    fun fromHostEndReason(reason: String?): SessionOutcome = when (reason) {
        null -> SessionOutcome.Completed
        "disconnected" -> SessionOutcome.Disconnected
        "connection_lost" -> SessionOutcome.ConnectionLost
        "security_error" -> SessionOutcome.SecurityError
        "protocol_error" -> SessionOutcome.Failed
        else -> SessionOutcome.HostClosed
    }
}

/** Stream settings sent with `set_stream`; ranges match the host's clamps. */
data class StreamDefaults(
    val quality: Int = DEFAULT_QUALITY,
    val maxFps: Int = DEFAULT_MAX_FPS,
    val scale: Double = DEFAULT_SCALE,
) {
    fun normalized(): StreamDefaults = StreamDefaults(
        quality = quality.coerceIn(MIN_QUALITY, MAX_QUALITY),
        maxFps = maxFps.coerceIn(MIN_FPS, MAX_FPS),
        scale = if (scale.isFinite()) scale.coerceIn(MIN_SCALE, MAX_SCALE) else DEFAULT_SCALE,
    )

    companion object {
        const val DEFAULT_QUALITY = 75
        const val DEFAULT_MAX_FPS = 30
        const val DEFAULT_SCALE = 1.0
        const val MIN_QUALITY = 20
        const val MAX_QUALITY = 95
        const val MIN_FPS = 1
        const val MAX_FPS = 30
        const val MIN_SCALE = 0.25
        const val MAX_SCALE = 1.0
    }
}

/** One-tap stream presets exposed in the viewer. */
enum class StreamPreset(val label: String, val defaults: StreamDefaults) {
    Balanced("Balanced", StreamDefaults(quality = 75, maxFps = 30, scale = 1.0)),
    HighQuality("High quality", StreamDefaults(quality = 90, maxFps = 30, scale = 1.0)),
    TextOffice("Text & office", StreamDefaults(quality = 90, maxFps = 15, scale = 1.0)),
    LowBandwidth("Low bandwidth", StreamDefaults(quality = 45, maxFps = 15, scale = 0.75)),
}

/**
 * A host saved on this device. Secrets (one-time codes, passwords) are never stored here; the
 * user re-enters them for each connection.
 */
@Serializable
data class SavedDevice(
    val id: String,
    val name: String,
    val route: ConnectionRoute = ConnectionRoute.Direct,
    val address: String = "",
    val deviceId: String = "",
    val relayUrl: String = "",
    val lastConnectedAt: Long = 0L,
    val favorite: Boolean = false,
    /** Optional address-book group name; empty means ungrouped. */
    val group: String = "",
) {
    val targetLabel: String
        get() = when (route) {
            ConnectionRoute.Relay -> deviceId
            ConnectionRoute.Direct, ConnectionRoute.Lan -> address
        }

    /** User-visible name; falls back to the target when no custom name is set. */
    val displayName: String
        get() = name.trim().ifEmpty { targetLabel }

    val groupLabel: String
        get() = group.trim()

    val summary: String
        get() = when (route) {
            ConnectionRoute.Relay -> "Relay \u2022 $deviceId"
            ConnectionRoute.Direct -> "Direct \u2022 $address"
            ConnectionRoute.Lan -> "LAN \u2022 $address"
        }

    /** Trims fields, enforces Windows address-book limits, and clears relay URLs for direct rows. */
    fun normalized(): SavedDevice {
        val safeRelay = if (route == ConnectionRoute.Relay) {
            relayUrl.trim().take(MAX_RELAY_URL_LENGTH)
        } else {
            ""
        }
        return copy(
            name = name.trim().take(MAX_NAME_LENGTH),
            group = group.trim().take(MAX_GROUP_LENGTH),
            relayUrl = safeRelay,
            address = address.trim(),
            deviceId = deviceId.trim(),
        )
    }

    companion object {
        const val MAX_NAME_LENGTH = 64
        const val MAX_GROUP_LENGTH = 32
        const val MAX_RELAY_URL_LENGTH = 512
    }
}

/**
 * Sanitizes saved devices loaded from or written to storage: trims fields, enforces limits,
 * drops entries without a target, removes duplicate ids, and caps the list.
 */
fun normalizeSavedDevices(devices: List<SavedDevice>): List<SavedDevice> {
    val merged = LinkedHashMap<String, SavedDevice>()
    for (raw in devices) {
        val normalized = raw.normalized()
        if (normalized.targetLabel.isBlank()) {
            continue
        }
        val device = normalized.canonicalized()
        val existing = merged[device.id]
        merged[device.id] = if (existing == null) device else mergeSavedDevices(existing, device)
    }
    return merged.values.take(AppSettings.MAX_SAVED_DEVICES)
}

/**
 * Rewrites legacy saved-device ids to stable target-based ids (Windows-style):
 * - relay rows are keyed only by the 9-digit device id, so editing the per-device relay URL keeps
 *   the custom name/group/favorite and does not create a duplicate row;
 * - direct and LAN rows are keyed by normalized host:port.
 */
private fun SavedDevice.canonicalized(): SavedDevice {
    val canonical = when (route) {
        ConnectionRoute.Relay -> {
            val id = deviceId.trim()
            if (id.isEmpty()) this.id else "relay:$id"
        }

        ConnectionRoute.Direct, ConnectionRoute.Lan -> {
            val parsed = ConnectRules.parseDirectAddress(address, ConnectRules.DEFAULT_DIRECT_PORT)
            if (parsed != null) {
                ConnectRules.savedDeviceId(route, parsed, "", "")
            } else {
                this.id
            }
        }
    }
    return if (canonical == id) this else copy(id = canonical)
}

private fun mergeSavedDevices(first: SavedDevice, second: SavedDevice): SavedDevice {
    val primary = if (second.lastConnectedAt > first.lastConnectedAt) second else first
    val secondary = if (primary === first) second else first
    return primary.copy(
        name = primary.name.ifBlank { secondary.name },
        group = primary.group.ifBlank { secondary.group },
        relayUrl = primary.relayUrl.ifBlank { secondary.relayUrl },
        favorite = first.favorite || second.favorite,
        lastConnectedAt = maxOf(first.lastConnectedAt, second.lastConnectedAt),
    )
}

/** A finished remote session stored in local history. */
@Serializable
data class SessionRecord(
    val id: String,
    val hostName: String,
    val route: ConnectionRoute = ConnectionRoute.Direct,
    val startedAt: Long,
    val endedAt: Long = 0L,
    val outcome: SessionOutcome = SessionOutcome.Completed,
    val errorCode: String? = null,
    val framesReceived: Long = 0L,
    val bytesReceived: Long = 0L,
    val viewOnly: Boolean = false,
    /** Host address or 9-digit device ID used for this session, for prefilling a reconnect. */
    val target: String = "",
    /** Relay base URL for relay sessions; empty for direct/LAN sessions. */
    val relayUrl: String = "",
    /** True when a relayed session was upgraded to direct UDP hole punching. */
    val p2p: Boolean = false,
    /** Controller sessions are outgoing connections; host sessions are accepted controllers. */
    val direction: SessionDirection = SessionDirection.Controller,
    /** Raw auth mode for host sessions ("code" or "password"); empty for legacy/controller rows. */
    val authMode: String = "",
) {
    val durationMs: Long
        get() = if (endedAt > startedAt) endedAt - startedAt else 0L
}

/** Update check schedule choices. */
enum class UpdateFrequency(val label: String) {
    Daily("Daily"),
    Weekly("Weekly"),
    Monthly("Monthly"),
    CustomDays("Custom");

    fun intervalDays(customDays: Int): Int = when (this) {
        Daily -> 1
        Weekly -> 7
        Monthly -> 30
        CustomDays -> customDays.coerceIn(MIN_CUSTOM_DAYS, MAX_CUSTOM_DAYS)
    }

    companion object {
        const val MIN_CUSTOM_DAYS = 1
        const val MAX_CUSTOM_DAYS = 365
        const val DEFAULT_CUSTOM_DAYS = 14

        fun fromName(value: String?): UpdateFrequency =
            entries.firstOrNull { it.name.equals(value, ignoreCase = true) } ?: Weekly
    }
}

/** Update preferences documented in `docs/UPDATES.md`. Automatic checks are opt-in. */
data class UpdatePreferences(
    val autoUpdateEnabled: Boolean = false,
    val frequency: UpdateFrequency = UpdateFrequency.Weekly,
    val customDays: Int = UpdateFrequency.DEFAULT_CUSTOM_DAYS,
    val autoDownload: Boolean = false,
    val includePrereleases: Boolean = false,
    val allowMeteredDownloads: Boolean = false,
    val lastCheckedAt: Long = 0L,
    val lastNotifiedVersionCode: Int = 0,
    val skippedVersionCode: Int = 0,
) {
    fun normalized(): UpdatePreferences = copy(
        customDays = customDays.coerceIn(UpdateFrequency.MIN_CUSTOM_DAYS, UpdateFrequency.MAX_CUSTOM_DAYS),
        lastCheckedAt = lastCheckedAt.coerceAtLeast(0L),
        lastNotifiedVersionCode = lastNotifiedVersionCode.coerceAtLeast(0),
        skippedVersionCode = skippedVersionCode.coerceAtLeast(0),
    )
}

/** Everything persisted locally by the app. Nothing here leaves the device. */
data class AppSettings(
    val controllerName: String = DEFAULT_CONTROLLER_NAME,
    val theme: ThemeMode = ThemeMode.System,
    val accentColor: AccentColor = AccentColor.Neel,
    val language: AppLanguage = AppLanguage.System,
    val dynamicColor: Boolean = true,
    val stream: StreamDefaults = StreamDefaults(),
    /** Opt-in: keep the phone and host text clipboards in sync during sessions. */
    val clipboardAutoSync: Boolean = false,
    val savedDevices: List<SavedDevice> = emptyList(),
    val sessionHistory: List<SessionRecord> = emptyList(),
    val updates: UpdatePreferences = UpdatePreferences(),
    /** Persistent 9-digit device ID used when this phone hosts a session. */
    val hostDeviceId: String = "",
    /** Display name shown to controllers when hosting. */
    val hostName: String = "",
    /** Optional self-hosted relay base URL for hosting; blank keeps hosting LAN/direct only. */
    val hostRelayUrl: String = "",
    /** Optional HTTP proxy URL used for relay connections (hosting and connecting); blank is direct. */
    val proxyUrl: String = "",
    /** Direct TCP listen port while hosting. */
    val hostPort: Int = HostRules.DEFAULT_PORT,
    /** Base64 SRP salt for optional unattended host password auth; empty means disabled. */
    val hostUnattendedSalt: String = "",
    /** Base64 SRP verifier (v = g^x mod N) for optional unattended host access; never the password. */
    val hostUnattendedVerifier: String = "",
    /** Opt-in: share this device's media/game playback audio to controllers while hosting. */
    val hostShareAudio: Boolean = false,
    /** Opt-in: share this phone's microphone with controllers (off by default). */
    val hostShareMicrophone: Boolean = false,
    val hostAcceptControllerMicrophone: Boolean = false,
    /** Opt-out: allow relay sessions to upgrade to direct UDP hole punching when available. */
    val hostEnableP2P: Boolean = true,
    /** Longest-side capture cap while hosting (1280/1920/2560). */
    val hostCaptureMaxDimension: Int = HostRules.DEFAULT_CAPTURE_MAX_DIMENSION,
    /** Ask before saving regular files sent by controllers (clipboard batches stay automatic). */
    val hostAutoAcceptFiles: Boolean = false,
    /** Maximum number of recent recordings listed in Settings; older files stay in the folder. */
    val recordingListLimit: Int = DEFAULT_RECORDING_LIST_LIMIT,
    /** Default age in days for the Settings "delete older logs" action. */
    val logDeleteDays: Int = DEFAULT_LOG_DELETE_DAYS,
    /** Default file count for the Settings "keep latest logs" action. */
    val logKeepFiles: Int = DEFAULT_LOG_KEEP_FILES,
) {
    companion object {
        const val DEFAULT_CONTROLLER_NAME = "Android"
        const val MAX_CONTROLLER_NAME_LENGTH = 64
        const val MAX_HISTORY_ENTRIES = 100
        const val MAX_SAVED_DEVICES = 50
        const val DEFAULT_RECORDING_LIST_LIMIT = 10
        const val MIN_RECORDING_LIST_LIMIT = 1
        const val MAX_RECORDING_LIST_LIMIT = 500
        const val DEFAULT_LOG_DELETE_DAYS = 7
        const val DEFAULT_LOG_KEEP_FILES = 5
        const val MAX_LOG_KEEP_FILES = 5

        fun normalizeRecordingListLimit(value: Int): Int =
            value.coerceIn(MIN_RECORDING_LIST_LIMIT, MAX_RECORDING_LIST_LIMIT)

        fun normalizeLogDeleteDays(value: Int): Int = value.coerceIn(1, 365)

        fun normalizeLogKeepFiles(value: Int): Int = value.coerceIn(1, MAX_LOG_KEEP_FILES)
    }
}

internal val DrishtiJson: Json = Json {
    ignoreUnknownKeys = true
    coerceInputValues = true
    encodeDefaults = false
}
