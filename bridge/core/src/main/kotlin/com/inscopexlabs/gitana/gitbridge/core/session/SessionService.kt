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
import java.util.concurrent.CopyOnWriteArrayList

/** Result of an operator action on a session. */
sealed class SessionResult {

    /** A new, still locked session. [credential] is returned only here, for the operator. */
    data class Created(val session: Session, val credential: SessionCredential) : SessionResult()

    /**
     * @property cleanupIncomplete a session end could not tell every [SessionEndListener]. The
     *   session is unusable regardless; this says only that a draft, link or request may linger.
     */
    data class Updated(val session: Session, val cleanupIncomplete: Boolean = false) : SessionResult()

    data class Refused(val errorCode: ErrorCode, val reason: String, val retryable: Boolean = false) :
        SessionResult()

    /** The plan behind the session is not, or is no longer, approved and valid. */
    data class PlanNotUsable(val result: SessionPlanResult) : SessionResult()
}

/** Reason a pairing challenge was invalidated before successful confirmation. */
enum class PairingInvalidationReason {
    EXPIRED,
    MAX_ATTEMPTS_EXCEEDED,
}

/** Operator alert emitted when a pairing challenge is invalidated (E6). */
data class PairingAlert(
    val sessionId: String,
    val reason: PairingInvalidationReason,
    val atMillis: Long,
)

/** Whether a presented credential may act. Only [Active] permits anything. */
/** A session found by the credential it was issued with. */
internal data class IssuedLink(val session: Session, val expiresAtMillis: Long)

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
 * E6 (pairing): a six-digit challenge is generated at issue time via [SecureRandom], stored
 * only on the device with a bounded TTL and wrong-guess limit, and cleared on confirmation,
 * expiry, or invalidation. It is never returned on the agent plane or logged.
 *
 * S6 (end): [complete], [pause], [resume] and [revoke] are operator actions, and a session also
 * ends when its time passes. Each change takes effect at once: the state is written first, so
 * [resolve] and every later guard check refuse, and the credential hash is erased when the
 * session ends for good. Only then are [SessionEndListener]s told, so that drafts are dropped,
 * links revoked and undispatched requests cancelled. A request already dispatched is left to be
 * reconciled, never recalled. A listener that fails cannot reopen the session.
 *
 * [create], [openSession], [confirmPairing], [reissuePairingChallenge], [extend], [complete],
 * [pause], [resume] and [revoke] are operator actions on the device. No transport or agent route
 * may call them. Routes reach [resolve] through [SessionAccessGate].
 */
