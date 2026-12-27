package dev.drishti.remote.ui

/** Pure decision rule for keeping the screen awake while Drishti is actively in use. */
object KeepAwakeRules {
    fun shouldKeepScreenOn(sessionConnected: Boolean, hosting: Boolean): Boolean =
        sessionConnected || hosting
}
