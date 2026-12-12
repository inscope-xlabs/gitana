package com.inscopexlabs.gitana.gitbridge.core.limits

import com.inscopexlabs.gitana.gitbridge.contracts.authz.TransportKind
import com.inscopexlabs.gitana.gitbridge.contracts.envelope.RequestEnvelope
import com.inscopexlabs.gitana.gitbridge.contracts.tool.CreateBranchArgs
import com.inscopexlabs.gitana.gitbridge.contracts.tool.CreatePullRequestArgs
import com.inscopexlabs.gitana.gitbridge.contracts.tool.DeleteFileArgs
import com.inscopexlabs.gitana.gitbridge.contracts.tool.ListBranchesArgs
import com.inscopexlabs.gitana.gitbridge.contracts.tool.ReadFileArgs
import com.inscopexlabs.gitana.gitbridge.contracts.tool.ToolResult
import com.inscopexlabs.gitana.gitbridge.contracts.tool.WriteFileArgs

/**
 * Authoritative numerical limits and deadline bounds enforced across the Git bridge.
 *
 * Concrete defaults live in [DefaultResourceLimits] and match **Appendix D** of
 * `docs/remote_repository_tool_bridge_v2_specification.md` (no other configuration class
 * duplicates these bounds).
 */
interface ResourceLimits {

    /** `DV-RTB-REQUEST-MAX-BYTES`: Maximum bytes accepted for a request payload / file content (2 MiB). */
    val maxRequestBytes: Long

    /** `DV-RTB-RESPONSE-MAX-BYTES`: Maximum bytes accepted or emitted for a response payload (4 MiB). */
    val maxResponseBytes: Long

    /** `DV-RTB-WS-FRAME-MAX-BYTES`: Maximum bytes per relay WebSocket frame (1 MiB). */
    val maxFrameBytes: Int

    /** `DV-RTB-MAX-INFLIGHT`: Maximum concurrently in-flight bridge operations (global). */
    val maxInFlightOperations: Int

    /** `DV-RTB-LOCAL-HTTP-CONCURRENCY`: Maximum concurrent local HTTP requests. */
    val maxLocalHttpConcurrency: Int

    /** `DV-RTB-RATE-LOCAL`: Maximum local HTTP requests per minute **per session**. */
    val localRateLimitPerMinute: Int

    /**
     * `DV-RTB-RATE-LOCAL-GLOBAL`: Ceiling on authenticated local HTTP requests per minute
     * across all sessions.
     */
    val localRateLimitGlobalPerMinute: Int

    /** `DV-RTB-RATE-LOCAL-HEALTH`: Independent health-probe rate limit (requests per minute). */
    val localRateLimitHealthPerMinute: Int

    /**
     * `DV-RTB-RATE-LOCAL-FAILED-AUTH`: Independent failed-authentication rate limit
     * (requests per minute).
     */
    val localRateLimitFailedAuthPerMinute: Int

    /**
     * `DV-RTB-RATE-LOCAL-SESSION-BUCKETS-MAX`: Hard cap on concurrent per-session rate buckets.
     * Exceeding the cap fails closed with 429.
     */
    val localRateSessionBucketsMax: Int

    /**
     * `DV-RTB-RATE-LOCAL-SESSION-IDLE-MS`: Idle session rate buckets are discarded after this
     * many milliseconds (safety net alongside the S6 session-end path).
     */
    val localRateSessionIdleMillis: Long

    /** `DV-RTB-TIMEOUT-CONNECT-S`: Outbound connect timeout, in milliseconds. */
    val connectTimeoutMillis: Long

    /** `DV-RTB-TIMEOUT-GITHUB-S`: GitHub REST request timeout, in milliseconds. */
    val githubRequestTimeoutMillis: Long

    /** `DV-RTB-TIMEOUT-LOCAL-S`: Local HTTP request timeout, in milliseconds. */
    val localRequestTimeoutMillis: Long

