package dev.drishti.core.protocol

import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ControlMessageTests {
    @Test
    fun serializesCamelCaseAndOmitsNulls() {
        val json = ControlMessageCodec.serialize(
            ControlMessage(type = ControlTypes.PING, id = 7, timestampMs = 1_700_000_000_000L),
        )
        assertTrue(json.contains("\"type\":\"ping\""))
        assertTrue(json.contains("\"id\":7"))
        assertTrue(json.contains("\"timestampMs\":1700000000000"))
        assertFalse(json.contains("reason"))
        assertFalse(json.contains("null"))

        val decoded = ControlMessageCodec.deserialize(json)
        assertNotNull(decoded)
        assertEquals(ControlTypes.PING, decoded.type)
        assertEquals(7, decoded.id)
        assertEquals(1_700_000_000_000L, decoded.timestampMs)
    }

    @Test
    fun decodesCaseInsensitiveKeys() {
        val decoded = ControlMessageCodec.deserialize(
            """{"Type":"session_info","HOSTNAME":"Office PC","ViewOnly":true,"SupportsClipboard":true,"protocolVersion":1}""",
        )
        assertNotNull(decoded)
        assertEquals(ControlTypes.SESSION_INFO, decoded.type)
        assertEquals("Office PC", decoded.hostName)
        assertEquals(true, decoded.viewOnly)
        assertEquals(true, decoded.supportsClipboard)
        assertEquals(1, decoded.protocolVersion)
    }

    @Test
    fun ignoresUnknownFields() {
        val decoded = ControlMessageCodec.deserialize(
            """{"type":"notice","message":"hello","level":"info","futureField":{"nested":[1,2,3]}}""",
        )
        assertNotNull(decoded)
        assertEquals("hello", decoded.message)
        assertEquals("info", decoded.level)
    }

    @Test
    fun decodesDisplaysAndSessionInfo() {
        val decoded = ControlMessageCodec.deserialize(
            """{"type":"session_info","hostName":"PC","platform":"windows","version":"0.1.0",""" +
                """"displays":[{"index":0,"name":"Primary","x":0,"y":0,"width":1920,"height":1080,"primary":true}],""" +
                """"supportsClipboard":true,"supportsFileTransfer":false,"viewOnly":false,"protocolVersion":1}""",
        )
        assertNotNull(decoded)
        val displays = decoded.displays
        assertNotNull(displays)
        assertEquals(1, displays.size)
        val display = displays[0]
        assertEquals(0, display.index)
        assertEquals("Primary", display.name)
        assertEquals(1920, display.width)
        assertEquals(1080, display.height)
        assertTrue(display.primary)
        assertEquals("Primary \u2014 1920\u00D71080", display.label)
        assertEquals(false, decoded.supportsFileTransfer)
    }

    @Test
    fun roundTripsInputAndFileFields() {
        val original = ControlMessage(
            type = ControlTypes.FILE_START,
            transferId = "00112233445566778899aabbccddeeff",
            fileName = "report.pdf",
            fileSize = 123_456L,
            nx = 0.25,
            ny = 0.75,
            button = MouseButtons.LEFT,
            down = true,
            vk = 0x41,
            extended = false,
            text = "héllo \u4E16\u754C",
            delta = 120,
            scale = 0.5,
            quality = 80,
            maxFps = 30,
            paused = false,
            display = 1,
        )
        val decoded = ControlMessageCodec.deserialize(ControlMessageCodec.serializeToUtf8(original))
        assertEquals(original, decoded)
    }

    @Test
    fun decodesAndSerializesSupportsAudio() {
        val decoded = ControlMessageCodec.deserialize("""{"Type":"session_info","SupportsAudio":true}""")
        assertNotNull(decoded)
        assertEquals(true, decoded.supportsAudio)

        val json = ControlMessageCodec.serialize(
            ControlMessage(type = ControlTypes.SESSION_INFO, supportsAudio = false),
        )
        assertTrue(json.contains("\"supportsAudio\":false"))
    }

    @Test
    fun malformedInputReturnsNull() {
        assertNull(ControlMessageCodec.deserialize("not json"))
        assertNull(ControlMessageCodec.deserialize("[1,2,3]"))
        assertNull(ControlMessageCodec.deserialize(""))
        assertNull(ControlMessageCodec.deserialize("""{"type":"ping","id":"not-a-number"}"""))
    }
}

