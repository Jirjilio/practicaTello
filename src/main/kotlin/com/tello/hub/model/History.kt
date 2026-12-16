package com.tello.hub.model

import com.tello.hub.util.Json
import java.time.Instant
import java.util.concurrent.CopyOnWriteArrayList

data class HistoryEntry(
    val timestamp: String = Instant.now().toString(),
    val username: String,
    val clientId: String,
    val command: String,
    val accepted: Boolean,
    val detail: String = ""
) {
    fun toJson(): String = Json.obj(
        "timestamp" to Json.quote(timestamp),
        "username" to Json.quote(username),
        "clientId" to Json.quote(clientId),
        "command" to Json.quote(command),
        "accepted" to Json.bool(accepted),
        "detail" to Json.quote(detail)
    )
}

class FlightHistory(private val limit: Int = 1000) {
    private val entries = CopyOnWriteArrayList<HistoryEntry>()

    fun record(entry: HistoryEntry) {
        entries.add(entry)

        while (entries.size > limit) {
            entries.removeAt(0)
        }
    }

    fun snapshot(): List<HistoryEntry> = entries.toList()

    fun toJson(): String = Json.arr(snapshot().map { it.toJson() })
}
