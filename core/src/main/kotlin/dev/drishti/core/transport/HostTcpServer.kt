package dev.drishti.core.transport

import java.io.IOException
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Direct TCP listener for the Android host. Each accepted socket is wrapped in a
 * [TcpTransport] and handed to [onConnection] on its own IO coroutine; [localPort] reflects the
 * bound port (useful for tests using port 0).
 */
class HostTcpServer(
    private val port: Int = TcpTransport.DEFAULT_PORT,
    private val scope: CoroutineScope,
    private val onConnection: suspend (Transport) -> Unit,
) : AutoCloseable {
    private var serverSocket: ServerSocket? = null
    private var acceptJob: Job? = null
    private val connections = ConcurrentHashMap.newKeySet<Job>()

    val localPort: Int
        get() = serverSocket?.localPort ?: port

    val isRunning: Boolean
        get() = serverSocket?.isClosed == false

    fun start() {
        if (serverSocket != null) {
            return
        }
        require(port in 0..65535) { "Port must be between 0 and 65535." }
        val socket = ServerSocket()
        try {
            socket.reuseAddress = true
            socket.bind(InetSocketAddress(port))
        } catch (e: Exception) {
            try {
                socket.close()
            } catch (_: IOException) {
                // ignored
            }
            throw IOException("Could not listen for direct connections on TCP port $port.", e)
        }
        serverSocket = socket
        acceptJob = scope.launch(Dispatchers.IO) {
            acceptLoop(socket)
        }
    }

    private suspend fun acceptLoop(socket: ServerSocket) {
        while (currentCoroutineContext().isActive && !socket.isClosed) {
            val client = try {
                socket.accept()
            } catch (e: IOException) {
                if (socket.isClosed) {
                    break
                }
                if (e is java.net.SocketException) {
                    break
                }
                continue
            }
            if (connections.size >= MAX_CONNECTIONS) {
                try {
                    client.close()
                } catch (_: IOException) {
                    // ignored
                }
                continue
            }
            val job = scope.launch(Dispatchers.IO) {
                try {
                    val transport = TcpTransport.fromConnectedSocket(client)
                    transport.setReadTimeout(PRE_AUTH_READ_TIMEOUT_MS)
                    transport.setMaxReceiveFrameBytes(TcpTransport.PRE_AUTH_MAX_FRAME_BYTES)
                    onConnection(transport)
                } catch (e: CancellationException) {
                    try {
                        client.close()
                    } catch (_: IOException) {
                        // ignored
                    }
                    throw e
                } catch (_: Exception) {
                    try {
                        client.close()
                    } catch (_: IOException) {
                        // ignored
                    }
                }
            }
            connections.add(job)
            job.invokeOnCompletion { connections.remove(job) }
        }
    }

    override fun close() {
        acceptJob?.cancel()
        acceptJob = null
        val socket = serverSocket
        serverSocket = null
        try {
            socket?.close()
        } catch (_: IOException) {
            // ignored
        }
        val active = connections.toList()
        connections.clear()
        active.forEach { job -> job.cancel() }
    }

    companion object {
        const val MAX_CONNECTIONS = 32
        private const val PRE_AUTH_READ_TIMEOUT_MS = 25_000
    }
}
