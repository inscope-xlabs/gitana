package com.inscopexlabs.gitana.gitbridge.core.audit

import com.inscopexlabs.gitana.gitbridge.contracts.audit.AuditEvent
import java.time.Instant

/**
 * The wire form of an [AuditEvent]: the property names of `audit-event.v1.json` (plan task F2).
 *
 * Absent optional fields are left out, as the schema has no null. A test compares these keys with
 * the schema's `properties`, so the Kotlin type and the schema cannot drift apart.
 *
 * Standard 2 – Stage 4: stateless pure mapping with zero shared mutable state.
 * Standard 2 – Stage 5: pure JVM utility verified directly against JSON schema (`AuditEventValidatorF2Test`).
 */
object AuditEventWire {

    fun toMap(event: AuditEvent): Map<String, Any> = buildMap {
        put("timestamp", Instant.ofEpochMilli(event.timestampMillis).toString())
        put("request_id", event.requestId)
        put("principal_id", event.principalId)
        put("transport", event.transport.name.lowercase())
        event.repo?.let { put("repo", it) }
        event.operation?.let { put("operation", it) }
        event.branch?.let { put("branch", it) }
        event.path?.let { put("path", it) }
        put("decision", event.decision)
        put("outcome", event.outcome)
        event.upstreamStatusCategory?.let { put("upstream_status_category", it) }
        event.commitSha?.let { put("commit_sha", it) }
        event.pullRequestNumber?.let { put("pull_request_number", it) }
    }
}
