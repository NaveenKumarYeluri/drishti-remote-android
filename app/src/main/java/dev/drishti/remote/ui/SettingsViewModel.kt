package dev.drishti.remote.ui

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import dev.drishti.core.recording.InvalidRecordingException
import dev.drishti.core.recording.SessionRecordingConstants
import dev.drishti.core.recording.SessionRecordingFile
import dev.drishti.remote.data.AppSettings
import dev.drishti.remote.data.SavedDevice
import dev.drishti.remote.data.SettingsStore
import dev.drishti.remote.data.AccentColor
import dev.drishti.remote.data.AppLanguage
import dev.drishti.remote.data.ThemeMode
import dev.drishti.remote.data.UpdateFrequency
import dev.drishti.remote.host.HostUnattended
import dev.drishti.remote.logging.AppLog
import dev.drishti.remote.recording.AndroidRecordingMp4ExportRunner
import dev.drishti.remote.recording.RecordingMp4ExportCancelledException
import dev.drishti.remote.recording.RecordingMp4ExportOptions
import dev.drishti.remote.recording.RecordingMp4ExportRunner
import dev.drishti.remote.recording.RecordingsList
import dev.drishti.remote.recording.RecordingsUiState
import dev.drishti.remote.update.StagedUpdate
import dev.drishti.remote.update.UnavailableUpdateGateway
import dev.drishti.remote.update.UpdateCheckResult
import dev.drishti.remote.update.UpdateDownloadResult
import dev.drishti.remote.update.UpdateGateway
import dev.drishti.remote.update.UpdateInstallResult
import dev.drishti.remote.update.UpdateRelease
import java.io.File
import java.io.IOException
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** UI state for the Settings "Updates" card. */
data class UpdateUiState(
    val currentVersionName: String = "",
    val currentVersionCode: Int = 0,
    val isChecking: Boolean = false,
    val isDownloading: Boolean = false,
    val downloadPercent: Int = 0,
    val availableRelease: UpdateRelease? = null,
    val stagedUpdate: StagedUpdate? = null,
    val statusMessage: String? = null,
    val statusIsError: Boolean = false,
    val installPermissionRequired: Boolean = false,
)

/** UI state for the Settings "Diagnostics & logs" card. */
data class LogUiState(
    val message: String? = null,
    val isError: Boolean = false,
    val fileCount: Int = 0,
    val totalBytes: Long = 0L,
)

