package com.inscopexlabs.gitana.gitbridge.approval

import com.inscopexlabs.gitana.gitbridge.contracts.authz.TransportKind
import com.inscopexlabs.gitana.gitbridge.contracts.envelope.RequestEnvelope
import com.inscopexlabs.gitana.gitbridge.contracts.tool.DeleteFileArgs
import com.inscopexlabs.gitana.gitbridge.contracts.tool.ToolOperation
import com.inscopexlabs.gitana.gitbridge.contracts.tool.WriteFileArgs
import com.inscopexlabs.gitana.gitbridge.core.approval.ApprovalDeadlines
import com.inscopexlabs.gitana.gitbridge.core.approval.ApprovalGate
import com.inscopexlabs.gitana.gitbridge.core.approval.ApprovalResult
import com.inscopexlabs.gitana.gitbridge.core.limits.ResourceLimits
import com.inscopexlabs.gitana.gitbridge.core.ports.ClockPort
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * Coordinates in-process approval requests with bounded deadlines (`RTB-D17` 300s relay,
 * `RTB-D21` 600s local), duplicate-registration protection, race-safe resolution, and
 * Android notification/UI synchronization.
 *
 * Standard 2 – Stage 4: The coordinator waits in the caller's scope and launches no
 *                       coroutine of its own, so a cancelled request cancels the wait
 *                       with it and the waiter is released in the `finally` block. The
 *                       bounded wait is a deadline inside a live request, not deferrable
 *                       work, so it is not moved to `WorkManager`; the pending set is
 *                       in-process, so it does not survive process death (B11/F4).
 *                       The clock is injected, so no wall-clock read is hidden here.
 * Standard 2 – Stage 5: The notifier, the clock, the deadline windows and the token
 *                       generator are constructor-injected, so every branch is driven
 *                       in tests by a fake notifier and a fixed clock
 *                       ([ApprovalCoordinatorB6Test]).
 */
