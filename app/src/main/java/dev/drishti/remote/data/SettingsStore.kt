package dev.drishti.remote.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.doublePreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dev.drishti.core.transport.ProxyRules
import dev.drishti.remote.host.HostUnattended
import dev.drishti.remote.host.HostVerifierCipher
import java.io.IOException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString

private val Context.drishtiSettingsDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "drishti_settings",
)

/**
 * Local settings, saved devices, session history and update preferences backed by Preferences
 * DataStore. All reads go through [settings]; writes are serialized by DataStore's `edit`.
 */
class SettingsStore(private val dataStore: DataStore<Preferences>) {
    val settings: Flow<AppSettings> = dataStore.data
        .catch { error ->
            if (error is IOException) emit(emptyPreferences()) else throw error
        }
        .map { preferences -> preferences.toAppSettings() }

    suspend fun update(transform: (AppSettings) -> AppSettings) {
        dataStore.edit { preferences ->
            preferences.writeSettings(transform(preferences.toAppSettings()))
        }
    }

    suspend fun setControllerName(name: String) {
        update { it.copy(controllerName = normalizeControllerName(name)) }
    }

    suspend fun setTheme(mode: ThemeMode) {
        update { it.copy(theme = mode) }
    }

    suspend fun setAccentColor(color: AccentColor) {
        update { it.copy(accentColor = color) }
    }

    suspend fun setLanguage(language: AppLanguage) {
        update { it.copy(language = language) }
    }

    suspend fun setDynamicColor(enabled: Boolean) {
        update { it.copy(dynamicColor = enabled) }
    }

    suspend fun setStreamDefaults(stream: StreamDefaults) {
        update { it.copy(stream = stream.normalized()) }
    }

    suspend fun setClipboardAutoSync(enabled: Boolean) {
        update { it.copy(clipboardAutoSync = enabled) }
    }

    suspend fun saveDevice(device: SavedDevice) {
        val normalized = device.normalized()
        update { current ->
            val others = current.savedDevices.filterNot { it.id == normalized.id }
            current.copy(savedDevices = (others + normalized).take(AppSettings.MAX_SAVED_DEVICES))
        }
    }

    /** Replaces an existing saved device in place (address-book edit dialog). */
    suspend fun updateDevice(device: SavedDevice) {
        val normalized = device.normalized()
        update { current ->
            current.copy(
                savedDevices = current.savedDevices.map { existing ->
                    if (existing.id == normalized.id) normalized else existing
                },
            )
        }
    }

    suspend fun removeDevice(id: String) {
        update { current ->
            current.copy(savedDevices = current.savedDevices.filterNot { it.id == id })
        }
    }

    suspend fun setDeviceFavorite(id: String, favorite: Boolean) {
        update { current ->
            current.copy(
                savedDevices = current.savedDevices.map { device ->
                    if (device.id == id) device.copy(favorite = favorite) else device
                },
            )
        }
    }

    suspend fun addSessionRecord(record: SessionRecord) {
        update { current ->
            current.copy(
                sessionHistory = (listOf(record) + current.sessionHistory)
                    .take(AppSettings.MAX_HISTORY_ENTRIES),
            )
        }
    }

    suspend fun clearSessionHistory() {
        update { it.copy(sessionHistory = emptyList()) }
    }

    suspend fun updateUpdatePreferences(transform: (UpdatePreferences) -> UpdatePreferences) {
        update { current -> current.copy(updates = transform(current.updates).normalized()) }
    }

    suspend fun saveHostSettings(name: String, port: Int, relayUrl: String) {
        update { current ->
            current.copy(
                hostName = HostRules.normalizeHostName(name, DEFAULT_FALLBACK_HOST_NAME)
                    .takeUnless { it == DEFAULT_FALLBACK_HOST_NAME } ?: "",
                hostPort = HostRules.normalizePort(port),
                hostRelayUrl = (HostRules.normalizeRelayUrl(relayUrl) ?: "").trim(),
            )
        }
    }

