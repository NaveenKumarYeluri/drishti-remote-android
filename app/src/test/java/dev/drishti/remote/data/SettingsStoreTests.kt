package dev.drishti.remote.data

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.mutablePreferencesOf
import androidx.datastore.preferences.core.stringPreferencesKey
import dev.drishti.core.crypto.Srp
import dev.drishti.remote.host.HostUnattended
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private class InMemoryPreferencesDataStore(
    initial: Preferences = emptyPreferences(),
) : DataStore<Preferences> {
    private val state = MutableStateFlow(initial)
    override val data: Flow<Preferences> = state

    override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences {
        val updated = transform(state.value)
        state.value = updated
        return updated
    }
}

class SettingsStoreTests {
    private fun store(initial: Preferences = emptyPreferences()) =
        SettingsStore(InMemoryPreferencesDataStore(initial))

    @Test
    fun defaultsMatchDocumentedBehaviour(): Unit = runTest {
        val settings = store().settings.firstValue()
        assertEquals(AppSettings.DEFAULT_CONTROLLER_NAME, settings.controllerName)
        assertEquals(ThemeMode.System, settings.theme)
        assertTrue(settings.dynamicColor)
        assertEquals(StreamDefaults(), settings.stream)
        assertFalse(settings.clipboardAutoSync)
        assertTrue(settings.savedDevices.isEmpty())
        assertTrue(settings.sessionHistory.isEmpty())
        assertFalse(settings.updates.autoUpdateEnabled)
        assertEquals(UpdateFrequency.Weekly, settings.updates.frequency)
        assertEquals(UpdateFrequency.DEFAULT_CUSTOM_DAYS, settings.updates.customDays)
        assertFalse(settings.updates.autoDownload)
        assertFalse(settings.updates.includePrereleases)
        assertFalse(settings.hostAutoAcceptFiles)
        assertEquals("", settings.proxyUrl)
        assertEquals(AppSettings.DEFAULT_RECORDING_LIST_LIMIT, settings.recordingListLimit)
        assertEquals(AppSettings.DEFAULT_LOG_DELETE_DAYS, settings.logDeleteDays)
        assertEquals(AppSettings.DEFAULT_LOG_KEEP_FILES, settings.logKeepFiles)
    }

    @Test
    fun hostAutoAcceptRecordingLimitAndLogRetentionPersistAndClamp(): Unit = runTest {
        val store = store()
        store.setHostAutoAcceptFiles(true)
        assertTrue(store.settings.firstValue().hostAutoAcceptFiles)

        store.setRecordingListLimit(9999)
        assertEquals(AppSettings.MAX_RECORDING_LIST_LIMIT, store.settings.firstValue().recordingListLimit)
        store.setRecordingListLimit(0)
        assertEquals(AppSettings.MIN_RECORDING_LIST_LIMIT, store.settings.firstValue().recordingListLimit)
        store.setRecordingListLimit(25)
        assertEquals(25, store.settings.firstValue().recordingListLimit)

        store.setLogRetention(999, 99)
        val settings = store.settings.firstValue()
        assertEquals(365, settings.logDeleteDays)
        assertEquals(AppSettings.MAX_LOG_KEEP_FILES, settings.logKeepFiles)
        store.setLogRetention(14, 3)
        assertEquals(14, store.settings.firstValue().logDeleteDays)
        assertEquals(3, store.settings.firstValue().logKeepFiles)
    }

    @Test
    fun proxyUrlPersistsNormalizedAndClearsWhenBlank(): Unit = runTest {
        val store = store()
        store.setProxyUrl("127.0.0.1:8080")
        assertEquals("http://127.0.0.1:8080", store.settings.firstValue().proxyUrl)
        store.setProxyUrl(" https://proxy.example.com:8443/ ")
        assertEquals("https://proxy.example.com:8443", store.settings.firstValue().proxyUrl)
        store.setProxyUrl("")
        assertEquals("", store.settings.firstValue().proxyUrl)
    }

    @Test
    fun controllerNameIsTrimmedAndBounded(): Unit = runTest {
        val store = store()
        store.setControllerName("  Naveen's tablet  ")
        assertEquals("Naveen's tablet", store.settings.firstValue().controllerName)

        store.setControllerName("   ")
        assertEquals(AppSettings.DEFAULT_CONTROLLER_NAME, store.settings.firstValue().controllerName)

        store.setControllerName("x".repeat(AppSettings.MAX_CONTROLLER_NAME_LENGTH + 20))
        assertEquals(
            AppSettings.MAX_CONTROLLER_NAME_LENGTH,
            store.settings.firstValue().controllerName.length,
        )
    }

    @Test
    fun themeAndDynamicColorPersist(): Unit = runTest {
        val store = store()
        store.setTheme(ThemeMode.Dark)
        store.setDynamicColor(false)
        val settings = store.settings.firstValue()
        assertEquals(ThemeMode.Dark, settings.theme)
        assertFalse(settings.dynamicColor)
    }