class SessionService(
    private val plans: SessionPlanService,
    private val intake: TaskIntake,
    private val sessions: SessionRepository,
    private val issuers: Map<PlanChannel, SessionCredentialIssuer>,
    private val clock: ClockPort,
    private val sessionIds: () -> String = { "ses_" + UUID.randomUUID().toString().replace("-", "") },
    private val challengeRandom: SecureRandom = SecureRandom(),
    private val challengeTtlMillis: Long = DEFAULT_PAIRING_CHALLENGE_TTL_MILLIS,
    private val maxPairingAttempts: Int = DEFAULT_MAX_PAIRING_ATTEMPTS,
    private val logger: (String) -> Unit = {},
) {

    private val endListeners = CopyOnWriteArrayList<SessionEndListener>()
    private val pairingAlertListeners = CopyOnWriteArrayList<(PairingAlert) -> Unit>()

    /** Registers [listener] to be told when a session stops accepting agent requests (S6). */
    fun addEndListener(listener: SessionEndListener) {
        endListeners.add(listener)
    }

    /** Registers [listener] to receive pairing challenge invalidation alerts (E6). */
    fun addPairingAlertListener(listener: (PairingAlert) -> Unit) {
        pairingAlertListeners.add(listener)
    }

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
        if (held.challengeInvalidated || held.pairingChallenge == null) {
            return@guarded refused(ErrorCode.CONFLICT, "No active pairing challenge.")
        }
        val approved = plans.approved(held.session.grant.taskId)
        if (approved !is SessionPlanResult.Approved ||
            approved.plan.digest != held.session.grant.planDigest
        ) {
            return@guarded SessionResult.PlanNotUsable(approved)
        }
        // The session may have expired or changed while the plan was being checked.
        var activated = false
        val updated = sessions.update(sessionId) {
            if (it.session.state == SessionState.AWAITING_PIN &&
                !isExpired(it.session) &&
                !isChallengeExpired(it) &&
                !it.challengeInvalidated
            ) {
                activated = true
                it.with(
                    session = it.session.copy(state = SessionState.ACTIVE),
                    pairingChallenge = null,
                    challengeAttemptsUsed = 0,
                    challengeInvalidated = false,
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
     * Confirms pairing after verifying [candidateChallenge] against the device's challenge.
     * Enforces challenge TTL and the per-challenge wrong-guess retry limit; wrong guesses never
     * extend the TTL and invalidate the challenge on the Nth failure (E6).
     */
    suspend fun confirmPairing(sessionId: String, candidateChallenge: String): SessionResult = guarded {
        val held = live(sessionId) ?: return@guarded unknown()
        if (held.session.state != SessionState.AWAITING_PIN) return@guarded notAllowed(held.session)
        if (held.challengeInvalidated || held.pairingChallenge == null) {
            return@guarded refused(ErrorCode.CONFLICT, "No active pairing challenge.")
        }
        val approved = plans.approved(held.session.grant.taskId)
        if (approved !is SessionPlanResult.Approved ||
            approved.plan.digest != held.session.grant.planDigest
        ) {
            return@guarded SessionResult.PlanNotUsable(approved)
        }

        var outcome: SessionResult? = null
        var invalidatedNow = false
        var expiredNow = false
        val now = clock.nowMillis()
        val updated = sessions.update(sessionId) {
            when {
                it.session.state != SessionState.AWAITING_PIN -> {
                    outcome = notAllowed(it.session)
                    it
                }
                isExpired(it.session) || isChallengeExpired(it) -> {
                    expiredNow = true
                    it.with(
                        session = it.session.copy(state = SessionState.EXPIRED),
                        credentialExpiresAtMillis = 0,
                        pairingChallenge = null,
                        challengeInvalidated = true,
                    )
                }
                it.challengeInvalidated || it.pairingChallenge == null -> {
                    outcome = refused(ErrorCode.CONFLICT, "No active pairing challenge.")
                    it
                }
                constantTimeEquals(it.pairingChallenge!!, candidateChallenge) -> {
                    val next = it.with(
                        session = it.session.copy(state = SessionState.ACTIVE),
                        pairingChallenge = null,
                        challengeAttemptsUsed = 0,
                        challengeInvalidated = false,
                    )
                    outcome = SessionResult.Updated(next.session)
                    next
                }
                else -> {
                    val attempts = it.challengeAttemptsUsed + 1
                    if (attempts >= maxPairingAttempts) {
                        invalidatedNow = true
                        outcome = refused(
                            ErrorCode.SESSION_SUSPENDED,
                            "Pairing challenge invalidated after too many invalid attempts.",
                        )
                        it.with(
                            session = it.session.copy(state = SessionState.SUSPENDED),
                            pairingChallenge = null,
                            challengeAttemptsUsed = attempts,
                            challengeInvalidated = true,
                        )
                    } else {
                        outcome = refused(ErrorCode.VALIDATION_FAILED, "Invalid pairing challenge.")
                        it.with(challengeAttemptsUsed = attempts)
                    }
                }
            }
        } ?: return@guarded unknown()

        if (expiredNow) {
            notifyEnded(updated.session)
            notifyPairingAlert(PairingAlert(sessionId, PairingInvalidationReason.EXPIRED, now))
            logger("pairing_challenge_expired session=$sessionId")
            return@guarded refused(ErrorCode.EXPIRED, "The pairing challenge has expired.")
        }
        if (invalidatedNow) {
            notifyEnded(updated.session)
            notifyPairingAlert(PairingAlert(sessionId, PairingInvalidationReason.MAX_ATTEMPTS_EXCEEDED, now))
            logger("pairing_challenge_invalidated session=$sessionId reason=max_attempts")
        } else if (outcome is SessionResult.Refused) {
            logger("pairing_challenge_rejected session=$sessionId reason=invalid_attempt")
        } else if (outcome is SessionResult.Updated) {
            logger("pairing_confirmed session=$sessionId")
        }
        outcome ?: notAllowed(updated.session)
    }

    /**
     * Issues a fresh pairing challenge with a reset attempt counter for a session in
     * [SessionState.AWAITING_PIN] or [SessionState.SUSPENDED] (recovery after challenge invalidation).
     */
    suspend fun reissuePairingChallenge(sessionId: String): SessionResult = guarded {
        val held = live(sessionId) ?: return@guarded unknown()
        if (held.session.state != SessionState.AWAITING_PIN && held.session.state != SessionState.SUSPENDED) {
            return@guarded notAllowed(held.session)
        }
        val approved = plans.approved(held.session.grant.taskId)
        if (approved !is SessionPlanResult.Approved ||
            approved.plan.digest != held.session.grant.planDigest
        ) {
            return@guarded SessionResult.PlanNotUsable(approved)
        }
        val challenge = newPairingChallenge()
        val now = clock.nowMillis()
        var reissued = false
        val updated = sessions.update(sessionId) {
            val s = it.session
            if ((s.state == SessionState.AWAITING_PIN || s.state == SessionState.SUSPENDED) && !isExpired(s)) {
                reissued = true
                it.with(
                    session = s.copy(state = SessionState.AWAITING_PIN),
                    pairingChallenge = challenge,
                    challengeIssuedAtMillis = now,
                    challengeExpiresAtMillis = minOf(now + challengeTtlMillis, s.expiresAtMillis),
                    challengeAttemptsUsed = 0,
                    challengeInvalidated = false,
                )
            } else {
                it
            }
        } ?: return@guarded unknown()
        if (reissued) {
            logger("pairing_challenge_reissued session=$sessionId")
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

    /** The operator marks the task done. From `ACTIVE` or `SUSPENDED`; the session ends for good. */
    suspend fun complete(sessionId: String): SessionResult =
        end(sessionId, SessionState.COMPLETED, setOf(SessionState.ACTIVE, SessionState.SUSPENDED))

    /** The operator cuts the session off. From any open state; the session ends for good. */
    suspend fun revoke(sessionId: String): SessionResult =
        end(
            sessionId,
            SessionState.REVOKED,
            setOf(
                SessionState.CREATED,
                SessionState.AWAITING_PIN,
                SessionState.ACTIVE,
                SessionState.SUSPENDED,
            ),
        )

    /**
     * Pauses an `ACTIVE` session. Requests are refused with `SESSION_SUSPENDED` at once, the
     * draft is dropped and undispatched requests are cancelled. The credential is kept, so
     * [resume] needs no new one.
     */
    suspend fun pause(sessionId: String): SessionResult = guarded {
        live(sessionId) ?: return@guarded unknown()
        var applied = false
        val updated = sessions.update(sessionId) {
            if (it.session.state == SessionState.ACTIVE && !isExpired(it.session)) {
                applied = true
                it.with(session = it.session.copy(state = SessionState.SUSPENDED))
            } else {
                it
            }
        } ?: return@guarded unknown()
        if (!applied) return@guarded notAllowed(live(sessionId)?.session ?: updated.session)
        finish(updated.session)
    }

    /**
     * Resumes a `SUSPENDED` session, if its plan is still the approved one. Scope and expiry do
     * not change, and what was dropped on pausing does not come back.
     */
    suspend fun resume(sessionId: String): SessionResult = guarded {
        val held = live(sessionId) ?: return@guarded unknown()
        if (held.session.state != SessionState.SUSPENDED) return@guarded notAllowed(held.session)
        val approved = plans.approved(held.session.grant.taskId)
        if (approved !is SessionPlanResult.Approved ||
            approved.plan.digest != held.session.grant.planDigest
        ) {
            return@guarded SessionResult.PlanNotUsable(approved)
        }
        var applied = false
        val updated = sessions.update(sessionId) {
            if (it.session.state == SessionState.SUSPENDED && !isExpired(it.session)) {
                applied = true
                it.with(session = it.session.copy(state = SessionState.ACTIVE))
            } else {
                it
            }
        } ?: return@guarded unknown()
        if (applied) {
            SessionResult.Updated(updated.session)
        } else {
            notAllowed(live(sessionId)?.session ?: updated.session)
        }
    }

    /**
     * Moves every open session whose time has passed to `EXPIRED` and tells the listeners.
     * Credentials already stop working at their expiry without this; it makes sure drafts and
     * requests do not linger until something next touches the session. Returns how many
     * sessions expired. The service in Phase F calls it on a timer.
     */
    fun expireDue(): Int {
        var expired = 0
        sessions.all().forEach { held ->
            if (!held.session.state.terminal &&
                live(held.session.id)?.session?.state == SessionState.EXPIRED
            ) {
                expired++
            }
        }
        return expired
    }

    /**
     * The session that is still open, with its state brought up to date, or null. At most one can
     * exist. Operator-side only: it lets the device find a live session again to pause or revoke
     * it. It returns no credential.
     */
    fun openSession(): Session? =
        sessions.all()
            .mapNotNull { live(it.session.id)?.session }
            .firstOrNull { !it.state.terminal }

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

    /** The session whose stored credential is [secret], with the time that credential lapses. */
    internal fun relayLink(secret: String): IssuedLink? {
        if (secret.isEmpty()) return null
        val presented = sha256(secret)
        val match = sessions.all().firstOrNull {
            it.session.grant.channel == PlanChannel.RELAY &&
                it.credentialHash?.let { hash -> MessageDigest.isEqual(hash, presented) } == true
        } ?: return null
        val record = live(match.session.id) ?: return null
        val lapsed = record.session.state.terminal || clock.nowMillis() >= record.credentialExpiresAtMillis
        return if (lapsed) null else IssuedLink(record.session, record.credentialExpiresAtMillis)
    }

    /** The record of a session as it stands now, in any state, for the navigation adapter. */
    internal fun snapshot(sessionId: String): SessionRecord? = live(sessionId)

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
                    challengeIssuedAtMillis = now,
                    challengeExpiresAtMillis = minOf(now + challengeTtlMillis, expires),
                    challengeAttemptsUsed = 0,
                    challengeInvalidated = false,
                )
            } ?: return refused(ErrorCode.INTERNAL, "The session could not be stored.", true)
            completed = true
            logger("session_created session=${stored.session.id} state=AWAITING_PIN")
            return SessionResult.Created(stored.session, issued)
        } finally {
            // A session without a delivered credential does not exist.
            if (!completed) sessions.remove(session.id)
        }
    }

    /** The record of [sessionId], moved to `EXPIRED` first if its time or challenge TTL has passed. */
    private fun live(sessionId: String): SessionRecord? {
        var expired = false
        var challengeExpired = false
        val record = sessions.update(sessionId) {
            val sessionExpired = !it.session.state.terminal && isExpired(it.session)
            val awaitingChallengeExpired = it.session.state == SessionState.AWAITING_PIN && isChallengeExpired(it)
            if (sessionExpired || awaitingChallengeExpired) {
                expired = true
                challengeExpired = awaitingChallengeExpired && !sessionExpired
                it.with(
                    session = it.session.copy(state = SessionState.EXPIRED),
                    credentialExpiresAtMillis = 0,
                    pairingChallenge = null,
                    challengeInvalidated = it.challengeInvalidated || awaitingChallengeExpired,
                )
            } else {
                it
            }
        }
        if (expired && record != null) {
            notifyEnded(record.session)
            if (challengeExpired) {
                notifyPairingAlert(
                    PairingAlert(sessionId, PairingInvalidationReason.EXPIRED, clock.nowMillis()),
                )
            }
        }
        return record
    }

    /** Ends the session for good: the credential is erased before anything else happens. */
    private suspend fun end(
        sessionId: String,
        to: SessionState,
        from: Set<SessionState>,
    ): SessionResult = guarded {
        live(sessionId) ?: return@guarded unknown()
        var applied = false
        val updated = sessions.update(sessionId) {
            if (it.session.state in from && !isExpired(it.session)) {
                applied = true
                it.with(
                    session = it.session.copy(state = to),
                    credentialHash = null,
                    credentialExpiresAtMillis = 0,
                    pairingChallenge = null,
                )
            } else {
                it
            }
        } ?: return@guarded unknown()
        if (!applied) return@guarded notAllowed(live(sessionId)?.session ?: updated.session)
        finish(updated.session)
    }

    private fun finish(session: Session): SessionResult =
        SessionResult.Updated(session, cleanupIncomplete = !notifyEnded(session))

    /** Tells every listener. One that fails does not stop the others. False if any failed. */
    private fun notifyEnded(session: Session): Boolean {
        var complete = true
        endListeners.forEach {
            try {
                it.sessionEnded(session)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                complete = false
            }
        }
        return complete
    }

    /** A clock earlier than the session's creation cannot be trusted, so it also expires. */
    private fun isExpired(session: Session): Boolean {
        val now = clock.nowMillis()
        return now >= session.expiresAtMillis || now < session.createdAtMillis
    }

    private fun isChallengeExpired(record: SessionRecord): Boolean {
        if (record.challengeExpiresAtMillis <= 0L) return false
        val now = clock.nowMillis()
        return now >= record.challengeExpiresAtMillis || now < record.session.createdAtMillis
    }

    private fun notifyPairingAlert(alert: PairingAlert) {
        pairingAlertListeners.forEach {
            try {
                it(alert)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Keep operator alert isolation consistent with SessionEndListener handling.
            }
        }
    }

    private fun constantTimeEquals(expected: String, candidate: String): Boolean =
        MessageDigest.isEqual(
            expected.toByteArray(Charsets.UTF_8),
            candidate.toByteArray(Charsets.UTF_8),
        )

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
     * the session is not awaiting pairing or the challenge is expired/invalidated.
     * The challenge is never placed on an agent-facing surface (E6).
     */
    fun pairingChallengeForOperator(sessionId: String): String? {
        val held = live(sessionId) ?: return null
        if (held.session.state != SessionState.AWAITING_PIN ||
            isExpired(held.session) ||
            isChallengeExpired(held) ||
            held.challengeInvalidated
        ) {
            return null
        }
        return held.pairingChallenge
    }

    /** Builds a navigation panel for [sessionId] after enforcing live session expiry. */
    fun buildNavigationPanel(
        sessionId: String,
        node: SurfaceNode? = null,
        lastOutcome: String? = null,
        draftSummary: String? = null,
        nextSeq: Int = 1,
        builder: NavigationPanelBuilder = NavigationPanelBuilder(clock = clock),
    ): PanelBuildResult {
        val held = live(sessionId) ?: return PanelBuildResult.Rejected(
            "Session not found.",
            PanelBuildRejection.INVALID_STATE,
        )
        return builder.build(
            session = held.session,
            node = node,
            lastOutcome = lastOutcome,
            draftSummary = draftSummary,
            nextSeq = nextSeq,
            pairingChallenge = held.pairingChallenge,
            nowMillis = clock.nowMillis(),
        )
    }

    /** Cryptographically random six-digit challenge (000000–999999). */
    private fun newPairingChallenge(): String {
        val n = challengeRandom.nextInt(1_000_000)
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

    companion object {
        /** `DV-RTB-SESSION-EXTENSION-S`. */
        const val MAX_EXTENSION_SECONDS = 7_200L

        /** `DV-RTB-SESSION-MAX-S`. */
        const val MAX_SESSION_SECONDS = 28_800L

        /** Default pairing challenge TTL: 5 minutes (bounded by session lifetime). */
        const val DEFAULT_PAIRING_CHALLENGE_TTL_MILLIS = 300_000L

        /** Default wrong-guess retry limit per challenge (E6 brute-force protection). */
        const val DEFAULT_MAX_PAIRING_ATTEMPTS = 5
    }
}