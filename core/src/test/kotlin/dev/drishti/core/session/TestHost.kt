package dev.drishti.core.session

import dev.drishti.core.crypto.OneTimeCode
import dev.drishti.core.crypto.SecureChannel
import dev.drishti.core.crypto.Srp
import dev.drishti.core.crypto.SrpHostSession
import dev.drishti.core.protocol.ControlMessage
import dev.drishti.core.protocol.ControlTypes
import dev.drishti.core.protocol.FileChunkPacket
import dev.drishti.core.protocol.SessionPacket
import dev.drishti.core.protocol.SessionPacketCodec
import dev.drishti.core.protocol.VideoFramePacket
import dev.drishti.core.transport.Transport
import dev.drishti.core.transport.TransportFrame
import dev.drishti.core.transport.TransportKind
import java.io.IOException
import java.util.Base64
import kotlin.test.assertEquals
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/** In-memory bidirectional transport used to test the handshake and session without sockets. */
internal class MemoryTransport : Transport {
    override val kind: TransportKind = TransportKind.DirectTcp
    private val inbox = Channel<TransportFrame>(Channel.UNLIMITED)
    private var peer: MemoryTransport? = null

    @Volatile
    var closed: Boolean = false
        private set

    fun link(other: MemoryTransport) {
        peer = other
        other.peer = this
    }

    override suspend fun sendText(text: String) = send(TransportFrame.Text(text))

    override suspend fun sendBinary(data: ByteArray) = send(TransportFrame.Binary(data))

    private fun send(frame: TransportFrame) {
        val target = peer ?: throw IOException("Transport is not linked.")
        if (closed || target.closed) {
            throw IOException("Transport is closed.")
        }
        target.inbox.trySend(frame)
    }

    override suspend fun receive(): TransportFrame? =
        inbox.receiveCatching().getOrNull()

    override fun close() {
        closed = true
        inbox.close()
        peer?.let { other ->
            other.closed = true
            other.inbox.close()
        }
    }
}

