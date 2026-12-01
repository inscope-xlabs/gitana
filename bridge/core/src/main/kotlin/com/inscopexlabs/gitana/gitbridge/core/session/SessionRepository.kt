// bridge/core/src/main/kotlin/com/inscopexlabs/gitana/gitbridge/core/session/SessionRepository.kt
package com.inscopexlabs.gitana.gitbridge.core.session

/**
 * A stored session. Only the SHA-256 of its credential is kept.
 *
 * @property credentialHash null until a credential is issued.
 * @property mutationsUsed agent mutation requests accepted so far.
 */
class SessionRecord(
    val session: Session,
    credentialHash: ByteArray? = null,
    val credentialExpiresAtMillis: Long = 0,
    val mutationsUsed: Int = 0,
) {
    private val hash: ByteArray? = credentialHash?.copyOf()

    val credentialHash: ByteArray? get() = hash?.copyOf()

    fun with(
        session: Session = this.session,
        credentialHash: ByteArray? = hash,
        credentialExpiresAtMillis: Long = this.credentialExpiresAtMillis,
        mutationsUsed: Int = this.mutationsUsed,
    ) = SessionRecord(session, credentialHash, credentialExpiresAtMillis, mutationsUsed)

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
