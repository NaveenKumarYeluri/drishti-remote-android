package dev.drishti.remote.ui

import dev.drishti.core.session.ControllerSession
import dev.drishti.core.session.ControllerSessionInfo
import dev.drishti.core.transport.TransportKind

/**
 * Process-wide handle for the live controller session so an Activity recreation (for example
 * "Don't keep activities", a task swipe, or a background reclaim) can reattach to the same
 * encrypted connection instead of closing it. Cleared when the session ends or disconnects.
 */
data class HeldControllerSession(
    val session: ControllerSession,
    val request: ConnectRequest,
    val info: ControllerSessionInfo,
    val startedAt: Long,
    val targetLabel: String,
    val transportKind: TransportKind,
)

object ControllerSessionHolder {
    @Volatile
    var current: HeldControllerSession? = null
}
