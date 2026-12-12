package com.inscopexlabs.gitana.gitbridge.local.limits

import com.inscopexlabs.gitana.gitbridge.core.limits.DefaultResourceLimits
import com.inscopexlabs.gitana.gitbridge.core.limits.ResourceLimits
import com.inscopexlabs.gitana.gitbridge.core.ports.ClockPort
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.ceil

/**
 * Local interface limits (RTB-20). Defaults are the Appendix D starting values; accepted ranges
 * follow `local-transport.v1.json`.
 *
 * Rate limiting (IR-002 / A4):
 * - Authenticated requests are limited **per session** (`RequestGuard.owner`) at
 *   [rateLimitPerMinute] (`DV-RTB-RATE-LOCAL`).
 * - A global ceiling of [globalRateLimitPerMinute] authenticated requests per minute applies
 *   across all sessions (`DV-RTB-RATE-LOCAL-GLOBAL`).
 * - Health and failed-authentication traffic each have independent buckets
 *   (`DV-RTB-RATE-LOCAL-HEALTH`, `DV-RTB-RATE-LOCAL-FAILED-AUTH`) so neither can starve an agent.
 * - A session bucket is discarded when the session ends (S6 listener). Idle buckets are
 *   evicted after [sessionRateBucketIdleMillis]; the number of live session buckets is capped
 *   at [maxSessionRateBuckets] (fail closed with 429 when the cap would be exceeded).
 *
 * @throws IllegalArgumentException if a value is outside its contract range.
 */
data class LocalLimits(
    /** `DV-RTB-REQUEST-MAX-BYTES`. */
    val maxRequestBytes: Long = DefaultResourceLimits.DEFAULT_MAX_REQUEST_BYTES,
    /** `DV-RTB-RESPONSE-MAX-BYTES`. */
    val maxResponseBytes: Long = DefaultResourceLimits.DEFAULT_MAX_RESPONSE_BYTES,
    /** `DV-RTB-TIMEOUT-LOCAL-S`. */
    val requestTimeoutSeconds: Int = (DefaultResourceLimits.DEFAULT_LOCAL_REQUEST_TIMEOUT_MILLIS / 1_000L).toInt(),
    /** `DV-RTB-RATE-LOCAL`: per-session authenticated requests per minute. */
    val rateLimitPerMinute: Int = DefaultResourceLimits.DEFAULT_LOCAL_RATE_LIMIT_PER_MINUTE,
    /**
     * `DV-RTB-RATE-LOCAL-GLOBAL`: ceiling on authenticated requests across all sessions
     * (same order as the per-session limit).
     */
    val globalRateLimitPerMinute: Int = DefaultResourceLimits.DEFAULT_LOCAL_RATE_LIMIT_GLOBAL_PER_MINUTE,
    /** `DV-RTB-RATE-LOCAL-HEALTH`: independent bucket for health probes. */
    val healthRateLimitPerMinute: Int = DefaultResourceLimits.DEFAULT_LOCAL_RATE_LIMIT_HEALTH_PER_MINUTE,
    /** `DV-RTB-RATE-LOCAL-FAILED-AUTH`: independent bucket for failed authentication. */
    val failedAuthRateLimitPerMinute: Int = DefaultResourceLimits.DEFAULT_LOCAL_RATE_LIMIT_FAILED_AUTH_PER_MINUTE,
    /**
     * `DV-RTB-RATE-LOCAL-SESSION-BUCKETS-MAX`: hard cap on concurrent per-session buckets.
     * Exceeding the cap fails closed (429).
     */
    val maxSessionRateBuckets: Int = DefaultResourceLimits.DEFAULT_LOCAL_RATE_SESSION_BUCKETS_MAX,
    /**
     * `DV-RTB-RATE-LOCAL-SESSION-IDLE-MS`: idle session buckets are discarded after this
     * many milliseconds (safety net in addition to the S6 session-end path).
     */
    val sessionRateBucketIdleMillis: Long = DefaultResourceLimits.DEFAULT_LOCAL_RATE_SESSION_IDLE_MILLIS,
    /**
     * `DV-RTB-LOCAL-HTTP-CONCURRENCY`. Requests being processed by the bridge are limited
     * separately (`DV-RTB-MAX-INFLIGHT`).
     */
    val maxConcurrentRequests: Int = DefaultResourceLimits.DEFAULT_MAX_LOCAL_HTTP_CONCURRENCY,
) {
    init {
        require(maxRequestBytes in 1024L..4_194_304L) { "maxRequestBytes out of range" }
        require(maxResponseBytes in 1024L..8_388_608L) { "maxResponseBytes out of range" }
        require(requestTimeoutSeconds in 1..120) { "requestTimeoutSeconds out of range" }
        require(rateLimitPerMinute in 1..600) { "rateLimitPerMinute out of range" }
        require(globalRateLimitPerMinute in 1..1200) { "globalRateLimitPerMinute out of range" }
        require(healthRateLimitPerMinute in 1..600) { "healthRateLimitPerMinute out of range" }
        require(failedAuthRateLimitPerMinute in 1..600) { "failedAuthRateLimitPerMinute out of range" }
        require(maxSessionRateBuckets in 1..10_000) { "maxSessionRateBuckets out of range" }
        require(sessionRateBucketIdleMillis in 60_000L..3_600_000L) {
            "sessionRateBucketIdleMillis out of range"
        }
        require(maxConcurrentRequests >= 1) { "maxConcurrentRequests must be positive" }
    }

    /** Judges the declared body size from every `Content-Length` header value, before any parsing. */
    fun checkContentLength(values: List<String>): ContentLengthCheck {
        if (values.isEmpty()) return ContentLengthCheck.ACCEPTED
        val value = values.singleOrNull()
        if (value.isNullOrEmpty() || value.any { it !in '0'..'9' }) return ContentLengthCheck.MALFORMED
        // A digit string too large for a Long is certainly over the limit.
        val length = value.toLongOrNull() ?: return ContentLengthCheck.TOO_LARGE
        return if (length > maxRequestBytes) ContentLengthCheck.TOO_LARGE else ContentLengthCheck.ACCEPTED
    }

    companion object {
        /** Builds [LocalLimits] from the authoritative bridge [ResourceLimits]. */
        fun from(limits: ResourceLimits): LocalLimits = LocalLimits(
            maxRequestBytes = limits.maxRequestBytes,
            maxResponseBytes = limits.maxResponseBytes,
            requestTimeoutSeconds = (limits.localRequestTimeoutMillis / 1_000L).toInt(),
            rateLimitPerMinute = limits.localRateLimitPerMinute,
            globalRateLimitPerMinute = limits.localRateLimitGlobalPerMinute,
            healthRateLimitPerMinute = limits.localRateLimitHealthPerMinute,
            failedAuthRateLimitPerMinute = limits.localRateLimitFailedAuthPerMinute,
            maxSessionRateBuckets = limits.localRateSessionBucketsMax,
            sessionRateBucketIdleMillis = limits.localRateSessionIdleMillis,
            maxConcurrentRequests = limits.maxLocalHttpConcurrency,
        )
    }
}

