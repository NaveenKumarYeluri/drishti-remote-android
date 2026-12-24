package dev.drishti.core.protocol

import java.io.File
import java.security.MessageDigest

/** A local file candidate for a clipboard copied-file batch. */
data class ClipboardFileCandidate(
    val name: String,
    val size: Long,
)

/** Result of validating a clipboard copied-file batch. */
data class ClipboardFilesValidation(
    val files: List<String>,
    val error: String? = null,
) {
    /** True when the batch is non-empty and within the clipboard limits. */
    val accepted: Boolean
        get() = files.isNotEmpty() && error == null
}

/**
 * Limits and validation for clipboard sync beyond plain text. Images travel as PNG bytes (max
 * [MAX_IMAGE_BYTES]) and copied files are sent through the ordinary encrypted file-transfer path
 * only when the whole batch fits the clipboard limits.
 */
object ClipboardRules {
    const val MAX_IMAGE_BYTES = 12 * 1024 * 1024
    const val MAX_FILES = 8
    const val MAX_FILE_BYTES = 16L * 1024 * 1024
    const val MAX_FILES_TOTAL_BYTES = 32L * 1024 * 1024

    private val pngSignature = byteArrayOf(
        0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A,
    )

    /** True when [data] starts with the standard 8-byte PNG signature. */
    fun isPng(data: ByteArray): Boolean {
        if (data.size < pngSignature.size) {
            return false
        }
        for (index in pngSignature.indices) {
            if (data[index] != pngSignature[index]) {
                return false
            }
        }
        return true
    }

    /** Validates a clipboard image payload: PNG signature and size limit. */
    fun isValidImage(png: ByteArray?): Boolean =
        png != null && png.isNotEmpty() && png.size <= MAX_IMAGE_BYTES && isPng(png)

    /**
     * Validates clipboard file metadata (count, per-file size, total size). The error text matches
     * the Windows controller so both apps surface the same messages.
     */
    fun validateFileCandidates(candidates: List<ClipboardFileCandidate>): ClipboardFilesValidation {
        if (candidates.isEmpty()) {
            return ClipboardFilesValidation(emptyList())
        }
        if (candidates.size > MAX_FILES) {
            return ClipboardFilesValidation(
                emptyList(),
                "Clipboard sync supports at most $MAX_FILES files at a time.",
            )
        }
        var total = 0L
        for (candidate in candidates) {
            if (candidate.size < 0L) {
                return ClipboardFilesValidation(emptyList(), "One of the copied files could not be read.")
            }
            if (candidate.size > MAX_FILE_BYTES) {
                return ClipboardFilesValidation(
                    emptyList(),
                    "Clipboard sync skips files larger than ${MAX_FILE_BYTES / (1024 * 1024)} MB.",
                )
            }
            total += candidate.size
            if (total > MAX_FILES_TOTAL_BYTES) {
                return ClipboardFilesValidation(
                    emptyList(),
                    "Clipboard sync skips more than ${MAX_FILES_TOTAL_BYTES / (1024 * 1024)} MB of files at a time.",
                )
            }
        }
        return ClipboardFilesValidation(candidates.map { it.name })
    }

    /**
     * Filters a copied clipboard file list down to existing regular files (deduplicated by
     * canonical path) and enforces the clipboard batch limits. Useful for tests and desktop JVM
     * callers; Android resolves content URIs and validates the resulting sizes instead.
     */
    fun tryValidateLocalFiles(paths: List<String>?): ClipboardFilesValidation {
        if (paths.isNullOrEmpty()) {
            return ClipboardFilesValidation(emptyList())
        }
        val unique = mutableListOf<File>()
        val seen = HashSet<String>()
        for (path in paths) {
            if (path.isBlank()) {
                continue
            }
            val file = try {
                File(path).canonicalFile
            } catch (_: Exception) {
                continue
            }
            if (file.isFile && seen.add(file.path)) {
                unique += file
            }
        }
        if (unique.isEmpty()) {
            return ClipboardFilesValidation(emptyList())
        }
        val validation = validateFileCandidates(
            unique.map { ClipboardFileCandidate(it.path, it.length()) },
        )
        return validation
    }

    fun textSignature(text: String): String = "t:" + hash(text.toByteArray(Charsets.UTF_8))

    fun imageSignature(png: ByteArray): String = "i:" + hash(png)

    fun filesSignature(files: List<String>): String =
        "f:" + hash(files.joinToString("\u0000").toByteArray(Charsets.UTF_8))

    private fun hash(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        val builder = StringBuilder(digest.size * 2)
        for (byte in digest) {
            builder.append(HEX[(byte.toInt() shr 4) and 0xF])
            builder.append(HEX[byte.toInt() and 0xF])
        }
        return builder.toString()
    }

    private const val HEX = "0123456789ABCDEF"
}