    /** `DV-RTB-RELAY-EXPIRY-S`: Relay path request & approval window, in milliseconds. */
    val relayApprovalWindowMillis: Long

    /** `DV-RTB-APPROVAL-LOCAL-S`: Local path approval window from acceptance, in milliseconds. */
    val localApprovalWindowMillis: Long

    /** `DV-RTB-TIMEOUT-EXEC-S`: Execution-time allowance after approval, in milliseconds (`RTB-D21`). */
    val executionTimeoutMillis: Long

    /** `DV-RTB-TIMEOUT-E2E-S`: Relay path end-to-end deadline (accepted -> terminal), in milliseconds. */
    val relayEndToEndDeadlineMillis: Long

    /** `DV-RTB-TIMEOUT-E2E-S`: Local path end-to-end deadline (accepted -> terminal), in milliseconds. */
    val localEndToEndDeadlineMillis: Long

    /** `DV-RTB-BACKOFF`: Initial retry backoff interval, in milliseconds. */
    val backoffInitialMillis: Long

    /** `DV-RTB-BACKOFF`: Maximum retry backoff interval, in milliseconds. */
    val backoffMaxMillis: Long

    /** `DV-RTB-BACKOFF`: Exponential retry backoff multiplier (must be > 1.0). */
    val backoffMultiplier: Double

    /** `DV-RTB-BACKOFF`: Maximum retry attempts (including the initial attempt). */
    val backoffMaxAttempts: Int

    /** Alias for local HTTP request timeout, in milliseconds. */
    val requestTimeoutMillis: Long
        get() = localRequestTimeoutMillis

    companion object {
        val DEFAULT: ResourceLimits = DefaultResourceLimits()
    }
}

/**
 * Default [ResourceLimits] implementation aligned with Appendix D of the v2 specification.
 *
 * All limits are validated eagerly on construction; invalid bounds fail fast.
 */
