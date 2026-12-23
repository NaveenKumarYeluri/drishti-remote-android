package dev.drishti.remote.transfer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TransferFileNamesTests {
    @Test
    fun returnsOriginalNameWhenFree() {
        assertEquals("report.pdf", TransferFileNames.uniqueName("report.pdf", emptySet()))
    }

    @Test
    fun appendsCounterBeforeExtension() {
        assertEquals(
            "notes (2).txt",
            TransferFileNames.uniqueName("notes.txt", setOf("notes.txt", "notes (1).txt")),
        )
        assertEquals(
            "archive (1)",
            TransferFileNames.uniqueName("archive", setOf("archive")),
        )
    }

    @Test
    fun treatsExistingNamesCaseInsensitively() {
        assertEquals(
            "Photo (1).JPG",
            TransferFileNames.uniqueName("Photo.JPG", setOf("photo.jpg")),
        )
    }

    @Test
    fun rejectsBlankNames() {
        assertNull(TransferFileNames.uniqueName("", emptySet()))
        assertNull(TransferFileNames.uniqueName("   ", setOf("a.txt")))
    }
}
