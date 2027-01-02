package dev.drishti.core.session

import dev.drishti.core.crypto.OneTimeCode
import dev.drishti.core.crypto.SecureChannel
import dev.drishti.core.crypto.SecureChannelException
import dev.drishti.core.crypto.Srp
import dev.drishti.core.crypto.SrpHostSession
import dev.drishti.core.crypto.SrpVerifier
import dev.drishti.core.protocol.ControlMessage
import dev.drishti.core.protocol.ControlTypes
import dev.drishti.core.transport.Transport
import dev.drishti.core.transport.TransportFrame
import dev.drishti.core.transport.TransportKind
import java.io.IOException
import java.util.Base64
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/** Consent prompt details for an incoming controller before the session starts. */
data class HostConsentRequest(
    val controllerName: String,
    val viewOnly: Boolean,
    val authMode: String,
    val transportKind: TransportKind,
)

data class HostHandshakeResult(
    val success: Boolean,
    val session: SecureSession? = null,
    val errorCode: String? = null,
    val errorMessage: String? = null,
    val controllerName: String = "",
    val viewOnly: Boolean = false,
    val authMode: String = ControlTypes.AUTH_CODE,
    val supportsAdpcmAudio: Boolean = false,
) {
    companion object {
        fun fail(code: String, message: String? = null): HostHandshakeResult =
            HostHandshakeResult(success = false, errorCode = code, errorMessage = message)
    }
}

/**
 * Host side of the SRP-6a handshake carried over the pre-session text channel. Supports attended
 * sessions with a one-time code plus an approval callback, and optional unattended password
 * sessions backed by a stored [SrpVerifier] (password connections skip the approval prompt and
 * fail with `unattended_disabled` when no verifier is configured).
 */
object HostHandshake {
    const val PROTOCOL_VERSION = 1
    const val DEFAULT_HANDSHAKE_TIMEOUT_MS = 20_000L
    const val DEFAULT_APPROVAL_TIMEOUT_MS = 60_000L

    private val json = Json

