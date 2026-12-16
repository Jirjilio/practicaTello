package com.tello.hub.simulator

import com.tello.hub.config.SimulatorConfig
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.SocketTimeoutException
import java.util.Locale
import kotlin.concurrent.thread
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

private class SimulatorState {
    @Volatile var running = true
    @Volatile var flying = false
    @Volatile var heightCm = 0
    @Volatile var battery = 87
    @Volatile var temperature = 61.0
    @Volatile var speed = 0.0
    @Volatile var lastCommand = "none"
    @Volatile var startedAt = System.currentTimeMillis()
}

fun main(args: Array<String>) {
    val config = SimulatorConfig.from(args)
    val state = SimulatorState()

    val commandSocket = try {
        DatagramSocket(config.commandPort).apply {
            reuseAddress = true
            soTimeout = 1_000
        }
    } catch (exception: Exception) {
        System.err.println("SIM_ERROR: no se pudo abrir UDP ${config.commandPort}: ${exception.message}")
        return
    }

    val telemetrySocket = DatagramSocket()
    val telemetryAddress = InetAddress.getByName(config.telemetryHost)

    val telemetryThread = thread(name = "tello-telemetry", isDaemon = true) {
        while (state.running) {
            runCatching {
                sendTelemetry(
                    socket = telemetrySocket,
                    address = telemetryAddress,
                    port = config.telemetryPort,
                    state = state
                )
            }
            Thread.sleep(1_000)
        }
    }

    val shutdownHook = Thread {
        state.running = false
        runCatching { commandSocket.close() }
        runCatching { telemetrySocket.close() }
    }
    Runtime.getRuntime().addShutdownHook(shutdownHook)

    println("SIM_READY")
    println("SIM: escuchando comandos UDP en 0.0.0.0:${config.commandPort}")
    println("SIM: enviando telemetria a ${config.telemetryHost}:${config.telemetryPort}")
    System.out.flush()

    val buffer = ByteArray(1_024)

    while (state.running) {
        try {
            val packet = DatagramPacket(buffer, buffer.size)
            commandSocket.receive(packet)

            val command = String(
                packet.data,
                packet.offset,
                packet.length,
                Charsets.UTF_8
            ).trim()

            state.lastCommand = command
            println("SIM <- $command")

            val response = execute(command, state)
            val responseBytes = response.toByteArray(Charsets.UTF_8)
            commandSocket.send(
                DatagramPacket(
                    responseBytes,
                    responseBytes.size,
                    packet.address,
                    packet.port
                )
            )

            println("SIM -> $response")
        } catch (_: SocketTimeoutException) {
            // Permite comprobar running y atender el shutdown.
        } catch (exception: Exception) {
            if (state.running) {
                System.err.println("SIM_ERROR: ${exception.message}")
            }
        }
    }

    telemetryThread.join(1_000)
    println("SIM: detenido.")
}

private fun execute(rawCommand: String, state: SimulatorState): String {
    val command = rawCommand.trim().lowercase()

    return when {
        command == "command" -> "ok"
        command == "takeoff" -> {
            state.flying = true
            state.heightCm = 50
            state.speed = 0.0
            "ok"
        }
        command == "land" -> {
            state.flying = false
            state.heightCm = 0
            state.speed = 0.0
            "ok"
        }
        command == "emergency" -> {
            state.flying = false
            state.heightCm = 0
            state.speed = 0.0
            "ok"
        }
        command == "stop" -> {
            state.speed = 0.0
            "ok"
        }
        command == "streamon" || command == "streamoff" -> "ok"
        command == "battery?" -> state.battery.toString()
        command == "time?" -> "${(System.currentTimeMillis() - state.startedAt) / 1000}s"
        command == "speed?" -> state.speed.roundToInt().toString()
        command.startsWith("up ") -> {
            val distance = command.substringAfter(' ').toIntOrNull() ?: 0
            state.heightCm = min(500, state.heightCm + max(0, distance))
            state.speed = 0.0
            "ok"
        }
        command.startsWith("down ") -> {
            val distance = command.substringAfter(' ').toIntOrNull() ?: 0
            state.heightCm = max(0, state.heightCm - max(0, distance))
            state.speed = 0.0
            "ok"
        }
        command.startsWith("left ") ||
            command.startsWith("right ") ||
            command.startsWith("forward ") ||
            command.startsWith("back ") -> {
            state.speed = command.substringAfter(' ').toDoubleOrNull() ?: 0.0
            "ok"
        }
        command.startsWith("cw ") || command.startsWith("ccw ") -> "ok"
        command.startsWith("flip ") -> "ok"
        command.startsWith("speed ") -> {
            val requested = command.substringAfter(' ').toIntOrNull() ?: 10
            state.speed = requested.toDouble()
            "ok"
        }
        else -> "error"
    }
}

private fun sendTelemetry(
    socket: DatagramSocket,
    address: InetAddress,
    port: Int,
    state: SimulatorState
) {
    if (state.flying) {
        state.battery = max(0, state.battery - 1)
        state.temperature = (state.temperature + 0.1).coerceAtMost(90.0)
        state.speed = (state.speed * 0.95).coerceAtLeast(0.0)
    } else {
        state.speed = 0.0
    }

    val uptime = (System.currentTimeMillis() - state.startedAt) / 1_000
    val telemetry = buildString {
        append("pitch:0;roll:0;yaw:0;")
        append("vgx:${java.lang.String.format(Locale.US, "%.1f", state.speed)};vgy:0.0;vgz:0.0;")
        append("templ:${java.lang.String.format(Locale.US, "%.1f", state.temperature - 1.0)};")
        append("temph:${java.lang.String.format(Locale.US, "%.1f", state.temperature + 1.0)};")
        append("tof:10;h:${state.heightCm};bat:${state.battery};")
        append("baro:100.0;time:$uptime;agx:0.0;agy:0.0;agz:0.0;")
    }

    val bytes = telemetry.toByteArray(Charsets.UTF_8)
    socket.send(DatagramPacket(bytes, bytes.size, address, port))
}
