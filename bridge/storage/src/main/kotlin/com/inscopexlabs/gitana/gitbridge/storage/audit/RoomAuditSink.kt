package com.inscopexlabs.gitana.gitbridge.storage.audit

import com.inscopexlabs.gitana.gitbridge.contracts.audit.AuditEvent
import com.inscopexlabs.gitana.gitbridge.contracts.authz.TransportKind
import com.inscopexlabs.gitana.gitbridge.core.ports.AuditSinkPort
import com.inscopexlabs.gitana.gitbridge.core.ports.ClockPort

/**
 * Room-backed [AuditSinkPort] with configurable retention window and inspect/clear support.
 */
class RoomAuditSink(
    private val auditDao: AuditDao,
    private val clock: ClockPort,
    private val retentionWindowMillis: Long = DEFAULT_RETENTION_WINDOW_MILLIS,
) : AuditSinkPort {

    override fun record(event: AuditEvent) {
        auditDao.insert(
            AuditEntity(
                timestampMillis = event.timestampMillis,
                requestId = event.requestId,
                principalId = event.principalId,
                transport = event.transport.name,
                repo = event.repo,
                operation = event.operation,
                branch = event.branch,
                path = event.path,
                decision = event.decision,
                outcome = event.outcome,
                upstreamStatusCategory = event.upstreamStatusCategory,
                commitSha = event.commitSha,
                pullRequestNumber = event.pullRequestNumber,
            ),
        )
    }

    fun listRecent(limit: Int = DEFAULT_QUERY_LIMIT): List<AuditEvent> {
        require(limit > 0) { "limit must be positive" }
        return auditDao.listRecent(limit).map { entity ->
            AuditEvent(
                timestampMillis = entity.timestampMillis,
                requestId = entity.requestId,
                principalId = entity.principalId,
                transport = TransportKind.valueOf(entity.transport),
                repo = entity.repo,
                operation = entity.operation,
                branch = entity.branch,
                path = entity.path,
                decision = entity.decision,
                outcome = entity.outcome,
                upstreamStatusCategory = entity.upstreamStatusCategory,
                commitSha = entity.commitSha,
                pullRequestNumber = entity.pullRequestNumber,
            )
        }
    }

    fun pruneExpired(): Int {
        val cutoff = clock.nowMillis() - retentionWindowMillis
        return auditDao.pruneOlderThan(cutoff)
    }

    fun clearAll(): Int = auditDao.clearAll()

    companion object {
        const val DEFAULT_RETENTION_WINDOW_MILLIS: Long = 30L * 24L * 60L * 60L * 1000L
        const val DEFAULT_QUERY_LIMIT: Int = 200
    }
}
