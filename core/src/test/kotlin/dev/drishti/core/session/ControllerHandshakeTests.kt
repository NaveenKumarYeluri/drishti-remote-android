package dev.drishti.core.session

import dev.drishti.core.protocol.ControlMessage
import dev.drishti.core.protocol.ControlTypes
import dev.drishti.core.protocol.SessionPacket
import dev.drishti.core.protocol.SessionPacketCodec
import dev.drishti.core.transport.TransportFrame
import dev.drishti.core.transport.TransportKind
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest

class ControllerHandshakeTests {
    private fun transports(): Pair<MemoryTransport, MemoryTransport> {
        val controller = MemoryTransport()
        val host = MemoryTransport()
        controller.link(host)
        return controller to host
    }

    @Test
    fun successfulHandshakeReturnsEncryptedSession() = runTest {
        val (controllerTransport, hostTransport) = transports()
        val host = FakeHost(hostTransport, code = "ABCD-2345")
        host.start(this)

        val result = ControllerHandshake.connect(
            transport = controllerTransport,
            secret = "abcd-2345",
            authMode = ControlTypes.AUTH_CODE,
            controllerName = "  My Phone  ",
        )

        assertTrue(result.success, "Expected success but got ${result.errorCode}")
        assertNull(result.errorCode)
        assertEquals(false, result.viewOnly)
        assertEquals("My Phone", host.controllerName)
        val session = result.session
        assertNotNull(session)
        assertEquals(TransportKind.DirectTcp, session.transportKind)

        // Host -> controller encrypted control message.
        val info = ControlMessage(
            type = ControlTypes.SESSION_INFO,
            hostName = "Office PC",
            viewOnly = false,
            supportsClipboard = true,
        )
        hostTransport.sendBinary(host.channel!!.seal(SessionPacketCodec.encode(info)))
        val received = session.receive()
        assertIs<SessionPacket.Control>(received)
        assertEquals("Office PC", received.message.hostName)
        assertEquals(true, received.message.supportsClipboard)

        // Controller -> host encrypted control message.
        val hello = ControlMessage(
            type = ControlTypes.HELLO,
            name = "My Phone",
            version = "0.1.0",
            platform = "android",
        )
        session.sendControl(hello)
        val frame = hostTransport.receive()
        assertIs<TransportFrame.Binary>(frame)
        val decoded = SessionPacketCodec.decode(host.channel!!.open(frame.data))
        assertIs<SessionPacket.Control>(decoded)
        assertEquals("My Phone", decoded.message.name)
        assertEquals("android", decoded.message.platform)

        session.close()
        assertTrue(session.isClosed)
    }

    @Test
    fun wrongCodeFailsWithAuthFailed() = runTest {
        val (controllerTransport, hostTransport) = transports()
        FakeHost(hostTransport, code = "ABCD-2345").start(this)

        val result = ControllerHandshake.connect(
            controllerTransport,
            "WXYZ-6789",
            ControlTypes.AUTH_CODE,
            "Phone",
        )

        assertFalse(result.success)
        assertEquals(HandshakeErrors.AUTH_FAILED, result.errorCode)
        assertNull(result.session)
        assertEquals("The security code or password is incorrect.", HandshakeErrors.toUserMessage(result.errorCode))
    }

    @Test
    fun rejectedRequestReportsRejection() = runTest {
        val (controllerTransport, hostTransport) = transports()
        FakeHost(hostTransport, code = "ABCD2345", accept = false).start(this)

        val result = ControllerHandshake.connect(controllerTransport, "ABCD2345", ControlTypes.AUTH_CODE, "Phone")

        assertFalse(result.success)
        assertEquals(HandshakeErrors.REJECTED, result.errorCode)
        assertEquals("The remote user denied the connection request.", result.errorMessage)
    }

    @Test
    fun rejectedRequestPreservesApprovalTimeoutReason() = runTest {
        val (controllerTransport, hostTransport) = transports()
        FakeHost(
            hostTransport,
            code = "ABCD2345",
            accept = false,
            rejectReason = HandshakeErrors.APPROVAL_TIMEOUT,
        ).start(this)

        val result = ControllerHandshake.connect(controllerTransport, "ABCD2345", ControlTypes.AUTH_CODE, "Phone")

        assertFalse(result.success)
        assertEquals(HandshakeErrors.APPROVAL_TIMEOUT, result.errorCode)
        assertEquals("The remote user did not respond to the connection request in time.", result.errorMessage)
    }

    @Test
    fun requestedViewOnlyIsEchoedByHost() = runTest {
        val (controllerTransport, hostTransport) = transports()
        FakeHost(hostTransport, code = "ABCD2345").start(this)

        val result = ControllerHandshake.connect(
            controllerTransport,
            "ABCD2345",
            ControlTypes.AUTH_CODE,
            "Phone",
            viewOnly = true,
        )

        assertTrue(result.success)
        assertTrue(result.viewOnly)
        assertNotNull(result.session)
    }

