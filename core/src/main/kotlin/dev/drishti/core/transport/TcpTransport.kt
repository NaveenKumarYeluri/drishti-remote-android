package dev.drishti.core.transport

import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Length-prefixed TCP transport used for direct / LAN sessions. Frame layout:
 * `[kind:1][length:int32 big-endian][payload]`. Text frames are UTF-8, binary frames carry
 * AES-GCM sealed session packets. Frames before the handshake completes are plaintext SRP
 * messages, which are safe to send over an untrusted channel.
 */
class TcpTransport private constructor(private val socket: Socket) : Transport {
    companion object {
        const val DEFAULT_PORT = 47821
        const val DEFAULT_CONNECT_TIMEOUT_MS = 12_000
        const val MAX_FRAME_BYTES = 16 * 1024 * 1024
        private const val FRAME_KIND_TEXT = 1
        private const val FRAME_KIND_BINARY = 2
        private const val HEADER_SIZE = 5

        /** Wraps an already-connected socket, e.g. one returned by `ServerSocket.accept()`. */
        fun fromConnectedSocket(socket: Socket): TcpTransport {
            require(socket.isConnected && !socket.isClosed) { "The socket is not connected." }
            socket.tcpNoDelay = true
            return TcpTransport(socket)
        }

        suspend fun connect(
            host: String,
            port: Int = DEFAULT_PORT,
            connectTimeoutMs: Int = DEFAULT_CONNECT_TIMEOUT_MS,
        ): TcpTransport {
            require(host.isNotBlank()) { "Host is required." }
            require(port in 1..65535) { "Port must be between 1 and 65535." }
            require(connectTimeoutMs > 0) { "Connect timeout must be positive." }
            return suspendCancellableCoroutine { continuation ->
                val socket = Socket()
                continuation.invokeOnCancellation {
                    runCatching { socket.close() }
                }
                val thread = Thread({
                    try {
                        socket.tcpNoDelay = true
                        socket.keepAlive = true
                        socket.connect(InetSocketAddress(host.trim(), port), connectTimeoutMs)
                        val transport = TcpTransport(socket)
                        if (continuation.isActive) {
                            continuation.resumeWith(Result.success(transport))
                        } else {
                            runCatching { socket.close() }
                        }
                    } catch (e: Throwable) {
                        runCatching { socket.close() }
                        if (continuation.isActive) {
                            continuation.resumeWith(Result.failure(e))
                        }
                    }
                }, "drishti-tcp-connect")
                thread.isDaemon = true
                thread.start()
            }
        }
    }

    override val kind: TransportKind = TransportKind.DirectTcp

    private val sendMutex = Mutex()
    private val closed = AtomicBoolean(false)
    private val input: InputStream = socket.getInputStream()
    private val output: OutputStream = socket.getOutputStream()

    val remoteEndPoint: String?
        get() = socket.remoteSocketAddress?.toString()

    override suspend fun sendText(text: String) {
        sendFrame(FRAME_KIND_TEXT, text.toByteArray(Charsets.UTF_8))
    }

    override suspend fun sendBinary(data: ByteArray) {
        sendFrame(FRAME_KIND_BINARY, data)
    }

    private suspend fun sendFrame(kind: Int, payload: ByteArray) {
        if (payload.size > MAX_FRAME_BYTES) {
            throw IOException("Frame of ${payload.size} bytes exceeds the $MAX_FRAME_BYTES byte limit.")
        }
        if (closed.get()) {
            throw IOException("TCP transport is closed.")
        }
        val header = ByteArray(HEADER_SIZE)
        header[0] = kind.toByte()
        ByteBuffer.wrap(header, 1, 4).putInt(payload.size)
        sendMutex.withLock {
            if (closed.get()) {
                throw IOException("TCP transport is closed.")
            }
            withContext(Dispatchers.IO) {
                try {
                    output.write(header)
                    if (payload.isNotEmpty()) {
                        output.write(payload)
                    }
                    output.flush()
                } catch (e: IOException) {
                    throw IOException("Failed to send frame.", e)
                }
            }
        }
    }

    override suspend fun receive(): TransportFrame? = withContext(Dispatchers.IO) {
        if (closed.get()) {
            return@withContext null
        }
        try {
            val header = ByteArray(HEADER_SIZE)
            val first = input.read()
            if (first == -1) {
                return@withContext null
            }
            header[0] = first.toByte()
            readFully(header, 1, HEADER_SIZE - 1)
            val kind = header[0].toInt() and 0xFF
            val length = ByteBuffer.wrap(header).getInt(1)
            if (length < 0 || length > MAX_FRAME_BYTES) {
                return@withContext null
            }
            val payload = ByteArray(length)
            if (length > 0) {
                readFully(payload, 0, length)
            }
            when (kind) {
                FRAME_KIND_TEXT -> TransportFrame.Text(String(payload, Charsets.UTF_8))
                FRAME_KIND_BINARY -> TransportFrame.Binary(payload)
                else -> null
            }
        } catch (_: IOException) {
            null
        }
    }

    private fun readFully(buffer: ByteArray, offset: Int, length: Int) {
        var read = 0
        while (read < length) {
            val count = input.read(buffer, offset + read, length - read)
            if (count < 0) {
                throw EOFException("Stream ended mid-frame.")
            }
            read += count
        }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) {
            return
        }
        try {
            input.close()
        } catch (_: IOException) {
            // ignored
        }
        try {
            output.close()
        } catch (_: IOException) {
            // ignored
        }
        try {
            socket.close()
        } catch (_: IOException) {
            // ignored
        }
    }
}