    suspend fun clearHostUnattendedVerifier() {
        update { current ->
            current.copy(hostUnattendedSalt = "", hostUnattendedVerifier = "")
        }
    }

    suspend fun saveHostUnattendedVerifier(saltBase64: String, verifierBase64: String) {
        update { current ->
            current.copy(
                hostUnattendedSalt = HostUnattended.sanitizeStored(saltBase64),
                hostUnattendedVerifier = HostUnattended.sanitizeStored(verifierBase64),
            )
        }
    }

    suspend fun setHostShareAudio(enabled: Boolean) {
        update { current -> current.copy(hostShareAudio = enabled) }
    }

    suspend fun setHostShareMicrophone(enabled: Boolean) {
        update { current -> current.copy(hostShareMicrophone = enabled) }
    }

    suspend fun setHostAcceptControllerMicrophone(enabled: Boolean) {
        update { current -> current.copy(hostAcceptControllerMicrophone = enabled) }
    }

    suspend fun setHostEnableP2P(enabled: Boolean) {
        update { current -> current.copy(hostEnableP2P = enabled) }
    }

    suspend fun setHostCaptureMaxDimension(value: Int) {
        update { current ->
            current.copy(hostCaptureMaxDimension = HostRules.normalizeCaptureMaxDimension(value))
        }
    }

    suspend fun setHostAutoAcceptFiles(enabled: Boolean) {
        update { current -> current.copy(hostAutoAcceptFiles = enabled) }
    }

    suspend fun setProxyUrl(rawUrl: String) {
        update { current -> current.copy(proxyUrl = ProxyRules.normalizeProxyUrl(rawUrl).orEmpty()) }
    }

    suspend fun setRecordingListLimit(limit: Int) {
        update { current ->
            current.copy(recordingListLimit = AppSettings.normalizeRecordingListLimit(limit))
        }
    }

    suspend fun setLogRetention(days: Int, keepFiles: Int) {
        update { current ->
            current.copy(
                logDeleteDays = AppSettings.normalizeLogDeleteDays(days),
                logKeepFiles = AppSettings.normalizeLogKeepFiles(keepFiles),
            )
        }
    }

    suspend fun ensureHostDeviceId(): String {
        val existing = settings.first().hostDeviceId
        if (HostRules.isValidDeviceId(existing)) {
            return existing
        }
        val generated = HostRules.generateDeviceId()
        update { current ->
            if (HostRules.isValidDeviceId(current.hostDeviceId)) {
                current
            } else {
                current.copy(hostDeviceId = generated)
            }
        }
        return settings.first().hostDeviceId.ifEmpty { generated }
    }

    companion object {
        private const val DEFAULT_FALLBACK_HOST_NAME = "Android device"

        fun from(context: Context): SettingsStore =
            SettingsStore(context.applicationContext.drishtiSettingsDataStore)
    }
}

private object Keys {
    val CONTROLLER_NAME = stringPreferencesKey("controller_name")
    val THEME_MODE = stringPreferencesKey("theme_mode")
    val ACCENT_COLOR = stringPreferencesKey("accent_color")
    val LANGUAGE = stringPreferencesKey("language")
    val DYNAMIC_COLOR = booleanPreferencesKey("dynamic_color")

    val STREAM_QUALITY = intPreferencesKey("stream_quality")
    val STREAM_MAX_FPS = intPreferencesKey("stream_max_fps")
    val STREAM_SCALE = doublePreferencesKey("stream_scale")
    val CLIPBOARD_AUTO_SYNC = booleanPreferencesKey("clipboard_auto_sync")

    val SAVED_DEVICES = stringPreferencesKey("saved_devices_json")
    val SESSION_HISTORY = stringPreferencesKey("session_history_json")

