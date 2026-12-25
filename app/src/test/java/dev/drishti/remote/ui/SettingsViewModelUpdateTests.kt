package dev.drishti.remote.ui

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import dev.drishti.remote.data.SettingsStore
import dev.drishti.remote.update.StagedUpdate
import dev.drishti.remote.update.UpdateCheckResult
import dev.drishti.remote.update.UpdateDownloadResult
import dev.drishti.remote.update.UpdateGateway
import dev.drishti.remote.update.UpdateInstallResult
import dev.drishti.remote.update.UpdateRelease
import dev.drishti.remote.update.UpdateVersion
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlinx.coroutines.ExperimentalCoroutinesApi

@OptIn(ExperimentalCoroutinesApi::class)
private class UpdateTestDataStore : DataStore<Preferences> {
    private val state = MutableStateFlow(emptyPreferences())
    override val data: Flow<Preferences> = state
    override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences {
        val updated = transform(state.value)
        state.value = updated
        return updated
    }
}

private class FakeUpdateGateway : UpdateGateway {
    override val currentVersionName: String = "0.1.0"
    override val currentVersionCode: Int = 10099
    var canInstall: Boolean = false
    var staged: StagedUpdate? = null
    var discardCount: Int = 0
    var checkCalls: Int = 0
    var downloadCalls: Int = 0
    var installCalls: Int = 0
    var checkResult: UpdateCheckResult = UpdateCheckResult.Failed("unset")
    var downloadResult: UpdateDownloadResult? = null
    var installResult: UpdateInstallResult = UpdateInstallResult.Started

    override fun canInstallPackages(): Boolean = canInstall
    override fun loadStagedUpdate(): StagedUpdate? = staged

    override suspend fun checkForUpdates(
        includePrereleases: Boolean,
        skippedVersionCode: Int,
    ): UpdateCheckResult {
        checkCalls += 1
        return checkResult
    }

    override suspend fun downloadAndVerify(
        release: UpdateRelease,
        onProgress: (Int) -> Unit,
    ): UpdateDownloadResult {
        downloadCalls += 1
        onProgress(42)
        return downloadResult ?: UpdateDownloadResult.Failed("unset")
    }

    override suspend fun installDownloaded(file: File): UpdateInstallResult {
        installCalls += 1
        return installResult
    }

    override fun discardStagedUpdate() {
        discardCount += 1
        staged = null
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class SettingsViewModelUpdateTests {
    private val release = UpdateRelease(
        version = UpdateVersion.parse("0.1.1")!!,
        versionName = "0.1.1",
        versionCode = 10199,
        tagName = "v0.1.1",
        title = "Bug fixes",
        notes = "Release notes",
        isPrerelease = false,
        sizeBytes = 2048L,
        apkUrl = "https://github.com/a/b/releases/download/v0.1.1/app.apk",
        checksumUrl = "https://github.com/a/b/releases/download/v0.1.1/app.apk.sha256",
        publishedAtMs = 123456L,
    )

    @Test
    fun checkDownloadAndInstallFlowPersistsLastChecked(): Unit = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        try {
            val store = SettingsStore(UpdateTestDataStore())
            val gateway = FakeUpdateGateway().apply {
                checkResult = UpdateCheckResult.Available(release, "Version 0.1.1 is available.")
                downloadResult = UpdateDownloadResult.Ready(File("update.apk"), release)
            }
            val viewModel = SettingsViewModel(store, gateway)
            assertEquals("0.1.0", viewModel.updateState.value.currentVersionName)
            assertNull(viewModel.updateState.value.stagedUpdate)

            viewModel.checkForUpdatesNow()
            advanceUntilIdle()
            val checked = viewModel.updateState.value
            assertFalse(checked.isChecking)
            assertEquals(release, checked.availableRelease)
            assertEquals("Version 0.1.1 is available.", checked.statusMessage)
            assertFalse(checked.statusIsError)
            assertTrue((store.settings.first().updates.lastCheckedAt) > 0L)

            viewModel.downloadUpdate()
            advanceUntilIdle()
            val downloaded = viewModel.updateState.value
            assertFalse(downloaded.isDownloading)
            assertEquals(100, downloaded.downloadPercent)
            assertNotNull(downloaded.stagedUpdate)
            assertEquals(10199, downloaded.stagedUpdate?.versionCode)
            assertEquals(File("update.apk").absolutePath, downloaded.stagedUpdate?.path)
            assertEquals(1, gateway.downloadCalls)

            viewModel.installDownloaded()
            advanceUntilIdle()
            assertTrue(viewModel.updateState.value.installPermissionRequired)
            assertEquals(0, gateway.installCalls)

            gateway.canInstall = true
            gateway.installResult = UpdateInstallResult.Started
            viewModel.installDownloaded()
            advanceUntilIdle()
            assertFalse(viewModel.updateState.value.installPermissionRequired)
            assertEquals(1, gateway.installCalls)
            assertTrue(viewModel.updateState.value.statusMessage.orEmpty().contains("Installing"))
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test
    fun autoDownloadStartsAfterSuccessfulCheck(): Unit = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        try {
            val store = SettingsStore(UpdateTestDataStore())
            store.updateUpdatePreferences { it.copy(autoDownload = true) }
            val gateway = FakeUpdateGateway().apply {
                checkResult = UpdateCheckResult.Available(release, "Version 0.1.1 is available.")
                downloadResult = UpdateDownloadResult.Ready(File("update.apk"), release)
            }
            val viewModel = SettingsViewModel(store, gateway)
            viewModel.checkForUpdatesNow()
            advanceUntilIdle()
            assertEquals(1, gateway.checkCalls)
            assertEquals(1, gateway.downloadCalls)
            assertEquals(10199, viewModel.updateState.value.stagedUpdate?.versionCode)
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test
    fun skipVersionStoresSkippedCodeAndDiscardsStagedCopy(): Unit = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        try {
            val store = SettingsStore(UpdateTestDataStore())
            val staged = StagedUpdate(10199, "0.1.1", "update.apk")
            val gateway = FakeUpdateGateway().apply {
                this.staged = staged
                checkResult = UpdateCheckResult.Available(release, "Version 0.1.1 is available.")
                downloadResult = UpdateDownloadResult.Ready(File("update.apk"), release)
            }
            val viewModel = SettingsViewModel(store, gateway)
            assertEquals(staged, viewModel.updateState.value.stagedUpdate)
            viewModel.checkForUpdatesNow()
            advanceUntilIdle()
            viewModel.skipAvailableUpdate()
            advanceUntilIdle()
            val unchanged = viewModel.updateState.value
            assertNull(unchanged.availableRelease)
            assertNull(unchanged.stagedUpdate)
            assertEquals(1, gateway.discardCount)
            assertEquals(10199, store.settings.first().updates.skippedVersionCode)
        } finally {
            Dispatchers.resetMain()
        }
    }
}
