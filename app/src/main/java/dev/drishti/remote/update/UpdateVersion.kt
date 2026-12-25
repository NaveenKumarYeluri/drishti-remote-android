package dev.drishti.remote.update

import kotlinx.serialization.Serializable

/**
 * Semantic version parsed from a GitHub release tag. Ordering follows SemVer 2.0: a stable release
 * outranks its pre-releases and numeric pre-release identifiers compare numerically. Build metadata
 * is ignored for ordering.
 */
@Serializable
data class UpdateVersion(
    val major: Int,
    val minor: Int,
    val patch: Int,
    val prerelease: List<String> = emptyList(),
    val build: String? = null,
) : Comparable<UpdateVersion> {
    val normalized: String
        get() = buildString {
            append(major).append('.').append(minor).append('.').append(patch)
            if (prerelease.isNotEmpty()) {
                append('-').append(prerelease.joinToString("."))
            }
            if (!build.isNullOrEmpty()) {
                append('+').append(build)
            }
        }

    /**
     * Maps the version to the same Android `versionCode` scheme used by the release workflow:
     * stable = base + 99, supported pre-release (`preview`/`rc`/`beta`/`alpha` + `N` in 1..98) =
     * base + N. Returns null for suffixes the release workflow cannot publish.
     */
    fun toVersionCode(): Int? {
        if (major < 0 || minor < 0 || patch < 0) return null
        val base = major.toLong() * 1_000_000L + minor.toLong() * 10_000L + patch.toLong() * 100L
        if (base < 0L || base > Int.MAX_VALUE) return null
        if (prerelease.isEmpty()) {
            val code = base + 99L
            return if (code <= Int.MAX_VALUE) code.toInt() else null
        }
        if (prerelease.size != 2) return null
        val kind = prerelease[0].lowercase()
        if (kind !in SUPPORTED_PRERELEASE_KINDS) return null
        val number = prerelease[1].toIntOrNull() ?: return null
        if (number !in 1..98) return null
        val code = base + number
        return if (code <= Int.MAX_VALUE) code.toInt() else null
    }

    override fun compareTo(other: UpdateVersion): Int {
        compareValues(major, other.major).let { if (it != 0) return it }
        compareValues(minor, other.minor).let { if (it != 0) return it }
        compareValues(patch, other.patch).let { if (it != 0) return it }
        if (prerelease.isEmpty() && other.prerelease.isEmpty()) return 0
        if (prerelease.isEmpty()) return 1
        if (other.prerelease.isEmpty()) return -1
        val shared = minOf(prerelease.size, other.prerelease.size)
        for (index in 0 until shared) {
            val result = compareIdentifier(prerelease[index], other.prerelease[index])
            if (result != 0) return result
        }
        return compareValues(prerelease.size, other.prerelease.size)
    }

    companion object {
        private val SUPPORTED_PRERELEASE_KINDS = setOf("preview", "rc", "beta", "alpha")
        private val TAG_REGEX = Regex(
            "^[vV]?(\\d+)\\.(\\d+)\\.(\\d+)(?:-([0-9A-Za-z.-]+))?(?:\\+([0-9A-Za-z.-]+))?$",
        )
        private val IDENTIFIER_REGEX = Regex("^[0-9A-Za-z-]+$")

        fun parse(raw: String?): UpdateVersion? {
            val text = raw?.trim().orEmpty()
            if (text.isEmpty()) return null
            val match = TAG_REGEX.matchEntire(text) ?: return null
            val major = match.groupValues[1].toIntOrNull() ?: return null
            val minor = match.groupValues[2].toIntOrNull() ?: return null
            val patch = match.groupValues[3].toIntOrNull() ?: return null
            val preRaw = match.groupValues[4]
            val prerelease = if (preRaw.isEmpty()) {
                emptyList()
            } else {
                val parts = preRaw.split('.')
                if (parts.any { it.isEmpty() || !IDENTIFIER_REGEX.matches(it) }) return null
                parts
            }
            val build = match.groupValues[5].ifEmpty { null }
            if (build != null && build.split('.').any { it.isEmpty() || !IDENTIFIER_REGEX.matches(it) }) {
                return null
            }
            return UpdateVersion(major, minor, patch, prerelease, build)
        }

        private fun compareIdentifier(left: String, right: String): Int {
            val leftNumeric = left.all { it.isDigit() }
            val rightNumeric = right.all { it.isDigit() }
            return when {
                leftNumeric && rightNumeric -> compareNumeric(left, right)
                leftNumeric -> -1
                rightNumeric -> 1
                else -> left.compareTo(right)
            }
        }

        private fun compareNumeric(left: String, right: String): Int {
            val a = left.trimStart('0').ifEmpty { "0" }
            val b = right.trimStart('0').ifEmpty { "0" }
            if (a.length != b.length) return a.length.compareTo(b.length)
            return a.compareTo(b)
        }
    }
}
