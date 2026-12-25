package dev.drishti.core.session

/** Coarse connection health derived from the viewer round-trip ping time. */
enum class ConnectionQuality {
    Unknown,
    Excellent,
    Good,
    Fair,
    Poor,
}

/** Thresholds that map round-trip latency to a user-facing quality label (matches Windows). */
object ConnectionQualityRules {
    const val EXCELLENT_MAX_RTT_MS: Int = 40
    const val GOOD_MAX_RTT_MS: Int = 100
    const val FAIR_MAX_RTT_MS: Int = 200

    /** Non-positive values mean no ping response yet. */
    fun classify(roundTripMs: Int): ConnectionQuality = when {
        roundTripMs <= 0 -> ConnectionQuality.Unknown
        roundTripMs <= EXCELLENT_MAX_RTT_MS -> ConnectionQuality.Excellent
        roundTripMs <= GOOD_MAX_RTT_MS -> ConnectionQuality.Good
        roundTripMs <= FAIR_MAX_RTT_MS -> ConnectionQuality.Fair
        else -> ConnectionQuality.Poor
    }

    fun label(quality: ConnectionQuality): String = when (quality) {
        ConnectionQuality.Unknown -> "Unknown"
        ConnectionQuality.Excellent -> "Excellent"
        ConnectionQuality.Good -> "Good"
        ConnectionQuality.Fair -> "Fair"
        ConnectionQuality.Poor -> "Poor"
    }
}
