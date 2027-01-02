package dev.drishti.core.session

import dev.drishti.core.crypto.OneTimeCode
import dev.drishti.core.crypto.SecureChannel
import dev.drishti.core.crypto.SecureChannelException
import dev.drishti.core.crypto.Srp
import dev.drishti.core.crypto.SrpClientSession
import dev.drishti.core.protocol.ControlTypes
import dev.drishti.core.protocol.SessionPacket
import dev.drishti.core.transport.Transport
import dev.drishti.core.transport.TransportFrame
import java.io.IOException
import java.util.Base64
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

object HandshakeErrors {
    const val INVALID_REQUEST = "invalid_request"
    const val VERSION_UNSUPPORTED = "version_unsupported"
    const val CONNECTIONS_DISABLED = "connections_disabled"
    const val UNATTENDED_DISABLED = "unattended_disabled"
    const val AUTH_FAILED = "auth_failed"
    const val REJECTED = "rejected"
    const val APPROVAL_TIMEOUT = "approval_timeout"
    const val TIMEOUT = "timeout"
    const val PROTOCOL_ERROR = "protocol_error"
    const val CONNECTION_CLOSED = "connection_closed"
    const val MISSING_CREDENTIALS = "missing_credentials"

    fun toUserMessage(code: String?): String = when (code) {
        AUTH_FAILED -> "The security code or password is incorrect."
        REJECTED -> "The remote user denied the connection request."
        APPROVAL_TIMEOUT -> "The remote user did not respond to the connection request in time."
        CONNECTIONS_DISABLED -> "The remote device is not accepting connections right now."
        UNATTENDED_DISABLED -> "Unattended access is not enabled on the remote device. Use its one-time code instead."
        TIMEOUT -> "The connection timed out. Check the address and network, then try again."
        CONNECTION_CLOSED -> "The connection was closed before the session could start."
        MISSING_CREDENTIALS -> "Enter the security code or password."
        VERSION_UNSUPPORTED -> "The remote device is running an incompatible protocol version."
        PROTOCOL_ERROR -> "The remote device sent an unexpected response."
        else -> "The connection could not be established."
    }
}

data class ControllerHandshakeResult(
    val success: Boolean,
    val session: SecureSession? = null,
    val errorCode: String? = null,
    val errorMessage: String? = null,
    val viewOnly: Boolean = false,
) {
    companion object {
        fun fail(code: String, message: String? = null): ControllerHandshakeResult =
            ControllerHandshakeResult(
                success = false,
                errorCode = code,
                errorMessage = message ?: HandshakeErrors.toUserMessage(code),
            )
    }
}

/**
 * Controller side of the SRP-6a handshake carried over the pre-session text channel. The same
 * sequence is used for direct TCP and relayed sessions.
 */
/** Coarse handshake progress reported to callers that show connection progress in the UI. */
enum class ControllerHandshakeStage {
    /** SRP hello/challenge/proof exchange with the host. */
    Authenticating,

    /** Proof verified; waiting for the person at the host to accept or reject the request. */
    WaitingForApproval,
}

object ControllerHandshake {
    const val PROTOCOL_VERSION = 1
    const val DEFAULT_HANDSHAKE_TIMEOUT_MS = 20_000L
    const val DEFAULT_APPROVAL_TIMEOUT_MS = 90_000L

    private val json = Json

    private sealed interface PhaseOne {
        data class Success(val session: SecureSession) : PhaseOne
        data class Failure(val code: String, val message: String? = null) : PhaseOne
    }