data class DefaultResourceLimits(
    override val maxRequestBytes: Long = DEFAULT_MAX_REQUEST_BYTES,
    override val maxResponseBytes: Long = DEFAULT_MAX_RESPONSE_BYTES,
    override val maxFrameBytes: Int = DEFAULT_MAX_FRAME_BYTES,
    override val maxInFlightOperations: Int = DEFAULT_MAX_IN_FLIGHT_OPERATIONS,
    override val maxLocalHttpConcurrency: Int = DEFAULT_MAX_LOCAL_HTTP_CONCURRENCY,
    override val localRateLimitPerMinute: Int = DEFAULT_LOCAL_RATE_LIMIT_PER_MINUTE,
    override val localRateLimitGlobalPerMinute: Int = DEFAULT_LOCAL_RATE_LIMIT_GLOBAL_PER_MINUTE,
    override val localRateLimitHealthPerMinute: Int = DEFAULT_LOCAL_RATE_LIMIT_HEALTH_PER_MINUTE,
    override val localRateLimitFailedAuthPerMinute: Int = DEFAULT_LOCAL_RATE_LIMIT_FAILED_AUTH_PER_MINUTE,
    override val localRateSessionBucketsMax: Int = DEFAULT_LOCAL_RATE_SESSION_BUCKETS_MAX,
    override val localRateSessionIdleMillis: Long = DEFAULT_LOCAL_RATE_SESSION_IDLE_MILLIS,
    override val connectTimeoutMillis: Long = DEFAULT_CONNECT_TIMEOUT_MILLIS,
    override val githubRequestTimeoutMillis: Long = DEFAULT_GITHUB_REQUEST_TIMEOUT_MILLIS,
    override val localRequestTimeoutMillis: Long = DEFAULT_LOCAL_REQUEST_TIMEOUT_MILLIS,
    override val relayApprovalWindowMillis: Long = DEFAULT_RELAY_APPROVAL_WINDOW_MILLIS,
    override val localApprovalWindowMillis: Long = DEFAULT_LOCAL_APPROVAL_WINDOW_MILLIS,
    override val executionTimeoutMillis: Long = DEFAULT_EXECUTION_TIMEOUT_MILLIS,
    override val relayEndToEndDeadlineMillis: Long = DEFAULT_RELAY_E2E_DEADLINE_MILLIS,
    override val localEndToEndDeadlineMillis: Long = DEFAULT_LOCAL_E2E_DEADLINE_MILLIS,
    override val backoffInitialMillis: Long = DEFAULT_BACKOFF_INITIAL_MILLIS,
    override val backoffMaxMillis: Long = DEFAULT_BACKOFF_MAX_MILLIS,
    override val backoffMultiplier: Double = DEFAULT_BACKOFF_MULTIPLIER,
    override val backoffMaxAttempts: Int = DEFAULT_BACKOFF_MAX_ATTEMPTS,
) : ResourceLimits {

    init {
        require(maxRequestBytes > 0L) {
            "maxRequestBytes must be > 0 (was $maxRequestBytes)"
        }
        require(maxResponseBytes > 0L) {
            "maxResponseBytes must be > 0 (was $maxResponseBytes)"
        }
        require(maxFrameBytes > 0) {
            "maxFrameBytes must be > 0 (was $maxFrameBytes)"
        }
        require(maxInFlightOperations > 0) {
            "maxInFlightOperations must be > 0 (was $maxInFlightOperations)"
        }
        require(maxLocalHttpConcurrency > 0) {
            "maxLocalHttpConcurrency must be > 0 (was $maxLocalHttpConcurrency)"
        }
        require(localRateLimitPerMinute > 0) {
            "localRateLimitPerMinute must be > 0 (was $localRateLimitPerMinute)"
        }
        require(localRateLimitGlobalPerMinute > 0) {
            "localRateLimitGlobalPerMinute must be > 0 (was $localRateLimitGlobalPerMinute)"
        }
        require(localRateLimitHealthPerMinute > 0) {
            "localRateLimitHealthPerMinute must be > 0 (was $localRateLimitHealthPerMinute)"
        }
        require(localRateLimitFailedAuthPerMinute > 0) {
            "localRateLimitFailedAuthPerMinute must be > 0 (was $localRateLimitFailedAuthPerMinute)"
        }
        require(localRateSessionBucketsMax > 0) {
            "localRateSessionBucketsMax must be > 0 (was $localRateSessionBucketsMax)"
        }
        require(localRateSessionIdleMillis > 0L) {
            "localRateSessionIdleMillis must be > 0 (was $localRateSessionIdleMillis)"
        }
        require(connectTimeoutMillis > 0L) {
            "connectTimeoutMillis must be > 0 (was $connectTimeoutMillis)"
        }
        require(githubRequestTimeoutMillis > 0L) {
            "githubRequestTimeoutMillis must be > 0 (was $githubRequestTimeoutMillis)"
        }
        require(localRequestTimeoutMillis > 0L) {
            "localRequestTimeoutMillis must be > 0 (was $localRequestTimeoutMillis)"
        }
        require(relayApprovalWindowMillis > 0L) {
            "relayApprovalWindowMillis must be > 0 (was $relayApprovalWindowMillis)"
        }
        require(localApprovalWindowMillis > 0L) {
            "localApprovalWindowMillis must be > 0 (was $localApprovalWindowMillis)"
        }
        require(executionTimeoutMillis > 0L) {
            "executionTimeoutMillis must be > 0 (was $executionTimeoutMillis)"
        }
        require(relayEndToEndDeadlineMillis > 0L) {
            "relayEndToEndDeadlineMillis must be > 0 (was $relayEndToEndDeadlineMillis)"
        }
        require(localEndToEndDeadlineMillis > 0L) {
            "localEndToEndDeadlineMillis must be > 0 (was $localEndToEndDeadlineMillis)"
        }
        require(backoffInitialMillis > 0L) {
            "backoffInitialMillis must be > 0 (was $backoffInitialMillis)"
        }
        require(backoffMaxMillis >= backoffInitialMillis) {
            "backoffMaxMillis ($backoffMaxMillis) must be >= backoffInitialMillis ($backoffInitialMillis)"
        }
        require(backoffMultiplier.isFinite() && backoffMultiplier > 1.0) {
            "backoffMultiplier must be > 1.0 (was $backoffMultiplier)"
        }
        require(backoffMaxAttempts > 0) {
            "backoffMaxAttempts must be > 0 (was $backoffMaxAttempts)"
        }
    }

    companion object {
        /** `DV-RTB-REQUEST-MAX-BYTES`: 2 097 152 bytes (2 MiB). */
        const val DEFAULT_MAX_REQUEST_BYTES: Long = 2_097_152L

        /** `DV-RTB-RESPONSE-MAX-BYTES`: 4 194 304 bytes (4 MiB). */
        const val DEFAULT_MAX_RESPONSE_BYTES: Long = 4_194_304L

        /** `DV-RTB-WS-FRAME-MAX-BYTES`: 1 048 576 bytes (1 MiB). */
        const val DEFAULT_MAX_FRAME_BYTES: Int = 1_048_576

        /** `DV-RTB-MAX-INFLIGHT`: 2 concurrent in-flight bridge operations. */
        const val DEFAULT_MAX_IN_FLIGHT_OPERATIONS: Int = 2

        /** `DV-RTB-LOCAL-HTTP-CONCURRENCY`: 8 concurrent local HTTP requests. */
        const val DEFAULT_MAX_LOCAL_HTTP_CONCURRENCY: Int = 8

        /** `DV-RTB-RATE-LOCAL`: 30 requests per minute per session. */
        const val DEFAULT_LOCAL_RATE_LIMIT_PER_MINUTE: Int = 30

        /** `DV-RTB-RATE-LOCAL-GLOBAL`: 60 authenticated requests per minute across all sessions. */
        const val DEFAULT_LOCAL_RATE_LIMIT_GLOBAL_PER_MINUTE: Int = 60

        /** `DV-RTB-RATE-LOCAL-HEALTH`: 30 health probes per minute (independent bucket). */
        const val DEFAULT_LOCAL_RATE_LIMIT_HEALTH_PER_MINUTE: Int = 30

        /** `DV-RTB-RATE-LOCAL-FAILED-AUTH`: 30 failed-auth attempts per minute (independent bucket). */
        const val DEFAULT_LOCAL_RATE_LIMIT_FAILED_AUTH_PER_MINUTE: Int = 30

        /** `DV-RTB-RATE-LOCAL-SESSION-BUCKETS-MAX`: hard cap on concurrent session rate buckets. */
        const val DEFAULT_LOCAL_RATE_SESSION_BUCKETS_MAX: Int = 64

        /** `DV-RTB-RATE-LOCAL-SESSION-IDLE-MS`: idle session buckets discarded after 10 minutes. */
        const val DEFAULT_LOCAL_RATE_SESSION_IDLE_MILLIS: Long = 600_000L

        /** `DV-RTB-TIMEOUT-CONNECT-S`: 15 seconds. */
        const val DEFAULT_CONNECT_TIMEOUT_MILLIS: Long = 15_000L

        /** `DV-RTB-TIMEOUT-GITHUB-S`: 45 seconds. */
        const val DEFAULT_GITHUB_REQUEST_TIMEOUT_MILLIS: Long = 45_000L

        /** `DV-RTB-TIMEOUT-LOCAL-S`: 60 seconds. */
        const val DEFAULT_LOCAL_REQUEST_TIMEOUT_MILLIS: Long = 60_000L

        /** `DV-RTB-RELAY-EXPIRY-S`: 300 seconds. */
        const val DEFAULT_RELAY_APPROVAL_WINDOW_MILLIS: Long = 300_000L

        /** `DV-RTB-APPROVAL-LOCAL-S`: 600 seconds. */
        const val DEFAULT_LOCAL_APPROVAL_WINDOW_MILLIS: Long = 600_000L

        /** `DV-RTB-TIMEOUT-EXEC-S`: 120 seconds. */
        const val DEFAULT_EXECUTION_TIMEOUT_MILLIS: Long = 120_000L

        /** `DV-RTB-TIMEOUT-E2E-S` (relay path): 420 seconds. */
        const val DEFAULT_RELAY_E2E_DEADLINE_MILLIS: Long = 420_000L

        /** `DV-RTB-TIMEOUT-E2E-S` (local path): 720 seconds. */
        const val DEFAULT_LOCAL_E2E_DEADLINE_MILLIS: Long = 720_000L

        /** `DV-RTB-BACKOFF` initial interval: 1 second. */
        const val DEFAULT_BACKOFF_INITIAL_MILLIS: Long = 1_000L

        /** `DV-RTB-BACKOFF` max interval: 60 seconds. */
        const val DEFAULT_BACKOFF_MAX_MILLIS: Long = 60_000L

        /** `DV-RTB-BACKOFF` exponential multiplier. */
        const val DEFAULT_BACKOFF_MULTIPLIER: Double = 2.0

        /** `DV-RTB-BACKOFF` maximum attempts. */
        const val DEFAULT_BACKOFF_MAX_ATTEMPTS: Int = 5
    }
}

