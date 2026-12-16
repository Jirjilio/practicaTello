package com.tello.hub.network

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import com.tello.hub.model.FlightHistory
import com.tello.hub.model.TelemetryStore
import com.tello.hub.queue.FlightQueueManager
import com.tello.hub.util.Log
import java.net.InetSocketAddress
import java.nio.charset.StandardCharsets
import java.util.concurrent.Executors

class HttpApiServer(
    private val port: Int,
    private val queue: FlightQueueManager,
    private val history: FlightHistory,
    private val telemetryStore: TelemetryStore
) {
    private var server: HttpServer? = null
    private val executor = Executors.newFixedThreadPool(4)

    fun start() {
        val httpServer = HttpServer.create(InetSocketAddress(port), 0)

        httpServer.createContext("/") { exchange -> handle(exchange) }

        httpServer.executor = executor
        httpServer.start()
        server = httpServer

        Log.info("HTTP", "API REST escuchando en http://0.0.0.0:$port")
        Log.info("HTTP", "GET /api/v1/queue, /api/v1/history, /api/v1/telemetry")
    }

    fun stop() {
        server?.stop(0)
        server = null
        executor.shutdownNow()
        Log.info("HTTP", "API REST detenida.")
    }

    private fun handle(exchange: HttpExchange) {
        try {
            exchange.responseHeaders.add("Content-Type", "application/json; charset=utf-8")
            exchange.responseHeaders.add("Cache-Control", "no-store")

            if (!exchange.requestMethod.equals("GET", ignoreCase = true)) {
                exchange.responseHeaders.add("Allow", "GET")
                send(exchange, 405, """{"error":"method_not_allowed"}""")
                return
            }

            val body = when (exchange.requestURI.path) {
                "/api/v1/queue" -> queue.snapshot.value.toJson()
                "/api/v1/history" -> history.toJson()
                "/api/v1/telemetry" -> telemetryStore.latest()?.toJson() ?: "{}"
                else -> {
                    send(exchange, 404, """{"error":"not_found"}""")
                    return
                }
            }

            send(exchange, 200, body)
        } catch (exception: Exception) {
            Log.error("HTTP", "Error atendiendo ${exchange.requestURI}", exception)
            runCatching {
                send(exchange, 500, """{"error":"internal_error"}""")
            }
        } finally {
            exchange.close()
        }
    }

    private fun send(exchange: HttpExchange, status: Int, body: String) {
        val bytes = body.toByteArray(StandardCharsets.UTF_8)
        exchange.sendResponseHeaders(status, bytes.size.toLong())
        exchange.responseBody.use { it.write(bytes) }
    }
}
