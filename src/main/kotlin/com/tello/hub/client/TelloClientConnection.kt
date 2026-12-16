package com.tello.hub.client

import com.tello.hub.config.ClientConfig
import com.tello.hub.security.TlsConfig
import com.tello.hub.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.OutputStreamWriter
import java.nio.charset.StandardCharsets
import java.util.concurrent.atomic.AtomicBoolean
import javax.net.ssl.SSLSocket

data class ConnectResult(
    val success: Boolean,
    val message: String
)

class TelloClientConnection(
    private val config: ClientConfig
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val writeLock = Any()
    private val closed = AtomicBoolean(false)

    private var socket: SSLSocket? = null
    private var reader: BufferedReader? = null
    private var writer: BufferedWriter? = null
    private var readJob: Job? = null

    fun connect(): ConnectResult {
        return try {
            val context = TlsConfig.clientContext()
            val sslSocket = context.socketFactory.createSocket(
                config.host,
                config.port
            ) as SSLSocket

            sslSocket.soTimeout = 5_000
            sslSocket.startHandshake()

            val input = sslSocket.inputStream.bufferedReader(StandardCharsets.UTF_8)
            val output = BufferedWriter(
                OutputStreamWriter(
                    sslSocket.outputStream,
                    StandardCharsets.UTF_8
                )
            )

            socket = sslSocket
            reader = input
            writer = output

            send("AUTH:${config.username}:${config.password}")

            val response = input.readLine()
                ?: return ConnectResult(false, "El servidor cerro la conexion.")

            if (!response.startsWith("AUTH_OK:", ignoreCase = true)) {
                close()
                return ConnectResult(false, response)
            }

            sslSocket.soTimeout = 0
            ConnectResult(true, response)
        } catch (exception: Exception) {
            Log.error("CLIENT", "No se pudo conectar a ${config.host}:${config.port}", exception)
            close()
            ConnectResult(false, exception.message ?: exception.javaClass.simpleName)
        }
    }

    fun startListening(
        onLine: (String) -> Unit,
        onError: (Throwable) -> Unit = {}
    ) {
        val input = reader ?: return

        readJob = scope.launch {
            try {
                while (isActive) {
                    val line = input.readLine() ?: break
                    onLine(line)
                }
            } catch (exception: Exception) {
                if (!closed.get()) {
                    onError(exception)
                }
            }
        }
    }

    fun send(line: String): Boolean {
        val output = writer ?: return false

        return try {
            synchronized(writeLock) {
                output.write(line)
                output.newLine()
                output.flush()
            }
            true
        } catch (exception: Exception) {
            Log.warn("CLIENT", "No se pudo enviar '$line': ${exception.message}")
            false
        }
    }

    fun requestControl(): Boolean = send("REQUEST_CONTROL")

    fun releaseControl(token: String): Boolean =
        send("RELEASE_CONTROL:$token")

    fun sendFlightCommand(token: String, command: String): Boolean =
        send("COMMAND:$command;TOKEN:$token")

    fun status(): Boolean = send("STATUS")

    fun close() {
        if (!closed.compareAndSet(false, true)) {
            return
        }

        readJob?.cancel()
        readJob = null

        runCatching { socket?.close() }
        socket = null
        reader = null
        writer = null

        scope.cancel()
    }
}
