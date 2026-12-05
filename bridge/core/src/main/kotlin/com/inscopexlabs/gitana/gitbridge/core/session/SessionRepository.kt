// bridge/core/src/main/kotlin/com/inscopexlabs/gitana/gitbridge/core/session/SessionRepository.kt
package com.inscopexlabs.gitana.gitbridge.core.session

/**
 * A stored session. Only the SHA-256 of its credential is kept. The pairing
 * challenge is held only on the device and is never placed on an agent-facing
 * surface (E6, XGN-05, Navigation Transport §7).
 *
 * @property credentialHash null until a credential is issued.
 * @property mutationsUsed agent mutation requests accepted so far.
 * @property pairingChallenge six-digit challenge shown only on the device while
 *   the session is [SessionState.AWAITING_PIN]; null after pairing or when none
 *   was issued.
 * @property challengeIssuedAtMillis timestamp when the current pairing challenge was issued.
 * @property challengeExpiresAtMillis timestamp after which the current pairing challenge expires (0 if unset).
 * @property challengeAttemptsUsed wrong-guess attempts recorded against the current pairing challenge.
 * @property challengeInvalidated true after the pairing challenge was invalidated due to retry limit or expiry.
 */
class SessionRecord(
    val session: Session,
    credentialHash: ByteArray? = null,
    val credentialExpiresAtMillis: Long = 0,
    val mutationsUsed: Int = 0,
    pairingChallenge: String? = null,
    val challengeIssuedAtMillis: Long = 0,
    val challengeExpiresAtMillis: Long = 0,
    val challengeAttemptsUsed: Int = 0,
    val challengeInvalidated: Boolean = false,
) {
    private val hash: ByteArray? = credentialHash?.copyOf()
    private val challenge: String? = pairingChallenge

    val credentialHash: ByteArray? get() = hash?.copyOf()

    /** Six-digit challenge for the operator UI only. Never sent to the agent. */
    val pairingChallenge: String? get() = challenge

    fun with(
        session: Session = this.session,
        credentialHash: ByteArray? = hash,
        credentialExpiresAtMillis: Long = this.credentialExpiresAtMillis,
        mutationsUsed: Int = this.mutationsUsed,
        pairingChallenge: String? = challenge,
        challengeIssuedAtMillis: Long = this.challengeIssuedAtMillis,
        challengeExpiresAtMillis: Long = this.challengeExpiresAtMillis,
        challengeAttemptsUsed: Int = this.challengeAttemptsUsed,
        challengeInvalidated: Boolean = this.challengeInvalidated,
    ) = SessionRecord(
        session = session,
        credentialHash = credentialHash,
        credentialExpiresAtMillis = credentialExpiresAtMillis,
        mutationsUsed = mutationsUsed,
        pairingChallenge = pairingChallenge,
        challengeIssuedAtMillis = challengeIssuedAtMillis,
        challengeExpiresAtMillis = challengeExpiresAtMillis,
        challengeAttemptsUsed = challengeAttemptsUsed,
        challengeInvalidated = challengeInvalidated,
    )

    override fun toString(): String = "SessionRecord(id=${session.id}, state=${session.state})"
}

/**
 * Standard 1 – Stage 2: holds sessions. Rules live in [SessionService]. Each function is
 * atomic. Implementations may throw if the store fails.
 */
interface SessionRepository {

    /** Adds [record] only if no held session is in a non-terminal state. */
    fun addIfNoneOpen(record: SessionRecord): Boolean

    fun find(sessionId: String): SessionRecord?

    fun all(): List<SessionRecord>

    /** Replaces a record with [change] of it. Returns the new record, or null if unknown. */
    fun update(sessionId: String, change: (SessionRecord) -> SessionRecord): SessionRecord?

    fun remove(sessionId: String)
}

/** Process-local [SessionRepository] (RTB-07, `RTB-D20`). A restart ends every session. */
class InMemorySessionRepository : SessionRepository {

    private val records = LinkedHashMap<String, SessionRecord>()

    @Synchronized
    override fun addIfNoneOpen(record: SessionRecord): Boolean {
        if (record.session.id in records || records.values.any { !it.session.state.terminal }) {
            return false
        }
        records[record.session.id] = record
        return true
    }

    @Synchronized
    override fun find(sessionId: String): SessionRecord? = records[sessionId]

    @Synchronized
    override fun all(): List<SessionRecord> = records.values.toList()

    @Synchronized
    override fun update(sessionId: String, change: (SessionRecord) -> SessionRecord): SessionRecord? {
        val held = records[sessionId] ?: return null
        return change(held).also { records[sessionId] = it }
    }

    @Synchronized
    override fun remove(sessionId: String) {
        records.remove(sessionId)
    }
}
