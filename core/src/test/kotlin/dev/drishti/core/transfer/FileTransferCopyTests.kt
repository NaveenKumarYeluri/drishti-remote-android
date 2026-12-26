package dev.drishti.core.transfer

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class FileTransferCopyTests {
    @Test
    fun copiesBytesAndReportsBoundedProgress() {
        val payload = ByteArray(200_000) { index -> ((index * 17) % 251).toByte() }
        val output = ByteArrayOutputStream()
        val progress = mutableListOf<Pair<Long, Long>>()

        FileTransferCopy.copy(
            input = ByteArrayInputStream(payload),
            output = output,
            totalBytes = payload.size.toLong(),
            onProgress = { copied, total -> progress += copied to total },
        )

        assertContentEquals(payload, output.toByteArray())
        assertEquals(
            listOf(0L to 200_000L, 65_536L to 200_000L, 131_072L to 200_000L, 196_608L to 200_000L, 200_000L to 200_000L),
            progress,
        )
    }

    @Test
    fun handlesEmptyFiles() {
        val output = ByteArrayOutputStream()
        val progress = mutableListOf<Long>()
        FileTransferCopy.copy(
            input = ByteArrayInputStream(ByteArray(0)),
            output = output,
            totalBytes = 0L,
            onProgress = { copied, _ -> progress += copied },
        )
        assertEquals(0, output.size())
        assertEquals(listOf(0L), progress)
    }

    @Test
    fun cancellationBetweenChunksStopsCopying() {
        val output = ByteArrayOutputStream()
        val progress = mutableListOf<Long>()
        var checks = 0
        assertFailsWith<FileTransferCanceledException> {
            FileTransferCopy.copy(
                input = ByteArrayInputStream(ByteArray(200_000)),
                output = output,
                totalBytes = 200_000L,
                onProgress = { copied, _ -> progress += copied },
                isCanceled = {
                    checks += 1
                    checks > 2
                },
            )
        }
        assertEquals(65_536, output.size())
        assertEquals(listOf(0L, 65_536L), progress)
    }

    @Test
    fun sizeMismatchFailsWithoutPretendingToBeCanceled() {
        val error = assertFailsWith<IOException> {
            FileTransferCopy.copy(
                input = ByteArrayInputStream(ByteArray(5)),
                output = ByteArrayOutputStream(),
                totalBytes = 6L,
            )
        }
        assertTrue(error !is FileTransferCanceledException)
    }
}