    suspend fun accept(
        transport: Transport,
        oneTimeCode: String,
        approve: suspend (HostConsentRequest) -> Boolean,
        unattendedVerifier: SrpVerifier? = null,
        handshakeTimeoutMs: Long = DEFAULT_HANDSHAKE_TIMEOUT_MS,
        approvalTimeoutMs: Long = DEFAULT_APPROVAL_TIMEOUT_MS,
    ): HostHandshakeResult {
        val normalizedCode = OneTimeCode.normalize(oneTimeCode)
        if (normalizedCode.isEmpty() && unattendedVerifier == null) {
            closeQuietly(transport)
            return HostHandshakeResult.fail(HandshakeErrors.CONNECTIONS_DISABLED, "Hosting is not accepting connections.")
        }

        var session: SecureSession? = null
        var handedOff = false
        try {
            val helloResult = try {
                withTimeout(handshakeTimeoutMs) { readHello(transport) }
            } catch (_: TimeoutCancellationException) {
                return HostHandshakeResult.fail(HandshakeErrors.TIMEOUT)
            } catch (_: IOException) {
                return HostHandshakeResult.fail(HandshakeErrors.CONNECTION_CLOSED)
            }

            val hello = when (helloResult) {
                is HelloResult.Failure -> return helloResult.result
                is HelloResult.Success -> helloResult.hello
            }
            if (hello.version != PROTOCOL_VERSION) {
                sendWireError(transport, HandshakeErrors.VERSION_UNSUPPORTED, "Unsupported protocol version.")
                return HostHandshakeResult.fail(
                    HandshakeErrors.VERSION_UNSUPPORTED,
                    "The controller uses an incompatible protocol version.",
                )
            }
            val isPassword = hello.authMode == ControlTypes.AUTH_PASSWORD
            if (hello.authMode != ControlTypes.AUTH_CODE && !isPassword) {
                sendWireError(transport, HandshakeErrors.INVALID_REQUEST, HandshakeErrors.toUserMessage(HandshakeErrors.INVALID_REQUEST))
                return HostHandshakeResult.fail(HandshakeErrors.INVALID_REQUEST).copy(controllerName = hello.controllerName)
            }
            if (isPassword && unattendedVerifier == null) {
                sendWireError(
                    transport,
                    HandshakeErrors.UNATTENDED_DISABLED,
                    HandshakeErrors.toUserMessage(HandshakeErrors.UNATTENDED_DISABLED),
                )
                return HostHandshakeResult.fail(HandshakeErrors.UNATTENDED_DISABLED)
                    .copy(controllerName = hello.controllerName)
            }

            val requiresApproval = !isPassword
            val verifier = if (isPassword) {
                val configured = unattendedVerifier!!
                if (configured.kdf == Srp.KDF_PBKDF2_SHA256_V1 &&
                    Srp.KDF_PBKDF2_SHA256_V1 !in hello.supportedKdfs
                ) {
                    sendWireError(
                        transport,
                        HandshakeErrors.VERSION_UNSUPPORTED,
                        "Please update your client to connect with this host's unattended password.",
                    )
                    return HostHandshakeResult.fail(
                        HandshakeErrors.VERSION_UNSUPPORTED,
                        "Please update your client to connect with this host's unattended password.",
                    ).copy(controllerName = hello.controllerName, authMode = hello.authMode)
                }
                configured
            } else {
                if (normalizedCode.isEmpty()) {
                    sendWireError(
                        transport,
                        HandshakeErrors.CONNECTIONS_DISABLED,
                        HandshakeErrors.toUserMessage(HandshakeErrors.CONNECTIONS_DISABLED),
                    )
                    return HostHandshakeResult.fail(HandshakeErrors.CONNECTIONS_DISABLED)
                        .copy(controllerName = hello.controllerName)
                }
                Srp.createVerifier(Srp.DEFAULT_IDENTITY, normalizedCode)
            }
            val srp = try {
                SrpHostSession(verifier)
            } catch (_: Exception) {
                sendWireError(
                    transport,
                    HandshakeErrors.CONNECTIONS_DISABLED,
                    "Host credentials are invalid.",
                )
                return HostHandshakeResult.fail(HandshakeErrors.CONNECTIONS_DISABLED)
                    .copy(controllerName = hello.controllerName)
            }
            try {
                transport.sendText(
                    buildJsonObject {
                        put("t", "challenge")
                        put("salt", Base64.getEncoder().encodeToString(srp.salt))
                        put("b", Base64.getEncoder().encodeToString(srp.B))
                        if (verifier.kdf == Srp.KDF_PBKDF2_SHA256_V1) {
                            put("kdf", verifier.kdf)
                            put("kdfIterations", verifier.kdfIterations)
                        }
                    }.toString(),
                )
            } catch (_: IOException) {
                return HostHandshakeResult.fail(HandshakeErrors.CONNECTION_CLOSED)
                    .copy(controllerName = hello.controllerName)
            }

            val proof = try {
                withTimeout(handshakeTimeoutMs) { readProof(transport) }
            } catch (_: TimeoutCancellationException) {
                return HostHandshakeResult.fail(HandshakeErrors.TIMEOUT)
            } catch (_: IOException) {
                return HostHandshakeResult.fail(HandshakeErrors.CONNECTION_CLOSED)
            }
            if (proof == null || !srp.verifyClientProof(proof.a, proof.m1)) {
                sendWireError(transport, HandshakeErrors.AUTH_FAILED, "Authentication failed.")
                return HostHandshakeResult.fail(HandshakeErrors.AUTH_FAILED)
                    .copy(controllerName = hello.controllerName, authMode = hello.authMode)
            }

            val shouldRekeyP2P = hello.supportsP2PRekey &&
                transport is dev.drishti.core.transport.RekeyableUdpTransport
            try {
                transport.sendText(
                    buildJsonObject {
                        put("t", "ok")
                        put("m2", Base64.getEncoder().encodeToString(srp.hostEvidence))
                        if (shouldRekeyP2P) {
                            put("p2pRekey", true)
                        }
                    }.toString(),
                )
            } catch (_: IOException) {
                return HostHandshakeResult.fail(HandshakeErrors.CONNECTION_CLOSED)
                    .copy(controllerName = hello.controllerName)
            }
            val srpKey = srp.sessionKey
            if (shouldRekeyP2P) {
                (transport as? dev.drishti.core.transport.RekeyableUdpTransport)?.rekeySessionToken(srpKey)
            }
            val (c2h, h2c) = Srp.deriveSessionKeys(srpKey)
            val hostChannel = SecureChannel(h2c, c2h)
            val active = SecureSession(transport, hostChannel)
            session = active

            if (requiresApproval) {
                val consent = HostConsentRequest(
                    controllerName = hello.controllerName,
                    viewOnly = hello.viewOnly,
                    authMode = hello.authMode,
                    transportKind = transport.kind,
                )
                val decision: Boolean? = try {
                    withTimeoutOrNull(approvalTimeoutMs) { approve(consent) }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    false
                }
                if (decision != true) {
                    val reason = if (decision == null) HandshakeErrors.APPROVAL_TIMEOUT else HandshakeErrors.REJECTED
                    try {
                        active.sendControl(ControlMessage(type = ControlTypes.REJECTED, reason = reason))
                    } catch (_: Exception) {
                        // Best effort rejection; the transport closes below.
                    }
                    return HostHandshakeResult.fail(reason).copy(controllerName = hello.controllerName)
                }
            }

            val response = ControlMessage(type = ControlTypes.ACCEPTED, viewOnly = hello.viewOnly)
            try {
                active.sendControl(response)
            } catch (_: IOException) {
                return HostHandshakeResult.fail(HandshakeErrors.CONNECTION_CLOSED)
                    .copy(controllerName = hello.controllerName)
            } catch (_: SecureChannelException) {
                return HostHandshakeResult.fail(HandshakeErrors.CONNECTION_CLOSED)
                    .copy(controllerName = hello.controllerName)
            }
            handedOff = true
            (transport as? dev.drishti.core.transport.TcpTransport)?.let { tcp ->
                tcp.setReadTimeout(0)
                tcp.setMaxReceiveFrameBytes(dev.drishti.core.transport.TcpTransport.MAX_FRAME_BYTES)
            }
            return HostHandshakeResult(
                success = true,
                session = active,
                controllerName = hello.controllerName,
                viewOnly = hello.viewOnly,
                authMode = hello.authMode,
                supportsAdpcmAudio = hello.supportsAdpcmAudio,
            )
        } catch (e: CancellationException) {
            throw e
        } finally {
            if (!handedOff) {
                session?.dispose()
                closeQuietly(transport)
            }
        }
    }