    val UPDATE_AUTO_CHECK = booleanPreferencesKey("update.autoUpdateEnabled")
    val UPDATE_FREQUENCY = stringPreferencesKey("update.frequency")
    val UPDATE_CUSTOM_DAYS = intPreferencesKey("update.customDays")
    val UPDATE_AUTO_DOWNLOAD = booleanPreferencesKey("update.autoDownload")
    val UPDATE_INCLUDE_PRERELEASES = booleanPreferencesKey("update.includePrereleases")
    val UPDATE_ALLOW_METERED = booleanPreferencesKey("update.allowMeteredDownloads")
    val UPDATE_LAST_CHECKED_AT = longPreferencesKey("update.lastCheckedAt")
    val UPDATE_LAST_NOTIFIED_CODE = intPreferencesKey("update.lastNotifiedVersionCode")
    val UPDATE_SKIPPED_CODE = intPreferencesKey("update.skippedVersionCode")

    val HOST_DEVICE_ID = stringPreferencesKey("host.deviceId")
    val HOST_NAME = stringPreferencesKey("host.name")
    val HOST_RELAY_URL = stringPreferencesKey("host.relayUrl")
    val PROXY_URL = stringPreferencesKey("proxy_url")
    val HOST_PORT = intPreferencesKey("host.port")
    val HOST_UNATTENDED_SALT = stringPreferencesKey("host.unattendedSalt")
    val HOST_UNATTENDED_VERIFIER = stringPreferencesKey("host.unattendedVerifier")
    val HOST_SHARE_AUDIO = booleanPreferencesKey("host.shareAudio")
    val HOST_SHARE_MICROPHONE = booleanPreferencesKey("host.shareMicrophone")
    val HOST_ACCEPT_CONTROLLER_MICROPHONE = booleanPreferencesKey("host.acceptControllerMicrophone")
    val HOST_ENABLE_P2P = booleanPreferencesKey("host.enableP2P")
    val HOST_CAPTURE_MAX_DIMENSION = intPreferencesKey("host.captureMaxDimension")
    val HOST_AUTO_ACCEPT_FILES = booleanPreferencesKey("host.autoAcceptFiles")
    val RECORDING_LIST_LIMIT = intPreferencesKey("recordings.listLimit")
    val LOG_DELETE_DAYS = intPreferencesKey("logs.deleteDays")
    val LOG_KEEP_FILES = intPreferencesKey("logs.keepFiles")
}