class SessionPacketTests {
    @Test
    fun videoFrameRoundTrips() {
        val frame = VideoFramePacket(
            width = 1280,
            height = 720,
            x = 10,
            y = 20,
            frameId = 42,
            timestampMs = 1_700_000_000_000L,
            data = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 1, 2, 3),
        )
        val payload = frame.encode()
        assertEquals(VideoFramePacket.HEADER_SIZE + frame.data.size, payload.size)

        val decoded = VideoFramePacket.tryDecode(payload)
        assertNotNull(decoded)
        assertEquals(frame.width, decoded.width)
        assertEquals(frame.height, decoded.height)
        assertEquals(frame.x, decoded.x)
        assertEquals(frame.y, decoded.y)
        assertEquals(frame.format, decoded.format)
        assertEquals(frame.frameId, decoded.frameId)
        assertEquals(frame.timestampMs, decoded.timestampMs)
        assertContentEquals(frame.data, decoded.data)

        val packet = SessionPacketCodec.decode(SessionPacketCodec.encode(frame))
        assertIs<SessionPacket.Video>(packet)
        assertEquals(frame.frameId, packet.frame.frameId)
        assertContentEquals(frame.data, packet.frame.data)
    }

    @Test
    fun invalidVideoFramesAreRejected() {
        assertNull(VideoFramePacket.tryDecode(ByteArray(VideoFramePacket.HEADER_SIZE - 1)))
        assertFailsWith<IllegalArgumentException> { VideoFramePacket(width = 0, height = 10).encode() }
        assertFailsWith<IllegalArgumentException> { VideoFramePacket(width = 10, height = -1).encode() }
        assertFailsWith<UnsupportedOperationException> { VideoFramePacket(width = 1, height = 1, format = 1).encode() }

        val oversized = ByteArray(VideoFramePacket.HEADER_SIZE)
        java.nio.ByteBuffer.wrap(oversized).order(java.nio.ByteOrder.LITTLE_ENDIAN).putInt(0, 32769)
        assertNull(VideoFramePacket.tryDecode(oversized))
    }

    @Test
    fun controlPacketRoundTrips() {
        val message = ControlMessage(
            type = ControlTypes.SESSION_INFO,
            hostName = "Office PC",
            viewOnly = false,
            supportsClipboard = true,
            supportsFileTransfer = true,
        )
        val encoded = SessionPacketCodec.encode(message)
        assertEquals(PacketKind.Control.code.toByte(), encoded[0])
        val decoded = SessionPacketCodec.decode(encoded)
        assertIs<SessionPacket.Control>(decoded)
        assertEquals(message, decoded.message)
    }

    @Test
    fun clipboardPacketRoundTripsUtf8() {
        val text = "Hello \u4E16\u754C \uD83D\uDE80"
        val encoded = SessionPacketCodec.encodeClipboard(text)
        assertEquals(PacketKind.Clipboard.code.toByte(), encoded[0])
        val decoded = SessionPacketCodec.decode(encoded)
        assertIs<SessionPacket.ClipboardText>(decoded)
        assertEquals(text, decoded.text)
    }

    @Test
    fun clipboardImagePacketsValidatePngAndSize() {
        val png = byteArrayOf(
            0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 1, 2, 3,
        )
        val encoded = SessionPacketCodec.encodeClipboardImage(png)
        assertEquals(PacketKind.ClipboardImage.code.toByte(), encoded[0])
        val decoded = SessionPacketCodec.decode(encoded)
        assertIs<SessionPacket.ClipboardImage>(decoded)
        assertContentEquals(png, decoded.png)

        // Invalid payloads decode to null so the session skips them like unknown packets.
        val wrappedInvalid = byteArrayOf(PacketKind.ClipboardImage.code.toByte(), 1, 2, 3, 4, 5, 6, 7, 8, 9)
        assertNull(SessionPacketCodec.decode(wrappedInvalid))
        assertFailsWith<IllegalArgumentException> {
            SessionPacketCodec.encodeClipboardImage(byteArrayOf(1, 2, 3))
        }
    }

    @Test
    fun audioRulesMatchWireFormat() {
        assertEquals(48000, AudioRules.SAMPLE_RATE)
        assertEquals(2, AudioRules.CHANNELS)
        assertEquals(16, AudioRules.BITS_PER_SAMPLE)
        assertEquals(4, AudioRules.FRAME_BYTES)
        assertEquals(192_000, AudioRules.BYTES_PER_SECOND)
        assertEquals(20, AudioRules.CHUNK_MILLISECONDS)
        assertEquals(3840, AudioRules.CHUNK_BYTES)
        assertEquals(16 * 1024, AudioRules.MAX_CHUNK_BYTES)
        assertEquals(0, AudioRules.MIN_VOLUME)
        assertEquals(100, AudioRules.MAX_VOLUME)
        assertEquals(80, AudioRules.DEFAULT_VOLUME)
        assertTrue(AudioRules.isValidChunk(ByteArray(AudioRules.CHUNK_BYTES)))
        assertTrue(AudioRules.isValidChunk(ByteArray(AudioRules.MAX_CHUNK_BYTES)))
        assertFalse(AudioRules.isValidChunk(ByteArray(0)))
        assertFalse(AudioRules.isValidChunk(ByteArray(3)))
        assertFalse(AudioRules.isValidChunk(ByteArray(6)))
        assertFalse(AudioRules.isValidChunk(ByteArray(AudioRules.MAX_CHUNK_BYTES + AudioRules.FRAME_BYTES)))
    }

    @Test
    fun audioPacketsRoundTripAndValidatePcm() {
        val pcm = ByteArray(AudioRules.CHUNK_BYTES) { (it % 251).toByte() }
        val encoded = SessionPacketCodec.encodeAudio(pcm)
        assertEquals(6, PacketKind.Audio.code)
        assertEquals(PacketKind.Audio.code.toByte(), encoded[0])
        val decoded = SessionPacketCodec.decode(encoded)
        assertIs<SessionPacket.Audio>(decoded)
        assertContentEquals(pcm, decoded.pcm)

        val kind = PacketKind.Audio.code.toByte()
        assertNull(SessionPacketCodec.decode(byteArrayOf(kind)))
        assertNull(SessionPacketCodec.decode(byteArrayOf(kind, 1, 2, 3)))
        assertNull(SessionPacketCodec.decode(byteArrayOf(kind) + ByteArray(6)))
        assertNull(SessionPacketCodec.decode(byteArrayOf(kind) + ByteArray(AudioRules.MAX_CHUNK_BYTES + 4)))
        assertFailsWith<IllegalArgumentException> { SessionPacketCodec.encodeAudio(byteArrayOf(1, 2, 3)) }
        assertFailsWith<IllegalArgumentException> {
            SessionPacketCodec.encodeAudio(ByteArray(AudioRules.MAX_CHUNK_BYTES + 4))
        }
    }

    @Test
    fun unknownOrInvalidPacketsAreRejected() {
        assertNull(SessionPacketCodec.decode(ByteArray(0)))
        assertNull(SessionPacketCodec.decode(byteArrayOf(99, 1, 2, 3)))
        assertNull(SessionPacketCodec.decode(byteArrayOf(PacketKind.VideoFrame.code.toByte(), 1, 2)))
        assertNull(SessionPacketCodec.decode(byteArrayOf(PacketKind.Control.code.toByte()) + "not json".toByteArray()))
    }

    @Test
    fun fileChunkRoundTripsWithDotNetGuidOrder() {
        val id = UUID.fromString("00112233-4455-6677-8899-aabbccddeeff")
        val chunk = FileChunkPacket(
            transferId = id,
            offset = 65_536L,
            data = byteArrayOf(1, 2, 3, 4, 250.toByte()),
        )
        val encoded = chunk.encode()
        assertEquals(FileChunkPacket.HEADER_SIZE + chunk.data.size, encoded.size)
        assertContentEquals(
            byteArrayOf(
                0x33, 0x22, 0x11, 0x00, 0x55, 0x44, 0x77, 0x66,
                0x88.toByte(), 0x99.toByte(), 0xaa.toByte(), 0xbb.toByte(),
                0xcc.toByte(), 0xdd.toByte(), 0xee.toByte(), 0xff.toByte(),
            ),
            encoded.copyOfRange(0, 16),
        )

        val decoded = FileChunkPacket.tryDecode(encoded)
        assertNotNull(decoded)
        assertEquals(id, decoded.transferId)
        assertEquals(65_536L, decoded.offset)
        assertContentEquals(chunk.data, decoded.data)

        val packet = SessionPacketCodec.decode(SessionPacketCodec.encode(chunk))
        assertIs<SessionPacket.FileChunk>(packet)
        assertEquals(id, packet.chunk.transferId)
        assertContentEquals(chunk.data, packet.chunk.data)
    }

    @Test
    fun invalidFileChunksAreRejected() {
        val id = UUID.fromString("00112233-4455-6677-8899-aabbccddeeff")
        assertNull(FileChunkPacket.tryDecode(ByteArray(FileChunkPacket.HEADER_SIZE - 1)))
        // Header without data is rejected.
        assertNull(FileChunkPacket.tryDecode(FileChunkPacket(id, 0, ByteArray(0)).encode()))
        // Empty GUID is rejected.
        assertFailsWith<IllegalArgumentException> {
            FileChunkPacket(UUID(0L, 0L), 0, byteArrayOf(1)).encode()
        }
        // Negative offset is rejected.
        assertFailsWith<IllegalArgumentException> { FileChunkPacket(id, -1, byteArrayOf(1)).encode() }
        // Oversized chunk is rejected on decode.
        val tooBig = FileChunkPacket(id, 0, ByteArray(FileTransferRules.CHUNK_SIZE + 1)).encode()
        assertNull(FileChunkPacket.tryDecode(tooBig))
        // Zero GUID on the wire is rejected on decode.
        val zeroGuid = ByteArray(FileChunkPacket.HEADER_SIZE + 1)
        zeroGuid[FileChunkPacket.HEADER_SIZE] = 1
        assertNull(FileChunkPacket.tryDecode(zeroGuid))
    }
}

