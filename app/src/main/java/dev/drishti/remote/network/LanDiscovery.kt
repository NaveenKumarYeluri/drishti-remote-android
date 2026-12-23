package dev.drishti.remote.network

import android.content.Context
import android.net.wifi.WifiManager
import dev.drishti.core.transport.DiscoveredDevice
import dev.drishti.core.transport.LanDiscoveryListener
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Lifecycle-controlled LAN discovery for Android: holds a `WifiManager.MulticastLock` while
 * [LanDiscoveryListener] listens on UDP 47825 and polls its live device list once per second.
 */
class LanDiscovery(context: Context) {
    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val _devices = MutableStateFlow<List<DiscoveredDevice>>(emptyList())
    val devices: StateFlow<List<DiscoveredDevice>> = _devices.asStateFlow()

    private val _running = MutableStateFlow(false)
    val running: StateFlow<Boolean> = _running.asStateFlow()

    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error.asStateFlow()

    private var job: Job? = null

    fun start() {
        if (job?.isActive == true) {
            return
        }
        _error.value = null
        job = scope.launch {
            val myJob = coroutineContext[Job]
            _running.value = true
            val lock = acquireMulticastLock()
            val listener = LanDiscoveryListener()
            try {
                withContext(Dispatchers.IO) { listener.start() }
                while (isActive) {
                    _devices.value = listener.getDevices()
                    delay(1_000L)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                _error.value =
                    "Could not listen for nearby PCs. Check that Wi-Fi is on, then try again."
            } finally {
                withContext(NonCancellable) {
                    withContext(Dispatchers.IO) { listener.close() }
                    try {
                        lock?.release()
                    } catch (_: Exception) {
                        // Lock already released or not acquired.
                    }
                }
                if (job === myJob) {
                    job = null
                    _running.value = false
                    _devices.value = emptyList()
                }
            }
        }
    }

    fun stop() {
        job?.cancel()
        job = null
        _running.value = false
        _devices.value = emptyList()
    }

    fun restart() {
        stop()
        start()
    }

    fun close() {
        stop()
        scope.cancel()
    }

    private fun acquireMulticastLock(): WifiManager.MulticastLock? {
        val wifi = appContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager ?: return null
        return try {
            wifi.createMulticastLock("drishti-lan-discovery").apply {
                setReferenceCounted(false)
                acquire()
            }
        } catch (_: Exception) {
            null
        }
    }
}
