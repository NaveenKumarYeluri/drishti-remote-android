package dev.drishti.core.transport

import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetSocketAddress

/**
 * Broadcasts LAN discovery announcements for the Android host every
 * [LanDiscoveryProtocol.ANNOUNCE_INTERVAL_MS] using the same JSON packet shape as the Windows
 * host. Pure JVM; on Android hold a `WifiManager.MulticastLock` while this is running so
 * multicast delivery works.
 */
class LanDiscoveryAnnouncer(
    private val deviceId: String,
    private val name: String,
    private val directPort: Int,
    private val platform: String = "android",
    private val version: String = "0.1.0",
    private val udpPort: Int = LanDiscoveryProtocol.DEFAULT_UDP_PORT,
    private val intervalMs: Long = LanDiscoveryProtocol.ANNOUNCE_INTERVAL_MS,
) : AutoCloseable {
    @Volatile
    private var running = false

    private var socket: DatagramSocket? = null
    private var thread: Thread? = null

    val isRunning: Boolean
        get() = running

    internal fun announcementBytes(): ByteArray =
        DiscoveryPacketCodec.encode(
            DiscoveryPacket(
                magic = LanDiscoveryProtocol.MAGIC,
                deviceId = deviceId,
                name = name.trim().ifEmpty { "Android device" }.take(64),
                platform = platform.trim().ifEmpty { "android" },
                directPort = directPort,
                version = version.trim().ifEmpty { "0.1.0" },
            ),
        )

    fun start() {
        if (running) {
            return
        }
        require(deviceId.length in 3..32) { "Device ID must be 3..32 characters." }
        require(directPort in 1..65535) { "Direct port must be between 1 and 65535." }
        require(udpPort in 1..65535) { "Discovery UDP port must be between 1 and 65535." }
        val datagramSocket = try {
            DatagramSocket().apply { broadcast = true }
        } catch (e: IOException) {
            throw IOException("Could not open LAN discovery announcer.", e)
        }
        socket = datagramSocket
        running = true
        thread = Thread({ sendLoop(datagramSocket) }, "drishti-lan-announcer").apply {
            isDaemon = true
            start()
        }
    }

    private fun sendLoop(datagramSocket: DatagramSocket) {
        val payload = announcementBytes()
        val targets = listOf(
            InetSocketAddress(LanDiscoveryProtocol.MULTICAST_GROUP, udpPort),
            InetSocketAddress("255.255.255.255", udpPort),
            InetSocketAddress("127.0.0.1", udpPort),
        )
        while (running) {
            for (target in targets) {
                try {
                    val packet = DatagramPacket(payload, payload.size, target.address, target.port)
                    datagramSocket.send(packet)
                } catch (_: Exception) {
                    // A missing network/interface must not stop announcements on the others.
                }
            }
            try {
                Thread.sleep(intervalMs.coerceAtLeast(50L))
            } catch (_: InterruptedException) {
                if (!running) {
                    return
                }
                Thread.currentThread().interrupt()
                return
            }
        }
    }

    override fun close() {
        running = false
        try {
            socket?.close()
        } catch (_: Exception) {
            // ignored
        }
        socket = null
        val worker = thread
        thread = null
        if (worker != null && worker !== Thread.currentThread()) {
            try {
                worker.join(1500L)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            }
        }
    }
}
