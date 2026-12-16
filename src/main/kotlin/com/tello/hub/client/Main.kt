package com.tello.hub.client

import com.tello.hub.config.AppConfig
import java.util.concurrent.atomic.AtomicReference

fun main(args: Array<String>) {
    val config = AppConfig.clientFrom(args)
    val connection = TelloClientConnection(config)
    val result = connection.connect()

    if (!result.success) {
        System.err.println("No se pudo conectar con el broker: ${result.message}")
        connection.close()
        return
    }

    val token = AtomicReference<String?>(null)

    connection.startListening(
        onLine = { line ->
            when {
                line.startsWith("GRANTED:", ignoreCase = true) -> {
                    token.set(line.split(':', limit = 3).getOrNull(1))
                    println()
                    println("*** TURNO CONCEDIDO ***")
                    println(line)
                }

                line.startsWith("REVOKED:", ignoreCase = true) ||
                    line.equals("RELEASED", ignoreCase = true) -> {
                    token.set(null)
                    println(line)
                }

                else -> println(line)
            }
        },
        onError = {
            System.err.println("Conexión perdida: ${it.message}")
        }
    )

    println("Conectado por TLS a ${config.host}:${config.port} como ${config.username}")
    println("Comandos: request/turno, release/liberar, status, ayuda, salir")
    println("Órdenes de vuelo: takeoff, land, up 30, down 30, forward 50, back 50, left 50, right 50, cw 90, ccw 90, emergency")
    println("Las órdenes de vuelo necesitan turno activo.")

    while (true) {
        print("Comando > ")
        System.out.flush()

        val input = readLine()?.trim() ?: break
        if (input.isEmpty()) {
            continue
        }

        when (input.lowercase()) {
            "salir", "quit", "exit" -> break

            "ayuda", "help" -> {
                println("request / turno : pide el turno de vuelo")
                println("release / liberar : libera el turno activo")
                println("status : solicita el estado de la cola")
                println("takeoff, land, emergency, stop, streamon, streamoff")
                println("up 30, down 30, forward 50, back 50, left 50, right 50")
                println("cw 90, ccw 90, flip f|b|l|r")
                println("salir : cierra la conexión")
            }

            "request", "turno" -> connection.requestControl()

            "release", "liberar" -> {
                val current = token.get()
                if (current == null) {
                    println("No tienes turno.")
                } else {
                    connection.releaseControl(current)
                }
            }

            "status" -> connection.status()

            else -> {
                val current = token.get()
                if (current == null) {
                    println("Sin turno. Escribe 'request' o 'turno' primero.")
                } else {
                    connection.sendFlightCommand(current, input)
                }
            }
        }
    }

    val current = token.get()
    if (current != null) {
        connection.releaseControl(current)
    }
    connection.close()
}
