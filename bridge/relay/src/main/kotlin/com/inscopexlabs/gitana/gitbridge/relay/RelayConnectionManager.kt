// bridge/relay/src/main/kotlin/com/inscopexlabs/gitana/gitbridge/relay/RelayConnectionManager.kt
package com.inscopexlabs.gitana.gitbridge.relay

import com.inscopexlabs.gitana.gitbridge.core.limits.DefaultResourceLimits
import com.inscopexlabs.gitana.gitbridge.core.limits.ResourceLimits
import com.inscopexlabs.gitana.gitbridge.core.ports.ClockPort
import kotlin.math.min
import kotlin.math.pow
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Standard 1 – Stage 1: The phone keeps one outbound relay connection alive,
 *                       reconnecting after a drop and reporting the session
 *                       state to the rest of the bridge.
 * Standard 1 – Stage 2: The client, the scope, the clock, the randomness
 *                       source and the backoff bounds are injected, and the
 *                       state is exposed as a typed flow.
 * Standard 1 – Stage 3: A refused connection, a TLS failure, a refused
 *                       upgrade, an authentication close, a half-open socket
 *                       and an exhausted retry budget are all mapped to typed
 *                       states; the loop never throws at the caller and never
 *                       blocks the local bridge.
 *
 * Relay spec 8, 9.2, v2 spec 5.2, 9.2, `RTB-29`, `RTB-46`, `DV-RTB-BACKOFF`,
 * `DV-RTB-RELAY-PING-S`, `DV-RTB-RELAY-TIMEOUT-S`.
 */
