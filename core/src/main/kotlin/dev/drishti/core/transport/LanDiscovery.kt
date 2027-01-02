package dev.drishti.core.transport

import java.io.IOException
import java.net.DatagramPacket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.MulticastSocket
import java.net.SocketAddress
import java.net.SocketTimeoutException
import java.util.concurrent.ConcurrentHashMap
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

object LanDiscoveryProtocol {
    const val DEFAULT_UDP_PORT = 47825
    const val MAGIC = "DRISHTI_DISCOVERY_V1"
    const val ANNOUNCE_INTERVAL_MS = 2_000L
    const val DEFAULT_MAX_AGE_MS = 12_000L
    const val MAX_DATAGRAM_BYTES = 4096
    val MULTICAST_GROUP: InetAddress = InetAddress.getByName("239.255.47.82")
}

@Serializable
data class DiscoveryPacket(
    val magic: String = "",
    val deviceId: String = "",
    val name: String = "",
    val platform: String = "windows",
    val directPort: Int = 0,
    val version: String = "0.1.0",
)

object DiscoveryPacketCodec {
    private val json = Json {
        encodeDefaults = true
        ignoreUnknownKeys = true
    }

    private val canonicalFields: Map<String, String> = listOf(
        "magic", "deviceId", "name", "platform", "directPort", "version",
    ).associateBy { it.lowercase() }

    fun encode(packet: DiscoveryPacket): ByteArray =
        json.encodeToString(DiscoveryPacket.serializer(), packet).toByteArray(Charsets.UTF_8)

    /** Parses and validates an announcement datagram; returns a normalized packet or null. */
    fun decode(bytes: ByteArray): DiscoveryPacket? {
        if (bytes.isEmpty() || bytes.size > LanDiscoveryProtocol.MAX_DATAGRAM_BYTES) {
            return null
        }
        return try {
            val element = json.parseToJsonElement(bytes.toString(Charsets.UTF_8)) as? JsonObject ?: return null
            val normalized = JsonObject(
                element.entries.associate { (key, value) ->
                    (canonicalFields[key.lowercase()] ?: key) to value
                },
            )
            val packet = json.decodeFromJsonElement(DiscoveryPacket.serializer(), normalized)
            validate(packet)
        } catch (_: Exception) {
            null
        }
    }

    private fun validate(packet: DiscoveryPacket): DiscoveryPacket? {
        if (packet.magic != LanDiscoveryProtocol.MAGIC) {
            return null
        }
        val deviceId = packet.deviceId.trim()
        if (deviceId.length !in 3..32) {
            return null
        }
        if (packet.directPort !in 1..65535) {
            return null
        }
        val name = packet.name.trim().ifEmpty { "Windows PC" }.take(64)
        val platform = packet.platform.trim().ifEmpty { "windows" }
        val version = packet.version.trim().ifEmpty { "0.1.0" }
        return packet.copy(
            deviceId = deviceId,
            name = name,
            platform = platform,
            version = version,
        )
    }
}

data class DiscoveredDevice(
    val deviceId: String,
    val name: String,
    val platform: String = "windows",
    val version: String = "0.1.0",
    val directPort: Int,
    val address: InetAddress,
    val lastSeenUtcMs: Long,
) {
    val endpointText: String
        get() = "${address.hostAddress}:$directPort"
}

/**
 * Listens for Drishti Remote host announcements on UDP 47825 (multicast 239.255.47.82 plus
 * broadcast/loopback) and tracks live devices. Pure JVM: on Android, hold a
 * `WifiManager.MulticastLock` while this listener is running so multicast is delivered.
 */
