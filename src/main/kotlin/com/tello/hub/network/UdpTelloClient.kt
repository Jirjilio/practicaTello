package com.tello.hub.network

import com.tello.hub.model.TelemetryParser
import com.tello.hub.model.TelemetryStore
import com.tello.hub.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.SocketTimeoutException

class UdpTelloClient(
    private val scope: CoroutineScope,
    private val targetHost: String,
    private val commandPort: Int,
    private val telemetryPort: Int,
    private val telemetryStore: TelemetryStore
) {
    private val commandMutex = Mutex()
    private val commandSocket = DatagramSocket()

    @Volatile
    private var running = false

    private var telemetrySocket: DatagramSocket? = null
    private var telemetryJob: Job? = null

    fun start() {
        running = true

        telemetrySocket = DatagramSocket(null).apply {
            reuseAddress = true
            bind(InetSocketAddress(telemetryPort))
            soTimeout = 1_000
        }

        telemetryJob = scope.launch(Dispatchers.IO) {
            receiveTelemetry()
        }

        Log.info(
            "UDP",
            "Escuchando telemetria en 0.0.0.0:$telemetryPort y enviando comandos a $targetHost:$commandPort"
        )
    }

    suspend fun sendCommand(
        command: String,
        timeoutMs: Int = 1_500
    ): String = commandMutex.withLock {
        try {
            val address = InetAddress.getByName(targetHost)
            val payload = command.toByteArray(Charsets.UTF_8)

            commandSocket.send(
                DatagramPacket(payload, payload.size, address, commandPort)
            )

            val buffer = ByteArray(2_048)
            val response = DatagramPacket(buffer, buffer.size)
            commandSocket.soTimeout = timeoutMs
            commandSocket.receive(response)

            String(
                response.data,
                response.offset,
                response.length,
                Charsets.UTF_8
            ).trim()
        } catch (timeout: SocketTimeoutException) {
            "TIMEOUT"
        } catch (exception: Exception) {
            Log.warn("UDP", "Error enviando '$command': ${exception.message}")
            "ERROR:${exception.message}"
        }
    }

    fun close() {
        running = false
        telemetryJob?.cancel()
        telemetryJob = null

        runCatching { telemetrySocket?.close() }
        telemetrySocket = null

        runCatching { commandSocket.close() }
        Log.info("UDP", "Cliente UDP cerrado.")
    }

    private fun receiveTelemetry() {
        val socket = telemetrySocket ?: return
        val buffer = ByteArray(2_048)

        while (running && scope.isActive) {
            try {
                val packet = DatagramPacket(buffer, buffer.size)
                socket.receive(packet)

                val raw = String(
                    packet.data,
                    packet.offset,
                    packet.length,
                    Charsets.UTF_8
                ).trim()

                val telemetry = TelemetryParser.parse(raw)
                if (telemetry != null) {
                    telemetryStore.update(telemetry)
                }
            } catch (_: SocketTimeoutException) {
                // Sin datos en este intervalo: el watchdog decide si es un problema.
            } catch (exception: Exception) {
                if (running) {
                    Log.warn("UDP", "Error recibiendo telemetria: ${exception.message}")
                }
            }
        }
    }
}