class RelayConnectionManager private constructor(
    private val client: RelayClient,
    private val scope: CoroutineScope,
    private val clock: ClockPort,
    private val random: RelayRandom,
    private val limits: FrameLimits,
    private val maxAttemptsProvider: () -> Int,
    private val initialBackoffMillisProvider: () -> Long,
    private val backoffMultiplierProvider: () -> Double,
    private val maxBackoffMillisProvider: () -> Long,
) {
    constructor(
        client: RelayClient,
        scope: CoroutineScope,
        clock: ClockPort,
        random: RelayRandom,
        limits: FrameLimits = FrameLimits,
        maxAttempts: Int = MAX_ATTEMPTS,
        initialBackoffMillis: Long = INITIAL_BACKOFF_MILLIS,
        backoffMultiplier: Double = BACKOFF_MULTIPLIER,
        maxBackoffMillis: Long = MAX_BACKOFF_MILLIS,
    ) : this(
        client = client,
        scope = scope,
        clock = clock,
        random = random,
        limits = limits,
        maxAttemptsProvider = { maxAttempts },
        initialBackoffMillisProvider = { initialBackoffMillis },
        backoffMultiplierProvider = { backoffMultiplier },
        maxBackoffMillisProvider = { maxBackoffMillis },
    )

    constructor(
        client: RelayClient,
        scope: CoroutineScope,
        clock: ClockPort,
        random: RelayRandom,
        resourceLimits: ResourceLimits,
        limits: FrameLimits = FrameLimits,
    ) : this(
        client = client,
        scope = scope,
        clock = clock,
        random = random,
        limits = limits,
        maxAttemptsProvider = { resourceLimits.backoffMaxAttempts },
        initialBackoffMillisProvider = { resourceLimits.backoffInitialMillis },
        backoffMultiplierProvider = { resourceLimits.backoffMultiplier },
        maxBackoffMillisProvider = { resourceLimits.backoffMaxMillis },
    )

    private val _state = MutableStateFlow<RelayConnectionState>(RelayConnectionState.Idle)
    private val outboundEvents = Channel<RelayClientEvent>(EVENT_BUFFER)
    private var loop: Job? = null

    /** The current connection state. */
    val state: StateFlow<RelayConnectionState> = _state.asStateFlow()

    /**
     * The client events, in order.
     *
     * Exactly one consumer may collect from this flow.
     */
    fun events(): Flow<RelayClientEvent> = outboundEvents.receiveAsFlow()

    /**
     * Starts the connection loop in the injected scope.
     *
     * Calling [start] again while a loop is running does nothing.
     */
    fun start() {
        if (loop?.isActive == true) return
        _state.value = RelayConnectionState.Idle
        loop = scope.launch {
            val collector = launch { client.events().collect { onEvent(it) } }
            try {
                runLoop()
            } finally {
                collector.cancel()
            }
        }
    }

    /**
     * Stops the connection loop and closes the socket.
     *
     * The relay path is optional: stopping it never changes the local path.
     */
    fun stop() {
        loop?.cancel()
        loop = null
        client.close()
        _state.value = RelayConnectionState.Stopped
    }

    /**
     * The delay before the next attempt, in milliseconds.
     *
     * [attempt] is 1-based: attempt 1 is the first retry. The delay is drawn
     * from the exponential window with full jitter and never exceeds
     * [maxBackoffMillis] (`DV-RTB-BACKOFF`).
     */
    fun backoffDelayMillis(attempt: Int): Long {
        val safeAttempt = attempt.coerceAtLeast(1)
        val initialBackoffMillis = initialBackoffMillisProvider()
        val backoffMultiplier = backoffMultiplierProvider()
        val maxBackoffMillis = maxBackoffMillisProvider()
        val exponential = min(
            initialBackoffMillis * backoffMultiplier.pow((safeAttempt - 1).toDouble()),
            maxBackoffMillis.toDouble(),
        )
        val jittered = (exponential * random.nextDouble()).toLong()
        return jittered.coerceIn(0L, maxBackoffMillis)
    }

    /**
     * True when another attempt is allowed.
     *
     * The budget is configured by [maxAttemptsProvider] per cycle (`DV-RTB-BACKOFF`).
     */
    fun canRetry(attempt: Int): Boolean = attempt < maxAttemptsProvider()

    /**
     * The deadline of the current connection, in epoch milliseconds.
     *
     * A session that has not produced its hello by then is a dead peer
     * (`DV-RTB-RELAY-TIMEOUT-S`).
     */
    fun deadPeerDeadlineMillis(): Long =
        clock.nowMillis() + limits.RELAY_DEAD_PEER_TIMEOUT_SECONDS * 1_000L

    // --- Internals -------------------------------------------------------

    /**
     * The reconnect loop.
     *
     * A successful connection resets the attempt counter; a dropped connection
     * is retried with exponential backoff and jitter until the attempt budget
     * is spent, after which the manager reports the terminal state and stops.
     */
    private suspend fun runLoop() {
        var attempt = 0
        var endedWithFailure = false
        while (currentCoroutineContext().isActive) {
            if (!client.isEnabled()) break
            attempt++
            _state.value = RelayConnectionState.Connecting(attempt)
            val result = try {
                client.connect()
            } catch (_: RuntimeException) {
                RelayConnectResult.Failed(RelayFailure.Internal("The relay connection attempt failed"))
            }
            var terminalFailure: RelayFailure? = null
            when (result) {
                is RelayConnectResult.Connected -> {
                    _state.value = RelayConnectionState.Connected(result.sessionId)
                    attempt = 0
                    val failure = try {
                        result.termination.await()
                    } catch (_: RuntimeException) {
                        RelayFailure.Internal("The relay session ended unexpectedly")
                    }
                    _state.value = RelayConnectionState.Disconnected(failure)
                    attempt = 1
                }
                is RelayConnectResult.Failed -> {
                    val failure = result.failure
                    if (!client.isEnabled()) break
                    if (failure is RelayFailure.ConfigurationInvalid ||
                        failure is RelayFailure.CredentialMissing ||
                        failure is RelayFailure.CredentialInvalid
                    ) {
                        terminalFailure = failure
                    } else {
                        _state.value = RelayConnectionState.Disconnected(failure)
                    }
                }
            }
            if (!currentCoroutineContext().isActive) break
            if (terminalFailure != null) {
                _state.value = RelayConnectionState.Failed(terminalFailure)
                endedWithFailure = true
                break
            }
            if (!canRetry(attempt)) {
                _state.value = RelayConnectionState.Failed(
                    RelayFailure.ConnectionRefused("The relay could not be reached"),
                )
                endedWithFailure = true
                break
            }
            val waitMillis = backoffDelayMillis(attempt)
            _state.value = RelayConnectionState.Reconnecting(attempt, waitMillis)
            delay(waitMillis)
        }
        if (!endedWithFailure) {
            _state.value = RelayConnectionState.Stopped
        }
    }

    /** Republishes a client event and keeps the connection state current. */
    private fun onEvent(event: RelayClientEvent) {
        when (event) {
            is RelayClientEvent.SessionEstablished ->
                _state.value = RelayConnectionState.Connected(event.sessionId)

            is RelayClientEvent.EnvelopeReceived ->
                publish(RelayClientEvent.EnvelopeReceived(event.envelope))

            is RelayClientEvent.FrameDropped ->
                publish(RelayClientEvent.FrameDropped(event.failure))

            is RelayClientEvent.Disconnected ->
                publish(RelayClientEvent.Disconnected(event.failure))
        }
    }

    private fun publish(event: RelayClientEvent) {
        outboundEvents.trySend(event)
    }

    companion object {
        /** Maximum attempts per connection cycle (`DV-RTB-BACKOFF`). */
        const val MAX_ATTEMPTS: Int = DefaultResourceLimits.DEFAULT_BACKOFF_MAX_ATTEMPTS

        /** Initial backoff interval in milliseconds (`DV-RTB-BACKOFF`). */
        const val INITIAL_BACKOFF_MILLIS: Long = DefaultResourceLimits.DEFAULT_BACKOFF_INITIAL_MILLIS

        /** Backoff multiplier (`DV-RTB-BACKOFF`). */
        const val BACKOFF_MULTIPLIER: Double = DefaultResourceLimits.DEFAULT_BACKOFF_MULTIPLIER

        /** Maximum backoff interval in milliseconds (`DV-RTB-BACKOFF`). */
        const val MAX_BACKOFF_MILLIS: Long = DefaultResourceLimits.DEFAULT_BACKOFF_MAX_MILLIS

        private const val EVENT_BUFFER: Int = 256
    }
}

/**
 * The state of the outbound relay connection.
 */
sealed class RelayConnectionState {

    /** The manager is not running. */
    object Idle : RelayConnectionState()

    /** A connection attempt is in progress; [attempt] is 1-based. */
    data class Connecting(val attempt: Int) : RelayConnectionState()

    /** The session is established; [sessionId] is the relay session. */
    data class Connected(val sessionId: String) : RelayConnectionState()

    /** The next attempt is scheduled; [delayMillis] is the wait. */
    data class Reconnecting(val attempt: Int, val delayMillis: Long) : RelayConnectionState()

    /** The connection ended; [failure] is the typed reason. */
    data class Disconnected(val failure: RelayFailure) : RelayConnectionState()

    /** The attempt budget is spent; [failure] is the typed reason. */
    data class Failed(val failure: RelayFailure) : RelayConnectionState()

    /** The manager stopped. */
    object Stopped : RelayConnectionState()
}