/** Outcome of [LocalLimits.checkContentLength]. */
enum class ContentLengthCheck { ACCEPTED, MALFORMED, TOO_LARGE }

/**
 * Thread-safe token bucket holding [perMinute] tokens, refilled continuously.
 *
 * Used as a building block for the per-session / global / health / failed-auth ceilings.
 */
class LocalRateLimiter private constructor(
    private val perMinuteProvider: () -> Int,
    private val clock: ClockPort,
    @Suppress("UNUSED_PARAMETER") marker: Unit,
) {
    constructor(perMinute: Int, clock: ClockPort) : this(
        perMinuteProvider = { perMinute },
        clock = clock,
        marker = Unit,
    )

    constructor(clock: ClockPort, perMinuteProvider: () -> Int) : this(
        perMinuteProvider = perMinuteProvider,
        clock = clock,
        marker = Unit,
    )

    private var tokens = perMinuteProvider().coerceAtLeast(1).toDouble()
    private var refilledAt = clock.nowMillis()

    /** Takes one token and returns 0, or returns the whole seconds to wait before retrying. */
    @Synchronized
    fun tryAcquire(): Int {
        val perMinute = perMinuteProvider().coerceAtLeast(1)
        val maxTokens = perMinute.toDouble()
        val now = clock.nowMillis()
        // A wall clock that moves backwards must not drain or over-fill the bucket.
        val elapsed = (now - refilledAt).coerceAtLeast(0)
        refilledAt = now
        tokens = (tokens.coerceAtMost(maxTokens) + elapsed * perMinute / MILLIS_PER_MINUTE).coerceAtMost(maxTokens)
        if (tokens >= 1) {
            tokens -= 1
            return 0
        }
        return ceil((1 - tokens) * SECONDS_PER_MINUTE / perMinute).toInt().coerceAtLeast(1)
    }

    private companion object {
        const val MILLIS_PER_MINUTE = 60_000.0
        const val SECONDS_PER_MINUTE = 60.0
    }
}