/** Returns the approval waiting window for [transport]. */
fun ResourceLimits.approvalWindowMillis(transport: TransportKind): Long = when (transport) {
    TransportKind.RELAY -> relayApprovalWindowMillis
    TransportKind.LOCALHOST -> localApprovalWindowMillis
}

/** Returns the total end-to-end budget (accepted -> terminal) for [transport]. */
fun ResourceLimits.endToEndDeadlineWindowMillis(transport: TransportKind): Long = when (transport) {
    TransportKind.RELAY -> relayEndToEndDeadlineMillis
    TransportKind.LOCALHOST -> localEndToEndDeadlineMillis
}

/**
 * Computes the earliest applicable end-to-end deadline across the transport E2E window from
 * [acceptedAtMillis], [request.expiresAtMillis], and an optional [sessionExpiresAtMillis].
 */
fun ResourceLimits.effectiveEndToEndDeadlineMillis(
    request: RequestEnvelope,
    acceptedAtMillis: Long,
    sessionExpiresAtMillis: Long? = null,
): Long {
    val windowDeadline = addClamped(acceptedAtMillis, endToEndDeadlineWindowMillis(request.principal.transport))
    return minOf(
        windowDeadline,
        request.expiresAtMillis,
        sessionExpiresAtMillis ?: Long.MAX_VALUE,
    )
}