private fun Preferences.toAppSettings(): AppSettings {
    val stream = StreamDefaults(
        quality = this[Keys.STREAM_QUALITY] ?: StreamDefaults.DEFAULT_QUALITY,
        maxFps = this[Keys.STREAM_MAX_FPS] ?: StreamDefaults.DEFAULT_MAX_FPS,
        scale = this[Keys.STREAM_SCALE] ?: StreamDefaults.DEFAULT_SCALE,
    ).normalized()
    val updates = UpdatePreferences(
        autoUpdateEnabled = this[Keys.UPDATE_AUTO_CHECK] ?: false,
        frequency = UpdateFrequency.fromName(this[Keys.UPDATE_FREQUENCY]),
        customDays = this[Keys.UPDATE_CUSTOM_DAYS] ?: UpdateFrequency.DEFAULT_CUSTOM_DAYS,
        autoDownload = this[Keys.UPDATE_AUTO_DOWNLOAD] ?: false,
        includePrereleases = this[Keys.UPDATE_INCLUDE_PRERELEASES] ?: false,
        allowMeteredDownloads = this[Keys.UPDATE_ALLOW_METERED] ?: false,
        lastCheckedAt = this[Keys.UPDATE_LAST_CHECKED_AT] ?: 0L,
        lastNotifiedVersionCode = this[Keys.UPDATE_LAST_NOTIFIED_CODE] ?: 0,
        skippedVersionCode = this[Keys.UPDATE_SKIPPED_CODE] ?: 0,
    ).normalized()
    return AppSettings(
        controllerName = normalizeControllerName(this[Keys.CONTROLLER_NAME]),
        theme = ThemeMode.fromName(this[Keys.THEME_MODE]),
        accentColor = AccentColor.fromName(this[Keys.ACCENT_COLOR]),
        language = AppLanguage.fromName(this[Keys.LANGUAGE]),
        dynamicColor = this[Keys.DYNAMIC_COLOR] ?: true,
        stream = stream,
        clipboardAutoSync = this[Keys.CLIPBOARD_AUTO_SYNC] ?: false,
        savedDevices = normalizeSavedDevices(decodeList(this[Keys.SAVED_DEVICES])),
        sessionHistory = decodeList<SessionRecord>(this[Keys.SESSION_HISTORY])
            .take(AppSettings.MAX_HISTORY_ENTRIES),
        updates = updates,
        hostDeviceId = HostRules.normalizeDeviceId(this[Keys.HOST_DEVICE_ID])
            .takeIf { HostRules.isValidDeviceId(it) } ?: "",
        hostName = HostRules.normalizeHostName(this[Keys.HOST_NAME], "")
            .takeUnless { it == "Android device" && this[Keys.HOST_NAME].isNullOrBlank() } ?: "",
        hostRelayUrl = this[Keys.HOST_RELAY_URL]?.trim()?.take(HostRules.MAX_RELAY_URL_LENGTH) ?: "",
        proxyUrl = ProxyRules.normalizeProxyUrl(this[Keys.PROXY_URL]).orEmpty(),
        hostPort = HostRules.normalizePort(this[Keys.HOST_PORT]),
        hostUnattendedSalt = HostUnattended.sanitizeStored(this[Keys.HOST_UNATTENDED_SALT]),
        hostUnattendedVerifier = HostUnattended.sanitizeStored(
            HostVerifierCipher.decrypt(this[Keys.HOST_UNATTENDED_VERIFIER].orEmpty()),
        ),
        hostShareAudio = this[Keys.HOST_SHARE_AUDIO] ?: false,
        hostShareMicrophone = this[Keys.HOST_SHARE_MICROPHONE] ?: false,
        hostAcceptControllerMicrophone = this[Keys.HOST_ACCEPT_CONTROLLER_MICROPHONE] ?: false,
        hostEnableP2P = this[Keys.HOST_ENABLE_P2P] ?: true,
        hostCaptureMaxDimension = HostRules.normalizeCaptureMaxDimension(
            this[Keys.HOST_CAPTURE_MAX_DIMENSION],
        ),
        hostAutoAcceptFiles = this[Keys.HOST_AUTO_ACCEPT_FILES] ?: false,
        recordingListLimit = AppSettings.normalizeRecordingListLimit(
            this[Keys.RECORDING_LIST_LIMIT] ?: AppSettings.DEFAULT_RECORDING_LIST_LIMIT,
        ),
        logDeleteDays = AppSettings.normalizeLogDeleteDays(
            this[Keys.LOG_DELETE_DAYS] ?: AppSettings.DEFAULT_LOG_DELETE_DAYS,
        ),
        logKeepFiles = AppSettings.normalizeLogKeepFiles(
            this[Keys.LOG_KEEP_FILES] ?: AppSettings.DEFAULT_LOG_KEEP_FILES,
        ),
    )
}

