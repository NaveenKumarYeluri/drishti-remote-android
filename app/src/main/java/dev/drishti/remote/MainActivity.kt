package dev.drishti.remote

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.drishti.remote.data.SettingsStore
import dev.drishti.remote.ui.DrishtiRoot
import dev.drishti.remote.ui.SessionViewModel
import dev.drishti.remote.ui.SettingsViewModel
import dev.drishti.remote.ui.theme.DrishtiTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            val store = remember { SettingsStore.from(applicationContext) }
            val settingsViewModel: SettingsViewModel = viewModel(
                factory = SettingsViewModel.factory(store),
            )
            val sessionViewModel: SessionViewModel = viewModel(
                factory = SessionViewModel.factory(store, applicationContext),
            )
            val settings by settingsViewModel.settings.collectAsStateWithLifecycle()
            DrishtiTheme(
                themeMode = settings.theme,
                dynamicColor = settings.dynamicColor,
            ) {
                DrishtiRoot(
                    settingsViewModel = settingsViewModel,
                    sessionViewModel = sessionViewModel,
                )
            }
        }
    }
}
