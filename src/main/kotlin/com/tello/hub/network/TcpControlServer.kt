package com.tello.hub.network

import com.tello.hub.model.FlightHistory
import com.tello.hub.model.HistoryEntry
import com.tello.hub.model.QueueEvent
import com.tello.hub.model.TelemetryStore
import com.tello.hub.queue.FlightQueueManager
import com.tello.hub.security.PasswordStore
import com.tello.hub.security.TlsConfig
import com.tello.hub.service.CommandService
import com.tello.hub.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.BufferedWriter
import java.io.OutputStreamWriter
import java.net.SocketException
import java.nio.charset.StandardCharsets
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.SSLSocket

class TcpControlServer(
    private val scope: CoroutineScope,
    private val port: Int,
    private val passwordStore: PasswordStore,
    private val queue: FlightQueueManager,
    private val telemetryStore: TelemetryStore,
    private val commandService: CommandService,
    private val history: FlightHistory
) {
    private var serverSocket: SSLServerSocket? = null
    private var acceptJob: Job? = null

    fun start() {
        val context = TlsConfig.serverContext()
        val socket = context.serverSocketFactory.createServerSocket(port) as SSLServerSocket
        socket.reuseAddress = true
        serverSocket = socket

        acceptJob = scope.launch(Dispatchers.IO) {
            while (isActive) {
                try {
                    val client = socket.accept() as SSLSocket
                    launch {
                        handleClient(client)
                    }
                } catch (exception: SocketException) {
                    if (isActive) {
                        Log.warn("TCP", "Socket TCP cerrado: ${exception.message}")
                    }
                } catch (exception: Exception) {
                    if (isActive) {
                        Log.error("TCP", "Error aceptando cliente.", exception)
                    }
                }
            }
        }

        Log.info("TCP", "Servidor TLS escuchando en 0.0.0.0:$port")
    }

    fun stop() {
        acceptJob?.cancel()
        acceptJob = null
        runCatching { serverSocket?.close() }
        serverSocket = null
        Log.info("TCP", "Servidor TCP detenido.")
    }

    private suspend fun handleClient(socket: SSLSocket) = coroutineScope {
        val clientAddress = socket.remoteSocketAddress?.toString() ?: "desconocido"
        Log.info("TCP", "Nueva conexion TLS desde $clientAddress")

        socket.use { sslSocket ->
            val reader = sslSocket.inputStream.bufferedReader(StandardCharsets.UTF_8)
            val writer = BufferedWriter(
                OutputStreamWriter(sslSocket.outputStream, StandardCharsets.UTF_8)
            )
            val outgoing = Channel<String>(Channel.UNLIMITED)

            val writerJob = launch(Dispatchers.IO) {
                try {
                    for (line in outgoing) {
                        writer.write(line)
                        writer.newLine()
                        writer.flush()
                    }
                } catch (_: Exception) {
                    outgoing.close()
                }
            }

            var username: String? = null
            var clientId: String? = null
            var requestJob: Job? = null
            var telemetryJob: Job? = null
            var queueJob: Job? = null
            var eventsJob: Job? = null

            try {
                val authLine = reader.readLine() ?: return@use
                val credentials = parseAuth(authLine) ?: run {
                    outgoing.send("AUTH_ERROR:formato")
                    return@use
                }

                val candidateUser = credentials.first
                val candidatePassword = credentials.second

                if (!passwordStore.verify(candidateUser, candidatePassword)) {
                    history.record(
                        HistoryEntry(
                            username = candidateUser,
                            clientId = clientAddress,
                            command = "AUTH",
                            accepted = false,
                            detail = "credenciales invalidas"
                        )
                    )
                    outgoing.send("AUTH_ERROR:credenciales")
                    return@use
                }

                val currentClientId = UUID.randomUUID().toString()
                username = candidateUser
                clientId = currentClientId
                val grantedToken = AtomicReference<String?>(null)

                telemetryJob = launch {
                    telemetryStore.flow.collect { telemetry ->
                        outgoing.send("TELEMETRY:${telemetry.toJson()}")
                    }
                }

                queueJob = launch {
                    queue.snapshot.collect { snapshot ->
                        outgoing.send("QUEUE:${snapshot.toJson()}")
                    }
                }

                eventsJob = launch {
                    queue.events.collect { event ->
                        if (event is QueueEvent.Revoked && event.clientId == currentClientId) {
                            grantedToken.set(null)
                            outgoing.send("REVOKED:${event.reason}")
                        }
                    }
                }

                outgoing.send("AUTH_OK:$candidateUser")
                Log.info("TCP", "Cliente autenticado: $candidateUser ($currentClientId)")

                while (isActive) {
                    val line = reader.readLine() ?: break

                    when {
                        line.equals("REQUEST_CONTROL", ignoreCase = true) -> {
                            if (requestJob?.isActive == true || grantedToken.get() != null) {
                                outgoing.send("ERROR:ya_estas_en_cola_o_tienes_turno")
                                continue
                            }

                            requestJob = launch {
                                try {
                                    val grant = queue.requestControl(candidateUser, currentClientId)
                                    grantedToken.set(grant.token)
                                    outgoing.send("GRANTED:${grant.token}:${grant.expiresAt}")
                                } catch (cancellation: CancellationException) {
                                    throw cancellation
                                } catch (exception: Exception) {
                                    outgoing.send("ERROR:${exception.message}")
                                }
                            }
                        }

                        line.startsWith("RELEASE_CONTROL:", ignoreCase = true) -> {
                            val token = line.substringAfter(':').trim()
                            val released = queue.releaseControl(token, candidateUser)
                            if (released) {
                                grantedToken.set(null)
                                outgoing.send("RELEASED")
                            } else {
                                outgoing.send("ERROR:token_invalido")
                            }
                        }

                        line.startsWith("COMMAND:", ignoreCase = true) -> {
                            val payload = line.substringAfter(':')
                            val commandPart = payload.substringBefore(";TOKEN:", missingDelimiterValue = "")
                            val token = payload.substringAfter(";TOKEN:", missingDelimiterValue = "").trim()

                            if (commandPart.isBlank() || token.isBlank()) {
                                outgoing.send("ERROR:formato_esperado_COMMAND:orden;TOKEN:uuid")
                                continue
                            }

                            val result = commandService.execute(
                                username = candidateUser,
                                clientId = currentClientId,
                                token = token,
                                command = commandPart
                            )

                            if (result.accepted) {
                                outgoing.send("OK:${commandPart.trim()}:${result.message}")
                            } else {
                                outgoing.send("ERROR:${result.message}")
                            }
                        }

                        line.equals("STATUS", ignoreCase = true) -> {
                            outgoing.send("QUEUE:${queue.snapshot.value.toJson()}")
                        }

                        line.equals("PING", ignoreCase = true) -> {
                            outgoing.send("PONG")
                        }

                        else -> {
                            outgoing.send("ERROR:comando_desconocido")
                        }
                    }
                }
            } finally {
                requestJob?.cancel()
                telemetryJob?.cancel()
                queueJob?.cancel()
                eventsJob?.cancel()

                val currentUsername = username
                val currentClientId = clientId
                if (currentUsername != null && currentClientId != null) {
                    withContext(NonCancellable) {
                        queue.cancelWaiting(currentClientId, currentUsername)
                        queue.releaseByClient(currentClientId, currentUsername, "disconnect")
                    }
                }

                outgoing.close()
                withContext(NonCancellable) {
                    withTimeoutOrNull(1_000) { writerJob.join() }
                }
                writerJob.cancel()
                runCatching { sslSocket.close() }
                Log.info("TCP", "Conexion cerrada: $clientAddress")
            }
        }
    }

    private fun parseAuth(line: String): Pair<String, String>? {
        if (!line.startsWith("AUTH:", ignoreCase = true)) {
            return null
        }

        val values = line.split(':', limit = 3)
        if (values.size < 3) {
            return null
        }

        val username = values[1].trim()
        val password = values[2]
        if (username.isEmpty() || password.isEmpty()) {
            return null
        }

        return username to password
    }
}
