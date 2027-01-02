package dev.drishti.remote

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.drishti.core.net.PairingLink
import dev.drishti.remote.data.SettingsStore
import dev.drishti.remote.logging.AppLog
import dev.drishti.remote.recording.AppRecordings
import dev.drishti.remote.ui.DrishtiRoot
import dev.drishti.remote.ui.SessionViewModel
import dev.drishti.remote.ui.SettingsViewModel
import dev.drishti.remote.ui.theme.DrishtiTheme
import dev.drishti.remote.update.AndroidUpdateGateway
import dev.drishti.remote.update.UpdateNotifications
import dev.drishti.remote.update.UpdateScheduler
import dev.drishti.remote.update.UpdateStagingStore

class MainActivity : ComponentActivity() {
    private var openUpdatesRequest by mutableStateOf(false)
    private var pendingPairingLink by mutableStateOf<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        AppLog.initialize(applicationContext)
        AppLog.info("App", "Drishti Remote ${BuildConfig.VERSION_NAME} started.")
        openUpdatesRequest = intent
            ?.getBooleanExtra(UpdateNotifications.EXTRA_OPEN_UPDATES, false) == true
        pendingPairingLink = extractPairingLink(intent)
        enableEdgeToEdge()
        setContent {
            val appContext = applicationContext
            val store = remember { SettingsStore.from(appContext) }
            val updateGateway = remember { AndroidUpdateGateway(appContext) }
            val settingsViewModel: SettingsViewModel = viewModel(
                factory = SettingsViewModel.factory(
                    store = store,
                    updateGateway = updateGateway,
                    recordingsDirectory = AppRecordings.defaultDirectory(appContext),
                ),
            )
            val sessionViewModel: SessionViewModel = viewModel(
                factory = SessionViewModel.factory(store, appContext),
            )
            val settings by settingsViewModel.settings.collectAsStateWithLifecycle()

            LaunchedEffect(Unit) {
                UpdateStagingStore.cleanupCache(appContext, BuildConfig.VERSION_CODE)
            }
            LaunchedEffect(
                settings.updates.autoUpdateEnabled,
                settings.updates.frequency,
                settings.updates.customDays,
            ) {
                UpdateScheduler.sync(appContext, settings.updates)
            }

            DrishtiTheme(
                themeMode = settings.theme,
                dynamicColor = settings.dynamicColor,
                accentColor = settings.accentColor,
            ) {
                DrishtiRoot(
                    settingsViewModel = settingsViewModel,
                    sessionViewModel = sessionViewModel,
                    openUpdatesRequest = openUpdatesRequest,
                    onUpdatesRequestHandled = { openUpdatesRequest = false },
                    pendingPairingLink = pendingPairingLink,
                    onPairingLinkHandled = { pendingPairingLink = null },
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.getBooleanExtra(UpdateNotifications.EXTRA_OPEN_UPDATES, false)) {
            openUpdatesRequest = true
        }
        extractPairingLink(intent)?.let { pendingPairingLink = it }
    }

    private fun extractPairingLink(intent: Intent?): String? {
        if (intent?.action != Intent.ACTION_VIEW) {
            return null
        }
        val raw = intent.dataString ?: return null
        return raw.takeIf { PairingLink.tryParse(it) != null }
    }
}