/**
 * Per-session local rate limiter with independent health / failed-auth buckets and a global
 * authenticated ceiling (IR-002, P11–P13).
 *
 * - Authenticated traffic: per-session bucket + global authenticated bucket.
 * - Health: its own bucket (does not draw from any session).
 * - Failed authentication: its own bucket (does not draw from any session).
 * - Session buckets are discarded on [discardSession] (S6 path) and by idle eviction.
 * - Creating a new session bucket when [maxSessionRateBuckets] is already reached fails closed
 *   (returns a positive retry-after).
 */
class SessionLocalRateLimiter(
    private val clock: ClockPort,
    private val limitsProvider: () -> LocalLimits,
) {
    private val globalAuth = LocalRateLimiter(clock) {
        limitsProvider().globalRateLimitPerMinute
    }
    private val health = LocalRateLimiter(clock) {
        limitsProvider().healthRateLimitPerMinute
    }
    private val failedAuth = LocalRateLimiter(clock) {
        limitsProvider().failedAuthRateLimitPerMinute
    }

    private data class SessionBucket(
        val limiter: LocalRateLimiter,
        @Volatile var lastUsedMillis: Long,
    )

    private val sessions = ConcurrentHashMap<String, SessionBucket>()

    /**
     * Authenticated request for [owner] (session id from
     * [com.inscopexlabs.gitana.gitbridge.core.application.RequestGuard.owner]).
     * Returns 0 when both the session and the global authenticated ceiling allow the request,
     * otherwise the whole seconds to wait (Retry-After).
     */
    fun tryAcquireAuthenticated(owner: String): Int {
        val limits = limitsProvider()
        val now = clock.nowMillis()
        evictIdle(now, limits.sessionRateBucketIdleMillis)

        val existing = sessions[owner]
        if (existing == null) {
            if (sessions.size >= limits.maxSessionRateBuckets) {
                // Fail closed: do not create unbounded state.
                return 1
            }
            val created = SessionBucket(
                limiter = LocalRateLimiter(clock) { limitsProvider().rateLimitPerMinute },
                lastUsedMillis = now,
            )
            val raced = sessions.putIfAbsent(owner, created)
            val active = raced ?: created
            // If we raced past the cap, drop the extra and fail closed.
            if (sessions.size > limits.maxSessionRateBuckets && raced == null) {
                sessions.remove(owner, created)
                return 1
            }
            active.lastUsedMillis = now
            val sessionWait = active.limiter.tryAcquire()
            if (sessionWait > 0) return sessionWait
            val globalWait = globalAuth.tryAcquire()
            if (globalWait > 0) return globalWait
            return 0
        }

        existing.lastUsedMillis = now
        val sessionWait = existing.limiter.tryAcquire()
        if (sessionWait > 0) return sessionWait
        val globalWait = globalAuth.tryAcquire()
        if (globalWait > 0) return globalWait
        return 0
    }

    /** Health probe; independent of session and authenticated global ceilings. */
    fun tryAcquireHealth(): Int = health.tryAcquire()

    /** Failed authentication attempt; independent of session and authenticated global ceilings. */
    fun tryAcquireFailedAuth(): Int = failedAuth.tryAcquire()

    /** Drops the bucket for [owner] when the session ends (S6 listener path). */
    fun discardSession(owner: String) {
        sessions.remove(owner)
    }

    private fun evictIdle(now: Long, idleMillis: Long) {
        val cutoff = now - idleMillis
        val iterator = sessions.entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            if (entry.value.lastUsedMillis < cutoff) {
                iterator.remove()
            }
        }
    }
}

/** Thread-safe ceiling on requests being processed at once. Excess requests are not queued. */
class InFlightLimiter private constructor(
    private val maximumProvider: () -> Int,
    @Suppress("UNUSED_PARAMETER") marker: Unit,
) {
    constructor(maximum: Int) : this(maximumProvider = { maximum }, marker = Unit)

    constructor(maximumProvider: () -> Int) : this(maximumProvider = maximumProvider, marker = Unit)

    private val active = AtomicInteger()

    /** Reserves a slot. Every `true` must be paired with one [release]. */
    fun tryAcquire(): Boolean {
        val maximum = maximumProvider().coerceAtLeast(1)
        while (true) {
            val current = active.get()
            if (current >= maximum) return false
            if (active.compareAndSet(current, current + 1)) return true
        }
    }

    /** Returns a slot obtained from [tryAcquire]. */
    fun release() {
        active.decrementAndGet()
    }
}
