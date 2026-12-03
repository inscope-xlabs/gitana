package com.inscopexlabs.gitana.gitbridge.core.approval

import com.inscopexlabs.gitana.gitbridge.contracts.authz.TransportKind
import com.inscopexlabs.gitana.gitbridge.contracts.envelope.RequestEnvelope
import com.inscopexlabs.gitana.gitbridge.core.limits.DefaultResourceLimits

/** Result returned after the user responds to an approval request or a deadline lapses. */
enum class ApprovalResult {
    APPROVED,
    DENIED,
    TIMED_OUT,
    EXPIRED,
    DUPLICATE_CONFLICT,
}

/**
 * Platform-independent approval window constants and deadline calculation (`RTB-D17`, `RTB-D21`).
 */
object ApprovalDeadlines {
    /** Maximum request & approval lifetime on the relay path (300 seconds). */
    const val RELAY_APPROVAL_WINDOW_MILLIS: Long =
        DefaultResourceLimits.DEFAULT_RELAY_APPROVAL_WINDOW_MILLIS

    /** Maximum local-path approval window from request acceptance (600 seconds). */
    const val LOCAL_APPROVAL_WINDOW_MILLIS: Long =
        DefaultResourceLimits.DEFAULT_LOCAL_APPROVAL_WINDOW_MILLIS

    fun maxWindowMillis(transport: TransportKind): Long = when (transport) {
        TransportKind.RELAY -> RELAY_APPROVAL_WINDOW_MILLIS
        TransportKind.LOCALHOST -> LOCAL_APPROVAL_WINDOW_MILLIS
    }

    /**
     * Computes the earliest applicable approval deadline bounded by the transport
     * window from [acceptedAtMillis], [request.expiresAtMillis], and an optional
     * active [sessionExpiresAtMillis].
     */
    fun effectiveDeadlineMillis(
        request: RequestEnvelope,
        acceptedAtMillis: Long,
        sessionExpiresAtMillis: Long? = null,
        overrideWindowMillis: Long? = null,
    ): Long {
        val windowMillis = overrideWindowMillis ?: maxWindowMillis(request.principal.transport)
        val windowDeadline = if (Long.MAX_VALUE - acceptedAtMillis < windowMillis) {
            Long.MAX_VALUE
        } else {
            acceptedAtMillis + windowMillis
        }
        return minOf(
            windowDeadline,
            request.expiresAtMillis,
            sessionExpiresAtMillis ?: Long.MAX_VALUE,
        )
    }
}

/**
 * Suspends a request until an approval decision is received or a deadline elapses.
 *
 * The implementation belongs to the Android app; this interface remains in core so
 * the core module does not depend on Android UI or notification APIs.
 *
 * Standard 2 – Stage 4: The gate suspends in the caller's scope and owns no scope of
 *                       its own, so a cancelled request releases the waiter with it.
 *                       The approval window is a deadline inside a live request rather
 *                       than deferrable work, so it is not moved to `WorkManager`.
 * Standard 2 – Stage 5: The gate is an interface, so the pipeline is driven in tests by
 *                       a fake gate that returns each decision in turn, with no Android
 *                       runtime and no notification channel
 *                       ([ApprovalGateTest]).
 */
interface ApprovalGate {
    /**
     * Requests approval for [request] and suspends until a terminal decision occurs.
     *
     * @param request the request awaiting approval
     * @param reason the policy explanation shown to the user
     * @return the approval decision
     */
    suspend fun requestApproval(
        request: RequestEnvelope,
        reason: String,
    ): ApprovalResult

    /**
     * Requests approval for [request] bounded by [acceptedAtMillis], [request.expiresAtMillis],
     * and an optional [sessionExpiresAtMillis].
     */
    suspend fun requestApproval(
        request: RequestEnvelope,
        reason: String,
        acceptedAtMillis: Long,
        sessionExpiresAtMillis: Long? = null,
    ): ApprovalResult = requestApproval(request, reason)
}