    @Test
    fun streamDefaultsAreClampedToHostRanges(): Unit = runTest {
        val store = store()
        store.setStreamDefaults(StreamDefaults(quality = 5, maxFps = 90, scale = 4.0))
        val stream = store.settings.firstValue().stream
        assertEquals("quality", StreamDefaults.MIN_QUALITY, stream.quality)
        assertEquals("maxFps", StreamDefaults.MAX_FPS, stream.maxFps)
        assertEquals("scale", StreamDefaults.MAX_SCALE, stream.scale, 0.0)
    }

    @Test
    fun clipboardAutoSyncPersistsAndDefaultsOff(): Unit = runTest {
        val store = store()
        assertFalse(store.settings.firstValue().clipboardAutoSync)
        store.setClipboardAutoSync(true)
        assertTrue(store.settings.firstValue().clipboardAutoSync)
        store.setClipboardAutoSync(false)
        assertFalse(store.settings.firstValue().clipboardAutoSync)
    }

    @Test
    fun hostSessionHistoryRecordsDirectionAuthAndOutcome(): Unit = runTest {
        val store = store()
        store.addSessionRecord(
            SessionRecord(
                id = "host-1",
                hostName = "Pixel 9",
                route = ConnectionRoute.Relay,
                startedAt = 1_000L,
                endedAt = 6_000L,
                outcome = SessionOutcomes.fromHostEndReason("disconnected"),
                viewOnly = true,
                p2p = true,
                direction = SessionDirection.Host,
                authMode = "password",
            ),
        )
        val saved = store.settings.firstValue().sessionHistory.single()
        assertEquals(SessionDirection.Host, saved.direction)
        assertEquals("password", saved.authMode)
        assertTrue(saved.viewOnly)
        assertTrue(saved.p2p)
        assertEquals(5_000L, saved.durationMs)
        assertEquals(SessionOutcome.Disconnected, saved.outcome)
        assertEquals(SessionOutcome.Failed, SessionOutcomes.fromHostEndReason("protocol_error"))
        assertEquals(SessionOutcome.ConnectionLost, SessionOutcomes.fromHostEndReason("connection_lost"))
        assertEquals(SessionOutcome.SecurityError, SessionOutcomes.fromHostEndReason("security_error"))
        assertEquals(SessionOutcome.HostClosed, SessionOutcomes.fromHostEndReason("other"))
    }

    @Test
    fun hostCaptureMaxDimensionDefaultsTo1920AndPersists(): Unit = runTest {
        val store = store()
        assertEquals(1920, store.settings.firstValue().hostCaptureMaxDimension)
        store.setHostCaptureMaxDimension(1280)
        assertEquals(1280, store.settings.firstValue().hostCaptureMaxDimension)
        store.setHostCaptureMaxDimension(2560)
        assertEquals(2560, store.settings.firstValue().hostCaptureMaxDimension)
        store.setHostCaptureMaxDimension(9999)
        assertEquals(2560, store.settings.firstValue().hostCaptureMaxDimension)
    }

    @Test
    fun hostEnableP2PDefaultsOnAndPersists(): Unit = runTest {
        val store = store()
        assertTrue(store.settings.firstValue().hostEnableP2P)
        store.setHostEnableP2P(false)
        assertFalse(store.settings.firstValue().hostEnableP2P)
        store.setHostEnableP2P(true)
        assertTrue(store.settings.firstValue().hostEnableP2P)
    }

    @Test
    fun hostShareAudioDefaultsOffAndPersists(): Unit = runTest {
        val store = store()
        assertFalse(store.settings.firstValue().hostShareAudio)
        store.setHostShareAudio(true)
        assertTrue(store.settings.firstValue().hostShareAudio)
        store.setHostShareAudio(false)
        assertFalse(store.settings.firstValue().hostShareAudio)
    }

    @Test
    fun hostUnattendedVerifierPersistsAndClears(): Unit = runTest {
        val store = store()
        val verifier = HostUnattended.createVerifier("password123")
        val salt = HostUnattended.encodeSalt(verifier)
        val value = HostUnattended.encodeVerifier(verifier)

        store.saveHostUnattendedVerifier(salt, value)
        val saved = store.settings.firstValue()
        assertEquals(salt, saved.hostUnattendedSalt)
        assertEquals(value, saved.hostUnattendedVerifier)
        val parsed = HostUnattended.parse(saved.hostUnattendedSalt, saved.hostUnattendedVerifier)
        assertNotNull(parsed)
        assertTrue(Srp.verifySecret(parsed!!, Srp.DEFAULT_IDENTITY, "password123"))
        assertFalse(Srp.verifySecret(parsed, Srp.DEFAULT_IDENTITY, "wrong-password"))

        store.clearHostUnattendedVerifier()
        val cleared = store.settings.firstValue()
        assertEquals("", cleared.hostUnattendedSalt)
        assertEquals("", cleared.hostUnattendedVerifier)
        assertNull(HostUnattended.parse(cleared.hostUnattendedSalt, cleared.hostUnattendedVerifier))
    }

