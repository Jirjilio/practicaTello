package com.tello.hub.server

import com.tello.hub.config.AppConfig
import com.tello.hub.config.BrokerMode
import com.tello.hub.model.FlightHistory
import com.tello.hub.model.TelemetryStore
import com.tello.hub.network.HttpApiServer
import com.tello.hub.network.SimulatorProcessManager
import com.tello.hub.network.TcpControlServer
import com.tello.hub.network.TelloDetector
import com.tello.hub.network.UdpTelloClient
import com.tello.hub.queue.FlightQueueManager
import com.tello.hub.security.PasswordStore
import com.tello.hub.service.CommandService
import com.tello.hub.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import java.nio.file.Paths
import java.util.concurrent.atomic.AtomicBoolean

fun main(args: Array<String>) {
    runBlocking {
    val config = AppConfig.from(args)
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    val history = FlightHistory(config.historyLimit)
    val telemetryStore = TelemetryStore()
    val passwordStore = PasswordStore(Paths.get(config.usersFile))

    var simulator: SimulatorProcessManager? = null
    var udp: UdpTelloClient? = null
    var queue: FlightQueueManager? = null
    var commandService: CommandService? = null
    var http: HttpApiServer? = null
    var tcp: TcpControlServer? = null

    val shuttingDown = AtomicBoolean(false)

    fun shutdown() {
        if (!shuttingDown.compareAndSet(false, true)) {
            return
        }

        Log.info("SERVER", "Apagando Tello Mission Control Hub...")

        runCatching { tcp?.stop() }
        runCatching { http?.stop() }
        runCatching {
            if (udp != null) {
                runBlocking { udp?.sendCommand("land", timeoutMs = 500) }
            }
        }
        runCatching { udp?.close() }
        runCatching {
            if (queue != null) {
                runBlocking { queue?.stop() }
            }
        }
        runCatching { simulator?.stop() }
        runCatching { scope.cancel() }

        Log.info("SERVER", "Apagado completado.")
    }

    Runtime.getRuntime().addShutdownHook(Thread(::shutdown, "tello-shutdown"))

    try {
        val realDetected = when (config.brokerMode) {
            BrokerMode.REAL -> true
            BrokerMode.SIMULATION -> false
            BrokerMode.AUTO -> TelloDetector.detect(
                config.realTelloHost,
                config.commandPort,
                config.detectionTimeoutMs
            )
        }

        val targetHost: String

        if (realDetected) {
            targetHost = config.realTelloHost
            Log.info("SERVER", "MODO REAL: dron Tello en ${config.realTelloHost}")
        } else {
            if (config.brokerMode == BrokerMode.REAL) {
                Log.warn(
                    "SERVER",
                    "Modo REAL forzado pero no hay respuesta del Tello; se usara simulacion."
                )
            }

            targetHost = config.simulateHost
            simulator = SimulatorProcessManager(
                scope = scope,
                commandPort = config.commandPort,
                telemetryPort = config.telemetryPort
            )

            if (!simulator.start()) {
                error("No se pudo iniciar el simulador UDP del Tello.")
            }

            Log.info("SERVER", "MODO SIMULACION: simulador local en ${config.simulateHost}")
        }

        val udpClient = UdpTelloClient(
            scope = scope,
            targetHost = targetHost,
            commandPort = config.commandPort,
            telemetryPort = config.telemetryPort,
            telemetryStore = telemetryStore
        )
        udp = udpClient
        udpClient.start()

        val queueManager = FlightQueueManager(
            scope = scope,
            sessionTimeoutSeconds = config.sessionTimeoutSeconds,
            telemetryLossSeconds = config.telemetryLossSeconds,
            history = history,
            telemetryStore = telemetryStore,
            landDrone = {
                udpClient.sendCommand("land")
            }
        )
        queue = queueManager
        queueManager.startWatchdog()

        val commandServiceInstance = CommandService(queueManager, udpClient, history)
        commandService = commandServiceInstance

        http = HttpApiServer(
            port = config.httpPort,
            queue = queueManager,
            history = history,
            telemetryStore = telemetryStore
        ).also { it.start() }

        tcp = TcpControlServer(
            scope = scope,
            port = config.tcpPort,
            passwordStore = passwordStore,
            queue = queueManager,
            telemetryStore = telemetryStore,
            commandService = commandServiceInstance,
            history = history
        ).also { it.start() }

        Log.info("SERVER", "Tello Mission Control Hub listo.")
        Log.info("SERVER", "TCP/TLS: ${config.tcpPort} | HTTP: ${config.httpPort}")
        Log.info("SERVER", "Usuarios demo en ${config.usersFile} (ver README)")
        Log.info("SERVER", "Pulsa Ctrl+C para apagar de forma ordenada.")

        awaitCancellation()
    } catch (exception: Throwable) {
        Log.error("SERVER", "Error fatal: ${exception.message}", exception)
        shutdown()
        throw exception
    }
    }
}