private fun MutablePreferences.writeSettings(settings: AppSettings) {
    this[Keys.CONTROLLER_NAME] = normalizeControllerName(settings.controllerName)
    this[Keys.THEME_MODE] = settings.theme.name
    this[Keys.ACCENT_COLOR] = settings.accentColor.name
    this[Keys.LANGUAGE] = settings.language.name
    this[Keys.DYNAMIC_COLOR] = settings.dynamicColor

    val stream = settings.stream.normalized()
    this[Keys.STREAM_QUALITY] = stream.quality
    this[Keys.STREAM_MAX_FPS] = stream.maxFps
    this[Keys.STREAM_SCALE] = stream.scale
    this[Keys.CLIPBOARD_AUTO_SYNC] = settings.clipboardAutoSync

    this[Keys.SAVED_DEVICES] = DrishtiJson.encodeToString(
        normalizeSavedDevices(settings.savedDevices),
    )
    this[Keys.SESSION_HISTORY] = DrishtiJson.encodeToString(
        settings.sessionHistory.take(AppSettings.MAX_HISTORY_ENTRIES),
    )

    val updates = settings.updates.normalized()
    this[Keys.UPDATE_AUTO_CHECK] = updates.autoUpdateEnabled
    this[Keys.UPDATE_FREQUENCY] = updates.frequency.name
    this[Keys.UPDATE_CUSTOM_DAYS] = updates.customDays
    this[Keys.UPDATE_AUTO_DOWNLOAD] = updates.autoDownload
    this[Keys.UPDATE_INCLUDE_PRERELEASES] = updates.includePrereleases
    this[Keys.UPDATE_ALLOW_METERED] = updates.allowMeteredDownloads
    this[Keys.UPDATE_LAST_CHECKED_AT] = updates.lastCheckedAt
    this[Keys.UPDATE_LAST_NOTIFIED_CODE] = updates.lastNotifiedVersionCode
    this[Keys.UPDATE_SKIPPED_CODE] = updates.skippedVersionCode

    this[Keys.HOST_DEVICE_ID] = HostRules.normalizeDeviceId(settings.hostDeviceId)
        .takeIf { HostRules.isValidDeviceId(it) } ?: ""
    this[Keys.HOST_NAME] = HostRules.normalizeHostName(settings.hostName, "").takeUnless {
        it == "Android device" && settings.hostName.isBlank()
    } ?: ""
    this[Keys.HOST_RELAY_URL] = settings.hostRelayUrl.trim().take(HostRules.MAX_RELAY_URL_LENGTH)
    this[Keys.PROXY_URL] = ProxyRules.normalizeProxyUrl(settings.proxyUrl).orEmpty()
    this[Keys.HOST_PORT] = HostRules.normalizePort(settings.hostPort)
    this[Keys.HOST_UNATTENDED_SALT] = HostUnattended.sanitizeStored(settings.hostUnattendedSalt)
    this[Keys.HOST_UNATTENDED_VERIFIER] = HostVerifierCipher.encrypt(
        HostUnattended.sanitizeStored(settings.hostUnattendedVerifier),
    )
    this[Keys.HOST_SHARE_AUDIO] = settings.hostShareAudio
    this[Keys.HOST_SHARE_MICROPHONE] = settings.hostShareMicrophone
    this[Keys.HOST_ACCEPT_CONTROLLER_MICROPHONE] = settings.hostAcceptControllerMicrophone
    this[Keys.HOST_ENABLE_P2P] = settings.hostEnableP2P
    this[Keys.HOST_CAPTURE_MAX_DIMENSION] = HostRules.normalizeCaptureMaxDimension(
        settings.hostCaptureMaxDimension,
    )
    this[Keys.HOST_AUTO_ACCEPT_FILES] = settings.hostAutoAcceptFiles
    this[Keys.RECORDING_LIST_LIMIT] = AppSettings.normalizeRecordingListLimit(settings.recordingListLimit)
    this[Keys.LOG_DELETE_DAYS] = AppSettings.normalizeLogDeleteDays(settings.logDeleteDays)
    this[Keys.LOG_KEEP_FILES] = AppSettings.normalizeLogKeepFiles(settings.logKeepFiles)
}

internal fun normalizeControllerName(raw: String?): String {
    val trimmed = raw?.trim().orEmpty()
    if (trimmed.isEmpty()) {
        return AppSettings.DEFAULT_CONTROLLER_NAME
    }
    return trimmed.take(AppSettings.MAX_CONTROLLER_NAME_LENGTH)
}

private inline fun <reified T> decodeList(text: String?): List<T> {
    if (text.isNullOrBlank()) {
        return emptyList()
    }
    return try {
        DrishtiJson.decodeFromString<List<T>>(text)
    } catch (_: Exception) {
        emptyList()
    }
}
