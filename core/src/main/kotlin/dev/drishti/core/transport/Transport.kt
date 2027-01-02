package dev.drishti.core.transport

import java.io.IOException

enum class TransportKind {
    DirectTcp,
    Relay,
    DirectUdp,
}

sealed interface TransportFrame {
    data class Text(val value: String) : TransportFrame
    data class Binary(val data: ByteArray) : TransportFrame
}

/**
 * Byte transport used by the handshake and encrypted session. Direct TCP and relayed sessions
 * implement the same interface, so the handshake and session code never branch on the route.
 */
interface Transport {
    val kind: TransportKind

    /** Sends a UTF-8 text frame (used by the pre-session handshake). */
    suspend fun sendText(text: String)

    /** Sends a binary frame (used for encrypted session packets after the handshake). */
    suspend fun sendBinary(data: ByteArray)

    /** Waits for the next frame. Returns null when the peer closes the transport. */
    suspend fun receive(): TransportFrame?

    /** Closes the transport. Safe to call multiple times. */
    fun close()
}

/**
 * Metadata exposed by relay transports that can be upgraded to a direct UDP path before the
 * session handshake. Kept separate from [Transport] so legacy transports need not implement it.
 */
interface P2PRelayEndpoint {
    val supportsP2P: Boolean
    val udpReflectorPort: Int?
    val relayHost: String
}

/** Transport that can switch paths mid-session; listeners are notified when failover occurs. */
interface FailoverAwareTransport {
    var onSwitchedToFallback: (() -> Unit)?
}

/** UDP-backed transport whose packet token can be rotated to an SRP-derived token after authentication. */
interface RekeyableUdpTransport {
    fun rekeySessionToken(srpSessionKey: ByteArray)
}

/** A relay signaling or connection failure. Extends IOException so handshake code maps it to connection_closed. */
class RelayException(val code: String, message: String) : IOException(message)
