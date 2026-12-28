package dev.drishti.remote.host

import android.content.Context
import dev.drishti.core.session.HostFileReceiveSink
import dev.drishti.core.transfer.FileTransferTarget
import dev.drishti.remote.transfer.AndroidReceiveTargets

/**
 * Saves controller-sent files into `Downloads/DrishtiRemote` using the same MediaStore/legacy
 * resumable receive targets as the Android controller. On Android 8-9 the host needs the storage
 * permission granted from the Host tab; Android 10+ uses MediaStore without storage permission.
 */
class AndroidHostFileReceive(context: Context) : HostFileReceiveSink {
    private val appContext = context.applicationContext

    override fun createReceiveTarget(
        fileName: String,
        resumeKey: String?,
        expectedSize: Long,
    ): FileTransferTarget? = AndroidReceiveTargets.create(
        context = appContext,
        offeredFileName = fileName,
        resumeKey = resumeKey,
        expectedSize = expectedSize,
    )
}