class UuidWireTests {
    @Test
    fun dotNetLayoutMatchesKnownExample() {
        val id = UUID.fromString("00112233-4455-6677-8899-aabbccddeeff")
        val expected = byteArrayOf(
            0x33, 0x22, 0x11, 0x00, 0x55, 0x44, 0x77, 0x66,
            0x88.toByte(), 0x99.toByte(), 0xaa.toByte(), 0xbb.toByte(),
            0xcc.toByte(), 0xdd.toByte(), 0xee.toByte(), 0xff.toByte(),
        )
        assertContentEquals(expected, UuidWire.toDotNetBytes(id))
        assertEquals(id, UuidWire.fromDotNetBytes(expected))
    }

    @Test
    fun roundTripsArbitraryUuids() {
        repeat(50) {
            val id = UUID.randomUUID()
            assertEquals(id, UuidWire.fromDotNetBytes(UuidWire.toDotNetBytes(id)))
        }
    }

    @Test
    fun hex32Helpers() {
        val id = UUID.fromString("00112233-4455-6677-8899-aabbccddeeff")
        assertEquals(id, UuidWire.fromHex32("00112233445566778899aabbccddeeff"))
        assertEquals(id, UuidWire.fromHex32("00112233-4455-6677-8899-aabbccddeeff"))
        assertEquals("00112233445566778899aabbccddeeff", UuidWire.toHex32(id))
        assertFailsWith<IllegalArgumentException> { UuidWire.fromHex32("1234") }
        assertFailsWith<IllegalArgumentException> { UuidWire.fromHex32("zz112233445566778899aabbccddeeff") }
    }
}

