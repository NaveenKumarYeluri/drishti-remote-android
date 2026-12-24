package dev.drishti.remote.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import dev.drishti.remote.data.AppSettings
import dev.drishti.remote.data.SavedDevice
import dev.drishti.remote.data.SettingsStore
import dev.drishti.remote.data.ThemeMode
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** Exposes persisted [AppSettings] to the UI and applies settings changes. */
class SettingsViewModel(private val store: SettingsStore) : ViewModel() {
    val settings: StateFlow<AppSettings> = store.settings.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000L),
        initialValue = AppSettings(),
    )

    fun setTheme(mode: ThemeMode) {
        viewModelScope.launch { store.setTheme(mode) }
    }

    fun setDynamicColor(enabled: Boolean) {
        viewModelScope.launch { store.setDynamicColor(enabled) }
    }

    fun setControllerName(name: String) {
        viewModelScope.launch { store.setControllerName(name) }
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

    companion object {
        fun factory(store: SettingsStore): ViewModelProvider.Factory = viewModelFactory {
            initializer { SettingsViewModel(store) }
        }
    }
}
