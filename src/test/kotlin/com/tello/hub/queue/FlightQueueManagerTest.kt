package com.tello.hub.queue

import com.tello.hub.model.FlightHistory
import com.tello.hub.model.TelemetryStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.concurrent.atomic.AtomicInteger

class FlightQueueManagerTest {
    @Test
    fun `el primer cliente recibe el turno y el segundo espera en FIFO`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val history = FlightHistory()
        val telemetryStore = TelemetryStore()
        val landCount = AtomicInteger()
        val queue = FlightQueueManager(
            scope = scope,
            sessionTimeoutSeconds = 60,
            telemetryLossSeconds = 5,
            history = history,
            telemetryStore = telemetryStore,
            landDrone = { landCount.incrementAndGet() }
        )

        try {
            val first = queue.requestControl("pilot", "client-1")
            assertTrue(first.token.isNotBlank())
            assertEquals("pilot", queue.snapshot.value.active?.username)

            val second = async {
                queue.requestControl("observer", "client-2")
            }

            delay(150)
            assertEquals(1, queue.snapshot.value.waiting.size)
            assertEquals("observer", queue.snapshot.value.waiting.first().username)

            assertTrue(queue.releaseControl(first.token, "pilot"))
            val secondGrant = withTimeout(2_000) { second.await() }

            assertEquals("observer", secondGrant.username)
            assertEquals("observer", queue.snapshot.value.active?.username)
            assertEquals(0, landCount.get())

            assertTrue(queue.releaseControl(secondGrant.token, "observer"))
            assertEquals(null, queue.snapshot.value.active)
        } finally {
            queue.stop()
            scope.cancel()
        }
    }

    @Test
    fun `un token ajeno no valida`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val queue = FlightQueueManager(
            scope = scope,
            sessionTimeoutSeconds = 60,
            telemetryLossSeconds = 5,
            history = FlightHistory(),
            telemetryStore = TelemetryStore(),
            landDrone = {}
        )

        try {
            val grant = queue.requestControl("pilot", "client-1")
            assertTrue(queue.validateToken(grant.token, "pilot"))
            assertFalse(queue.validateToken(grant.token, "observer"))
            assertFalse(queue.validateToken("token-inventado", "pilot"))
            assertNotNull(grant.expiresAt)
        } finally {
            queue.stop()
            scope.cancel()
        }
    }
}
