package com.tello.hub.service

import com.tello.hub.model.FlightHistory
import com.tello.hub.model.HistoryEntry
import com.tello.hub.network.UdpTelloClient
import com.tello.hub.queue.FlightQueueManager
import com.tello.hub.util.Log

data class CommandResult(
    val accepted: Boolean,
    val message: String
)

class CommandService(
    private val queue: FlightQueueManager,
    private val udp: UdpTelloClient,
    private val history: FlightHistory
) {
    private val allowedCommand = Regex(
        pattern = """^(takeoff|land|emergency|stop|streamon|streamoff|battery\?|time\?|speed\?|speed\s+\d{1,3}|(up|down|left|right|forward|back)\s+\d{1,3}|(cw|ccw)\s+\d{1,3}|flip\s+[fblr])$""",
        option = RegexOption.IGNORE_CASE
    )

    suspend fun execute(
        username: String,
        clientId: String,
        token: String,
        command: String
    ): CommandResult {
        val normalized = command.trim().lowercase()

        if (!queue.validateToken(token, username)) {
            history.record(
                HistoryEntry(
                    username = username,
                    clientId = clientId,
                    command = command,
                    accepted = false,
                    detail = "token invalido o expirado"
                )
            )
            return CommandResult(false, "token invalido o expirado")
        }

        if (!allowedCommand.matches(normalized)) {
            history.record(
                HistoryEntry(
                    username = username,
                    clientId = clientId,
                    command = command,
                    accepted = false,
                    detail = "comando no permitido"
                )
            )
            return CommandResult(false, "comando no permitido")
        }

        val response = udp.sendCommand(normalized)
        val accepted = !response.startsWith("ERROR", ignoreCase = true)

        history.record(
            HistoryEntry(
                username = username,
                clientId = clientId,
                command = normalized,
                accepted = accepted,
                detail = response
            )
        )

        if (accepted) {
            Log.info("CMD", "$username ejecuto '$normalized' -> $response")
            return CommandResult(true, response)
        }

        Log.warn("CMD", "$username fallo '$normalized' -> $response")
        return CommandResult(false, response)
    }
}