/**
 * Computes the execution deadline bounded by [executionTimeoutMillis] (`120 s`),
 * the request's remaining [endToEndDeadlineMillis], and [requestExpiresAtMillis].
 */
fun ResourceLimits.effectiveExecutionDeadlineMillis(
    executionStartedAtMillis: Long,
    endToEndDeadlineMillis: Long,
    requestExpiresAtMillis: Long,
): Long {
    val execDeadline = addClamped(executionStartedAtMillis, executionTimeoutMillis)
    return minOf(execDeadline, endToEndDeadlineMillis, requestExpiresAtMillis)
}

fun addClamped(baseMillis: Long, deltaMillis: Long): Long {
    if (deltaMillis <= 0L) return baseMillis
    return if (baseMillis > Long.MAX_VALUE - deltaMillis) {
        Long.MAX_VALUE
    } else {
        baseMillis + deltaMillis
    }
}

/**
 * Checks whether [value]'s UTF-8 encoding strictly exceeds [maxBytes] without allocating a buffer.
 */
fun utf8ByteLengthExceeds(value: String, maxBytes: Long): Boolean {
    if (maxBytes <= 0L) return value.isNotEmpty()
    val len = value.length.toLong()
    if (len > maxBytes) return true
    if (maxBytes / 3L >= len) return false

    var bytes = 0L
    var index = 0
    while (index < value.length) {
        val ch = value[index]
        val code = ch.code
        val isPair = Character.isHighSurrogate(ch) &&
            index + 1 < value.length &&
            Character.isLowSurrogate(value[index + 1])
        bytes += when {
            code < 0x80 -> 1L
            code < 0x800 -> 2L
            isPair -> 4L
            code in 0xD800..0xDFFF -> 1L
            else -> 3L
        }
        if (bytes > maxBytes) return true
        index += if (isPair) 2 else 1
    }
    return false
}

