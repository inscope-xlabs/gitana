package com.inscopexlabs.gitana.gitbridge.storage.audit

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * Audit row mirroring `AuditEvent` (spec 11, `RTB-07`).
 *
 * Explicitly excludes file contents, credentials, tool inputs, and full response bodies.
 */
@Entity(
    tableName = "audit_events",
    indices = [
        Index(value = ["timestampMillis"]),
        Index(value = ["requestId"]),
    ],
)
data class AuditEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0L,
    val timestampMillis: Long,
    val requestId: String,
    val principalId: String,
    val transport: String,
    val repo: String?,
    val operation: String?,
    val branch: String?,
    val path: String?,
    val decision: String,
    val outcome: String,
    val upstreamStatusCategory: String?,
    val commitSha: String?,
    val pullRequestNumber: Int?,
)
