// bridge/core/src/main/kotlin/com/inscopexlabs/gitana/gitbridge/core/session/SessionService.kt
package com.inscopexlabs.gitana.gitbridge.core.session

import com.inscopexlabs.gitana.gitbridge.contracts.error.ErrorCode
import com.inscopexlabs.gitana.gitbridge.core.ports.ClockPort
import com.inscopexlabs.gitana.gitbridge.core.ports.CredentialIssue
import com.inscopexlabs.gitana.gitbridge.core.ports.SessionCredential
import com.inscopexlabs.gitana.gitbridge.core.ports.SessionCredentialIssuer
import kotlinx.coroutines.CancellationException
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Collections
import java.util.UUID
import java.util.WeakHashMap

/** Result of an operator action on a session. */
sealed class SessionResult {

    /** A new, still locked session. [credential] is returned only here, for the operator. */
    data class Created(val session: Session, val credential: SessionCredential) : SessionResult()

    data class Updated(val session: Session) : SessionResult()

    data class Refused(val errorCode: ErrorCode, val reason: String, val retryable: Boolean = false) :
        SessionResult()

    /** The plan behind the session is not, or is no longer, approved and valid. */
    data class PlanNotUsable(val result: SessionPlanResult) : SessionResult()
}

/** Whether a presented credential may act. Only [Active] permits anything. */
sealed class SessionAccess {
    data class Active(val session: Session) : SessionAccess()
    data class Refused(val errorCode: ErrorCode) : SessionAccess()
}

/**
 * Creates sessions from bootstrapped plans, issues their credential, confirms pairing and
 * resolves a credential to its session (plan task S4).
 *
 * Standard 1 – Stage 1: a [BootstrapReceipt] becomes a locked session; pairing confirmation
 *                       makes it active.
 * Standard 1 – Stage 2: plans, tasks, storage, credential issuers and time are injected, and
 *                       outcomes are sealed types.
 * Standard 1 – Stage 3: reused receipts, stale plans, a second open session, issuer and store
 *                       failures, expiry and unknown credentials all fail closed.
 *                       Cancellation propagates.
 *
 * E6 (pairing): a six-digit challenge is generated at issue time, stored only on the device,
 * and cleared on confirmation. It is never returned on the agent plane.
 *
 * [create], [confirmPairing] and [extend] are operator actions on the device. No transport or
 * agent route may call them. Routes reach [resolve] through [SessionAccessGate]. Ending a
 * session is S6.
 */
