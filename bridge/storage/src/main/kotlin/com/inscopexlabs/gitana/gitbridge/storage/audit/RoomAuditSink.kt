package com.inscopexlabs.gitana.gitbridge.storage.audit

import com.inscopexlabs.gitana.gitbridge.contracts.audit.AuditEvent
import com.inscopexlabs.gitana.gitbridge.contracts.authz.TransportKind
import com.inscopexlabs.gitana.gitbridge.core.ports.AuditSinkPort
import com.inscopexlabs.gitana.gitbridge.core.ports.ClockPort
import com.inscopexlabs.gitana.gitbridge.core.ports.atomicStorageStep
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/**
 * Room-backed [AuditSinkPort] with configurable retention window and inspect/clear support.
 *
 * Standard 1 - Stage 3 (failure modes): every field is checked against the bound declared in
 * `audit-event.v1.json` and `common.v1.json` before it is written, so file content, a token or
 * a request body cannot reach an audit row through a metadata field. A storage failure, an
 * unknown transport value or a closed database fails closed with [AuditStorageException] instead
 * of a raw SQLite error.
 *
 * Standard 1 - Stage 3 (retention and clear): [pruneExpired] drops rows older than
 * [retentionWindowMillis] and [clearAll] empties the history; the operator may clear the audit
 * history at any time (`RTB-56`). The default window is 30 days (owner default P8,
 * 1 December 2026).
 *
 * Standard 2 - Stage 4: all DAO operations suspend on [ioDispatcher], never blocking the caller's
 * or main thread, rethrow [CancellationException], and wrap writes in [atomicStorageStep].
 * Standard 2 - Stage 5: DAO, clock, retention window, and [ioDispatcher] are constructor-injected.
 *
 * Only metadata is stored: no file content, no credential, no request or response body
 * (`RTB-07`, `RTB-D26`).
 */