class LanDiscoveryListener(
    private val excludeDeviceId: String? = null,
    private val udpPort: Int = LanDiscoveryProtocol.DEFAULT_UDP_PORT,
) : AutoCloseable {
    private val devices = ConcurrentHashMap<String, DiscoveredDevice>()

    @Volatile
    private var socket: MulticastSocket? = null

    @Volatile
    private var thread: Thread? = null

    @Volatile
    private var running = false

    val isRunning: Boolean
        get() = running

    fun start() {
        if (running) {
            return
        }
        val multicast = try {
            MulticastSocket(null as SocketAddress?).apply {
                reuseAddress = true
                broadcast = true
                soTimeout = 500
                bind(InetSocketAddress(udpPort))
            }
        } catch (e: IOException) {
            throw IOException("Could not open LAN discovery socket on UDP $udpPort.", e)
        }
        try {
            multicast.joinGroup(InetSocketAddress(LanDiscoveryProtocol.MULTICAST_GROUP, udpPort), null)
        } catch (_: IOException) {
            // Multicast may be unavailable on some networks; broadcast reception still works.
        }
        socket = multicast
        running = true
        thread = Thread({ receiveLoop(multicast) }, "drishti-lan-discovery").apply {
            isDaemon = true
            start()
        }
    }

    private fun receiveLoop(multicast: MulticastSocket) {
        val buffer = ByteArray(LanDiscoveryProtocol.MAX_DATAGRAM_BYTES + 1)
        while (running) {
            try {
                val packet = DatagramPacket(buffer, buffer.size)
                multicast.receive(packet)
                val data = packet.data.copyOfRange(packet.offset, packet.offset + packet.length)
                handleDatagram(data, packet.address)
            } catch (_: SocketTimeoutException) {
                // Poll loop so stop() is observed promptly.
            } catch (_: IOException) {
                if (!running) {
                    return
                }
                // A transient error or ICMP port-unreachable must not stop discovery.
            }
        }
    }

    internal fun handleDatagram(
        buffer: ByteArray,
        address: InetAddress,
        nowMs: Long = System.currentTimeMillis(),
    ) {
        val packet = DiscoveryPacketCodec.decode(buffer) ?: return
        if (excludeDeviceId != null && packet.deviceId == excludeDeviceId) {
            return
        }
        if (!devices.containsKey(packet.deviceId) && devices.size >= MAX_DEVICES) {
            val cutoff = nowMs - LanDiscoveryProtocol.DEFAULT_MAX_AGE_MS
            for (entry in devices.entries) {
                if (entry.value.lastSeenUtcMs < cutoff) {
                    devices.remove(entry.key, entry.value)
                }
            }
            if (devices.size >= MAX_DEVICES) {
                return
            }
        }
        val device = DiscoveredDevice(
            deviceId = packet.deviceId,
            name = packet.name,
            platform = packet.platform,
            version = packet.version,
            directPort = packet.directPort,
            address = address,
            lastSeenUtcMs = nowMs,
        )
        devices.compute(packet.deviceId) { _, existing ->
            // Prefer a non-loopback LAN address over loopback announcements for the same device.
            if (existing != null &&
                address.isLoopbackAddress &&
                !existing.address.isLoopbackAddress &&
                existing.lastSeenUtcMs > nowMs - 4_000L
            ) {
                existing.copy(lastSeenUtcMs = nowMs)
            } else {
                device
            }
        }
    }

    fun getDevices(
        maxAgeMs: Long = LanDiscoveryProtocol.DEFAULT_MAX_AGE_MS,
        nowMs: Long = System.currentTimeMillis(),
    ): List<DiscoveredDevice> {
        val cutoff = nowMs - maxAgeMs
        for (entry in devices.entries) {
            if (entry.value.lastSeenUtcMs < cutoff) {
                devices.remove(entry.key, entry.value)
            }
        }
        return devices.values
            .filter { it.lastSeenUtcMs >= cutoff }
            .sortedWith(compareByDescending<DiscoveredDevice> { it.lastSeenUtcMs }.thenBy { it.name.lowercase() })
    }

    override fun close() {
        running = false
        try {
            socket?.close()
        } catch (_: IOException) {
            // ignored
        }
        socket = null
        val worker = thread
        thread = null
        if (worker != null && worker !== Thread.currentThread()) {
            try {
                worker.join(1500)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            }
        }
    }

    companion object {
        private const val MAX_DEVICES = 128
    }
}