class ApprovalCoordinator private constructor(
    private val notifier: ApprovalNotifier,
    private val clock: ClockPort,
    private val relayWindowMillisProvider: () -> Long,
    private val localWindowMillisProvider: () -> Long,
    private val tokenGenerator: () -> String,
    private val baselineReader: BranchFileBaselineReader?,
) : ApprovalGate, ApprovalDecider {

    constructor(
        notifier: ApprovalNotifier,
        clock: ClockPort,
        relayWindowMillis: Long = ApprovalDeadlines.RELAY_APPROVAL_WINDOW_MILLIS,
        localWindowMillis: Long = ApprovalDeadlines.LOCAL_APPROVAL_WINDOW_MILLIS,
        tokenGenerator: () -> String = { UUID.randomUUID().toString() },
        baselineReader: BranchFileBaselineReader? = null,
    ) : this(
        notifier = notifier,
        clock = clock,
        relayWindowMillisProvider = { relayWindowMillis },
        localWindowMillisProvider = { localWindowMillis },
        tokenGenerator = tokenGenerator,
        baselineReader = baselineReader,
    )

    constructor(
        notifier: ApprovalNotifier,
        clock: ClockPort,
        resourceLimits: ResourceLimits,
        tokenGenerator: () -> String = { UUID.randomUUID().toString() },
        baselineReader: BranchFileBaselineReader? = null,
    ) : this(
        notifier = notifier,
        clock = clock,
        relayWindowMillisProvider = { resourceLimits.relayApprovalWindowMillis },
        localWindowMillisProvider = { resourceLimits.localApprovalWindowMillis },
        tokenGenerator = tokenGenerator,
        baselineReader = baselineReader,
    )

    private class PendingEntry(
        val summary: ApprovalSummary,
        val changePreview: ApprovalChangePreview,
        val decision: CompletableDeferred<ApprovalResult> = CompletableDeferred(),
    ) {
        private val resolved = AtomicBoolean(false)

        @Volatile
        var notificationState: NotificationDeliveryState = NotificationDeliveryState.PENDING

        @Volatile
        var notificationNote: String = ""

        fun resolveTerminal(result: ApprovalResult): Boolean {
            if (!resolved.compareAndSet(false, true)) return false
            decision.complete(result)
            return true
        }

        fun closeIfUnresolved() {
            resolved.set(true)
        }

        fun isResolved(): Boolean = resolved.get()

        fun snapshot(): PendingApprovalSnapshot = PendingApprovalSnapshot(
            summary = summary,
            notificationState = notificationState,
            notificationNote = notificationNote,
            changePreview = changePreview,
        )
    }

    private val pending = ConcurrentHashMap<String, PendingEntry>()
    private val eligibilityCheck = AtomicReference<(String) -> Boolean>({ true })

    private val _pendingApprovals = MutableStateFlow<List<PendingApprovalSnapshot>>(emptyList())
    override val pendingApprovals: StateFlow<List<PendingApprovalSnapshot>> =
        _pendingApprovals.asStateFlow()

    /**
     * Attaches a fast state-eligibility predicate (for example `BridgeService::isAwaitingApproval`)
     * so late actions cannot authorize requests that have already cancelled, expired, or terminated.
     */
    fun setEligibilityCheck(check: (String) -> Boolean) {
        eligibilityCheck.set(check)
    }

    override suspend fun requestApproval(
        request: RequestEnvelope,
        reason: String,
    ): ApprovalResult = requestApproval(
        request = request,
        reason = reason,
        acceptedAtMillis = clock.nowMillis(),
        sessionExpiresAtMillis = null,
    )

    override suspend fun requestApproval(
        request: RequestEnvelope,
        reason: String,
        acceptedAtMillis: Long,
        sessionExpiresAtMillis: Long?,
    ): ApprovalResult {
        if (request.requestId.isBlank()) {
            return ApprovalResult.DENIED
        }

        val now = clock.nowMillis()
        if (now >= request.expiresAtMillis) {
            return ApprovalResult.EXPIRED
        }

        val overrideWindow = when (request.principal.transport) {
            TransportKind.RELAY -> relayWindowMillisProvider()
            TransportKind.LOCALHOST -> localWindowMillisProvider()
        }
        val deadlineMillis = ApprovalDeadlines.effectiveDeadlineMillis(
            request = request,
            acceptedAtMillis = acceptedAtMillis,
            sessionExpiresAtMillis = sessionExpiresAtMillis,
            overrideWindowMillis = overrideWindow,
        )
        val remainingMillis = deadlineMillis - now
        if (remainingMillis <= 0L) {
            return if (now >= request.expiresAtMillis) ApprovalResult.EXPIRED else ApprovalResult.TIMED_OUT
        }

        val baseline = readBaselineSafely(request, remainingMillis)
        val afterBaselineNow = clock.nowMillis()
        if (afterBaselineNow >= request.expiresAtMillis) {
            return ApprovalResult.EXPIRED
        }
        if (afterBaselineNow >= deadlineMillis) {
            return ApprovalResult.TIMED_OUT
        }

        val summary = ApprovalSummary.from(
            request = request,
            reason = reason,
            approvalToken = tokenGenerator(),
            acceptedAtMillis = acceptedAtMillis,
            deadlineMillis = deadlineMillis,
        )
        val changePreview = ApprovalChangePreview.from(request, baseline)
        val entry = PendingEntry(summary = summary, changePreview = changePreview)

        // Never overwrite an already-live waiter for the same requestId.
        val existing = pending.putIfAbsent(request.requestId, entry)
        if (existing != null) {
            return ApprovalResult.DUPLICATE_CONFLICT
        }

        postNotificationSafe(entry)
        publishSnapshot()

        return try {
            val outcome = withTimeoutOrNull(remainingMillis) {
                entry.decision.await()
            }
            if (outcome != null) {
                outcome
            } else {
                val timeoutOutcome = if (clock.nowMillis() >= request.expiresAtMillis) {
                    ApprovalResult.EXPIRED
                } else {
                    ApprovalResult.TIMED_OUT
                }
                if (entry.resolveTerminal(timeoutOutcome)) {
                    timeoutOutcome
                } else {
                    entry.decision.await()
                }
            }
        } catch (cancelled: CancellationException) {
            entry.resolveTerminal(ApprovalResult.DENIED)
            throw cancelled
        } finally {
            entry.closeIfUnresolved()
            pending.remove(request.requestId, entry)
            publishSnapshot()
            runCatching { notifier.cancelNotification(request.requestId) }
        }
    }

    /** Completes a pending request as approved if still live, unexpired, and eligible. */
    override fun approve(requestId: String): Boolean =
        resolveDecision(requestId, expectedToken = null, outcome = ApprovalResult.APPROVED)

    /** Token-validated approval entry point for notification PendingIntent actions. */
    fun approve(requestId: String, approvalToken: String): Boolean {
        if (approvalToken.isBlank()) return false
        return resolveDecision(requestId, expectedToken = approvalToken, outcome = ApprovalResult.APPROVED)
    }

    /** Completes a pending request as denied if still live and eligible. */
    fun deny(requestId: String): Boolean =
        resolveDecision(requestId, expectedToken = null, outcome = ApprovalResult.DENIED)

    /** Declines a pending request. The name the operator-facing UI uses. */
    override fun decline(requestId: String): Boolean = deny(requestId)

    /** Token-validated decline entry point for notification PendingIntent actions. */
    fun deny(requestId: String, approvalToken: String): Boolean {
        if (approvalToken.isBlank()) return false
        return resolveDecision(requestId, expectedToken = approvalToken, outcome = ApprovalResult.DENIED)
    }

    /** Returns whether a live unresolved waiter currently exists for [requestId]. */
    fun isPending(requestId: String): Boolean {
        val entry = pending[requestId] ?: return false
        return !entry.isResolved()
    }

    private fun resolveDecision(
        requestId: String,
        expectedToken: String?,
        outcome: ApprovalResult,
    ): Boolean {
        if (requestId.isBlank()) return false
        val entry = pending[requestId]
        if (entry == null) {
            runCatching { notifier.cancelNotification(requestId) }
            return false
        }
        if (expectedToken != null && entry.summary.approvalToken != expectedToken) {
            return false
        }
        if (!eligibilityCheck.get().invoke(requestId)) {
            entry.resolveTerminal(ApprovalResult.DENIED)
            pending.remove(requestId, entry)
            publishSnapshot()
            runCatching { notifier.cancelNotification(requestId) }
            return false
        }
        val now = clock.nowMillis()
        if (now >= entry.summary.expiresAtMillis) {
            entry.resolveTerminal(ApprovalResult.EXPIRED)
            pending.remove(requestId, entry)
            publishSnapshot()
            runCatching { notifier.cancelNotification(requestId) }
            return false
        }
        if (now >= entry.summary.deadlineMillis) {
            entry.resolveTerminal(ApprovalResult.TIMED_OUT)
            pending.remove(requestId, entry)
            publishSnapshot()
            runCatching { notifier.cancelNotification(requestId) }
            return false
        }

        val won = entry.resolveTerminal(outcome)
        if (won) {
            pending.remove(requestId, entry)
            publishSnapshot()
            runCatching { notifier.cancelNotification(requestId) }
        }
        return won
    }

    private fun postNotificationSafe(entry: PendingEntry) {
        val postResult = try {
            notifier.showApprovalNotification(entry.summary)
        } catch (e: Exception) {
            NotificationPostResult.Failed(e.message ?: e::class.simpleName ?: "Notification failed")
        }
        when (postResult) {
            NotificationPostResult.Posted -> {
                entry.notificationState = NotificationDeliveryState.POSTED
                entry.notificationNote = ""
            }
            NotificationPostResult.PermissionUnavailable -> {
                entry.notificationState = NotificationDeliveryState.PERMISSION_UNAVAILABLE
                entry.notificationNote = "Notification permission unavailable"
            }
            is NotificationPostResult.Failed -> {
                entry.notificationState = NotificationDeliveryState.FAILED
                entry.notificationNote = postResult.reason
            }
        }
    }

    private suspend fun readBaselineSafely(
        request: RequestEnvelope,
        remainingMillis: Long,
    ): BranchFileBaseline? {
        val reader = baselineReader ?: return null
        val (repo, path, branch) = when (val args = request.arguments) {
            is WriteFileArgs -> if (request.operation == ToolOperation.WRITE_FILE) Triple(args.repo, args.path, args.branch) else return null
            is DeleteFileArgs -> if (request.operation == ToolOperation.DELETE_FILE) Triple(args.repo, args.path, args.branch) else return null
            else -> return null
        }
        val lookupWindow = minOf(remainingMillis, BASELINE_LOOKUP_TIMEOUT_MILLIS)
        if (lookupWindow <= 0L) return BranchFileBaseline.Unavailable("Insufficient approval window")
        return try {
            withTimeoutOrNull(lookupWindow) {
                reader.readFile(repo, path, branch)
            } ?: BranchFileBaseline.Unavailable("Baseline lookup timed out")
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (e: Exception) {
            BranchFileBaseline.Unavailable(e.message ?: e::class.simpleName ?: "Lookup failed")
        }
    }

    private fun publishSnapshot() {
        _pendingApprovals.value = pending.values
            .filter { !it.isResolved() }
            .map { it.snapshot() }
            .sortedBy { it.summary.acceptedAtMillis }
    }

    private companion object {
        const val BASELINE_LOOKUP_TIMEOUT_MILLIS: Long = 5_000L
    }
}