/** Minimal host that mirrors the Windows host handshake (and optionally the session loop). */
internal class FakeHost(
    val transport: Transport,
    private val code: String,
    private val accept: Boolean = true,
    private val rejectReason: String? = null,
    private val negotiateViewOnly: Boolean? = null,
    private val sendApproval: Boolean = true,
) {
    var channel: SecureChannel? = null
        private set

    var controllerName: String? = null
        private set

    var hello: ControlMessage? = null
        private set

    var disconnectReason: String? = null
        private set

    var pingCount: Int = 0
        private set

    val receivedControls = Channel<ControlMessage>(Channel.UNLIMITED)

    /** Runs only the SRP handshake and the host approval response. */
    fun start(scope: CoroutineScope): Job = scope.launch {
        performHandshake()
    }

    /** Runs the handshake, then answers the controller hello with [sessionInfo] and serves the session. */
    fun startSessionHost(
        scope: CoroutineScope,
        sessionInfo: ControlMessage,
        respondToPing: Boolean = true,
    ): Job = scope.launch {
        if (!performHandshake()) return@launch
        val helloPacket = receivePacket() as? SessionPacket.Control ?: return@launch
        if (helloPacket.message.type != ControlTypes.HELLO) return@launch
        hello = helloPacket.message
        sendControl(sessionInfo)
        loop@ while (true) {
            val packet = receivePacket() ?: break@loop
            if (packet !is SessionPacket.Control) continue
            when (packet.message.type) {
                ControlTypes.PING -> {
                    pingCount++
                    if (respondToPing) {
                        sendControl(
                            ControlMessage(
                                type = ControlTypes.PONG,
                                id = packet.message.id,
                                timestampMs = packet.message.timestampMs,
                                hostTimeMs = 1L,
                            ),
                        )
                    }
                }
                ControlTypes.DISCONNECT -> {
                    disconnectReason = packet.message.reason
                    break@loop
                }
                else -> receivedControls.trySend(packet.message)
            }
        }
    }

    /** Runs the handshake, reads the controller hello, and sends [error] instead of session_info. */
    fun startSessionHostWithError(scope: CoroutineScope, error: ControlMessage): Job = scope.launch {
        if (!performHandshake()) return@launch
        val helloPacket = receivePacket() as? SessionPacket.Control ?: return@launch
        hello = helloPacket.message
        sendControl(error)
    }

    /** Runs the handshake, reads the controller hello, and never sends session_info. */
    fun startSessionHostWithoutInfo(scope: CoroutineScope): Job = scope.launch {
        if (!performHandshake()) return@launch
        val helloPacket = receivePacket() as? SessionPacket.Control ?: return@launch
        hello = helloPacket.message
    }

    suspend fun sendControl(message: ControlMessage) {
        sendPacket(SessionPacketCodec.encode(message))
    }

    suspend fun sendVideo(frame: VideoFramePacket) {
        sendPacket(SessionPacketCodec.encode(frame))
    }

    suspend fun sendClipboard(text: String) {
        sendPacket(SessionPacketCodec.encodeClipboard(text))
    }

    suspend fun sendClipboardImage(png: ByteArray) {
        sendPacket(SessionPacketCodec.encodeClipboardImage(png))
    }

    suspend fun sendFileChunk(chunk: FileChunkPacket) {
        sendPacket(SessionPacketCodec.encode(chunk))
    }

    suspend fun sendAudio(pcm: ByteArray) {
        sendPacket(SessionPacketCodec.encodeAudio(pcm))
    }

    suspend fun sendMicrophoneAudio(pcm: ByteArray) {
        sendPacket(SessionPacketCodec.encodeMicrophoneAudio(pcm))
    }

    suspend fun sendMicrophoneAudioAdpcm(adpcm: ByteArray) {
        sendPacket(SessionPacketCodec.encodeMicrophoneAudioAdpcm(adpcm))
    }

    private suspend fun sendPacket(plaintext: ByteArray) {
        val hostChannel = channel ?: throw IOException("Handshake has not completed.")
        transport.sendBinary(hostChannel.seal(plaintext))
    }

    suspend fun receivePacket(): SessionPacket? {
        val frame = transport.receive() as? TransportFrame.Binary ?: return null
        val hostChannel = channel ?: return null
        return SessionPacketCodec.decode(hostChannel.open(frame.data))
    }

    private suspend fun performHandshake(): Boolean {
        val helloText = (transport.receive() as? TransportFrame.Text)?.value ?: return false
        val helloJson = Json.parseToJsonElement(helloText).jsonObject
        assertEquals("hello", helloJson.getValue("t").jsonPrimitive.content)
        assertEquals(1, helloJson.getValue("v").jsonPrimitive.int)
        assertEquals(ControlTypes.AUTH_CODE, helloJson.getValue("auth").jsonPrimitive.content)
        controllerName = helloJson.getValue("name").jsonPrimitive.content
        val requestedViewOnly = helloJson["viewOnly"]?.jsonPrimitive?.booleanOrNull ?: false

        val verifier = Srp.createVerifier(Srp.DEFAULT_IDENTITY, OneTimeCode.normalize(code))
        val host = SrpHostSession(verifier)
        transport.sendText(
            buildJsonObject {
                put("t", "challenge")
                put("salt", Base64.getEncoder().encodeToString(host.salt))
                put("b", Base64.getEncoder().encodeToString(host.B))
            }.toString(),
        )

        val proofText = (transport.receive() as? TransportFrame.Text)?.value ?: return false
        val proof = Json.parseToJsonElement(proofText).jsonObject
        assertEquals("proof", proof.getValue("t").jsonPrimitive.content)
        val a = Base64.getDecoder().decode(proof.getValue("a").jsonPrimitive.content)
        val m1 = Base64.getDecoder().decode(proof.getValue("m1").jsonPrimitive.content)
        if (!host.verifyClientProof(a, m1)) {
            transport.sendText(
                buildJsonObject {
                    put("t", "error")
                    put("code", HandshakeErrors.AUTH_FAILED)
                    put("message", "Authentication failed.")
                }.toString(),
            )
            transport.close()
            return false
        }

        transport.sendText(
            buildJsonObject {
                put("t", "ok")
                put("m2", Base64.getEncoder().encodeToString(host.hostEvidence))
            }.toString(),
        )
        val (c2h, h2c) = Srp.deriveSessionKeys(host.sessionKey)
        val hostChannel = SecureChannel(h2c, c2h)
        channel = hostChannel
        if (!sendApproval) {
            return true
        }
        val response = if (accept) {
            ControlMessage(type = ControlTypes.ACCEPTED, viewOnly = negotiateViewOnly ?: requestedViewOnly)
        } else {
            ControlMessage(type = ControlTypes.REJECTED, reason = rejectReason)
        }
        transport.sendBinary(hostChannel.seal(SessionPacketCodec.encode(response)))
        return true
    }
}
