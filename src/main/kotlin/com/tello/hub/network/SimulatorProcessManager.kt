package com.tello.hub.network

import com.tello.hub.util.Log
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.nio.file.Paths
import java.util.concurrent.TimeUnit

class SimulatorProcessManager(
    private val scope: CoroutineScope,
    private val commandPort: Int,
    private val telemetryPort: Int
) {
    private var process: Process? = null
    private var readerJob: Job? = null

    suspend fun start(): Boolean {
        if (process?.isAlive == true) {
            return true
        }

        val javaExecutable = Paths.get(
            System.getProperty("java.home"),
            "bin",
            if (isWindows()) "java.exe" else "java"
        ).toString()

        val classpath = System.getProperty("java.class.path")
            ?: return false

        val command = listOf(
            javaExecutable,
            "-cp",
            classpath,
            "com.tello.hub.simulator.TelloSimulatorKt",
            "--command-port",
            commandPort.toString(),
            "--telemetry-port",
            telemetryPort.toString(),
            "--telemetry-host",
            "127.0.0.1"
        )

        Log.info("SIM", "Lanzando simulador: ${command.joinToString(" ")}")

        val ready = CompletableDeferred<Boolean>()

        val started = runCatching {
            ProcessBuilder(command)
                .redirectErrorStream(true)
                .start()
        }.getOrElse { exception ->
            Log.error("SIM", "No se pudo lanzar el simulador.", exception)
            return false
        }

        process = started

        readerJob = scope.launch(Dispatchers.IO) {
            started.inputStream.bufferedReader().useLines { lines ->
                lines.forEach { line ->
                    Log.info("SIM", line)

                    if (line.contains("SIM_READY")) {
                        ready.complete(true)
                    }
                }
            }

            if (!ready.isCompleted) {
                ready.complete(false)
            }
        }

        val isReady = withTimeoutOrNull(8_000) { ready.await() } ?: false

        if (!isReady) {
            Log.error(
                "SIM",
                "El simulador no confirmo SIM_READY. Se detiene para evitar procesos zombis."
            )
            stop()
            return false
        }

        Log.info("SIM", "Simulador listo.")
        return true
    }

    fun stop() {
        readerJob?.cancel()
        readerJob = null

        val current = process
        process = null

        if (current == null) {
            return
        }

        Log.info("SIM", "Deteniendo simulador...")
        runCatching {
            current.destroy()

            if (!current.waitFor(3, TimeUnit.SECONDS)) {
                current.destroyForcibly()
                current.waitFor(2, TimeUnit.SECONDS)
            }
        }
        Log.info("SIM", "Simulador detenido.")
    }

    private fun isWindows(): Boolean =
        System.getProperty("os.name").lowercase().contains("win")
}
