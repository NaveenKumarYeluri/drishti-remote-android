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
}