class FileTransferRulesTests {
    @Test
    fun resumeKeyIsLowercaseSha256AndValidated() {
        val hello = "hello".toByteArray()
        val key = FileTransferRules.computeResumeKey(java.io.ByteArrayInputStream(hello))
        assertEquals(
            "2cf24dba5fb0a30e26e83b2ac5b9e29e1b161e5c1fa7425e73043362938b9824",
            key,
        )
        assertEquals(key, FileTransferRules.tryValidateResumeKey("  ${key.uppercase()}  "))
        assertNull(FileTransferRules.tryValidateResumeKey(null))
        assertNull(FileTransferRules.tryValidateResumeKey(""))
        assertNull(FileTransferRules.tryValidateResumeKey("abc"))
        assertNull(FileTransferRules.tryValidateResumeKey("g".repeat(64)))
        assertNull(FileTransferRules.tryValidateResumeKey("a".repeat(63)))
        assertNull(FileTransferRules.tryValidateResumeKey("a".repeat(65)))
    }

    @Test
    fun keepsPlainNames() {
        assertEquals("report.pdf", FileTransferRules.sanitizeFileName("report.pdf"))
        assertEquals("hello", FileTransferRules.sanitizeFileName("  hello  "))
        assertEquals("résumé.pdf", FileTransferRules.sanitizeFileName("résumé.pdf"))
    }

    @Test
    fun stripsDirectoryComponents() {
        assertEquals("photo.png", FileTransferRules.sanitizeFileName("C:\\Users\\me\\Desktop\\photo.png"))
        assertEquals("passwd", FileTransferRules.sanitizeFileName("../../etc/passwd"))
        assertEquals("evil.txt", FileTransferRules.sanitizeFileName("/tmp/evil.txt"))
    }

