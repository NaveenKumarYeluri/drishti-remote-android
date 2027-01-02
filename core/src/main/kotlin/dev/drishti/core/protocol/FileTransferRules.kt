package dev.drishti.core.protocol

import java.io.InputStream
import java.security.MessageDigest
import java.util.Locale

/** Limits and naming rules shared by file senders and receivers. */
object FileTransferRules {
    /** Payload bytes per chunk packet. Keeps each encrypted frame well below transport limits. */
    const val CHUNK_SIZE = 64 * 1024

    /** Maximum size of a single transferred file (2 GiB). */
    const val MAX_FILE_SIZE = 2L * 1024 * 1024 * 1024

    const val MAX_FILE_NAME_LENGTH = 120

    /** Subfolder used for interrupted resumable transfers (Windows host compatibility). */
    const val PARTIAL_DIRECTORY_NAME = ".drishti-partials"

    /** Unfinished partial files older than this are pruned when a new resume file is opened. */
    const val PARTIAL_RETENTION_MS = 14L * 24 * 60 * 60 * 1000

    private val invalidFileNameChars = charArrayOf('<', '>', ':', '"', '/', '\\', '|', '?', '*')

    /** Computes the SHA-256 content hash used to recognize the same file when resuming. */
    fun computeResumeKey(input: InputStream): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(CHUNK_SIZE)
        while (true) {
            val read = input.read(buffer)
            if (read <= 0) {
                break
            }
            digest.update(buffer, 0, read)
        }
        return hexLower(digest.digest())
    }

    /** Validates a peer-supplied resume key (64 hex characters) and returns it lowercase. */
    fun tryValidateResumeKey(value: String?): String? {
        if (value == null) {
            return null
        }
        val trimmed = value.trim()
        if (trimmed.length != 64) {
            return null
        }
        for (ch in trimmed) {
            val isHex = ch in '0'..'9' || ch in 'a'..'f' || ch in 'A'..'F'
            if (!isHex) {
                return null
            }
        }
        return trimmed.lowercase(Locale.ROOT)
    }

    internal fun hexLower(bytes: ByteArray): String {
        val builder = StringBuilder(bytes.size * 2)
        for (byte in bytes) {
            builder.append(HEX[(byte.toInt() shr 4) and 0xF])
            builder.append(HEX[byte.toInt() and 0xF])
        }
        return builder.toString()
    }

    private const val HEX = "0123456789abcdef"

    /**
     * Strips directories, invalid characters, trailing dots/spaces, and reserved device names
     * from a peer-supplied file name.
     */
    fun sanitizeFileName(name: String?): String {
        if (name.isNullOrBlank()) {
            return ""
        }

        // Treat both slash styles as separators so a Windows path can never escape the receive folder.
        var normalized = name.replace('\\', '/')
        val separator = normalized.lastIndexOf('/')
        if (separator >= 0) {
            normalized = normalized.substring(separator + 1)
        }

        normalized = normalized.trim()
        if (normalized == "." || normalized == "..") {
            return ""
        }

        val builder = StringBuilder(normalized.length)
        for (c in normalized) {
            if (isBidiControl(c)) {
                continue
            }
            builder.append(if (c.code < 32 || invalidFileNameChars.contains(c)) '_' else c)
        }

        var sanitized = builder.toString().trim().trimEnd(' ', '.')
        if (sanitized.isEmpty() || sanitized == "." || sanitized == "..") {
            return ""
        }

        if (isReservedDeviceName(sanitized)) {
            sanitized = "_$sanitized"
        }

        if (sanitized.length > MAX_FILE_NAME_LENGTH) {
            var extension = extensionOf(sanitized)
            if (extension.length > 16) {
                extension = ""
            }
            val stem = fileNameWithoutExtension(sanitized)
            val maxStem = maxOf(1, MAX_FILE_NAME_LENGTH - extension.length)
            sanitized = stem.take(minOf(stem.length, maxStem)) + extension
        }

        return sanitized
    }

    private fun isBidiControl(c: Char): Boolean =
        c == '\u061C' ||
            c == '\u200E' ||
            c == '\u200F' ||
            c in '\u202A'..'\u202E' ||
            c in '\u2066'..'\u2069'

    private fun isReservedDeviceName(fileName: String): Boolean {
        val stem = fileNameWithoutExtension(fileName).trim()
        if (stem.equals("CON", ignoreCase = true) ||
            stem.equals("PRN", ignoreCase = true) ||
            stem.equals("AUX", ignoreCase = true) ||
            stem.equals("NUL", ignoreCase = true)
        ) {
            return true
        }
        if (stem.length == 4 &&
            (stem.startsWith("COM", ignoreCase = true) || stem.startsWith("LPT", ignoreCase = true)) &&
            stem[3] in '1'..'9'
        ) {
            return true
        }
        return false
    }

    // Mirrors .NET Path.GetExtension: includes the dot; a trailing dot is not an extension.
    private fun extensionOf(name: String): String {
        for (i in name.length - 1 downTo 0) {
            val c = name[i]
            if (c == '.') {
                return if (i != name.length - 1) name.substring(i) else ""
            }
            if (c == '/' || c == '\\') {
                break
            }
        }
        return ""
    }

    private fun fileNameWithoutExtension(name: String): String {
        val extension = extensionOf(name)
        return if (extension.isEmpty()) name else name.substring(0, name.length - extension.length)
    }
}
