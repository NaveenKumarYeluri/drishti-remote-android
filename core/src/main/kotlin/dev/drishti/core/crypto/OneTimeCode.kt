package dev.drishti.core.crypto

import java.security.SecureRandom

/** Generates and normalizes 8-character one-time codes (40 bits of entropy, unambiguous alphabet). */
object OneTimeCode {
    const val ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"
    const val LENGTH = 8
    private val random = SecureRandom()

    fun generate(): String {
        val chars = CharArray(LENGTH) { ALPHABET[random.nextInt(ALPHABET.length)] }
        return format(String(chars))
    }

    /** Formats 8 normalized characters as XXXX-XXXX. */
    fun format(normalized: String): String =
        if (normalized.length != LENGTH) {
            normalized
        } else {
            normalized.substring(0, 4) + "-" + normalized.substring(4)
        }

    /** Strips separators and uppercases so "abcd-efgh" and "ABCDEFGH" are equivalent. */
    fun normalize(code: String?): String {
        if (code.isNullOrBlank()) {
            return ""
        }
        val builder = StringBuilder(code.length)
        for (ch in code) {
            if (ch.isWhitespace() || ch == '-') {
                continue
            }
            builder.append(ch.uppercaseChar())
        }
        return builder.toString()
    }

    /**
     * Formats free-form input while the user types: keeps letters/digits, strips separators,
     * uppercases, caps at [LENGTH] characters, and inserts the `XXXX-XXXX` hyphen once the fifth
     * character is present. Pasting an already formatted code ("abcd-2345") yields "ABCD-2345".
     */
    fun formatInput(code: String?): String {
        if (code.isNullOrEmpty()) {
            return ""
        }
        val builder = StringBuilder(LENGTH)
        for (ch in code) {
            if (ch.isWhitespace() || ch == '-') {
                continue
            }
            if (!ch.isLetterOrDigit()) {
                continue
            }
            if (builder.length >= LENGTH) {
                break
            }
            builder.append(ch.uppercaseChar())
        }
        val normalized = builder.toString()
        return if (normalized.length <= 4) {
            normalized
        } else {
            normalized.substring(0, 4) + "-" + normalized.substring(4)
        }
    }
}
