package dev.drishti.core.protocol

/** Ordered file-transfer traffic from the host, delivered in the same order as the receive loop. */
sealed interface FileSessionEvent {
    data class Control(val message: ControlMessage) : FileSessionEvent

    data class Chunk(val chunk: FileChunkPacket) : FileSessionEvent
}

/** Control message types that belong to file transfer in either direction. */
fun isFileTransferControlType(type: String): Boolean = type in FILE_TRANSFER_CONTROL_TYPES

private val FILE_TRANSFER_CONTROL_TYPES = setOf(
    ControlTypes.FILE_START,
    ControlTypes.FILE_COMPLETE,
    ControlTypes.FILE_CANCEL,
    ControlTypes.FILE_ACCEPT,
    ControlTypes.FILE_DONE,
    ControlTypes.FILE_ERROR,
    ControlTypes.HOST_FILE_START,
    ControlTypes.HOST_FILE_COMPLETE,
    ControlTypes.HOST_FILE_CANCEL,
    ControlTypes.HOST_FILE_ACCEPT,
    ControlTypes.HOST_FILE_REJECT,
    ControlTypes.HOST_FILE_DONE,
    ControlTypes.HOST_FILE_ERROR,
)
