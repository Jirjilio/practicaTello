package com.tello.hub.model

import com.tello.hub.util.Json
import java.time.Instant

data class ActivePilot(
    val username: String,
    val clientId: String,
    val expiresAt: Instant
) {
    fun toJson(): String = Json.obj(
        "username" to Json.quote(username),
        "clientId" to Json.quote(clientId),
        "expiresAt" to Json.quote(expiresAt.toString())
    )
}

data class WaitingClient(
    val username: String,
    val clientId: String
) {
    fun toJson(): String = Json.obj(
        "username" to Json.quote(username),
        "clientId" to Json.quote(clientId)
    )
}

data class QueueSnapshot(
    val active: ActivePilot?,
    val waiting: List<WaitingClient>,
    val timeoutSeconds: Long
) {
    fun toJson(): String {
        val activeJson = active?.toJson() ?: Json.nullValue()
        val waitingJson = Json.arr(waiting.map { it.toJson() })

        return Json.obj(
            "active" to activeJson,
            "waiting" to waitingJson,
            "timeoutSeconds" to Json.number(timeoutSeconds)
        )
    }
}

sealed interface QueueEvent {
    data class Revoked(
        val username: String,
        val clientId: String,
        val reason: String
    ) : QueueEvent
}