    @Test
    fun replacesInvalidAndControlCharacters() {
        assertEquals("g_h_i_j.txt", FileTransferRules.sanitizeFileName("a<b>c:d\"e/f\\g|h?i*j.txt"))
        assertEquals("a_b.txt", FileTransferRules.sanitizeFileName("a\u0001b.txt"))
        assertEquals("name", FileTransferRules.sanitizeFileName("name. . "))
    }

    @Test
    fun rejectsEmptyAndDotNames() {
        assertEquals("", FileTransferRules.sanitizeFileName(null))
        assertEquals("", FileTransferRules.sanitizeFileName(""))
        assertEquals("", FileTransferRules.sanitizeFileName("   "))
        assertEquals("", FileTransferRules.sanitizeFileName("."))
        assertEquals("", FileTransferRules.sanitizeFileName(".."))
        assertEquals("", FileTransferRules.sanitizeFileName("..."))
        assertEquals("", FileTransferRules.sanitizeFileName("folder/"))
    }

    @Test
    fun prefixesWindowsReservedDeviceNames() {
        assertEquals("_CON.txt", FileTransferRules.sanitizeFileName("CON.txt"))
        assertEquals("_nul", FileTransferRules.sanitizeFileName("nul"))
        assertEquals("_COM1", FileTransferRules.sanitizeFileName("COM1"))
        assertEquals("_lpt9.log", FileTransferRules.sanitizeFileName("lpt9.log"))
        assertEquals("console.txt", FileTransferRules.sanitizeFileName("console.txt"))
        assertEquals("COM0.txt", FileTransferRules.sanitizeFileName("COM0.txt"))
    }

    @Test
    fun truncatesLongNamesKeepingExtension() {
        val longName = "a".repeat(200) + ".txt"
        val sanitized = FileTransferRules.sanitizeFileName(longName)
        assertEquals(FileTransferRules.MAX_FILE_NAME_LENGTH, sanitized.length)
        assertTrue(sanitized.endsWith(".txt"))
        assertEquals("a".repeat(116) + ".txt", sanitized)

        val longExtension = "a".repeat(150) + "." + "b".repeat(20)
        val withoutExtension = FileTransferRules.sanitizeFileName(longExtension)
        assertEquals(FileTransferRules.MAX_FILE_NAME_LENGTH, withoutExtension.length)
        assertFalse(withoutExtension.contains('.'))
    }
}

class SignalingTests {
    @Test
    fun signalMessageSerializesCamelCaseAndOmitsNulls() {
        val json = SignalMessageCodec.serialize(
            SignalMessage(
                type = SignalTypes.CONNECT,
                requestId = "req1",
                targetId = "123456789",
                controllerName = "Phone",
            ),
        )
        assertTrue(json.contains("\"type\":\"connect\""))
        assertTrue(json.contains("\"requestId\":\"req1\""))
        assertTrue(json.contains("\"targetId\":\"123456789\""))
        assertTrue(json.contains("\"controllerName\":\"Phone\""))
        assertFalse(json.contains("sessionId"))
        assertFalse(json.contains("null"))
    }

    @Test
    fun signalMessageDecodesCaseInsensitiveKeys() {
        val message = SignalMessageCodec.deserialize(
            """{"Type":"session_created","RequestID":"r1","SessionID":"00112233445566778899aabbccddeeff","HOSTNAME":"Office PC"}""",
        )
        assertNotNull(message)
        assertEquals(SignalTypes.SESSION_CREATED, message.type)
        assertEquals("r1", message.requestId)
        assertEquals("00112233445566778899aabbccddeeff", message.sessionId)
        assertEquals("Office PC", message.hostName)
        assertNull(SignalMessageCodec.deserialize("not json"))
        assertNull(SignalMessageCodec.deserialize("[]"))
    }

    @Test
    fun relayFramingWrapsDotNetGuidAndPayload() {
        val sessionId = UUID.fromString("00112233-4455-6677-8899-aabbccddeeff")
        val payload = byteArrayOf(9, 8, 7, 6)
        val frame = RelayFraming.wrap(sessionId, payload)
        assertEquals(16 + payload.size, frame.size)
        assertEquals(0x33.toByte(), frame[0])
        assertEquals(0x88.toByte(), frame[8])

        val unwrapped = RelayFraming.tryUnwrap(frame)
        assertNotNull(unwrapped)
        assertEquals(sessionId, unwrapped.sessionId)
        assertContentEquals(payload, unwrapped.payload)
        assertNull(RelayFraming.tryUnwrap(ByteArray(15)))
    }
}
