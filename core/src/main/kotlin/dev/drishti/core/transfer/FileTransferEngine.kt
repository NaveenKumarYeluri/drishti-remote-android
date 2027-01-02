package dev.drishti.core.transfer

import dev.drishti.core.protocol.ClipboardRules
import dev.drishti.core.protocol.ControlMessage
import dev.drishti.core.protocol.ControlTypes
import dev.drishti.core.protocol.FileChunkPacket
import dev.drishti.core.protocol.FileSessionEvent
import dev.drishti.core.protocol.FileTransferRules
import java.io.IOException
import java.io.InputStream
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Drives controller-side file transfers over a [dev.drishti.core.session.ControllerSession]:
 * sends local files to the host, receives host-initiated offers and writes accepted files.
 *
 * At most one transfer runs per direction. Incoming file events must be fed in arrival order via
 * [eventsFlow] (use `ControllerSession.fileEvents`). All file processing runs on the context of
 * [scope]; callers should supply an IO-backed scope in production. Call [close] when the session
 * ends so partial receive files are deleted.
 */
class FileTransferEngine(
    eventsFlow: Flow<FileSessionEvent>,
    private val sendControl: suspend (ControlMessage) -> Unit,
    private val sendFileChunk: suspend (FileChunkPacket) -> Unit,
    private val createReceiveTarget: (String, String?, Long) -> FileTransferTarget?,
    scope: CoroutineScope,
    private val inspectResumeOffset: (String, Long) -> Long = { _, _ -> 0L },
    private val enabled: Boolean = true,
    private val disabledMessage: String = "File transfer is disabled in view-only sessions.",
    private val offerTimeoutMs: Long = DEFAULT_OFFER_TIMEOUT_MS,
    private val responseTimeoutMs: Long = DEFAULT_RESPONSE_TIMEOUT_MS,
    private val progressIntervalMs: Long = DEFAULT_PROGRESS_INTERVAL_MS,
    private val ownedScope: CoroutineScope? = null,
) {
    private val lock = Any()
    private val engineJob = SupervisorJob(scope.coroutineContext[Job])
    private val engineScope = CoroutineScope(scope.coroutineContext + engineJob)
    private val commands = Channel<EngineCommand>(DEFAULT_COMMAND_CAPACITY)
    private val localCommands = Channel<EngineCommand>(Channel.UNLIMITED)

    @Volatile
    private var closed = false

    // Controller-side trust: when true, regular host offers are accepted without a prompt for
    // the rest of this session (clipboard batches already auto-accept).
    @Volatile
    private var autoAcceptOffers = false

    // Guarded by lock.
    private var sendState: SendState? = null
    private var activeSendJob: Job? = null
    private val progressByDirection = mutableMapOf<FileTransferDirection, FileTransferProgress>()

    // Touched only by the command processor (and its shutdown cleanup); volatile so
    // cancelReceive() can flag an in-progress final copy without waiting for the command queue.
    @Volatile
    private var receiveState: ReceiveState? = null
    private var activeOffer: PendingOffer? = null
    private val hostClipboardGroups = mutableMapOf<String, ClipboardFileBatch>()
    private val hostClipboardGroupTimestamps = ArrayDeque<Long>()

    private val _pendingOffer = MutableStateFlow<FileTransferOffer?>(null)
    val pendingOffer: StateFlow<FileTransferOffer?> = _pendingOffer.asStateFlow()

    private val _activeTransfers = MutableStateFlow<List<FileTransferProgress>>(emptyList())
    val activeTransfers: StateFlow<List<FileTransferProgress>> = _activeTransfers.asStateFlow()

    private val _events = MutableSharedFlow<FileTransferEvent>(extraBufferCapacity = 64)
    val events: SharedFlow<FileTransferEvent> = _events.asSharedFlow()

    init {
        engineScope.launch {
            eventsFlow.collect { event ->
                val command = when (event) {
                    is FileSessionEvent.Chunk -> EngineCommand.IncomingChunk(event.chunk)
                    is FileSessionEvent.Control -> EngineCommand.IncomingControl(event.message)
                }
                commands.send(command)
            }
        }
        engineScope.launch { processCommands() }
    }

    /**
     * Sends [source] to the host and waits for `file_done`. Cancellation via [cancelSend] (or
     * cancelling the calling coroutine) sends `file_cancel` and returns a canceled outcome.
     *
     * When [clipboardGroup] is set the file is part of a copied-file clipboard batch: the group
     * UUID and [clipboardLast] flag travel in `file_start` and the clipboard limits are enforced.
     */
    suspend fun send(
        source: FileTransferSource,
        clipboardGroup: UUID? = null,
        clipboardLast: Boolean = false,
        onProgress: ((FileTransferProgress) -> Unit)? = null,
    ): FileTransferOutcome {
        if (!enabled) {
            return FileTransferOutcome.fail(disabledMessage)
        }
        if (closed) {
            return FileTransferOutcome.fail("The session is not connected.")
        }
        if (clipboardGroup != null &&
            clipboardGroup.mostSignificantBits == 0L &&
            clipboardGroup.leastSignificantBits == 0L
        ) {
            return FileTransferOutcome.fail("The clipboard file group is not valid.")
        }
        val safeName = FileTransferRules.sanitizeFileName(source.fileName)
        if (safeName.isEmpty()) {
            return FileTransferOutcome.fail("The file name is not valid.")
        }
        val size = try {
            source.fileSize
        } catch (_: Exception) {
            -1L
        }
        if (size < 0L) {
            return FileTransferOutcome.fail("Could not determine the file size.")
        }
        if (size > FileTransferRules.MAX_FILE_SIZE) {
            return FileTransferOutcome.fail("Files larger than 2 GB are not supported.")
        }
        if (clipboardGroup != null && size > ClipboardRules.MAX_FILE_BYTES) {
            return FileTransferOutcome.fail(
                "Clipboard sync skips files larger than ${ClipboardRules.MAX_FILE_BYTES / (1024 * 1024)} MB.",
            )
        }

        val state = SendState(
            id = UUID.randomUUID(),
            fileName = safeName,
            size = size,
            clipboardGroup = clipboardGroup?.toString(),
            clipboardLast = clipboardGroup != null && clipboardLast,
        )
        val busy = synchronized(lock) {
            if (sendState != null) {
                true
            } else {
                sendState = state
                false
            }
        }
        if (busy) {
            return FileTransferOutcome.fail("Another file transfer is already in progress.")
        }

        var outcome: FileTransferOutcome? = null
        try {
            coroutineScope {
                val job = launch(start = CoroutineStart.LAZY) {
                    outcome = executeSend(state, source, onProgress)
                }
                synchronized(lock) {
                    if (!closed && sendState === state) {
                        activeSendJob = job
                    }
                }
                job.start()
                job.join()
            }
        } finally {
            synchronized(lock) {
                if (sendState === state) {
                    sendState = null
                }
                activeSendJob = null
            }
            clearProgress(FileTransferDirection.Send, state.id)
        }
        return outcome ?: FileTransferOutcome.fail("The connection was lost.")
    }

    /** Cancels the active outgoing transfer, if any. */
    fun cancelSend() {
        val state = synchronized(lock) { sendState }
        state?.cancelRequested = true
        val job = synchronized(lock) { activeSendJob }
        job?.cancel()
    }

    /** Pauses the active outgoing transfer between chunks. Returns true when it was paused. */
    fun pauseSend(): Boolean {
        val state = synchronized(lock) { sendState } ?: return false
        if (state.paused) {
            return true
        }
        state.paused = true
        updatePausedProgress(state, paused = true)
        return true
    }

    /** Resumes the active paused outgoing transfer. Returns true when it was running or resumed. */
    fun resumeSend(): Boolean {
        val state = synchronized(lock) { sendState } ?: return false
        if (!state.paused) {
            return true
        }
        state.paused = false
        state.resumeSignal.trySend(Unit)
        updatePausedProgress(state, paused = false)
        return true
    }

    /** Toggles pause/resume for the active outgoing transfer. */
    fun toggleSendPause() {
        val state = synchronized(lock) { sendState } ?: return
        if (state.paused) resumeSend() else pauseSend()
    }

    private fun updatePausedProgress(state: SendState, paused: Boolean) {
        val current = synchronized(lock) {
            progressByDirection[FileTransferDirection.Send]?.takeIf { it.transferId == state.id }
        } ?: return
        val updated = current.copy(paused = paused)
        setProgress(updated)
        emitEvent(FileTransferEvent.Progress(updated))
    }

    /**
     * Accepts [transferId] if it is still the pending host offer. When [autoAcceptForSession] is
     * true, later regular host offers in this session are accepted without prompting.
     */
    fun acceptOffer(transferId: UUID, autoAcceptForSession: Boolean = false) {
        if (autoAcceptForSession) {
            autoAcceptOffers = true
        }
        localCommands.trySend(EngineCommand.AcceptOffer(transferId))
    }

    /** Declines [transferId] if it is still the pending host offer. */
    fun declineOffer(transferId: UUID) {
        localCommands.trySend(EngineCommand.DeclineOffer(transferId))
    }

    /** Cancels the active incoming transfer (or only [transferId]) and deletes its partial file. */
    fun cancelReceive(transferId: UUID? = null) {
        val state = receiveState
        if (state != null && (transferId == null || state.id == transferId)) {
            state.cancelRequested = true
        }
        localCommands.trySend(EngineCommand.CancelReceive(transferId))
    }

    /** Stops the engine and deletes any partial incoming file. Idempotent. */
    fun close() {
        if (closed) {
            return
        }
        closed = true
        val state = synchronized(lock) { sendState }
        if (state != null) {
            val message = "The connection was lost."
            state.errorMessage = message
            state.accepted.complete(SendAccepted(null, message, 0L))
            state.finished.complete(SendFinished(null, message))
        }
        val job = synchronized(lock) { activeSendJob }
        job?.cancel()
        _pendingOffer.value = null
        engineJob.cancel()
        ownedScope?.cancel()
        clearAllProgress()
    }

    private suspend fun processCommands() {
        try {
            while (true) {
                while (true) {
                    val local = localCommands.tryReceive().getOrNull() ?: break
                    try {
                        handleCommand(local)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        // One malformed event must not stop transfers for the rest of the session.
                    }
                }
                val next = kotlinx.coroutines.selects.select<EngineCommand?> {
                    localCommands.onReceiveCatching { it.getOrNull() }
                    commands.onReceiveCatching { it.getOrNull() }
                } ?: break
                try {
                    handleCommand(next)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // One malformed event must not stop transfers for the rest of the session.
                }
            }
        } finally {
            withContext(NonCancellable) {
                cleanupOnClose()
            }
        }
    }

    private suspend fun handleCommand(command: EngineCommand) {
        when (command) {
            is EngineCommand.IncomingChunk -> handleIncomingChunk(command.chunk)
            is EngineCommand.IncomingControl -> handleControlMessage(command.message)
            is EngineCommand.AcceptOffer -> handleAcceptOffer(command.transferId)
            is EngineCommand.DeclineOffer -> handleDeclineOffer(command.transferId)
            is EngineCommand.CancelReceive -> handleCancelReceive(command.transferId)
            is EngineCommand.OfferExpired -> handleOfferExpired(command.transferId)
        }
    }

    private suspend fun executeSend(
        state: SendState,
        source: FileTransferSource,
        onProgress: ((FileTransferProgress) -> Unit)?,
    ): FileTransferOutcome {
        var started = false
        val sendContext = currentCoroutineContext()
        val sendJob = sendContext[Job]
        try {
            if (closed) {
                return failSend(state, "The session is not connected.", sendCancel = false)
            }
            sendContext.ensureActive()
            reportSendPreparingProgress(state, 0L)
            val resumeKey = try {
                source.computeResumeKeyWithProgress(
                    onProgress = { hashed, _ -> reportSendPreparingProgress(state, hashed) },
                    isCanceled = { state.cancelRequested || closed || sendJob?.isActive != true },
                )
            } catch (e: CancellationException) {
                throw e
            } catch (_: FileTransferCanceledException) {
                throw CancellationException("The transfer was canceled.")
            } catch (_: Exception) {
                return failSend(state, "Could not read the file.", sendCancel = false)
            }
            sendControl(
                ControlMessage(
                    type = ControlTypes.FILE_START,
                    transferId = state.id.toString(),
                    fileName = state.fileName,
                    fileSize = state.size,
                    resumeKey = resumeKey,
                    clipboardGroup = state.clipboardGroup,
                    clipboardLast = if (state.clipboardGroup == null) null else state.clipboardLast,
                ),
            )
            started = true

            val accept = withTimeoutOrNull(responseTimeoutMs) { state.accepted.await() }
                ?: return failSend(state, "The host did not respond to the file offer.", sendCancel = true)
            if (accept.error != null) {
                return failSend(state, accept.error, sendCancel = false)
            }
            val displayName = accept.fileName?.takeIf { it.isNotBlank() } ?: state.fileName
            state.acceptedName = displayName
            val resumeOffset = accept.resumeOffset ?: 0L
            if (resumeOffset < 0L || resumeOffset > state.size) {
                return failSend(state, "The remote PC sent an invalid resume position.", sendCancel = true)
            }
            state.resumed = resumeOffset > 0L

            val startProgress = FileTransferProgress(
                transferId = state.id,
                direction = FileTransferDirection.Send,
                fileName = displayName,
                bytesTransferred = resumeOffset,
                totalBytes = state.size,
                resumed = state.resumed,
                paused = state.paused,
            )
            if (state.clipboardGroup == null) {
                setProgress(startProgress)
                onProgress?.invoke(startProgress)
                emitEvent(FileTransferEvent.Started(startProgress))
            }

            val input = try {
                source.open()
            } catch (_: Exception) {
                return failSend(state, "Could not read the file.", sendCancel = true)
            }

            var offset = resumeOffset
            var lastReportNanos = System.nanoTime()
            input.use { stream ->
                if (resumeOffset > 0L) {
                    try {
                        skipFully(stream, resumeOffset)
                    } catch (_: Exception) {
                        return failSend(state, "Could not read the file.", sendCancel = true)
                    }
                }
                val buffer = ByteArray(FileTransferRules.CHUNK_SIZE)
                while (offset < state.size) {
                    currentCoroutineContext().ensureActive()
                    state.errorMessage?.let { error ->
                        return failSend(state, error, sendCancel = false)
                    }
                    while (state.paused) {
                        currentCoroutineContext().ensureActive()
                        state.errorMessage?.let { error ->
                            return failSend(state, error, sendCancel = false)
                        }
                        withTimeoutOrNull(200L) { state.resumeSignal.receive() }
                    }
                    val toRead = minOf(buffer.size.toLong(), state.size - offset).toInt()
                    val read = try {
                        stream.read(buffer, 0, toRead)
                    } catch (_: Exception) {
                        return failSend(state, "Could not read the file.", sendCancel = true)
                    }
                    if (read <= 0) {
                        return failSend(state, "The file changed during the transfer.", sendCancel = true)
                    }
                    try {
                        sendFileChunk(
                            FileChunkPacket(
                                transferId = state.id,
                                offset = offset,
                                data = buffer.copyOf(read),
                            ),
                        )
                    } catch (_: Exception) {
                        return failSend(state, "The connection was lost.", sendCancel = false)
                    }
                    offset += read
                    val now = System.nanoTime()
                    if (offset >= state.size || now - lastReportNanos >= progressIntervalMs * 1_000_000L) {
                        lastReportNanos = now
                        reportSendProgress(state, displayName, offset, onProgress)
                    }
                }
            }

            state.errorMessage?.let { error ->
                return failSend(state, error, sendCancel = false)
            }
            currentCoroutineContext().ensureActive()
            try {
                sendControl(
                    ControlMessage(
                        type = ControlTypes.FILE_COMPLETE,
                        transferId = state.id.toString(),
                        fileSize = state.size,
                    ),
                )
            } catch (_: Exception) {
                return failSend(state, "The connection was lost.", sendCancel = false)
            }

            val done = withTimeoutOrNull(responseTimeoutMs) { state.finished.await() }
                ?: return failSend(state, "The host did not confirm the transfer.", sendCancel = true)
            if (done.error != null) {
                return failSend(state, done.error, sendCancel = false)
            }
            val savedName = done.fileName?.takeIf { it.isNotBlank() } ?: displayName
            if (state.clipboardGroup == null) {
                reportSendProgress(state, savedName, state.size, onProgress)
            }
            clearProgress(FileTransferDirection.Send, state.id)
            if (state.clipboardGroup == null) {
                emitEvent(
                    FileTransferEvent.Completed(
                        transferId = state.id,
                        direction = FileTransferDirection.Send,
                        fileName = savedName,
                        fileSize = state.size,
                        resumed = state.resumed,
                    ),
                )
            }
            return FileTransferOutcome.ok(savedName, resumed = state.resumed)
        } catch (_: CancellationException) {
            if (started && !closed) {
                withContext(NonCancellable) {
                    try {
                        sendControl(
                            ControlMessage(
                                type = ControlTypes.FILE_CANCEL,
                                transferId = state.id.toString(),
                            ),
                        )
                    } catch (_: Exception) {
                        // Best effort; the session may already be gone.
                    }
                }
            }
            clearProgress(FileTransferDirection.Send, state.id)
            emitEvent(
                FileTransferEvent.Canceled(
                    transferId = state.id,
                    direction = FileTransferDirection.Send,
                    fileName = state.acceptedName ?: state.fileName,
                    clipboardGroup = state.clipboardGroup,
                ),
            )
            return FileTransferOutcome.canceled()
        }
    }

    private fun reportSendPreparingProgress(state: SendState, hashedBytes: Long) {
        if (state.clipboardGroup != null) {
            return
        }
        val totalBytes = state.size.coerceAtLeast(0L)
        val hashed = hashedBytes.coerceIn(0L, totalBytes)
        if (state.lastPreparingBytes == hashed) {
            return
        }
        state.lastPreparingBytes = hashed
        val progress = FileTransferProgress(
            transferId = state.id,
            direction = FileTransferDirection.Send,
            fileName = state.fileName,
            bytesTransferred = hashed,
            totalBytes = totalBytes,
            resumed = false,
            preparing = true,
            paused = state.paused,
        )
        setProgress(progress)
        emitEvent(FileTransferEvent.Progress(progress))
    }

    private fun reportSendProgress(
        state: SendState,
        fileName: String,
        bytes: Long,
        onProgress: ((FileTransferProgress) -> Unit)?,
    ) {
        val progress = FileTransferProgress(
            transferId = state.id,
            direction = FileTransferDirection.Send,
            fileName = fileName,
            bytesTransferred = bytes,
            totalBytes = state.size,
            resumed = state.resumed,
            paused = state.paused,
        )
        if (state.clipboardGroup == null) {
            setProgress(progress)
            emitEvent(FileTransferEvent.Progress(progress))
        }
        onProgress?.invoke(progress)
    }

    private suspend fun failSend(
        state: SendState,
        message: String,
        sendCancel: Boolean,
    ): FileTransferOutcome {
        if (sendCancel && !closed) {
            try {
                sendControl(
                    ControlMessage(
                        type = ControlTypes.FILE_CANCEL,
                        transferId = state.id.toString(),
                    ),
                )
            } catch (_: Exception) {
                // Best effort cleanup of the host-side partial file.
            }
        }
        clearProgress(FileTransferDirection.Send, state.id)
        emitEvent(
            FileTransferEvent.Failed(
                transferId = state.id,
                direction = FileTransferDirection.Send,
                fileName = state.acceptedName ?: state.fileName,
                message = message,
                clipboardGroup = state.clipboardGroup,
            ),
        )
        return FileTransferOutcome.fail(message)
    }

    private suspend fun handleControlMessage(message: ControlMessage) {
        when (message.type) {
            ControlTypes.FILE_ACCEPT,
            ControlTypes.FILE_DONE,
            ControlTypes.FILE_ERROR,
            -> handleSendResponse(message)

            ControlTypes.HOST_FILE_START -> handleHostFileStart(message)
            ControlTypes.HOST_FILE_COMPLETE -> handleHostFileComplete(message)
            ControlTypes.HOST_FILE_CANCEL -> handleHostFileCancel(message)
            else -> Unit
        }
    }

    private fun handleSendResponse(message: ControlMessage) {
        val state = synchronized(lock) { sendState } ?: return
        if (!matchesTransfer(message.transferId, state.id)) {
            return
        }
        when (message.type) {
            ControlTypes.FILE_ACCEPT -> state.accepted.complete(
                SendAccepted(message.fileName, null, message.resumeOffset ?: 0L),
            )
            ControlTypes.FILE_DONE -> state.finished.complete(SendFinished(message.fileName, null))
            ControlTypes.FILE_ERROR -> {
                val error = message.message?.takeIf { it.isNotBlank() }
                    ?: "The host could not receive the file."
                state.errorMessage = error
                state.accepted.complete(SendAccepted(null, error, 0L))
                state.finished.complete(SendFinished(null, error))
            }
        }
    }

    private suspend fun handleHostFileStart(message: ControlMessage) {
        val transferId = parseTransferId(message.transferId) ?: return
        if (transferId.mostSignificantBits == 0L && transferId.leastSignificantBits == 0L) {
            return
        }
        if (!enabled) {
            rejectHostFile(transferId, disabledMessage)
            return
        }
        val size = message.fileSize
        if (size == null || size < 0L || size > FileTransferRules.MAX_FILE_SIZE) {
            rejectHostFile(transferId, "The file size is not supported (maximum 2 GB).")
            return
        }
        val safeName = FileTransferRules.sanitizeFileName(message.fileName)
        if (safeName.isEmpty()) {
            rejectHostFile(transferId, "The file name is not valid.")
            return
        }
        var resumeKey: String? = null
        if (!message.resumeKey.isNullOrEmpty()) {
            resumeKey = FileTransferRules.tryValidateResumeKey(message.resumeKey)
            if (resumeKey == null) {
                rejectHostFile(transferId, "The resume key is not valid.")
                return
            }
        }
        var clipboardGroup: String? = null
        var clipboardLast = false
        if (!message.clipboardGroup.isNullOrEmpty()) {
            val parsedGroup = try {
                UUID.fromString(message.clipboardGroup.trim())
            } catch (_: Exception) {
                null
            }
            if (parsedGroup == null ||
                (parsedGroup.mostSignificantBits == 0L && parsedGroup.leastSignificantBits == 0L)
            ) {
                rejectHostFile(transferId, "The clipboard file group is not valid.")
                return
            }
            if (size > ClipboardRules.MAX_FILE_BYTES) {
                rejectHostFile(
                    transferId,
                    "Clipboard sync skips files larger than ${ClipboardRules.MAX_FILE_BYTES / (1024 * 1024)} MB.",
                )
                return
            }
            clipboardGroup = parsedGroup.toString()
            clipboardLast = message.clipboardLast ?: false
            val nowMs = System.currentTimeMillis()
            pruneHostClipboardGroups(nowMs)
            val batch = hostClipboardGroups[clipboardGroup]
            val limitError = when {
                batch == null && hostClipboardGroups.size >= MAX_ACTIVE_CLIPBOARD_GROUPS ->
                    "Too many clipboard file batches are already in progress."

                batch == null && hostClipboardGroupTimestamps.size >= MAX_CLIPBOARD_GROUPS_PER_WINDOW ->
                    "Too many clipboard file batches received. Wait a moment and try again."

                batch != null && batch.fileCount >= ClipboardRules.MAX_FILES ->
                    "Clipboard sync supports at most ${ClipboardRules.MAX_FILES} files at a time."

                batch != null && batch.totalBytes + size > ClipboardRules.MAX_FILES_TOTAL_BYTES ->
                    "Clipboard sync skips more than ${ClipboardRules.MAX_FILES_TOTAL_BYTES / (1024 * 1024)} MB of files at a time."

                else -> {
                    if (batch == null) {
                        hostClipboardGroupTimestamps.addLast(nowMs)
                    }
                    null
                }
            }
            if (limitError != null) {
                rejectHostFile(transferId, limitError)
                return
            }
        }

        if (activeOffer != null || receiveState != null) {
            rejectHostFile(transferId, "Another file transfer is already in progress.")
            return
        }

        val resumeOffset = if (resumeKey != null) {
            try {
                inspectResumeOffset(resumeKey, size).coerceIn(0L, size)
            } catch (_: Exception) {
                0L
            }
        } else {
            0L
        }
        val offer = FileTransferOffer(
            transferId = transferId,
            fileName = safeName,
            fileSize = size,
            expiresAtMs = System.currentTimeMillis() + offerTimeoutMs,
            resumeKey = resumeKey,
            resumeOffset = resumeOffset,
        )
        if (clipboardGroup != null) {
            // Clipboard file batches are accepted automatically (no prompt); limits were checked above.
            acceptOfferInternal(offer, clipboardGroup, clipboardLast)
            return
        }
        if (autoAcceptOffers) {
            acceptOfferInternal(offer, clipboardGroup = null, clipboardLast = false)
            return
        }
        val pending = PendingOffer(offer)
        pending.expiryJob = engineScope.launch {
            delay(offerTimeoutMs)
            localCommands.trySend(EngineCommand.OfferExpired(transferId))
        }
        activeOffer = pending
        _pendingOffer.value = offer
        emitEvent(FileTransferEvent.Offered(offer))
    }

    private suspend fun handleAcceptOffer(transferId: UUID) {
        val pending = activeOffer
        if (pending == null || pending.offer.transferId != transferId) {
            return
        }
        pending.expiryJob?.cancel()
        activeOffer = null
        _pendingOffer.value = null
        acceptOfferInternal(pending.offer, clipboardGroup = null, clipboardLast = false)
    }

    private suspend fun acceptOfferInternal(
        offer: FileTransferOffer,
        clipboardGroup: String?,
        clipboardLast: Boolean,
    ) {
        val transferId = offer.transferId
        val size = offer.fileSize
        val state = ReceiveState(transferId, offer.fileName, size, clipboardGroup, clipboardLast)
        state.resumeKey = offer.resumeKey
        receiveState = state

        val target = try {
            createReceiveTarget(state.fileName, state.resumeKey, size)
        } catch (_: Exception) {
            null
        }
        if (target == null) {
            receiveState = null
            clearHostClipboardGroup(clipboardGroup)
            failAcceptedOffer(transferId, state.fileName, clipboardGroup)
            return
        }
        val targetOffset = target.resumeOffset
        if (targetOffset < 0L || targetOffset > size) {
            try {
                target.abort(false)
            } catch (_: Exception) {
                // Best effort cleanup.
            }
            receiveState = null
            clearHostClipboardGroup(clipboardGroup)
            failAcceptedOffer(transferId, state.fileName, clipboardGroup)
            return
        }
        val output = try {
            target.open()
        } catch (_: Exception) {
            try {
                // Keep a pre-existing resumable partial if opening the stream failed.
                target.abort(preservePartial = state.resumeKey != null)
            } catch (_: Exception) {
                // Best effort cleanup.
            }
            receiveState = null
            clearHostClipboardGroup(clipboardGroup)
            failAcceptedOffer(transferId, state.fileName, clipboardGroup)
            return
        }
        state.target = target
        state.stream = output
        state.savedName = target.fileName.takeIf { it.isNotBlank() } ?: state.fileName
        state.resumeOffset = targetOffset
        state.received = targetOffset
        state.wasResumed = targetOffset > 0L

        val accepted = try {
            sendControl(
                ControlMessage(
                    type = ControlTypes.HOST_FILE_ACCEPT,
                    transferId = transferId.toString(),
                    fileName = state.savedName,
                    resumeOffset = state.received,
                ),
            )
            true
        } catch (_: Exception) {
            false
        }
        if (!accepted) {
            if (receiveState === state) {
                receiveState = null
            }
            abortReceiveTarget(state, preservePartial = false)
            clearHostClipboardGroup(clipboardGroup)
            clearProgress(FileTransferDirection.Receive, transferId)
            if (clipboardGroup == null) {
                emitEvent(
                    FileTransferEvent.Failed(
                        transferId = transferId,
                        direction = FileTransferDirection.Receive,
                        fileName = state.savedName,
                        message = "The connection was lost.",
                    ),
                )
            }
            return
        }

        state.lastReportNanos = System.nanoTime()
        if (clipboardGroup == null) {
            val progress = FileTransferProgress(
                transferId = transferId,
                direction = FileTransferDirection.Receive,
                fileName = state.savedName,
                bytesTransferred = state.received,
                totalBytes = size,
                resumed = state.wasResumed,
            )
            setProgress(progress)
            emitEvent(FileTransferEvent.Started(progress))
        }
    }

    private suspend fun failAcceptedOffer(
        transferId: UUID,
        fileName: String,
        clipboardGroup: String? = null,
    ) {
        val message = "This device could not save the file."
        clearHostClipboardGroup(clipboardGroup)
        try {
            sendControl(
                ControlMessage(
                    type = ControlTypes.HOST_FILE_ERROR,
                    transferId = transferId.toString(),
                    message = message,
                ),
            )
        } catch (_: Exception) {
            // Best effort; the host will cancel the offer if the session is gone.
        }
        if (clipboardGroup == null) {
            emitEvent(
                FileTransferEvent.Failed(
                    transferId = transferId,
                    direction = FileTransferDirection.Receive,
                    fileName = fileName,
                    message = message,
                ),
            )
        }
    }

    private suspend fun handleIncomingChunk(chunk: FileChunkPacket) {
        val state = receiveState ?: return
        if (state.id != chunk.transferId) {
            return
        }
        val stream = state.stream ?: return
        if (chunk.offset != state.received) {
            failIncoming(state, "The file data arrived out of order.")
            return
        }
        if (state.received + chunk.data.size > state.size) {
            failIncoming(state, "The file was larger than announced.")
            return
        }
        try {
            stream.write(chunk.data)
        } catch (_: Exception) {
            failIncoming(state, "This device could not save the file.")
            return
        }
        state.received += chunk.data.size
        val now = System.nanoTime()
        if (state.clipboardGroup == null &&
            (state.received >= state.size || now - state.lastReportNanos >= progressIntervalMs * 1_000_000L)
        ) {
            state.lastReportNanos = now
            reportReceiveProgress(state, state.received)
        }
    }

    private fun reportReceiveProgress(state: ReceiveState, bytes: Long) {
        val progress = FileTransferProgress(
            transferId = state.id,
            direction = FileTransferDirection.Receive,
            fileName = state.savedName,
            bytesTransferred = bytes,
            totalBytes = state.size,
            resumed = state.wasResumed,
        )
        setProgress(progress)
        emitEvent(FileTransferEvent.Progress(progress))
    }

    private fun reportReceiveFinalizingProgress(state: ReceiveState, copied: Long, total: Long) {
        if (state.clipboardGroup != null) {
            return
        }
        state.finalizingStarted = true
        val totalBytes = if (state.size > 0L) state.size else total.coerceAtLeast(0L)
        val copiedBytes = copied.coerceIn(0L, totalBytes)
        state.lastFinalizingBytes = copiedBytes
        val progress = FileTransferProgress(
            transferId = state.id,
            direction = FileTransferDirection.Receive,
            fileName = state.savedName,
            bytesTransferred = copiedBytes,
            totalBytes = totalBytes,
            resumed = state.wasResumed,
            finalizing = true,
        )
        setProgress(progress)
        emitEvent(FileTransferEvent.Progress(progress))
    }

    private suspend fun handleHostFileComplete(message: ControlMessage) {
        val transferId = parseTransferId(message.transferId) ?: return
        val state = receiveState
        if (state == null || state.id != transferId) {
            return
        }
        if (state.received != state.size) {
            failIncoming(state, "The file size did not match the announcement.")
            return
        }
        val target = state.target
        val committedName: String? = try {
            target?.commitWithProgress(
                onProgress = { copied, total -> reportReceiveFinalizingProgress(state, copied, total) },
                isCanceled = { state.cancelRequested || closed },
            )?.takeIf { it.isNotBlank() } ?: state.savedName
        } catch (_: FileTransferCanceledException) {
            if (closed) {
                // Session teardown: cleanupOnClose aborts the target, preserves resumable
                // partials and reports the connection loss.
                return
            }
            cancelReceiveState(state)
            return
        } catch (_: Exception) {
            null
        }
        if (committedName == null) {
            failIncoming(state, "This device could not finish writing the file.")
            return
        }
        val savedLocation = try {
            target?.savedLocation
        } catch (_: Exception) {
            null
        }
        receiveState = null
        state.target = null
        state.stream = null
        state.savedName = committedName
        val group = state.clipboardGroup
        if (group == null) {
            if (state.finalizingStarted) {
                if (state.lastFinalizingBytes != state.size) {
                    reportReceiveFinalizingProgress(state, state.size, state.size)
                }
            } else {
                reportReceiveProgress(state, state.size)
            }
        }
        try {
            sendControl(
                ControlMessage(
                    type = ControlTypes.HOST_FILE_DONE,
                    transferId = transferId.toString(),
                    fileName = committedName,
                    fileSize = state.size,
                ),
            )
        } catch (_: Exception) {
            // The file is saved locally; the host notices a lost session on its own.
        }
        clearProgress(FileTransferDirection.Receive, transferId)
        if (group == null) {
            emitEvent(
                FileTransferEvent.Completed(
                    transferId = transferId,
                    direction = FileTransferDirection.Receive,
                    fileName = committedName,
                    fileSize = state.size,
                    resumed = state.wasResumed,
                ),
            )
        } else {
            val batch = hostClipboardGroups.getOrPut(group) { ClipboardFileBatch() }
            if (!savedLocation.isNullOrEmpty()) {
                batch.locations += savedLocation
            }
            batch.fileCount += 1
            batch.totalBytes += state.size
            if (state.clipboardLast) {
                hostClipboardGroups.remove(group)
                val locations = batch.locations.toList()
                if (locations.isNotEmpty() && enabled) {
                    emitEvent(FileTransferEvent.ClipboardFilesReceived(locations))
                }
            }
        }
    }

    private fun handleHostFileCancel(message: ControlMessage) {
        val transferId = parseTransferId(message.transferId) ?: return
        val state = receiveState ?: return
        if (state.id != transferId) {
            return
        }
        receiveState = null
        abortReceiveTarget(state, preservePartial = state.resumeKey != null)
        clearHostClipboardGroup(state.clipboardGroup)
        clearProgress(FileTransferDirection.Receive, transferId)
        if (state.clipboardGroup == null) {
            emitEvent(
                FileTransferEvent.Canceled(
                    transferId = transferId,
                    direction = FileTransferDirection.Receive,
                    fileName = state.savedName,
                ),
            )
        }
    }

    private suspend fun handleDeclineOffer(transferId: UUID) {
        val pending = activeOffer ?: return
        if (pending.offer.transferId != transferId) {
            return
        }
        pending.expiryJob?.cancel()
        activeOffer = null
        _pendingOffer.value = null
        rejectHostFile(transferId, "The file transfer was declined.")
    }

    private suspend fun handleOfferExpired(transferId: UUID) {
        val pending = activeOffer ?: return
        if (pending.offer.transferId != transferId) {
            return
        }
        activeOffer = null
        _pendingOffer.value = null
        rejectHostFile(transferId, "The file offer timed out.")
    }

    private suspend fun handleCancelReceive(transferId: UUID?) {
        val state = receiveState ?: return
        if (transferId != null && state.id != transferId) {
            return
        }
        cancelReceiveState(state)
    }

    private suspend fun cancelReceiveState(state: ReceiveState) {
        if (receiveState !== state) {
            return
        }
        receiveState = null
        abortReceiveTarget(state, preservePartial = state.resumeKey != null)
        clearHostClipboardGroup(state.clipboardGroup)
        clearProgress(FileTransferDirection.Receive, state.id)
        try {
            sendControl(
                ControlMessage(
                    type = ControlTypes.HOST_FILE_ERROR,
                    transferId = state.id.toString(),
                    message = "The file transfer was canceled.",
                ),
            )
        } catch (_: Exception) {
            // Best effort; the host will notice the missing completion.
        }
        if (state.clipboardGroup == null) {
            emitEvent(
                FileTransferEvent.Canceled(
                    transferId = state.id,
                    direction = FileTransferDirection.Receive,
                    fileName = state.savedName,
                ),
            )
        }
    }

    private suspend fun failIncoming(state: ReceiveState, message: String) {
        if (receiveState !== state) {
            return
        }
        receiveState = null
        abortReceiveTarget(state, preservePartial = false)
        clearHostClipboardGroup(state.clipboardGroup)
        clearProgress(FileTransferDirection.Receive, state.id)
        try {
            sendControl(
                ControlMessage(
                    type = ControlTypes.HOST_FILE_ERROR,
                    transferId = state.id.toString(),
                    message = message,
                ),
            )
        } catch (_: Exception) {
            // Best effort; the host will notice the missing completion.
        }
        if (state.clipboardGroup == null) {
            emitEvent(
                FileTransferEvent.Failed(
                    transferId = state.id,
                    direction = FileTransferDirection.Receive,
                    fileName = state.savedName,
                    message = message,
                ),
            )
        }
    }

    private fun abortReceiveTarget(state: ReceiveState, preservePartial: Boolean) {
        val target = state.target
        state.target = null
        state.stream = null
        try {
            target?.abort(preservePartial)
        } catch (_: Exception) {
            // Best effort partial-file cleanup.
        }
    }

    private suspend fun rejectHostFile(transferId: UUID, message: String) {
        try {
            sendControl(
                ControlMessage(
                    type = ControlTypes.HOST_FILE_REJECT,
                    transferId = transferId.toString(),
                    message = message,
                ),
            )
        } catch (_: Exception) {
            // Best effort rejection; the session may already be closed.
        }
    }

    private fun cleanupOnClose() {
        val offer = activeOffer
        activeOffer = null
        offer?.expiryJob?.cancel()
        _pendingOffer.value = null

        val state = receiveState
        receiveState = null
        if (state != null) {
            abortReceiveTarget(state, preservePartial = state.resumeKey != null)
            clearHostClipboardGroup(state.clipboardGroup)
            if (state.clipboardGroup == null) {
                emitEvent(
                    FileTransferEvent.Failed(
                        transferId = state.id,
                        direction = FileTransferDirection.Receive,
                        fileName = state.savedName,
                        message = "The connection was lost.",
                    ),
                )
            }
        }
        hostClipboardGroups.clear()
        hostClipboardGroupTimestamps.clear()
        clearAllProgress()
    }

    private fun pruneHostClipboardGroups(nowMs: Long) {
        val iterator = hostClipboardGroups.entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            if (nowMs - entry.value.createdAtMs > CLIPBOARD_GROUP_TTL_MS) {
                iterator.remove()
            }
        }
        val windowCutoff = nowMs - CLIPBOARD_GROUP_RATE_WINDOW_MS
        while (hostClipboardGroupTimestamps.isNotEmpty() &&
            hostClipboardGroupTimestamps.first() < windowCutoff
        ) {
            hostClipboardGroupTimestamps.removeFirst()
        }
    }

    private fun clearHostClipboardGroup(group: String?) {
        if (group != null) {
            hostClipboardGroups.remove(group)
        }
    }

    private fun setProgress(progress: FileTransferProgress) {
        val snapshot = synchronized(lock) {
            progressByDirection[progress.direction] = progress
            progressByDirection.values.sortedBy { it.direction.ordinal }
        }
        _activeTransfers.value = snapshot
    }

    private fun clearProgress(direction: FileTransferDirection, transferId: UUID) {
        val snapshot = synchronized(lock) {
            val current = progressByDirection[direction]
            if (current?.transferId == transferId) {
                progressByDirection.remove(direction)
            }
            progressByDirection.values.sortedBy { it.direction.ordinal }
        }
        _activeTransfers.value = snapshot
    }

    private fun clearAllProgress() {
        synchronized(lock) { progressByDirection.clear() }
        _activeTransfers.value = emptyList()
    }

    private suspend fun skipFully(stream: InputStream, bytes: Long) {
        var remaining = bytes
        val buffer = ByteArray(FileTransferRules.CHUNK_SIZE)
        while (remaining > 0L) {
            currentCoroutineContext().ensureActive()
            val skipped = try {
                stream.skip(remaining)
            } catch (_: Exception) {
                0L
            }
            if (skipped > 0L) {
                remaining -= skipped
                continue
            }
            val read = stream.read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
            if (read <= 0) {
                throw IOException("The file ended before the resume position.")
            }
            remaining -= read
        }
    }

    private fun emitEvent(event: FileTransferEvent) {
        _events.tryEmit(event)
    }

    private fun parseTransferId(raw: String?): UUID? {
        if (raw.isNullOrBlank()) {
            return null
        }
        return try {
            UUID.fromString(raw.trim())
        } catch (_: Exception) {
            null
        }
    }

    private fun matchesTransfer(raw: String?, expected: UUID): Boolean = parseTransferId(raw) == expected

    private sealed interface EngineCommand {
        data class IncomingChunk(val chunk: FileChunkPacket) : EngineCommand
        data class IncomingControl(val message: ControlMessage) : EngineCommand
        data class AcceptOffer(val transferId: UUID) : EngineCommand
        data class DeclineOffer(val transferId: UUID) : EngineCommand
        data class CancelReceive(val transferId: UUID?) : EngineCommand
        data class OfferExpired(val transferId: UUID) : EngineCommand
    }

    private class SendState(
        val id: UUID,
        val fileName: String,
        val size: Long,
        val clipboardGroup: String? = null,
        val clipboardLast: Boolean = false,
    ) {
        val accepted = CompletableDeferred<SendAccepted>()
        val finished = CompletableDeferred<SendFinished>()

        @Volatile
        var errorMessage: String? = null

        @Volatile
        var acceptedName: String? = null

        @Volatile
        var resumed: Boolean = false

        @Volatile
        var cancelRequested: Boolean = false

        @Volatile
        var paused: Boolean = false

        val resumeSignal = Channel<Unit>(Channel.CONFLATED)

        var lastPreparingBytes: Long = -1L
    }

    private data class SendAccepted(
        val fileName: String?,
        val error: String?,
        val resumeOffset: Long,
    )

    private data class SendFinished(val fileName: String?, val error: String?)

    private class PendingOffer(val offer: FileTransferOffer) {
        var expiryJob: Job? = null
    }

    private class ReceiveState(
        val id: UUID,
        val fileName: String,
        val size: Long,
        val clipboardGroup: String? = null,
        val clipboardLast: Boolean = false,
    ) {
        var savedName: String = fileName
        var target: FileTransferTarget? = null
        var stream: java.io.OutputStream? = null
        var received: Long = 0L
        var lastReportNanos: Long = 0L
        var resumeKey: String? = null
        var resumeOffset: Long = 0L
        var wasResumed: Boolean = false
        @Volatile
        var cancelRequested: Boolean = false
        var finalizingStarted: Boolean = false
        var lastFinalizingBytes: Long = -1L
    }

    private class ClipboardFileBatch(
        val locations: MutableList<String> = mutableListOf(),
        var fileCount: Int = 0,
        var totalBytes: Long = 0L,
        val createdAtMs: Long = System.currentTimeMillis(),
    )

    companion object {
        const val DEFAULT_OFFER_TIMEOUT_MS = 60_000L
        const val DEFAULT_RESPONSE_TIMEOUT_MS = 75_000L
        const val DEFAULT_PROGRESS_INTERVAL_MS = 100L
        private const val DEFAULT_COMMAND_CAPACITY = 128
        private const val CLIPBOARD_GROUP_TTL_MS = 60_000L
        private const val CLIPBOARD_GROUP_RATE_WINDOW_MS = 60_000L
        private const val MAX_ACTIVE_CLIPBOARD_GROUPS = 2
        private const val MAX_CLIPBOARD_GROUPS_PER_WINDOW = 10

        /**
         * Creates an engine backed by a live [dev.drishti.core.session.ControllerSession]. The
         * engine collects `session.fileEvents`; pass an IO-dispatched [scope] and keep it until
         * the session ends, then call [close].
         */
        fun forSession(
            session: dev.drishti.core.session.ControllerSession,
            createReceiveTarget: (String, String?, Long) -> FileTransferTarget?,
            inspectResumeOffset: (String, Long) -> Long = { _, _ -> 0L },
            scope: CoroutineScope? = null,
            offerTimeoutMs: Long = DEFAULT_OFFER_TIMEOUT_MS,
            responseTimeoutMs: Long = DEFAULT_RESPONSE_TIMEOUT_MS,
        ): FileTransferEngine {
            val defaultScope = if (scope == null) {
                CoroutineScope(SupervisorJob() + Dispatchers.IO)
            } else {
                null
            }
            val effectiveScope = scope ?: defaultScope!!
            return FileTransferEngine(
                eventsFlow = session.fileEvents,
                sendControl = { session.sendControl(it) },
                sendFileChunk = { session.sendFileChunk(it) },
                createReceiveTarget = createReceiveTarget,
                scope = effectiveScope,
                inspectResumeOffset = inspectResumeOffset,
                enabled = session.info.supportsFileTransfer,
                disabledMessage = if (session.info.viewOnly) {
                    "File transfer is disabled in view-only sessions."
                } else {
                    "File transfer is not available in this session."
                },
                offerTimeoutMs = offerTimeoutMs,
                responseTimeoutMs = responseTimeoutMs,
                ownedScope = defaultScope,
            )
        }
    }
}