    suspend fun connect(
        transport: Transport,
        secret: String,
        authMode: String,
        controllerName: String = "Controller",
        viewOnly: Boolean = false,
        handshakeTimeoutMs: Long = DEFAULT_HANDSHAKE_TIMEOUT_MS,
        approvalTimeoutMs: Long = DEFAULT_APPROVAL_TIMEOUT_MS,
        onStage: ((ControllerHandshakeStage) -> Unit)? = null,
    ): ControllerHandshakeResult {
        require(authMode == ControlTypes.AUTH_CODE || authMode == ControlTypes.AUTH_PASSWORD) {
            "Auth mode must be 'code' or 'password'."
        }
        val name = sanitizeName(controllerName)
        val normalizedSecret = if (authMode == ControlTypes.AUTH_CODE) OneTimeCode.normalize(secret) else secret
        if (normalizedSecret.isEmpty()) {
            return ControllerHandshakeResult.fail(HandshakeErrors.MISSING_CREDENTIALS)
        }

        var session: SecureSession? = null
        var handedOff = false
        try {
            notifyStage(onStage, ControllerHandshakeStage.Authenticating)
            val phaseOne = try {
                withTimeout(handshakeTimeoutMs) {
                    performHandshake(transport, normalizedSecret, authMode, name, viewOnly)
                }
            } catch (_: TimeoutCancellationException) {
                return ControllerHandshakeResult.fail(HandshakeErrors.TIMEOUT)
            } catch (_: IOException) {
                return ControllerHandshakeResult.fail(HandshakeErrors.CONNECTION_CLOSED)
            }

            when (phaseOne) {
                is PhaseOne.Failure -> return ControllerHandshakeResult.fail(phaseOne.code, phaseOne.message)
                is PhaseOne.Success -> session = phaseOne.session
            }
            val active = session ?: return ControllerHandshakeResult.fail(HandshakeErrors.PROTOCOL_ERROR)

            // Wait for host approval, encrypted under the fresh session keys.
            notifyStage(onStage, ControllerHandshakeStage.WaitingForApproval)
            val firstPacket = try {
                withTimeout(approvalTimeoutMs) { active.receive() }
            } catch (_: TimeoutCancellationException) {
                return ControllerHandshakeResult.fail(HandshakeErrors.APPROVAL_TIMEOUT)
            } catch (_: IOException) {
                return ControllerHandshakeResult.fail(HandshakeErrors.CONNECTION_CLOSED)
            } catch (_: SecureChannelException) {
                return ControllerHandshakeResult.fail(HandshakeErrors.CONNECTION_CLOSED)
            }

            if (firstPacket is SessionPacket.Control && firstPacket.message.type == ControlTypes.ACCEPTED) {
                handedOff = true
                return ControllerHandshakeResult(
                    success = true,
                    session = active,
                    viewOnly = firstPacket.message.viewOnly ?: false,
                )
            }

            val code = when {
                firstPacket is SessionPacket.Control && firstPacket.message.type == ControlTypes.REJECTED ->
                    firstPacket.message.reason?.takeIf { it.isNotBlank() } ?: HandshakeErrors.REJECTED
                firstPacket == null -> HandshakeErrors.CONNECTION_CLOSED
                else -> HandshakeErrors.PROTOCOL_ERROR
            }
            return ControllerHandshakeResult.fail(code)
        } catch (e: CancellationException) {
            throw e
        } finally {
            if (!handedOff) {
                session?.dispose()
            }
        }
    }

