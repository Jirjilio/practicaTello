package com.tello.hub.model

import com.tello.hub.util.Json
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import java.time.Instant
import kotlin.math.sqrt

data class Telemetry(
    val timestamp: String = Instant.now().toString(),
    val battery: Int? = null,
    val heightCm: Int? = null,
    val temperatureC: Double? = null,
    val speed: Double? = null,
    val raw: String = ""
) {
    fun toJson(): String = Json.obj(
        "timestamp" to Json.quote(timestamp),
        "battery" to Json.number(battery),
        "heightCm" to Json.number(heightCm),
        "temperatureC" to Json.number(temperatureC),
        "speed" to Json.number(speed),
        "raw" to Json.quote(raw)
    )
}

object TelemetryParser {
    private fun String?.toDoubleFlexible(): Double? =
        this?.replace(',', '.')?.toDoubleOrNull()

    fun parse(raw: String): Telemetry? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) {
            return null
        }

        val values = linkedMapOf<String, String>()
        for (part in trimmed.split(';')) {
            val separator = part.indexOf(':')
            if (separator <= 0 || separator >= part.lastIndex) {
                continue
            }

            val key = part.substring(0, separator).trim().lowercase()
            val value = part.substring(separator + 1).trim()
            values[key] = value
        }

        if (values.isEmpty()) {
            return null
        }

        val battery = values["bat"]?.toIntOrNull()
        val height = values["h"]?.toIntOrNull()

        val lowTemperature = values["templ"].toDoubleFlexible()
        val highTemperature = values["temph"].toDoubleFlexible()
        val temperature = when {
            lowTemperature != null && highTemperature != null ->
                (lowTemperature + highTemperature) / 2.0
            lowTemperature != null -> lowTemperature
            highTemperature != null -> highTemperature
            else -> null
        }

        val vgx = values["vgx"].toDoubleFlexible() ?: 0.0
        val vgy = values["vgy"].toDoubleFlexible() ?: 0.0
        val vgz = values["vgz"].toDoubleFlexible() ?: 0.0
        val speed = if (values.containsKey("vgx") || values.containsKey("vgy") || values.containsKey("vgz")) {
            sqrt(vgx * vgx + vgy * vgy + vgz * vgz)
        } else {
            null
        }

        return Telemetry(
            battery = battery,
            heightCm = height,
            temperatureC = temperature,
            speed = speed,
            raw = trimmed
        )
    }
}

class TelemetryStore {
    private val mutableFlow = MutableSharedFlow<Telemetry>(
        replay = 1,
        extraBufferCapacity = 32,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    )

    val flow: SharedFlow<Telemetry> = mutableFlow.asSharedFlow()

    @Volatile
    private var latestTelemetry: Telemetry? = null

    @Volatile
    var lastReceivedAt: Instant? = null
        private set

    fun update(telemetry: Telemetry) {
        latestTelemetry = telemetry
        lastReceivedAt = Instant.now()
        mutableFlow.tryEmit(telemetry)
    }

    fun latest(): Telemetry? = latestTelemetry
}