class RoomAuditSink(
    private val auditDao: AuditDao,
    private val clock: ClockPort,
    private val retentionWindowMillis: Long = DEFAULT_RETENTION_WINDOW_MILLIS,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : AuditSinkPort {

    /**
     * Writes one audit event on [ioDispatcher].
     *
     * @throws AuditStorageException if a field violates the contract bound or the row cannot be written.
     */
    override suspend fun record(event: AuditEvent) {
        val entity = event.toEntity()
        atomicStorageStep {
            withContext(ioDispatcher) {
                try {
                    auditDao.insert(entity)
                } catch (e: CancellationException) {
                    handleCancellation("Audit storage write failed", e)
                } catch (e: Exception) {
                    throw AuditStorageException(
                        "Audit storage write failed: ${e.message ?: e::class.simpleName}",
                        e,
                    )
                }
            }
        }
    }

    /**
     * Throws if the audit table cannot be reached now, so a caller can refuse work it could not audit.
     *
     * @throws AuditStorageException if the database is closed or unreadable.
     */
    override suspend fun probe() {
        withContext(ioDispatcher) {
            try {
                auditDao.probe()
                Unit
            } catch (e: CancellationException) {
                handleCancellation("Audit storage is unavailable", e)
            } catch (e: Exception) {
                throw AuditStorageException(
                    "Audit storage is unavailable: ${e.message ?: e::class.simpleName}",
                    e,
                )
            }
        }
    }

    /**
     * Returns the most recent audit events, newest first, capped at [limit].
     *
     * @throws AuditStorageException if the history cannot be read or a row is corrupt.
     */
    suspend fun listRecent(limit: Int = DEFAULT_QUERY_LIMIT): List<AuditEvent> {
        if (limit <= 0) {
            throw AuditStorageException("Audit listing limit must be positive, was $limit")
        }
        val rows = withContext(ioDispatcher) {
            try {
                auditDao.listRecent(limit)
            } catch (e: CancellationException) {
                handleCancellation("Audit storage read failed", e)
            } catch (e: Exception) {
                throw AuditStorageException(
                    "Audit storage read failed: ${e.message ?: e::class.simpleName}",
                    e,
                )
            }
        }
        return rows.map { row -> row.toAuditEvent() }
    }

    /**
     * Deletes audit events older than the retention window and returns the number removed.
     *
     * @throws AuditStorageException if the history cannot be pruned.
     */
    suspend fun pruneExpired(): Int {
        val cutoff = clock.nowMillis() - retentionWindowMillis
        return atomicStorageStep {
            withContext(ioDispatcher) {
                try {
                    auditDao.pruneOlderThan(cutoff)
                } catch (e: CancellationException) {
                    handleCancellation("Audit storage prune failed", e)
                } catch (e: Exception) {
                    throw AuditStorageException(
                        "Audit storage prune failed: ${e.message ?: e::class.simpleName}",
                        e,
                    )
                }
            }
        }
    }

    /**
     * Removes the whole audit history and returns the number of rows removed.
     *
     * @throws AuditStorageException if the history cannot be cleared.
     */
    suspend fun clearAll(): Int = atomicStorageStep {
        withContext(ioDispatcher) {
            try {
                auditDao.clearAll()
            } catch (e: CancellationException) {
                handleCancellation("Audit storage clear failed", e)
            } catch (e: Exception) {
                throw AuditStorageException(
                    "Audit storage clear failed: ${e.message ?: e::class.simpleName}",
                    e,
                )
            }
        }
    }

    private suspend fun handleCancellation(prefix: String, e: CancellationException): Nothing {
        currentCoroutineContext().ensureActive()
        // Room 2.8.5 cancels its internal coroutineScope when close() is called, raising
        // internal JobCancellationException while the caller's coroutine context is still active.
        if (e::class.java.name == "kotlinx.coroutines.JobCancellationException") {
            throw AuditStorageException("$prefix: ${e.message ?: "database closed"}", e)
        }
        throw e
    }

    private fun AuditEvent.toEntity(): AuditEntity {
        requirePresent("request_id", requestId)
        requirePresent("principal_id", principalId)
        requirePresent("decision", decision)
        requirePresent("outcome", outcome)
        requireWithin("request_id", requestId, MAX_REQUEST_ID_LENGTH)
        requireWithin("principal_id", principalId, MAX_PRINCIPAL_ID_LENGTH)
        requireWithin("decision", decision, MAX_DECISION_LENGTH)
        requireWithin("outcome", outcome, MAX_OUTCOME_LENGTH)
        requireWithin("operation", operation, MAX_OPERATION_LENGTH)
        requireWithin("upstream_status_category", upstreamStatusCategory, MAX_UPSTREAM_CATEGORY_LENGTH)
        requireWithin("branch", branch, MAX_BRANCH_LENGTH)
        requireWithin("path", path, MAX_PATH_LENGTH)
        requireNoControlCharacter("branch", branch)
        requireNoControlCharacter("path", path)
        requireRepositoryName(repo)
        requireCommitSha(commitSha)
        pullRequestNumber?.let { number ->
            if (number < 1) {
                throw AuditStorageException("Audit field 'pull_request_number' must be 1 or greater")
            }
        }
        return AuditEntity(
            timestampMillis = timestampMillis,
            requestId = requestId,
            principalId = principalId,
            transport = transport.name,
            repo = repo,
            operation = operation,
            branch = branch,
            path = path,
            decision = decision,
            outcome = outcome,
            upstreamStatusCategory = upstreamStatusCategory,
            commitSha = commitSha,
            pullRequestNumber = pullRequestNumber,
        )
    }

    private fun AuditEntity.toAuditEvent(): AuditEvent {
        val transportKind = TransportKind.entries.firstOrNull { it.name == transport }
            ?: throw AuditStorageException("Corrupt audit transport value '$transport'")
        return AuditEvent(
            timestampMillis = timestampMillis,
            requestId = requestId,
            principalId = principalId,
            transport = transportKind,
            repo = repo,
            operation = operation,
            branch = branch,
            path = path,
            decision = decision,
            outcome = outcome,
            upstreamStatusCategory = upstreamStatusCategory,
            commitSha = commitSha,
            pullRequestNumber = pullRequestNumber,
        )
    }

    private fun requirePresent(field: String, value: String) {
        if (value.isBlank()) {
            throw AuditStorageException("Audit field '$field' must not be blank")
        }
    }

    private fun requireWithin(field: String, value: String?, maxLength: Int) {
        if (value == null) return
        if (value.length > maxLength) {
            throw AuditStorageException(
                "Audit field '$field' exceeds the contract bound of $maxLength characters",
            )
        }
    }

    private fun requireNoControlCharacter(field: String, value: String?) {
        if (value == null) return
        if (value.any { it.code < 0x20 || it.code == 0x7F }) {
            throw AuditStorageException("Audit field '$field' contains a control character")
        }
    }

    private fun requireRepositoryName(repo: String?) {
        if (repo == null) return
        if (!REPOSITORY_NAME_PATTERN.matches(repo)) {
            throw AuditStorageException("Audit field 'repo' is not a canonical 'owner/name' value")
        }
    }

    private fun requireCommitSha(commitSha: String?) {
        if (commitSha == null) return
        if (!COMMIT_SHA_PATTERN.matches(commitSha)) {
            throw AuditStorageException(
                "Audit field 'commit_sha' is not a 40-character lowercase hex object id",
            )
        }
    }

    companion object {
        /**
         * Default audit retention window: 30 days (owner default P8, 1 December 2026).
         */
        const val DEFAULT_RETENTION_WINDOW_MILLIS: Long = 30L * 24L * 60L * 60L * 1000L
        const val DEFAULT_QUERY_LIMIT: Int = 200

        /** Bounds from `audit-event.v1.json` and `common.v1.json`. */
        const val MAX_REQUEST_ID_LENGTH: Int = 128
        const val MAX_PRINCIPAL_ID_LENGTH: Int = 128
        const val MAX_DECISION_LENGTH: Int = 64
        const val MAX_OUTCOME_LENGTH: Int = 64
        const val MAX_OPERATION_LENGTH: Int = 64
        const val MAX_UPSTREAM_CATEGORY_LENGTH: Int = 64
        const val MAX_BRANCH_LENGTH: Int = 255
        const val MAX_PATH_LENGTH: Int = 4096

        private val REPOSITORY_NAME_PATTERN: Regex =
            Regex("[A-Za-z0-9][A-Za-z0-9_.\\-]{0,38}/[A-Za-z0-9_.\\-]{1,100}")
        private val COMMIT_SHA_PATTERN: Regex = Regex("[0-9a-f]{40}")
    }
}