    private suspend fun performHandshake(
        transport: Transport,
        secret: String,
        authMode: String,
        controllerName: String,
        viewOnly: Boolean,
    ): PhaseOne {
        // 1. Say hello, ask for a challenge.
        sendJson(
            transport,
            buildJsonObject {
                put("t", "hello")
                put("v", PROTOCOL_VERSION)
                put("auth", authMode)
                put("name", controllerName)
                put("viewOnly", viewOnly)
                put("supportsAdpcmAudio", true)
                put("supportsP2PRekey", true)
                putJsonArray("supportedKdfs") {
                    for (kdf in Srp.SUPPORTED_KDFS) {
                        add(kdf)
                    }
                }
            },
        )

        val challengeText = receiveText(transport) ?: return PhaseOne.Failure(HandshakeErrors.CONNECTION_CLOSED)
        val challenge = parseObject(challengeText) ?: return PhaseOne.Failure(HandshakeErrors.PROTOCOL_ERROR)
        if (getString(challenge, "t") == "error") {
            return readWireError(challenge)
        }
        if (getString(challenge, "t") != "challenge") {
            return PhaseOne.Failure(HandshakeErrors.PROTOCOL_ERROR)
        }
        val salt = tryFromBase64(getString(challenge, "salt")) ?: return PhaseOne.Failure(HandshakeErrors.PROTOCOL_ERROR)
        val bBytes = tryFromBase64(getString(challenge, "b")) ?: return PhaseOne.Failure(HandshakeErrors.PROTOCOL_ERROR)
        val kdf = getString(challenge, "kdf") ?: Srp.KDF_SHA256_V1
        val kdfIterations = getInt(challenge, "kdfIterations") ?: 0
        if (kdf == Srp.KDF_PBKDF2_SHA256_V1 &&
            kdfIterations !in Srp.MIN_PBKDF2_ITERATIONS..Srp.MAX_PBKDF2_ITERATIONS
        ) {
            return PhaseOne.Failure(HandshakeErrors.PROTOCOL_ERROR)
        }

        // 2. Compute the proof.
        val clientSrp = SrpClientSession(Srp.DEFAULT_IDENTITY, secret)
        val m1 = try {
            clientSrp.computeProof(salt, bBytes, kdf, kdfIterations)
        } catch (_: IllegalArgumentException) {
            return PhaseOne.Failure(HandshakeErrors.PROTOCOL_ERROR)
        } catch (_: IllegalStateException) {
            return PhaseOne.Failure(HandshakeErrors.PROTOCOL_ERROR)
        }

        sendJson(
            transport,
            buildJsonObject {
                put("t", "proof")
                put("a", toBase64(clientSrp.A))
                put("m1", toBase64(m1))
            },
        )

        // 3. Check the host proof.
        val okText = receiveText(transport) ?: return PhaseOne.Failure(HandshakeErrors.CONNECTION_CLOSED)
        val okObj = parseObject(okText) ?: return PhaseOne.Failure(HandshakeErrors.PROTOCOL_ERROR)
        if (getString(okObj, "t") == "error") {
            return readWireError(okObj)
        }
        val m2 = tryFromBase64(getString(okObj, "m2"))
        if (getString(okObj, "t") != "ok" || m2 == null || !clientSrp.verifyHostProof(m2)) {
            return PhaseOne.Failure(HandshakeErrors.AUTH_FAILED)
        }

        val srpKey = clientSrp.sessionKey
        if (getBoolean(okObj, "p2pRekey") == true) {
            (transport as? dev.drishti.core.transport.RekeyableUdpTransport)?.rekeySessionToken(srpKey)
        }
        val (c2h, h2c) = Srp.deriveSessionKeys(srpKey)
        return PhaseOne.Success(SecureSession(transport, SecureChannel(c2h, h2c)))
    }

    private suspend fun sendJson(transport: Transport, payload: JsonObject) {
        transport.sendText(payload.toString())
    }

    private suspend fun receiveText(transport: Transport): String? {
        val frame = transport.receive()
        return if (frame is TransportFrame.Text) frame.value else null
    }

    private fun parseObject(text: String): JsonObject? {
        return try {
            json.parseToJsonElement(text) as? JsonObject
        } catch (_: Exception) {
            null
        }
    }

    private fun readWireError(obj: JsonObject): PhaseOne.Failure {
        val code = getString(obj, "code")?.takeIf { it.isNotBlank() } ?: HandshakeErrors.PROTOCOL_ERROR
        return PhaseOne.Failure(code, getString(obj, "message"))
    }

    private fun getString(obj: JsonObject, name: String): String? {
        val element = obj[name] as? JsonPrimitive ?: return null
        return if (element.isString) element.content else null
    }

    private fun getInt(obj: JsonObject, name: String): Int? {
        val element = obj[name] as? JsonPrimitive ?: return null
        return if (element.isString) null else element.intOrNull
    }

    private fun getBoolean(obj: JsonObject, name: String): Boolean? {
        val element = obj[name] as? JsonPrimitive ?: return null
        return element.booleanOrNull
    }

    private fun tryFromBase64(value: String?): ByteArray? {
        if (value.isNullOrEmpty()) {
            return null
        }
        return try {
            Base64.getDecoder().decode(value)
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    private fun toBase64(value: ByteArray): String = Base64.getEncoder().encodeToString(value)

    private fun notifyStage(onStage: ((ControllerHandshakeStage) -> Unit)?, stage: ControllerHandshakeStage) {
        try {
            onStage?.invoke(stage)
        } catch (_: Exception) {
            // Progress listeners must never break an authentication handshake.
        }
    }

    private fun sanitizeName(name: String?): String {
        if (name.isNullOrBlank()) {
            return "Controller"
        }
        val trimmed = name.trim()
        return if (trimmed.length <= 64) trimmed else trimmed.substring(0, 64)
    }
}
