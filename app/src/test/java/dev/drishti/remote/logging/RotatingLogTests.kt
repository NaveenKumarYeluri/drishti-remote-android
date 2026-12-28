package dev.drishti.remote.logging

import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RotatingLogTests {
    private fun withTempDirectory(block: (File) -> Unit) {
        val directory = Files.createTempDirectory("drishti-log-test").toFile()
        try {
            block(directory)
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun writesSingleLineEntriesAndReport(): Unit = withTempDirectory { directory ->
        val log = RotatingLog(directory)
        log.info("Session", "Connected via relay")
        log.warn("Update", "Download failed: network")
        log.error("Session", "Closed", IllegalStateException("dropped\nline"))

        val report = log.buildReport(exportedAtMs = 0L, appVersion = "0.1.0")
        assertTrue(report.startsWith("Drishti Remote logs"))
        assertTrue(report.contains("Exported: 1970-01-01 00:00:00 UTC"))
        assertTrue(report.contains("App version: 0.1.0"))
        assertTrue(report.contains("Files: 1"))
        assertTrue(report.contains("----- drishti.log -----"))
        assertTrue(report.contains("[INFO ] [Session] Connected via relay"))
        assertTrue(report.contains("[WARN ] [Update] Download failed: network"))
        assertTrue(report.contains("[ERROR] [Session] Closed | IllegalStateException: dropped line"))

        val lines = File(directory, "drishti.log").readLines()
        assertEquals(3, lines.size)
        assertTrue(lines[0].matches(Regex("^\\[\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}\\.\\d{3}Z] \\[INFO ] \\[Session] Connected via relay$")))
        assertTrue(log.logFiles().single().name == "drishti.log")
    }

    @Test
    fun emptyLogReportsNoEntries(): Unit = withTempDirectory { directory ->
        val report = RotatingLog(directory).buildReport(exportedAtMs = 0L)
        assertTrue(report.contains("Files: 0"))
        assertTrue(report.contains("(no log entries yet)"))
    }

    @Test
    fun rotatesFilesAndKeepsOnlyConfiguredCountOldestFirst(): Unit = withTempDirectory { directory ->
        val log = RotatingLog(directory, maxFileBytes = 180L, maxFiles = 3)
        repeat(12) { index ->
            log.info("Test", "Entry number $index with enough padding to force rotation")
        }
        val files = log.logFiles()
        assertEquals(3, files.size)
        assertEquals(listOf("drishti.2.log", "drishti.1.log", "drishti.log"), files.map { it.name })
        assertTrue(File(directory, "drishti.3.log").exists().not())

        val report = log.buildReport(exportedAtMs = 0L)
        val oldestIndex = report.indexOf("----- drishti.2.log -----")
        val middleIndex = report.indexOf("----- drishti.1.log -----")
        val activeIndex = report.indexOf("----- drishti.log -----")
        assertTrue(oldestIndex in 0 until middleIndex)
        assertTrue(middleIndex < activeIndex)
        assertTrue(report.contains("Entry number 11 with enough padding"))
        assertFalse(report.contains("Entry number 0 with enough padding"))
    }

    @Test
    fun singleFileModeTruncatesInsteadOfRotating(): Unit = withTempDirectory { directory ->
        val log = RotatingLog(directory, maxFileBytes = 80L, maxFiles = 1)
        log.info("Test", "First entry that is long enough to fill the file")
        log.info("Test", "Second entry after truncation")
        val files = log.logFiles()
        assertEquals(1, files.size)
        assertEquals("drishti.log", files.single().name)
        val content = files.single().readText()
        assertFalse(content.contains("First entry"))
        assertTrue(content.contains("Second entry"))
    }

    @Test
    fun sanitizesControlCharactersAndLimitsLength(): Unit = withTempDirectory { directory ->
        val log = RotatingLog(directory)
        log.write("verbose", "Category\nInjected", "message\nsecond line\u0007 " + "x".repeat(3_000))
        val content = File(directory, "drishti.log").readText()
        assertEquals(1, content.trimEnd('\n').lines().size)
        assertTrue(content.contains("[VERBO] [Category Injected] message second line"))
        assertTrue(content.contains("x".repeat(1_979)))
        assertFalse(content.contains("x".repeat(1_980)))
    }

    @Test
    fun deleteOlderKeepLatestAndDeleteAllManageFiles(): Unit = withTempDirectory { directory ->
        val log = RotatingLog(directory, maxFileBytes = 1024 * 1024, maxFiles = 4)
        val now = 1_700_000_000_000L
        val oldLine = "[2020-01-01T10:00:00.000Z] [INFO ] [Old] old line"
        val newLine = "[2023-11-10T10:00:00.000Z] [INFO ] [New] new line"
        File(directory, "drishti.log").writeText("$oldLine\n$newLine\n")
        val newerRotated = File(directory, "drishti.1.log").apply {
            writeText("[2023-11-10T10:00:00.000Z] [INFO ] [New] rotated\n")
            setLastModified(now - 24L * 60L * 60L * 1000L)
        }
        val olderRotated = File(directory, "drishti.2.log").apply {
            writeText(oldLine + "\n")
            setLastModified(now - 30L * 24L * 60L * 60L * 1000L)
        }

        assertEquals(3, log.logFileDetails().size)
        assertEquals(2, log.deleteOlderThan(now - 7L * 24L * 60L * 60L * 1000L))
        assertFalse(olderRotated.exists())
        assertTrue(newerRotated.exists())
        val active = File(directory, "drishti.log").readText()
        assertFalse(active.contains("old line"))
        assertTrue(active.contains("new line"))

        assertEquals(1, log.keepLatestFiles(1))
        assertFalse(newerRotated.exists())
        assertTrue(File(directory, "drishti.log").exists())
        assertEquals(0, log.keepLatestFiles(1))

        assertEquals(1, log.deleteAll())
        assertTrue(log.logFiles().isEmpty())
        assertEquals(0, log.deleteAll())
    }
}
