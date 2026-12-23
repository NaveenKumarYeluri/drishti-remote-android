package dev.drishti.remote.transfer

import java.util.Locale

/** Collision-free naming shared by Android receive targets (`name (1).ext`). */
object TransferFileNames {
    private const val MAX_ATTEMPTS = 1000

    fun uniqueName(safeName: String, existingNames: Set<String>): String? {
        if (safeName.isBlank()) {
            return null
        }
        val dot = safeName.lastIndexOf('.')
        val stem = if (dot > 0) safeName.substring(0, dot) else safeName
        val extension = if (dot > 0) safeName.substring(dot) else ""
        val existingLower = existingNames.mapTo(HashSet()) { it.lowercase(Locale.ROOT) }
        for (attempt in 0 until MAX_ATTEMPTS) {
            val candidate = if (attempt == 0) safeName else "$stem ($attempt)$extension"
            if (candidate.lowercase(Locale.ROOT) !in existingLower) {
                return candidate
            }
        }
        return null
    }
}