    private data class Hello(
        val version: Int,
        val authMode: String,
        val controllerName: String,
        val viewOnly: Boolean,
        val supportsAdpcmAudio: Boolean,
        val supportsP2PRekey: Boolean,
        val supportedKdfs: Set<String>,
    )

    private data class Proof(val a: ByteArray, val m1: ByteArray)

    private sealed interface HelloResult {
        data class Success(val hello: Hello) : HelloResult
        data class Failure(val result: HostHandshakeResult) : HelloResult
    }

    private suspend fun readHello(transport: Transport): HelloResult {
        val text = receiveText(transport)
            ?: return HelloResult.Failure(HostHandshakeResult.fail(HandshakeErrors.CONNECTION_CLOSED))
        val obj = parseObject(text)
            ?: return HelloResult.Failure(HostHandshakeResult.fail(HandshakeErrors.PROTOCOL_ERROR))
        val type = string(obj, "t")
        if (type == "error") {
            val code = string(obj, "code") ?: HandshakeErrors.PROTOCOL_ERROR
            return HelloResult.Failure(HostHandshakeResult.fail(code, string(obj, "message")))
        }
        if (type != "hello") {
            sendWireError(transport, HandshakeErrors.INVALID_REQUEST, "Expected hello.")
            return HelloResult.Failure(HostHandshakeResult.fail(HandshakeErrors.INVALID_REQUEST))
        }
        val version = int(obj, "v") ?: 0
        val authMode = string(obj, "auth") ?: ""
        val controllerName = sanitizeName(string(obj, "name"))
        val viewOnly = boolean(obj, "viewOnly") ?: false
        val supportsAdpcmAudio = boolean(obj, "supportsAdpcmAudio") ?: false
        val supportsP2PRekey = boolean(obj, "supportsP2PRekey") ?: false
        val supportedKdfs = stringArray(obj, "supportedKdfs")
        return HelloResult.Success(
            Hello(
                version = version,
                authMode = authMode,
                controllerName = controllerName,
                viewOnly = viewOnly,
                supportsAdpcmAudio = supportsAdpcmAudio,
                supportsP2PRekey = supportsP2PRekey,
                supportedKdfs = supportedKdfs,
            ),
        )
    }