class SessionService(
    private val plans: SessionPlanService,
    private val intake: TaskIntake,
    private val sessions: SessionRepository,
    private val issuers: Map<PlanChannel, SessionCredentialIssuer>,
    private val clock: ClockPort,
    private val sessionIds: () -> String = { "ses_" + UUID.randomUUID().toString().replace("-", "") },
) {

    /** Receipts that already produced a session. */
    private val usedReceipts: MutableSet<BootstrapReceipt> =
        Collections.newSetFromMap(WeakHashMap<BootstrapReceipt, Boolean>())

    /** Creates the session for a completed bootstrap and issues its credential. */
    suspend fun create(receipt: BootstrapReceipt): SessionResult = guarded {
        val plan = receipt.plan
        stale(plan)?.let { return@guarded it }
        val issuer = issuers[plan.channel] ?: return@guarded refused(
            ErrorCode.NOT_IMPLEMENTED,
            "No credential can be issued for the ${plan.channel.wireName} path.",
        )
        val task = intake.current(plan.taskId)
        if (task !is TaskIntakeResult.Accepted || task.task.revision != plan.taskRevision) {
            return@guarded SessionResult.PlanNotUsable(SessionPlanResult.Changed(plan.taskId))
        }
        // Nothing below suspends, so a cancelled call cannot leave a half-made session.
        synchronized(usedReceipts) {
            if (receipt in usedReceipts) {
                return@synchronized refused(ErrorCode.CONFLICT, "This bootstrap already produced a session.")
            }
            open(receipt, task.task, issuer).also {
                if (it is SessionResult.Created) usedReceipts.add(receipt)
            }
        }
    }

    /** Confirms pairing on the device, unlocking the session. */
    suspend fun confirmPairing(sessionId: String): SessionResult = guarded {
        val held = live(sessionId) ?: return@guarded unknown()
        if (held.session.state != SessionState.AWAITING_PIN) return@guarded notAllowed(held.session)
        val approved = plans.approved(held.session.grant.taskId)
        if (approved !is SessionPlanResult.Approved ||
            approved.plan.digest != held.session.grant.planDigest
        ) {
            return@guarded SessionResult.PlanNotUsable(approved)
        }
        // The session may have expired or changed while the plan was being checked.
        var activated = false
        val updated = sessions.update(sessionId) {
            if (it.session.state == SessionState.AWAITING_PIN && !isExpired(it.session)) {
                activated = true
                it.with(
                    session = it.session.copy(state = SessionState.ACTIVE),
                    pairingChallenge = null,
                )
            } else {
                it
            }
        } ?: return@guarded unknown()
        if (activated) {
            SessionResult.Updated(updated.session)
        } else {
            notAllowed(live(sessionId)?.session ?: updated.session)
        }
    }

    /**
     * Extends an open session by [seconds], at most 2 hours at a time and never past
     * [Session.latestExpiryMillis]. Scope does not change.
     */
    suspend fun extend(sessionId: String, seconds: Long): SessionResult = guarded {
        if (seconds < 1 || seconds > MAX_EXTENSION_SECONDS) {
            return@guarded refused(
                ErrorCode.VALIDATION_FAILED,
                "An extension is from 1 to $MAX_EXTENSION_SECONDS seconds.",
            )
        }
        val held = live(sessionId) ?: return@guarded unknown()
        var extended = false
        val updated = sessions.update(sessionId) {
            val session = it.session
            val expiry = minOf(session.expiresAtMillis + seconds * 1_000, session.latestExpiryMillis)
            if (!session.state.terminal && !isExpired(session) && expiry > session.expiresAtMillis) {
                extended = true
                // A local bearer lasts as long as its session; a relay link keeps its own expiry.
                val credentialExpiry = if (session.grant.channel == PlanChannel.LOCAL) {
                    expiry
                } else {
                    it.credentialExpiresAtMillis
                }
                it.with(
                    session = session.copy(expiresAtMillis = expiry),
                    credentialExpiresAtMillis = credentialExpiry,
                )
            } else {
                it
            }
        } ?: return@guarded unknown()
        if (extended) {
            SessionResult.Updated(updated.session)
        } else {
            refused(
                if (held.session.state.terminal) ErrorCode.CONFLICT else ErrorCode.EXPIRED,
                "The session cannot be extended further.",
            )
        }
    }

    /** The session with [sessionId], with its state brought up to date. */
    suspend fun current(sessionId: String): SessionResult = guarded {
        live(sessionId)?.let { SessionResult.Updated(it.session) } ?: unknown()
    }

    /**
     * Resolves a credential presented on [channel]. A credential works only on the path it was
     * issued for, and only while its session is [SessionState.ACTIVE] and unexpired.
     */
    fun resolve(secret: String, channel: PlanChannel): SessionAccess =
        try {
            access(secret, channel)
        } catch (e: Exception) {
            SessionAccess.Refused(ErrorCode.INTERNAL)
        }

    private fun access(secret: String, channel: PlanChannel): SessionAccess {
        if (secret.isEmpty()) return SessionAccess.Refused(ErrorCode.AUTH_FAILED)
        val presented = sha256(secret)
        val match = sessions.all().firstOrNull {
            it.session.grant.channel == channel &&
                it.credentialHash?.let { hash -> MessageDigest.isEqual(hash, presented) } == true
        } ?: return SessionAccess.Refused(ErrorCode.AUTH_FAILED)
        val record = live(match.session.id) ?: return SessionAccess.Refused(ErrorCode.AUTH_FAILED)
        val access = accessOf(record.session)
        val linkLapsed = !record.session.state.terminal &&
            clock.nowMillis() >= record.credentialExpiresAtMillis
        return if (linkLapsed) SessionAccess.Refused(ErrorCode.LINK_EXPIRED) else access
    }

    /**
     * Whether the session with [sessionId] may act now. Used to check an accepted request again;
     * it does not look at the credential, so callers must first have used [resolve].
     */
    internal fun access(sessionId: String): SessionAccess =
        try {
            live(sessionId)?.let { accessOf(it.session) }
                ?: SessionAccess.Refused(ErrorCode.AUTH_FAILED)
        } catch (e: Exception) {
            SessionAccess.Refused(ErrorCode.INTERNAL)
        }

    /**
     * Counts one agent mutation request against an active session. False when the session cannot
     * act or its limit is used up.
     */
    internal fun claimMutation(sessionId: String): Boolean {
        var claimed = false
        sessions.update(sessionId) {
            val session = it.session
            if (session.state == SessionState.ACTIVE && !isExpired(session) &&
                it.mutationsUsed < session.grant.limits.maxMutations
            ) {
                claimed = true
                it.with(mutationsUsed = it.mutationsUsed + 1)
            } else {
                it
            }
        }
        return claimed
    }

    private fun accessOf(session: Session): SessionAccess = when (session.state) {
        SessionState.ACTIVE -> SessionAccess.Active(session)
        SessionState.EXPIRED -> SessionAccess.Refused(ErrorCode.EXPIRED)
        SessionState.COMPLETED, SessionState.REVOKED -> SessionAccess.Refused(ErrorCode.AUTH_FAILED)
        SessionState.SUSPENDED -> SessionAccess.Refused(ErrorCode.SESSION_SUSPENDED)
        SessionState.CREATED, SessionState.AWAITING_PIN ->
            SessionAccess.Refused(ErrorCode.SESSION_LOCKED)
    }

    private fun open(
        receipt: BootstrapReceipt,
        task: ValidatedTask,
        issuer: SessionCredentialIssuer,
    ): SessionResult {
        // An expired session must not block a new one.
        sessions.all().forEach { live(it.session.id) }

        val now = clock.nowMillis()
        val core = task.contract.core
        val latest = listOfNotNull(
            now + MAX_SESSION_SECONDS * 1_000,
            core.authority.expiresAtMillis,
            core.constraints.deadlineMillis,
        ).min()
        val expires = minOf(now + receipt.plan.lifetimeSeconds * 1_000, latest)
        if (expires <= now) return refused(ErrorCode.EXPIRED, "The task has expired.")

        val session = Session(
            id = sessionIds(),
            grant = SessionGrant(receipt),
            state = SessionState.CREATED,
            createdAtMillis = now,
            expiresAtMillis = expires,
            latestExpiryMillis = latest,
        )
        if (!sessions.addIfNoneOpen(SessionRecord(session))) {
            return refused(ErrorCode.CONFLICT, "Another session is open. Only one may exist at a time.")
        }
        var completed = false
        try {
            val issued = when (val issue = issuer.issue(expires)) {
                is CredentialIssue.Issued -> issue.credential
                is CredentialIssue.Failed ->
                    return refused(ErrorCode.UPSTREAM_UNAVAILABLE, issue.reason, issue.retryable)
            }
            val credentialExpiry = minOf(issued.expiresAtMillis, expires)
            if (issued.secret.isEmpty() || credentialExpiry <= now) {
                return refused(ErrorCode.INTERNAL, "The issued credential is not usable.")
            }
            val challenge = newPairingChallenge()
            val stored = sessions.update(session.id) {
                it.with(
                    session = it.session.copy(state = SessionState.AWAITING_PIN),
                    credentialHash = sha256(issued.secret),
                    credentialExpiresAtMillis = credentialExpiry,
                    pairingChallenge = challenge,
                )
            } ?: return refused(ErrorCode.INTERNAL, "The session could not be stored.", true)
            completed = true
            return SessionResult.Created(stored.session, issued)
        } finally {
            // A session without a delivered credential does not exist.
            if (!completed) sessions.remove(session.id)
        }
    }

    /** The record of [sessionId], moved to `EXPIRED` first if its time has passed. */
    private fun live(sessionId: String): SessionRecord? =
        sessions.update(sessionId) {
            if (!it.session.state.terminal && isExpired(it.session)) {
                it.with(
                    session = it.session.copy(state = SessionState.EXPIRED),
                    credentialExpiresAtMillis = 0,
                )
            } else {
                it
            }
        }

    /** A clock earlier than the session's creation cannot be trusted, so it also expires. */
    private fun isExpired(session: Session): Boolean {
        val now = clock.nowMillis()
        return now >= session.expiresAtMillis || now < session.createdAtMillis
    }

    private suspend fun stale(plan: SessionPlan): SessionResult? {
        val approved = plans.approved(plan.taskId)
        return if (approved is SessionPlanResult.Approved && approved.plan == plan) {
            null
        } else {
            SessionResult.PlanNotUsable(approved)
        }
    }

    private fun refused(code: ErrorCode, reason: String, retryable: Boolean = false) =
        SessionResult.Refused(code, reason, retryable)

    private fun unknown() = refused(ErrorCode.NOT_FOUND, "No such session.")

    private fun notAllowed(session: Session) = refused(
        if (session.state == SessionState.EXPIRED) ErrorCode.EXPIRED else ErrorCode.CONFLICT,
        "Not possible while the session is ${session.state}.",
    )

    private fun sha256(value: String): ByteArray =
        MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8))

    /**
     * Returns the six-digit pairing challenge for the operator UI, or null when
     * the session is not awaiting pairing. The challenge is never placed on an
     * agent-facing surface (E6).
     */
    fun pairingChallengeForOperator(sessionId: String): String? {
        val held = live(sessionId) ?: return null
        if (held.session.state != SessionState.AWAITING_PIN || isExpired(held.session)) return null
        return held.pairingChallenge
    }

    /** Cryptographically random six-digit challenge (000000–999999). */
    private fun newPairingChallenge(): String {
        val n = SecureRandom().nextInt(1_000_000)
        return n.toString().padStart(6, '0')
    }

    private suspend fun guarded(block: suspend () -> SessionResult): SessionResult =
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            refused(ErrorCode.INTERNAL, "The session action failed: ${e.javaClass.simpleName}.", true)
        }

    private companion object {
        /** `DV-RTB-SESSION-EXTENSION-S`. */
        const val MAX_EXTENSION_SECONDS = 7_200L

        /** `DV-RTB-SESSION-MAX-S`. */
        const val MAX_SESSION_SECONDS = 28_800L
    }
}