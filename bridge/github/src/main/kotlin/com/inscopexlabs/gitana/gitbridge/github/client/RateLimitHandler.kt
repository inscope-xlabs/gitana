// bridge/github/src/main/kotlin/com/inscopexlabs/gitana/gitbridge/github/client/RateLimitHandler.kt
package com.inscopexlabs.gitana.gitbridge.github.client

import com.inscopexlabs.gitana.gitbridge.core.limits.DefaultResourceLimits
import com.inscopexlabs.gitana.gitbridge.core.limits.ResourceLimits
import kotlin.math.min
import kotlin.math.pow

/**
 * Standard 1 – Stage 1: A retryable upstream failure is retried after a
 *                       bounded delay instead of failing the request
 *                       immediately.
 * Standard 1 – Stage 2: The bounds come from `DV-RTB-BACKOFF` and are
 *                       injected, so a different profile can be supplied
 *                       without touching call sites. The jitter source is
 *                       injected as well, so the behaviour is reproducible.
 * Standard 1 – Stage 3: A server-supplied `Retry-After` is honoured but
 *                       capped at the maximum backoff, the attempt count is
 *                       bounded, and a delay that would outlive the request
 *                       deadline is refused rather than slept through.
 * Standard 2 – Stage 4: Synchronous calculations with no scope, I/O or
 *                       mutable state. The wait itself belongs to the
 *                       caller, which suspends cancellably. No ViewModel,
 *                       Flow or WorkManager applies to this module.
 * Standard 2 – Stage 5: The bounds and the jitter source are
 *                       constructor-injected and unit tested, including the
 *                       cap, jitter and deadline edges.
 *
 * Spec 11.1, RTB-47, RTB-D16, `DV-RTB-BACKOFF`.
 */
class RateLimitHandler private constructor(
    private val maxAttemptsProvider: () -> Int,
    private val initialDelayMillisProvider: () -> Long,
    private val multiplierProvider: () -> Double,
    private val maxDelayMillisProvider: () -> Long,
    private val random: () -> Double,
) {
    constructor(
        maxAttempts: Int = MAX_ATTEMPTS,
        initialDelayMillis: Long = INITIAL_DELAY_MILLIS,
        multiplier: Double = MULTIPLIER,
        maxDelayMillis: Long = MAX_DELAY_MILLIS,
        random: () -> Double = { Math.random() },
    ) : this(
        maxAttemptsProvider = { maxAttempts },
        initialDelayMillisProvider = { initialDelayMillis },
        multiplierProvider = { multiplier },
        maxDelayMillisProvider = { maxDelayMillis },
        random = random,
    )

    /**
     * Delay before the next attempt, in milliseconds.
     *
     * [attempt] is 1-based: attempt 1 is the first retry. A server-supplied
     * [retryAfterSeconds] is honoured exactly, but never beyond the configured
     * maximum delay; otherwise the delay is drawn from the exponential window
     * with full jitter.
     */
    fun delayMillis(attempt: Int, retryAfterSeconds: Long? = null): Long {
        val safeAttempt = attempt.coerceAtLeast(1)
        val maxDelayMillis = maxDelayMillisProvider()
        if (retryAfterSeconds != null && retryAfterSeconds >= 0) {
            // Compared in seconds first, so a huge value cannot overflow
            // into a short delay.
            if (retryAfterSeconds > maxDelayMillis / MILLIS_PER_SECOND) return maxDelayMillis
            return (retryAfterSeconds * MILLIS_PER_SECOND).coerceAtMost(maxDelayMillis)
        }
        val initialDelayMillis = initialDelayMillisProvider()
        val multiplier = multiplierProvider()
        val exponential = min(
            initialDelayMillis * multiplier.pow((safeAttempt - 1).toDouble()),
            maxDelayMillis.toDouble(),
        )
        val jittered = (exponential * random()).toLong()
        return jittered.coerceIn(0L, maxDelayMillis)
    }

    /**
     * True when another attempt is allowed: attempts remain and the deadline
     * has not passed.
     */
    fun canRetry(attempt: Int, deadlineMillis: Long, nowMillis: Long): Boolean =
        attempt < maxAttemptsProvider() && nowMillis < deadlineMillis

    /** True when a retry after [delayMillis] would be sent before the deadline. */
    fun fitsDeadline(delayMillis: Long, deadlineMillis: Long, nowMillis: Long): Boolean =
        if (delayMillis <= 0L) {
            nowMillis < deadlineMillis
        } else {
            nowMillis <= Long.MAX_VALUE - delayMillis && nowMillis + delayMillis < deadlineMillis
        }

    companion object {
        private const val MILLIS_PER_SECOND: Long = 1_000L

        /** Maximum attempts, including the first (`DV-RTB-BACKOFF`). */
        const val MAX_ATTEMPTS: Int = DefaultResourceLimits.DEFAULT_BACKOFF_MAX_ATTEMPTS

        /** Initial backoff interval in milliseconds (`DV-RTB-BACKOFF`). */
        const val INITIAL_DELAY_MILLIS: Long = DefaultResourceLimits.DEFAULT_BACKOFF_INITIAL_MILLIS

        /** Backoff multiplier (`DV-RTB-BACKOFF`). */
        const val MULTIPLIER: Double = DefaultResourceLimits.DEFAULT_BACKOFF_MULTIPLIER

        /** Maximum backoff interval in milliseconds (`DV-RTB-BACKOFF`). */
        const val MAX_DELAY_MILLIS: Long = DefaultResourceLimits.DEFAULT_BACKOFF_MAX_MILLIS

        /** Creates a [RateLimitHandler] bound live to authoritative [ResourceLimits]. */
        fun from(
            limits: ResourceLimits,
            random: () -> Double = { Math.random() },
        ): RateLimitHandler = RateLimitHandler(
            maxAttemptsProvider = { limits.backoffMaxAttempts },
            initialDelayMillisProvider = { limits.backoffInitialMillis },
            multiplierProvider = { limits.backoffMultiplier },
            maxDelayMillisProvider = { limits.backoffMaxMillis },
            random = random,
        )
    }
}