    @Test
    fun negotiatedViewOnlyOverridesRequest() = runTest {
        val (controllerTransport, hostTransport) = transports()
        FakeHost(hostTransport, code = "ABCD2345", negotiateViewOnly = true).start(this)

        val result = ControllerHandshake.connect(
            controllerTransport,
            "ABCD2345",
            ControlTypes.AUTH_CODE,
            "Phone",
            viewOnly = false,
        )

        assertTrue(result.success)
        assertTrue(result.viewOnly)
    }

    @Test
    fun approvalTimeoutIsReported() = runTest {
        val (controllerTransport, hostTransport) = transports()
        FakeHost(hostTransport, code = "ABCD2345", sendApproval = false).start(this)

        val result = ControllerHandshake.connect(
            controllerTransport,
            "ABCD2345",
            ControlTypes.AUTH_CODE,
            "Phone",
            approvalTimeoutMs = 50L,
        )

        assertFalse(result.success)
        assertEquals(HandshakeErrors.APPROVAL_TIMEOUT, result.errorCode)
        assertNull(result.session)
    }

    @Test
    fun stalledHostTimesOut() = runTest {
        val (controllerTransport, _) = transports()

        val result = ControllerHandshake.connect(
            controllerTransport,
            "ABCD2345",
            ControlTypes.AUTH_CODE,
            "Phone",
            handshakeTimeoutMs = 50L,
        )

        assertFalse(result.success)
        assertEquals(HandshakeErrors.TIMEOUT, result.errorCode)
        assertNull(result.session)
    }

    @Test
    fun blankCodeFailsWithMissingCredentials() = runTest {
        val (controllerTransport, _) = transports()

        val result = ControllerHandshake.connect(controllerTransport, "  -  ", ControlTypes.AUTH_CODE, "Phone")

        assertFalse(result.success)
        assertEquals(HandshakeErrors.MISSING_CREDENTIALS, result.errorCode)
        assertEquals("Enter the security code or password.", result.errorMessage)
    }

    @Test
    fun closedTransportReportsConnectionClosed() = runTest {
        val (controllerTransport, hostTransport) = transports()
        hostTransport.close()

        val result = ControllerHandshake.connect(controllerTransport, "ABCD2345", ControlTypes.AUTH_CODE, "Phone")

        assertFalse(result.success)
        assertEquals(HandshakeErrors.CONNECTION_CLOSED, result.errorCode)
    }

    @Test
    fun invalidAuthModeIsRejected() {
        val controller = MemoryTransport()
        assertFailsWith<IllegalArgumentException> {
            runBlocking {
                ControllerHandshake.connect(controller, "ABCD2345", "token", "Phone")
            }
        }
    }

    @Test
    fun userMessagesMatchWindowsHost() {
        assertEquals(
            "The security code or password is incorrect.",
            HandshakeErrors.toUserMessage(HandshakeErrors.AUTH_FAILED),
        )
        assertEquals(
            "The remote user denied the connection request.",
            HandshakeErrors.toUserMessage(HandshakeErrors.REJECTED),
        )
        assertEquals(
            "The remote user did not respond to the connection request in time.",
            HandshakeErrors.toUserMessage(HandshakeErrors.APPROVAL_TIMEOUT),
        )
        assertEquals(
            "The remote device is not accepting connections right now.",
            HandshakeErrors.toUserMessage(HandshakeErrors.CONNECTIONS_DISABLED),
        )
        assertEquals(
            "Unattended access is not enabled on the remote device. Use its one-time code instead.",
            HandshakeErrors.toUserMessage(HandshakeErrors.UNATTENDED_DISABLED),
        )
        assertEquals(
            "The connection timed out. Check the address and network, then try again.",
            HandshakeErrors.toUserMessage(HandshakeErrors.TIMEOUT),
        )
        assertEquals(
            "The connection was closed before the session could start.",
            HandshakeErrors.toUserMessage(HandshakeErrors.CONNECTION_CLOSED),
        )
        assertEquals(
            "Enter the security code or password.",
            HandshakeErrors.toUserMessage(HandshakeErrors.MISSING_CREDENTIALS),
        )
        assertEquals(
            "The remote device is running an incompatible protocol version.",
            HandshakeErrors.toUserMessage(HandshakeErrors.VERSION_UNSUPPORTED),
        )
        assertEquals(
            "The remote device sent an unexpected response.",
            HandshakeErrors.toUserMessage(HandshakeErrors.PROTOCOL_ERROR),
        )
        assertEquals(
            "The connection could not be established.",
            HandshakeErrors.toUserMessage("something_else"),
        )
        assertEquals(
            "The connection could not be established.",
            HandshakeErrors.toUserMessage(null),
        )
    }
}