/**
 * Enforces `DV-RTB-REQUEST-MAX-BYTES` on a parsed or directly-submitted [RequestEnvelope]
 * before fingerprinting, storage, or GitHub dispatch.
 */
fun exceedsRequestSizeLimit(request: RequestEnvelope, maxRequestBytes: Long): Boolean {
    if (utf8ByteLengthExceeds(request.requestId, maxRequestBytes) ||
        utf8ByteLengthExceeds(request.principal.id, maxRequestBytes)
    ) {
        return true
    }
    return when (val args = request.arguments) {
        is ListBranchesArgs -> utf8ByteLengthExceeds(args.repo, maxRequestBytes)
        is CreateBranchArgs -> utf8ByteLengthExceeds(args.repo, maxRequestBytes) ||
            utf8ByteLengthExceeds(args.base, maxRequestBytes) ||
            utf8ByteLengthExceeds(args.newBranch, maxRequestBytes)
        is ReadFileArgs -> utf8ByteLengthExceeds(args.repo, maxRequestBytes) ||
            utf8ByteLengthExceeds(args.path, maxRequestBytes) ||
            utf8ByteLengthExceeds(args.ref, maxRequestBytes)
        is WriteFileArgs -> utf8ByteLengthExceeds(args.content, maxRequestBytes) ||
            utf8ByteLengthExceeds(args.repo, maxRequestBytes) ||
            utf8ByteLengthExceeds(args.path, maxRequestBytes) ||
            utf8ByteLengthExceeds(args.branch, maxRequestBytes) ||
            utf8ByteLengthExceeds(args.message, maxRequestBytes)
        is DeleteFileArgs -> utf8ByteLengthExceeds(args.repo, maxRequestBytes) ||
            utf8ByteLengthExceeds(args.path, maxRequestBytes) ||
            utf8ByteLengthExceeds(args.branch, maxRequestBytes) ||
            utf8ByteLengthExceeds(args.message, maxRequestBytes)
        is CreatePullRequestArgs -> (args.body?.let { utf8ByteLengthExceeds(it, maxRequestBytes) } == true) ||
            utf8ByteLengthExceeds(args.repo, maxRequestBytes) ||
            utf8ByteLengthExceeds(args.head, maxRequestBytes) ||
            utf8ByteLengthExceeds(args.base, maxRequestBytes) ||
            utf8ByteLengthExceeds(args.title, maxRequestBytes)
    }
}

/**
 * Enforces `DV-RTB-RESPONSE-MAX-BYTES` on [result] before returning to callers.
 */
fun exceedsResponseSizeLimit(result: ToolResult, maxResponseBytes: Long): Boolean = when (result) {
    is ToolResult.FileContent -> utf8ByteLengthExceeds(result.content, maxResponseBytes)
    is ToolResult.BranchList -> {
        var total = 0L
        var exceeded = false
        for (branch in result.branches) {
            val branchBytes = branch.length.toLong()
            if (branchBytes > maxResponseBytes) {
                exceeded = true
                break
            }
            if (utf8ByteLengthExceeds(branch, maxResponseBytes - total)) {
                exceeded = true
                break
            }
            total += branch.toByteArray(Charsets.UTF_8).size
            if (total > maxResponseBytes) {
                exceeded = true
                break
            }
        }
        exceeded
    }
    else -> false
}