/** Exposes persisted [AppSettings] to the UI and drives the in-app updater. */
class SettingsViewModel(
    private val store: SettingsStore,
    private val updateGateway: UpdateGateway = UnavailableUpdateGateway,
    private val recordingsDirectory: File = SessionRecordingConstants.defaultDirectory(),
    private val recordingsDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val mp4Exporter: RecordingMp4ExportRunner = AndroidRecordingMp4ExportRunner,
) : ViewModel() {
    val settings: StateFlow<AppSettings> = store.settings.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000L),
        initialValue = AppSettings(),
    )

    private val initialStaged = updateGateway.loadStagedUpdate()
    private val _updateState = MutableStateFlow(
        UpdateUiState(
            currentVersionName = updateGateway.currentVersionName,
            currentVersionCode = updateGateway.currentVersionCode,
            stagedUpdate = initialStaged,
            statusMessage = initialStaged?.let {
                "Version ${it.versionName} is downloaded and verified. Tap Install to update."
            },
        ),
    )
    val updateState: StateFlow<UpdateUiState> = _updateState.asStateFlow()

    private val _logState = MutableStateFlow(LogUiState())
    val logState: StateFlow<LogUiState> = _logState.asStateFlow()

    private val _recordingsState = MutableStateFlow(
        RecordingsUiState(directoryPath = recordingsDirectory.path),
    )
    val recordingsState: StateFlow<RecordingsUiState> = _recordingsState.asStateFlow()

    private var checkJob: Job? = null
    private var downloadJob: Job? = null
    private var exportJob: Job? = null
    @Volatile
    private var exportCancelled = false

    fun refreshRecordings() {
        viewModelScope.launch { reloadRecordings() }
    }

    /** Changes how many recent recordings are listed and refreshes the list. */
    fun setRecordingListLimit(limit: Int) {
        val normalized = AppSettings.normalizeRecordingListLimit(limit)
        viewModelScope.launch {
            store.setRecordingListLimit(normalized)
            reloadRecordings()
        }
    }

    fun refreshLogs(context: android.content.Context) {
        viewModelScope.launch { reloadLogs(context) }
    }

    fun deleteLogsOlderThan(context: android.content.Context, days: Int) {
        val normalizedDays = AppSettings.normalizeLogDeleteDays(days)
        viewModelScope.launch {
            val keep = store.settings.first().logKeepFiles
            store.setLogRetention(normalizedDays, keep)
            val error = withContext(Dispatchers.IO) {
                runCatching { AppLog.deleteOlderThan(context, normalizedDays) }
            }
            val result = error.getOrNull()
            if (result == null) {
                AppLog.warn("Logs", "Could not delete older logs.")
            }
            reloadLogs(
                context = context,
                message = if (result == null) {
                    "Could not delete older logs."
                } else if (result == 0) {
                    "No logs older than $normalizedDays day${if (normalizedDays == 1) "" else "s"} were found."
                } else {
                    "Deleted or trimmed logs older than $normalizedDays day${if (normalizedDays == 1) "" else "s"} ($result file${if (result == 1) "" else "s"})."
                },
                isError = result == null,
            )
        }
    }

    fun keepLatestLogFiles(context: android.content.Context, keepFiles: Int) {
        val normalizedKeep = AppSettings.normalizeLogKeepFiles(keepFiles)
        viewModelScope.launch {
            val days = store.settings.first().logDeleteDays
            store.setLogRetention(days, normalizedKeep)
            val result = withContext(Dispatchers.IO) {
                runCatching { AppLog.keepLatestFiles(context, normalizedKeep) }
            }
            val removed = result.getOrNull()
            if (removed == null) {
                AppLog.warn("Logs", "Could not delete older log files.")
            }
            reloadLogs(
                context = context,
                message = when {
                    removed == null -> "Could not delete older log files."
                    removed == 0 -> "There are already at most $normalizedKeep log file${if (normalizedKeep == 1) "" else "s"}."
                    else -> "Removed $removed older log file${if (removed == 1) "" else "s"}; kept the latest $normalizedKeep."
                },
                isError = removed == null,
            )
        }
    }

    fun deleteAllLogs(context: android.content.Context) {
        viewModelScope.launch {
            val removed = withContext(Dispatchers.IO) {
                runCatching { AppLog.deleteAll(context) }
            }.getOrNull()
            if (removed == null) {
                AppLog.warn("Logs", "Could not delete logs.")
            }
            reloadLogs(
                context = context,
                message = when {
                    removed == null -> "Could not delete logs."
                    removed == 0 -> "No log files to delete."
                    else -> "Deleted $removed log file${if (removed == 1) "" else "s"}."
                },
                isError = removed == null,
            )
        }
    }

    private suspend fun reloadLogs(
        context: android.content.Context,
        message: String? = _logState.value.message,
        isError: Boolean = _logState.value.isError,
    ) {
        val details = withContext(Dispatchers.IO) {
            runCatching { AppLog.logFileDetails(context) }
        }.getOrNull()
        if (details == null) {
            _logState.value = LogUiState(
                message = message ?: "Could not read the logs folder.",
                isError = true,
                fileCount = 0,
                totalBytes = 0L,
            )
            return
        }
        _logState.value = LogUiState(
            message = message,
            isError = isError,
            fileCount = details.size,
            totalBytes = details.sumOf { it.sizeBytes },
        )
    }

    /** Deletes one recording inside the recordings folder and refreshes the Settings list. */
    fun deleteRecording(filePath: String) {
        viewModelScope.launch { deleteRecordingInternal(filePath) }
    }

    private suspend fun deleteRecordingInternal(filePath: String) {
        val root = try {
            recordingsDirectory.canonicalFile
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            null
        }
        val target = try {
            File(filePath).canonicalFile
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            null
        }
        val insideRoot = root != null && target != null &&
            target.path.startsWith(root.path + File.separator)
        if (!insideRoot || target == null || !target.isFile) {
            AppLog.warn("Recording", "Rejected deleting a recording outside the recordings folder.")
            setRecordingsError("Could not delete the recording.")
            return
        }
        val deleted = try {
            withContext(recordingsDispatcher) { target.delete() }
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            false
        }
        if (!deleted) {
            AppLog.warn("Recording", "Could not delete the recording.")
            setRecordingsError("Could not delete the recording.")
            return
        }
        AppLog.info("Recording", "Deleted a local session recording.")
        reloadRecordings()
        if (!_recordingsState.value.isStatusError) {
            _recordingsState.update { it.copy(statusMessage = "Recording deleted.", isStatusError = false) }
        }
    }

    fun reportPlaybackError(message: String) {
        setRecordingsError(message)
    }

    fun reportFolderError(message: String) {
        setRecordingsError(message)
    }

    /** Exports one recording inside the recordings folder to a local MP4 file (used by tests/tools). */
    fun exportRecordingMp4(
        recordingPath: String,
        outputFile: File,
        options: RecordingMp4ExportOptions = RecordingMp4ExportOptions(),
    ) {
        startMp4Export(recordingPath, outputFile, options, copyTo = null, ownedOutput = false)
    }

    /** Exports one recording to a user-selected SAF document (temp cache file copied then removed). */
    fun exportRecordingMp4ToUri(
        context: Context,
        recordingPath: String,
        uri: Uri,
        options: RecordingMp4ExportOptions = RecordingMp4ExportOptions(),
    ) {
        val appContext = context.applicationContext
        val tempFile = File(appContext.cacheDir, "drishti-mp4-${System.nanoTime()}.mp4")
        startMp4Export(
            recordingPath = recordingPath,
            outputFile = tempFile,
            options = options,
            copyTo = { exported ->
                val output = appContext.contentResolver.openOutputStream(uri, "w")
                    ?: throw IOException("Could not open the selected file.")
                output.use { stream ->
                    exported.inputStream().use { input -> input.copyTo(stream) }
                }
            },
            ownedOutput = true,
        )
    }

    fun cancelRecordingExport() {
        if (_recordingsState.value.isExporting) {
            exportCancelled = true
            _recordingsState.update { it.copy(statusMessage = "Canceling export\u2026") }
        }
    }

    private fun startMp4Export(
        recordingPath: String,
        outputFile: File,
        options: RecordingMp4ExportOptions,
        copyTo: ((File) -> Unit)?,
        ownedOutput: Boolean,
    ) {
        if (exportJob?.isActive == true) {
            setRecordingsError("An export is already in progress.")
            return
        }
        exportCancelled = false
        exportJob = viewModelScope.launch {
            val allowed = withContext(recordingsDispatcher) {
                resolveRecordingInsideFolder(recordingPath) != null
            }
            if (!allowed) {
                AppLog.warn("Recording", "Rejected exporting a recording outside the recordings folder.")
                setRecordingsError("Could not export the recording.")
                return@launch
            }
            _recordingsState.update {
                it.copy(
                    exportingPath = recordingPath,
                    exportProgressPercent = 0,
                    statusMessage = "Exporting MP4\u2026",
                    isStatusError = false,
                )
            }
            try {
                withContext(recordingsDispatcher) {
                    mp4Exporter.export(
                        recordingPath = recordingPath,
                        outputFile = outputFile,
                        options = options,
                        onProgress = { percent ->
                            _recordingsState.update {
                                it.copy(exportProgressPercent = percent.coerceIn(0, 100))
                            }
                        },
                        isCancelled = { exportCancelled },
                    )
                    copyTo?.invoke(outputFile)
                }
                AppLog.info("Recording", "Exported a local session recording to MP4.")
                _recordingsState.update {
                    it.copy(
                        exportingPath = "",
                        exportProgressPercent = 0,
                        statusMessage = "Exported MP4.",
                        isStatusError = false,
                    )
                }
            } catch (error: CancellationException) {
                throw error
            } catch (_: RecordingMp4ExportCancelledException) {
                _recordingsState.update {
                    it.copy(
                        exportingPath = "",
                        exportProgressPercent = 0,
                        statusMessage = "Export canceled.",
                        isStatusError = false,
                    )
                }
            } catch (error: Exception) {
                AppLog.warn("Recording", "Could not export MP4 (${error.javaClass.simpleName}).")
                _recordingsState.update {
                    it.copy(
                        exportingPath = "",
                        exportProgressPercent = 0,
                        statusMessage = "Could not export MP4.",
                        isStatusError = true,
                    )
                }
            } finally {
                if (ownedOutput) {
                    runCatching { if (outputFile.exists()) outputFile.delete() }
                }
            }
        }
    }

    private fun resolveRecordingInsideFolder(filePath: String): File? {
        val root = try {
            recordingsDirectory.canonicalFile
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            null
        }
        val target = try {
            File(filePath).canonicalFile
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            null
        }
        val insideRoot = root != null && target != null &&
            target.path.startsWith(root.path + File.separator)
        return if (insideRoot && target != null && target.isFile) target else null
    }

    /** Opens and validates a recording for playback, reporting friendly errors like Windows. */
    fun openRecording(filePath: String): SessionRecordingFile? {
        return try {
            SessionRecordingFile.open(filePath)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            AppLog.warn("Recording", "Could not open recording.")
            val message = if (error is InvalidRecordingException) {
                error.message?.takeIf { it.isNotBlank() } ?: "Could not open the recording file."
            } else {
                "Could not open the recording file."
            }
            reportPlaybackError(message)
            null
        }
    }

    suspend fun ensureRecordingsDirectory(): File? {
        val directory = recordingsDirectory
        val ready = try {
            withContext(recordingsDispatcher) {
                directory.isDirectory || directory.mkdirs() || directory.isDirectory
            }
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            false
        }
        if (!ready) {
            AppLog.warn("Recording", "Could not open the recordings folder.")
            reportFolderError("Could not open the recordings folder.")
            return null
        }
        return directory
    }

    suspend fun reloadRecordings() {
        try {
            val limit = AppSettings.normalizeRecordingListLimit(store.settings.first().recordingListLimit)
            val page = withContext(recordingsDispatcher) {
                RecordingsList.load(recordingsDirectory, limit)
            }
            val current = _recordingsState.value
            _recordingsState.value = RecordingsUiState(
                directoryPath = recordingsDirectory.path,
                items = page.items,
                totalCount = page.totalCount,
                limit = limit,
                statusMessage = "",
                isStatusError = false,
                exportingPath = current.exportingPath,
                exportProgressPercent = current.exportProgressPercent,
            )
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            val current = _recordingsState.value
            AppLog.warn("Recording", "Could not read the recordings folder.")
            _recordingsState.value = RecordingsUiState(
                directoryPath = recordingsDirectory.path,
                items = emptyList(),
                totalCount = 0,
                limit = _recordingsState.value.limit,
                statusMessage = "Could not read the recordings folder.",
                isStatusError = true,
                exportingPath = current.exportingPath,
                exportProgressPercent = current.exportProgressPercent,
            )
        }
    }

    private fun setRecordingsError(message: String) {
        _recordingsState.update { it.copy(statusMessage = message, isStatusError = true) }
    }

    fun setTheme(mode: ThemeMode) {
        viewModelScope.launch { store.setTheme(mode) }
    }

    fun setAccentColor(color: AccentColor) {
        viewModelScope.launch { store.setAccentColor(color) }
    }

    fun setLanguage(language: AppLanguage) {
        viewModelScope.launch { store.setLanguage(language) }
    }

    fun setDynamicColor(enabled: Boolean) {
        viewModelScope.launch { store.setDynamicColor(enabled) }
    }

    fun setControllerName(name: String) {
        viewModelScope.launch { store.setControllerName(name) }
    }

    fun ensureHostDeviceId() {
        viewModelScope.launch { store.ensureHostDeviceId() }
    }

    fun saveHostSettings(name: String, port: Int, relayUrl: String) {
        viewModelScope.launch { store.saveHostSettings(name, port, relayUrl) }
    }

    fun setProxyUrl(value: String) {
        viewModelScope.launch { store.setProxyUrl(value) }
    }

    /**
     * Creates and persists only the salted SRP verifier for unattended host password auth.
     * Returns a validation error synchronously, or null when the verifier save was launched.
     */
    fun saveHostUnattendedPassword(password: String, confirm: String): String? {
        val error = HostUnattended.validate(password, confirm)
        if (error != null) {
            return error
        }
        val verifier = HostUnattended.createVerifier(password)
        val salt = HostUnattended.encodeSalt(verifier)
        val value = HostUnattended.encodeVerifier(verifier)
        viewModelScope.launch {
            store.saveHostUnattendedVerifier(salt, value)
            AppLog.info("Host", "Unattended host access enabled.")
        }
        return null
    }

    fun clearHostUnattendedPassword() {
        viewModelScope.launch {
            store.clearHostUnattendedVerifier()
            AppLog.info("Host", "Unattended host access disabled.")
        }
    }

    fun setHostShareAudio(enabled: Boolean) {
        viewModelScope.launch {
            store.setHostShareAudio(enabled)
            AppLog.info("Host", "Host system audio sharing " + if (enabled) "enabled." else "disabled.")
        }
    }

    fun setHostShareMicrophone(enabled: Boolean) {
        viewModelScope.launch {
            store.setHostShareMicrophone(enabled)
            AppLog.info("Host", "Host microphone sharing " + if (enabled) "enabled." else "disabled.")
        }
    }

    fun setHostAcceptControllerMicrophone(enabled: Boolean) {
        viewModelScope.launch {
            store.setHostAcceptControllerMicrophone(enabled)
            AppLog.info("Host", "Controller microphone playback " + if (enabled) "enabled." else "disabled.")
        }
    }

    fun setHostEnableP2P(enabled: Boolean) {
        viewModelScope.launch {
            store.setHostEnableP2P(enabled)
            AppLog.info("Host", "Host direct P2P " + if (enabled) "enabled." else "disabled.")
        }
    }

    fun setHostCaptureMaxDimension(value: Int) {
        viewModelScope.launch {
            store.setHostCaptureMaxDimension(value)
            AppLog.info("Host", "Host capture resolution updated.")
        }
    }

    fun setHostAutoAcceptFiles(enabled: Boolean) {
        viewModelScope.launch {
            store.setHostAutoAcceptFiles(enabled)
            AppLog.info("Host", "Host file auto-accept " + if (enabled) "enabled." else "disabled.")
        }
    }

    fun setLogRetentionValues(days: Int, keepFiles: Int) {
        viewModelScope.launch {
            store.setLogRetention(days, keepFiles)
        }
    }

    fun setDeviceFavorite(id: String, favorite: Boolean) {
        viewModelScope.launch { store.setDeviceFavorite(id, favorite) }
    }

    fun removeDevice(id: String) {
        viewModelScope.launch { store.removeDevice(id) }
    }

    fun updateDevice(device: SavedDevice) {
        viewModelScope.launch { store.updateDevice(device) }
    }

    fun clearSessionHistory() {
        viewModelScope.launch { store.clearSessionHistory() }
    }

    fun setClipboardAutoSync(enabled: Boolean) {
        viewModelScope.launch { store.setClipboardAutoSync(enabled) }
    }

    fun reportLogExported(fileName: String) {
        val safeName = fileName.trim().ifEmpty { "exported file" }
        _logState.value = LogUiState("Logs exported to $safeName.", isError = false)
    }

    fun reportLogExportError(message: String) {
        val detail = message.trim().ifEmpty { "unknown error" }
        _logState.value = LogUiState("Could not export logs: $detail", isError = true)
    }

    fun setAutoUpdateEnabled(enabled: Boolean) {
        viewModelScope.launch {
            store.updateUpdatePreferences { it.copy(autoUpdateEnabled = enabled) }
        }
    }

    fun setUpdateFrequency(frequency: UpdateFrequency) {
        viewModelScope.launch {
            store.updateUpdatePreferences { it.copy(frequency = frequency) }
        }
    }

    fun setUpdateCustomDays(days: Int) {
        viewModelScope.launch {
            store.updateUpdatePreferences { it.copy(customDays = days) }
        }
    }

    fun setUpdateAutoDownload(enabled: Boolean) {
        viewModelScope.launch {
            store.updateUpdatePreferences { it.copy(autoDownload = enabled) }
        }
    }

    fun setUpdateIncludePrereleases(enabled: Boolean) {
        viewModelScope.launch {
            store.updateUpdatePreferences { it.copy(includePrereleases = enabled) }
        }
    }

    fun setUpdateAllowMetered(enabled: Boolean) {
        viewModelScope.launch {
            store.updateUpdatePreferences { it.copy(allowMeteredDownloads = enabled) }
        }
    }

    fun checkForUpdatesNow() {
        if (checkJob?.isActive == true || downloadJob?.isActive == true) return
        checkJob = viewModelScope.launch {
            _updateState.update {
                it.copy(
                    isChecking = true,
                    statusMessage = "Checking for updates\u2026",
                    statusIsError = false,
                    installPermissionRequired = false,
                )
            }
            val preferences = store.settings.first().updates
            val result = try {
                updateGateway.checkForUpdates(
                    includePrereleases = preferences.includePrereleases,
                    skippedVersionCode = preferences.skippedVersionCode,
                )
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                AppLog.error("Update", "Update check failed", error)
                UpdateCheckResult.Failed("Could not check for updates right now.")
            }
            val now = System.currentTimeMillis()
            store.updateUpdatePreferences { it.copy(lastCheckedAt = now) }
            when (result) {
                is UpdateCheckResult.Available -> {
                    val release = result.release
                    AppLog.info("Update", "Update check finished: version ${release.versionName} is available.")
                    val staged = _updateState.value.stagedUpdate
                    val stagedMatches = staged?.versionCode == release.versionCode
                    _updateState.update {
                        it.copy(
                            isChecking = false,
                            availableRelease = release,
                            statusMessage = if (stagedMatches) {
                                "Version ${release.versionName} is downloaded and verified. Tap Install to update."
                            } else {
                                result.message
                            },
                            statusIsError = false,
                        )
                    }
                    if (preferences.autoDownload && !stagedMatches) {
                        startDownload(release)
                    }
                }

                is UpdateCheckResult.UpToDate -> {
                    AppLog.info("Update", "Update check finished: up to date.")
                    _updateState.update { state ->
                        val staged = state.stagedUpdate
                        state.copy(
                            isChecking = false,
                            availableRelease = null,
                            statusMessage = if (staged != null) {
                                "Version ${staged.versionName} is downloaded and verified. Tap Install to update."
                            } else {
                                result.message
                            },
                            statusIsError = false,
                        )
                    }
                }

                is UpdateCheckResult.Failed -> {
                    AppLog.warn("Update", "Update check failed: ${result.message.take(200)}")
                    _updateState.update {
                        it.copy(
                            isChecking = false,
                            statusMessage = result.message,
                            statusIsError = true,
                        )
                    }
                }
            }
        }
    }

    fun downloadUpdate() {
        val release = _updateState.value.availableRelease ?: return
        startDownload(release)
    }

    private fun startDownload(release: UpdateRelease) {
        if (downloadJob?.isActive == true) return
        downloadJob = viewModelScope.launch {
            AppLog.info("Update", "Downloading update ${release.versionName}.")
            _updateState.update {
                it.copy(
                    isDownloading = true,
                    downloadPercent = 0,
                    statusMessage = "Downloading version ${release.versionName}\u2026",
                    statusIsError = false,
                    installPermissionRequired = false,
                )
            }
            val result = try {
                updateGateway.downloadAndVerify(release) { percent ->
                    _updateState.update { state ->
                        if (state.isDownloading) {
                            state.copy(downloadPercent = percent.coerceIn(0, 100))
                        } else {
                            state
                        }
                    }
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                AppLog.error("Update", "Update download failed", error)
                UpdateDownloadResult.Failed("The update could not be downloaded. Try again later.")
            }
            when (result) {
                is UpdateDownloadResult.Ready -> {
                    AppLog.info("Update", "Update ${release.versionName} downloaded and verified.")
                    _updateState.update {
                        it.copy(
                            isDownloading = false,
                            downloadPercent = 100,
                            stagedUpdate = StagedUpdate(
                                versionCode = release.versionCode,
                                versionName = release.versionName,
                                path = result.file.absolutePath,
                            ),
                            availableRelease = release,
                            statusMessage = "Version ${release.versionName} is downloaded and verified. Tap Install to update.",
                            statusIsError = false,
                        )
                    }
                }

                is UpdateDownloadResult.Failed -> {
                    AppLog.warn("Update", "Update download failed: ${result.message.take(200)}")
                    _updateState.update {
                        it.copy(
                            isDownloading = false,
                            downloadPercent = 0,
                            statusMessage = result.message,
                            statusIsError = true,
                        )
                    }
                }
            }
        }
    }

    fun cancelDownload() {
        if (downloadJob?.isActive != true) return
        downloadJob?.cancel()
        downloadJob = null
        _updateState.update {
            it.copy(
                isDownloading = false,
                downloadPercent = 0,
                statusMessage = "Update download cancelled.",
                statusIsError = false,
            )
        }
    }

    fun skipAvailableUpdate() {
        val release = _updateState.value.availableRelease ?: return
        viewModelScope.launch {
            store.updateUpdatePreferences { it.copy(skippedVersionCode = release.versionCode) }
            val staged = _updateState.value.stagedUpdate
            val discarded = staged != null && staged.versionCode == release.versionCode
            if (discarded) {
                updateGateway.discardStagedUpdate()
            }
            AppLog.info("Update", "Skipped update version ${release.versionName}.")
            _updateState.update {
                it.copy(
                    availableRelease = null,
                    stagedUpdate = if (discarded) null else it.stagedUpdate,
                    statusMessage = "Version ${release.versionName} will not be offered again. Check again when a newer version is released.",
                    statusIsError = false,
                )
            }
        }
    }

    fun installDownloaded() {
        val staged = _updateState.value.stagedUpdate ?: return
        if (!updateGateway.canInstallPackages()) {
            AppLog.warn("Update", "Install permission is required before installing an update.")
            _updateState.update {
                it.copy(
                    installPermissionRequired = true,
                    statusMessage = "Allow installs from Drishti Remote in the system settings, then tap Install again.",
                    statusIsError = true,
                )
            }
            return
        }
        viewModelScope.launch {
            AppLog.info("Update", "Launching update installer for ${staged.versionName}.")
            val result = try {
                updateGateway.installDownloaded(staged.file())
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                AppLog.error("Update", "Could not start the update installer", error)
                UpdateInstallResult.Failed("The update could not be installed.")
            }
            when (result) {
                UpdateInstallResult.Started -> {
                    _updateState.update {
                        it.copy(
                            statusMessage = "Installing version ${staged.versionName}\u2026 confirm the system prompt.",
                            statusIsError = false,
                            installPermissionRequired = false,
                        )
                    }
                }

                UpdateInstallResult.PermissionRequired -> {
                    _updateState.update {
                        it.copy(
                            installPermissionRequired = true,
                            statusMessage = "Allow installs from Drishti Remote in the system settings, then tap Install again.",
                            statusIsError = true,
                        )
                    }
                }

                is UpdateInstallResult.Failed -> {
                    AppLog.warn("Update", "Update install failed: ${result.message.take(200)}")
                    _updateState.update {
                        it.copy(
                            statusMessage = result.message,
                            statusIsError = true,
                            installPermissionRequired = false,
                        )
                    }
                }
            }
        }
    }

    fun onInstallPermissionHandled() {
        _updateState.update { it.copy(installPermissionRequired = false) }
    }

    companion object {
        fun factory(
            store: SettingsStore,
            updateGateway: UpdateGateway = UnavailableUpdateGateway,
            recordingsDirectory: File? = null,
        ): ViewModelProvider.Factory = viewModelFactory {
            initializer {
                SettingsViewModel(
                    store = store,
                    updateGateway = updateGateway,
                    recordingsDirectory = recordingsDirectory
                        ?: SessionRecordingConstants.defaultDirectory(),
                )
            }
        }
    }
}
