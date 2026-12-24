package dev.drishti.core.protocol

import java.io.File
import java.io.RandomAccessFile
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ClipboardRulesTests {
    private val tempDirs = mutableListOf<File>()

    @AfterTest
    fun cleanup() {
        tempDirs.forEach { it.deleteRecursively() }
        tempDirs.clear()
    }

    private fun tempDir(): File =
        Files.createTempDirectory("drishti-clipboard-rules").toFile().also { tempDirs += it }

    private fun pngBytes(vararg tail: Byte): ByteArray =
        byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, *tail)

    @Test
    fun validImageRequiresPngSignatureAndSizeLimit() {
        assertTrue(ClipboardRules.isValidImage(pngBytes(1, 2, 3)))
        assertFalse(ClipboardRules.isValidImage(null))
        assertFalse(ClipboardRules.isValidImage(ByteArray(0)))
        assertFalse(ClipboardRules.isValidImage(byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8, 9)))
        assertFalse(
            ClipboardRules.isValidImage(
                byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0B),
            ),
        )
        val oversized = ByteArray(ClipboardRules.MAX_IMAGE_BYTES + 1)
        pngBytes().copyInto(oversized)
        assertFalse(ClipboardRules.isValidImage(oversized))
    }

    @Test
    fun validatesClipboardFileCountPerFileAndTotalLimits() {
        val root = tempDir()
        val files = (0 until ClipboardRules.MAX_FILES).map { index ->
            File(root, "f$index.txt").apply { writeText("file $index") }
        }
        val missing = File(root, "missing.txt")
        val valid = ClipboardRules.tryValidateLocalFiles(files.map { it.path } + missing.path + files[0].path)
        assertTrue(valid.accepted)
        assertNull(valid.error)
        assertEquals(files.map { it.path }, valid.files)

        val extra = File(root, "extra.txt").apply { writeText("extra") }
        val tooMany = ClipboardRules.validateFileCandidates(
            (files + extra).map { ClipboardFileCandidate(it.path, it.length()) },
        )
        assertFalse(tooMany.accepted)
        assertTrue(tooMany.error.orEmpty().contains("at most"))

        val big = File(root, "big.bin")
        RandomAccessFile(big, "rw").use { it.setLength(ClipboardRules.MAX_FILE_BYTES + 1) }
        val bigResult = ClipboardRules.tryValidateLocalFiles(listOf(big.path))
        assertFalse(bigResult.accepted)
        assertTrue(bigResult.error.orEmpty().contains("larger than"))

        val parts = (0 until 3).map { index ->
            ClipboardFileCandidate("part$index.bin", 11L * 1024 * 1024)
        }
        val totalResult = ClipboardRules.validateFileCandidates(parts)
        assertFalse(totalResult.accepted)
        assertTrue(totalResult.error.orEmpty().contains("more than"))

        assertFalse(ClipboardRules.tryValidateLocalFiles(emptyList()).accepted)
        assertFalse(ClipboardRules.tryValidateLocalFiles(null).accepted)
        val onlyMissing = ClipboardRules.tryValidateLocalFiles(listOf(missing.path))
        assertFalse(onlyMissing.accepted)
        assertNull(onlyMissing.error)
    }

    @Test
    fun signaturesAreStableAndPrefixedByType() {
        assertTrue(ClipboardRules.textSignature("hello").startsWith("t:"))
        assertTrue(ClipboardRules.imageSignature(pngBytes(4, 5)).startsWith("i:"))
        assertTrue(ClipboardRules.filesSignature(listOf("a.txt")).startsWith("f:"))
        assertEquals(
            ClipboardRules.textSignature("hello"),
            ClipboardRules.textSignature("hello"),
        )
        assertNotNull(ClipboardRules.textSignature("hello").removePrefix("t:").takeIf { it.length == 64 })
    }

    @Test
    fun controlMessagesRoundTripFileResumeAndClipboardGroupFields() {
        val group = "00112233-4455-6677-8899-aabbccddeeff"
        val message = ControlMessage(
            type = ControlTypes.FILE_START,
            transferId = "aabbccdd-1122-3344-5566-77889900aabb",
            fileName = "a.txt",
            fileSize = 12,
            resumeKey = "a".repeat(64),
            clipboardGroup = group,
            clipboardLast = true,
        )
        val decoded = ControlMessageCodec.deserialize(ControlMessageCodec.serializeToUtf8(message))
        assertEquals(message, decoded)
        assertEquals(group, decoded?.clipboardGroup)
        assertEquals(true, decoded?.clipboardLast)

        val accept = ControlMessageCodec.deserialize(
            """{"type":"file_accept","transferId":"x","resumeOffset":4096}""",
        )
        assertEquals(4096L, accept?.resumeOffset)
    }
}
