package dev.drishti.core.transfer

import dev.drishti.core.protocol.FileTransferRules
import java.io.ByteArrayInputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class FileTransferHashTests {
    @Test
    fun hashMatchesReferenceAndReportsBoundedProgress() {
        val payload = ByteArray(200_000) { index -> ((index * 23) % 251).toByte() }
        val expected = FileTransferRules.computeResumeKey(ByteArrayInputStream(payload))
        val progress = mutableListOf<Pair<Long, Long>>()

        val key = FileTransferHash.computeResumeKey(
            input = ByteArrayInputStream(payload),
            totalBytes = payload.size.toLong(),
            onProgress = { hashed, total -> progress += hashed to total },
        )

        assertEquals(expected, key)
        assertEquals(
            listOf(
                0L to 200_000L,
                65_536L to 200_000L,
                131_072L to 200_000L,
                196_608L to 200_000L,
                200_000L to 200_000L,
            ),
            progress,
        )
    }

    @Test
    fun emptyInputProducesEmptySha256AndSingleProgress() {
        val progress = mutableListOf<Long>()
        val key = FileTransferHash.computeResumeKey(
            input = ByteArrayInputStream(ByteArray(0)),
            totalBytes = 0L,
            onProgress = { hashed, _ -> progress += hashed },
        )
        assertEquals(FileTransferRules.computeResumeKey(ByteArrayInputStream(ByteArray(0))), key)
        assertEquals(listOf(0L), progress)
    }

    @Test
    fun cancellationStopsHashingBetweenChunks() {
        val progress = mutableListOf<Long>()
        var checks = 0
        assertFailsWith<FileTransferCanceledException> {
            FileTransferHash.computeResumeKey(
                input = ByteArrayInputStream(ByteArray(200_000)),
                totalBytes = 200_000L,
                onProgress = { hashed, _ -> progress += hashed },
                isCanceled = {
                    checks += 1
                    checks > 2
                },
            )
        }
        assertEquals(listOf(0L, 65_536L), progress)
    }
}
