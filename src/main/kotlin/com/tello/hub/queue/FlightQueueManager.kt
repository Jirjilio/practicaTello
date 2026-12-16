package com.tello.hub.queue

import com.tello.hub.model.ActivePilot
import com.tello.hub.model.FlightHistory
import com.tello.hub.model.HistoryEntry
import com.tello.hub.model.QueueEvent
import com.tello.hub.model.QueueSnapshot
import com.tello.hub.model.TelemetryStore
import com.tello.hub.model.WaitingClient
import com.tello.hub.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.Duration
import java.time.Instant
import java.util.ArrayDeque
import java.util.UUID

data class ControlGrant(
    val token: String,
    val username: String,
    val clientId: String,
    val expiresAt: Instant
)

/**
 * Gestiona la cola FIFO de pilotos y el token de vuelo exclusivo.
 *
 * Todas las mutaciones de estado se hacen bajo un Mutex. Las esperas de los
 * clientes usan CompletableDeferred, de modo que no bloquean ningun hilo.
 */
class FlightQueueManager(
    private val scope: CoroutineScope,
    private val sessionTimeoutSeconds: Long,
    private val telemetryLossSeconds: Long,
    private val history: FlightHistory,
    private val telemetryStore: TelemetryStore,
    private val landDrone: suspend () -> Unit
) {
    private val mutex = Mutex()
    private val waiters = ArrayDeque<Waiter>()
    private var activeSession: ActiveSession? = null
    private var watchdogJob: Job? = null

    private val mutableSnapshot = MutableStateFlow<QueueSnapshot>(
        QueueSnapshot(
            active = null,
            waiting = emptyList(),
            timeoutSeconds = sessionTimeoutSeconds
        )
    )

    val snapshot: StateFlow<QueueSnapshot> = mutableSnapshot.asStateFlow()

    private val mutableEvents = MutableSharedFlow<QueueEvent>(
        extraBufferCapacity = 64
    )

    val events: SharedFlow<QueueEvent> = mutableEvents.asSharedFlow()

    fun startWatchdog() {
        if (watchdogJob != null) {
            return
        }

        watchdogJob = scope.launch {
            while (isActive) {
                delay(1_000)
                expireIfNeeded()
            }
        }
    }

    suspend fun requestControl(username: String, clientId: String): ControlGrant {
        var immediateGrant: ControlGrant? = null
        var waiter: Waiter? = null

        mutex.withLock {
            if (activeSession == null) {
                val grant = createGrant(username, clientId)
                activeSession = ActiveSession(grant)
                publishLocked()
                immediateGrant = grant
            } else {
                val newWaiter = Waiter(username, clientId)
                waiters.addLast(newWaiter)
                waiter = newWaiter
                publishLocked()
            }
        }

        immediateGrant?.let { grant ->
            history.record(
                HistoryEntry(
                    username = username,
                    clientId = clientId,
                    command = "CONTROL_GRANTED",
                    accepted = true,
                    detail = "expira=${grant.expiresAt}"
                )
            )
            return grant
        }

        val pending = waiter ?: error("No se pudo crear la espera de turno.")

        return try {
            pending.deferred.await()
        } catch (cancellation: CancellationException) {
            cancelWaiter(pending)
            throw cancellation
        }
    }

    suspend fun releaseControl(
        token: String,
        username: String,
        reason: String = "released"
    ): Boolean {
        val releasedGrant = mutex.withLock {
            val session = activeSession
            if (session == null ||
                session.grant.token != token ||
                session.grant.username != username
            ) {
                return@withLock null
            }

            activeSession = null
            publishLocked()
            session.grant
        } ?: return false

        history.record(
            HistoryEntry(
                username = releasedGrant.username,
                clientId = releasedGrant.clientId,
                command = "CONTROL_RELEASED",
                accepted = true,
                detail = reason
            )
        )

        // El cliente que libera ya recibe RELEASED por su socket. No hace
        // falta mandarle ademas un REVOKED duplicado.
        if (reason != "released") {
            mutableEvents.tryEmit(
                QueueEvent.Revoked(
                    username = releasedGrant.username,
                    clientId = releasedGrant.clientId,
                    reason = reason
                )
            )
        }

        grantNext()
        return true
    }

    suspend fun releaseByClient(
        clientId: String,
        username: String,
        reason: String
    ): Boolean {
        val token = mutex.withLock {
            val session = activeSession
            if (session == null ||
                session.grant.clientId != clientId ||
                session.grant.username != username
            ) {
                null
            } else {
                session.grant.token
            }
        } ?: return false

        return releaseControl(token, username, reason)
    }

    suspend fun validateToken(token: String, username: String): Boolean =
        mutex.withLock {
            val session = activeSession
            session != null &&
                session.grant.token == token &&
                session.grant.username == username &&
                Instant.now().isBefore(session.grant.expiresAt)
        }

    suspend fun cancelWaiting(clientId: String, username: String) {
        val removed = mutableListOf<Waiter>()

        mutex.withLock {
            val iterator = waiters.iterator()
            while (iterator.hasNext()) {
                val waiter = iterator.next()
                if (waiter.clientId == clientId && waiter.username == username) {
                    iterator.remove()
                    removed.add(waiter)
                }
            }
            publishLocked()
        }

        removed.forEach { it.deferred.cancel() }
    }

    suspend fun stop() {
        watchdogJob?.cancel()
        watchdogJob = null

        val pending = mutableListOf<Waiter>()
        mutex.withLock {
            while (waiters.isNotEmpty()) {
                pending.add(waiters.removeFirst())
            }
            activeSession = null
            publishLocked()
        }

        pending.forEach { it.deferred.cancel() }
    }

    private suspend fun expireIfNeeded() {
        val revocation = mutex.withLock {
            val session = activeSession ?: return@withLock null

            val now = Instant.now()
            val timedOut = !now.isBefore(session.grant.expiresAt)
            val lastTelemetry = telemetryStore.lastReceivedAt
            val telemetryLost = lastTelemetry != null &&
                Duration.between(lastTelemetry, now).seconds >= telemetryLossSeconds

            if (!timedOut && !telemetryLost) {
                return@withLock null
            }

            activeSession = null
            publishLocked()

            Revocation(
                grant = session.grant,
                reason = if (timedOut) "session_timeout" else "telemetry_lost"
            )
        } ?: return

        runCatching { landDrone() }
            .onFailure { Log.warn("QUEUE", "No se pudo enviar land: ${it.message}") }

        history.record(
            HistoryEntry(
                username = revocation.grant.username,
                clientId = revocation.grant.clientId,
                command = "CONTROL_REVOKED",
                accepted = true,
                detail = revocation.reason
            )
        )

        mutableEvents.tryEmit(
            QueueEvent.Revoked(
                username = revocation.grant.username,
                clientId = revocation.grant.clientId,
                reason = revocation.reason
            )
        )

        grantNext()
    }

    private suspend fun grantNext() {
        var assignment: Pair<Waiter, ControlGrant>? = null

        mutex.withLock {
            if (activeSession != null) {
                return@withLock
            }

            while (waiters.isNotEmpty()) {
                val waiter = waiters.removeFirst()
                if (!waiter.deferred.isActive) {
                    continue
                }

                val grant = createGrant(waiter.username, waiter.clientId)
                activeSession = ActiveSession(grant)
                assignment = waiter to grant
                break
            }

            publishLocked()
        }

        assignment?.let { (waiter, grant) ->
            history.record(
                HistoryEntry(
                    username = waiter.username,
                    clientId = waiter.clientId,
                    command = "CONTROL_GRANTED",
                    accepted = true,
                    detail = "expira=${grant.expiresAt}"
                )
            )
            waiter.deferred.complete(grant)
        }
    }

    private fun createGrant(username: String, clientId: String): ControlGrant =
        ControlGrant(
            token = UUID.randomUUID().toString(),
            username = username,
            clientId = clientId,
            expiresAt = Instant.now().plusSeconds(sessionTimeoutSeconds)
        )

    private fun publishLocked() {
        val active = activeSession?.grant?.let {
            ActivePilot(
                username = it.username,
                clientId = it.clientId,
                expiresAt = it.expiresAt
            )
        }

        val waiting = waiters
            .asSequence()
            .filter { it.deferred.isActive }
            .map { WaitingClient(it.username, it.clientId) }
            .toList()

        mutableSnapshot.value = QueueSnapshot(
            active = active,
            waiting = waiting,
            timeoutSeconds = sessionTimeoutSeconds
        )
    }

    private fun cancelWaiter(waiter: Waiter) {
        scope.launch {
            mutex.withLock {
                waiters.remove(waiter)
                publishLocked()
            }
        }
    }

    private data class Waiter(
        val username: String,
        val clientId: String,
        val deferred: CompletableDeferred<ControlGrant> = CompletableDeferred()
    )

    private data class ActiveSession(
        val grant: ControlGrant
    )

    private data class Revocation(
        val grant: ControlGrant,
        val reason: String
    )
}
