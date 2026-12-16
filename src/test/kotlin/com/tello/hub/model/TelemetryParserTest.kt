package com.tello.hub.model

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class TelemetryParserTest {
    @Test
    fun `parsea la telemetria del Tello y del simulador`() {
        val telemetry = TelemetryParser.parse(
            "pitch:0;roll:0;yaw:0;vgx:3.0;vgy:4.0;vgz:0.0;" +
                "templ:60.0;temph:62.0;h:50;bat:87;baro:100.0;"
        )

        assertNotNull(telemetry)
        assertEquals(87, telemetry?.battery)
        assertEquals(50, telemetry?.heightCm)
        assertEquals(61.0, telemetry?.temperatureC)
        assertEquals(5.0, telemetry?.speed)
    }

    @Test
    fun `una cadena vacia no genera telemetria`() {
        assertNull(TelemetryParser.parse("   "))
    }
}