    private suspend fun readProof(transport: Transport): Proof? {
        val text = receiveText(transport) ?: return null
        val obj = parseObject(text) ?: return null
        if (string(obj, "t") != "proof") {
            return null
        }
        val a = tryFromBase64(string(obj, "a")) ?: return null
        val m1 = tryFromBase64(string(obj, "m1")) ?: return null
        if (m1.size != 32) {
            return null
        }
        return Proof(a, m1)
    }

    private suspend fun sendWireError(transport: Transport, code: String, message: String) {
        try {
            transport.sendText(
                buildJsonObject {
                    put("t", "error")
                    put("code", code)
                    put("message", message)
                }.toString(),
            )
        } catch (_: Exception) {
            // Best effort; the caller closes the transport.
        }
    }

    private suspend fun receiveText(transport: Transport): String? {
        val frame = transport.receive()
        return if (frame is TransportFrame.Text) frame.value else null
    }

    private fun parseObject(text: String): JsonObject? = try {
        json.parseToJsonElement(text).jsonObject
    } catch (_: Exception) {
        null
    }

    private fun string(obj: JsonObject, key: String): String? {
        val element = obj[key] as? JsonPrimitive ?: return null
        return if (element.isString) element.content else null
    }

    private fun int(obj: JsonObject, key: String): Int? {
        val element = obj[key] as? JsonPrimitive ?: return null
        return if (element.isString) null else element.intOrNull
    }

    private fun boolean(obj: JsonObject, key: String): Boolean? {
        val element = obj[key] as? JsonPrimitive ?: return null
        return element.booleanOrNull
    }

    private fun stringArray(obj: JsonObject, key: String): Set<String> {
        val array = obj[key] as? JsonArray ?: return emptySet()
        val result = HashSet<String>()
        for (item in array) {
            val primitive = item as? JsonPrimitive ?: continue
            if (primitive.isString && primitive.content.isNotBlank()) {
                result.add(primitive.content)
            }
        }
        return result
    }

    private fun tryFromBase64(value: String?): ByteArray? {
        if (value.isNullOrEmpty()) return null
        return try {
            Base64.getDecoder().decode(value)
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    private fun sanitizeName(name: String?): String {
        val trimmed = name?.trim().orEmpty()
        if (trimmed.isEmpty()) return "Controller"
        return if (trimmed.length <= 64) trimmed else trimmed.substring(0, 64)
    }

    private fun closeQuietly(transport: Transport) {
        try {
            transport.close()
        } catch (_: Exception) {
            // ignored
        }
    }
}