    @Test
    fun savedDevicesSupportSaveFavoriteAndRemove(): Unit = runTest {
        val store = store()
        val id = "relay:123456789"
        val device = SavedDevice(
            id = id,
            name = "Office PC",
            route = ConnectionRoute.Relay,
            deviceId = "123456789",
            relayUrl = "wss://relay.example",
            favorite = false,
        )
        store.saveDevice(device)
        store.saveDevice(device.copy(name = "Office Workstation"))
        val saved = store.settings.firstValue().savedDevices
        assertEquals(1, saved.size)
        assertEquals("Office Workstation", saved.single().name)

        store.setDeviceFavorite(id, true)
        assertTrue(store.settings.firstValue().savedDevices.single().favorite)

        store.removeDevice(id)
        assertTrue(store.settings.firstValue().savedDevices.isEmpty())
    }

    @Test
    fun sessionHistoryIsNewestFirstAndCapped(): Unit = runTest {
        val store = store()
        repeat(AppSettings.MAX_HISTORY_ENTRIES + 5) { index ->
            store.addSessionRecord(
                SessionRecord(
                    id = "session-$index",
                    hostName = "PC $index",
                    startedAt = 1_000L + index,
                    endedAt = 2_000L + index,
                ),
            )
        }
        val history = store.settings.firstValue().sessionHistory
        assertEquals(AppSettings.MAX_HISTORY_ENTRIES, history.size)
        assertEquals("session-${AppSettings.MAX_HISTORY_ENTRIES + 4}", history.first().id)
        assertEquals(1_000L, history.first().durationMs)

        store.clearSessionHistory()
        assertTrue(store.settings.firstValue().sessionHistory.isEmpty())
    }

    @Test
    fun updatePreferencesPersistAndNormalize(): Unit = runTest {
        val store = store()
        store.updateUpdatePreferences { prefs ->
            prefs.copy(
                autoUpdateEnabled = false,
                frequency = UpdateFrequency.CustomDays,
                customDays = 0,
                autoDownload = true,
                includePrereleases = true,
                lastCheckedAt = 12_345L,
                skippedVersionCode = 10001,
            )
        }
        val updates = store.settings.firstValue().updates
        assertFalse(updates.autoUpdateEnabled)
        assertEquals(UpdateFrequency.CustomDays, updates.frequency)
        assertEquals(UpdateFrequency.MIN_CUSTOM_DAYS, updates.customDays)
        assertTrue(updates.autoDownload)
        assertTrue(updates.includePrereleases)
        assertEquals(12_345L, updates.lastCheckedAt)
        assertEquals(10001, updates.skippedVersionCode)
    }

    @Test
    fun corruptStoredJsonFallsBackToEmptyLists(): Unit = runTest {
        val initial = mutablePreferencesOf(
            stringPreferencesKey("saved_devices_json") to "{not json",
            stringPreferencesKey("session_history_json") to "42",
        )
        val settings = store(initial).settings.firstValue()
        assertTrue(settings.savedDevices.isEmpty())
        assertTrue(settings.sessionHistory.isEmpty())
    }

    @Test
    fun unknownJsonFieldsAreIgnored(): Unit = runTest {
        val initial = mutablePreferencesOf(
            stringPreferencesKey("saved_devices_json") to
                """[{"id":"d1","name":"Lab PC","route":"Direct","address":"192.168.1.20:47821","futureField":true}]""",
        )
        val device = store(initial).settings.firstValue().savedDevices.single()
        assertEquals("Lab PC", device.name)
        assertEquals(ConnectionRoute.Direct, device.route)
        assertEquals("192.168.1.20:47821", device.targetLabel)
        assertFalse(device.favorite)
    }

    @Test
    fun sessionOutcomeMapsCloseReasons(): Unit = runTest {
        assertEquals(SessionOutcome.Completed, SessionOutcomes.fromCloseReason(null))
        assertEquals(SessionOutcome.Disconnected, SessionOutcomes.fromCloseReason("disconnected"))
        assertEquals(SessionOutcome.ConnectionLost, SessionOutcomes.fromCloseReason("connection_lost"))
        assertEquals(SessionOutcome.SecurityError, SessionOutcomes.fromCloseReason("security_error"))
        assertEquals(SessionOutcome.HostClosed, SessionOutcomes.fromCloseReason("host_shutdown"))
    }

    @Test
    fun updateFrequencyIntervals(): Unit = runTest {
        assertEquals(1, UpdateFrequency.Daily.intervalDays(0))
        assertEquals(7, UpdateFrequency.Weekly.intervalDays(0))
        assertEquals(30, UpdateFrequency.Monthly.intervalDays(0))
        assertEquals(10, UpdateFrequency.CustomDays.intervalDays(10))
        assertEquals(
            UpdateFrequency.MAX_CUSTOM_DAYS,
            UpdateFrequency.CustomDays.intervalDays(10_000),
        )
    }

    @Test
    fun presetsStayInsideHostRanges(): Unit = runTest {
        StreamPreset.entries.forEach { preset ->
            val normalized = preset.defaults.normalized()
            assertEquals("preset ${preset.name} must already be valid", preset.defaults, normalized)
        }
    }
}

private suspend fun Flow<AppSettings>.firstValue(): AppSettings = first()
