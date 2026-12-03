package com.inscopexlabs.gitana.gitbridge.storage.request

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * Room entity for bounded request lifecycle metadata (`RTB-07`, `RTB-D26`, spec 8.3).
 *
 * Explicitly excludes request bodies, tool arguments, file contents, response bodies,
 * credentials, and stored operation results.
 *
 * Standard 1 – Stage 1/2: metadata-only columns with `(state, updatedAtMillis)` index for
 * pruning and owner-scoped cancellation queries.
 * Standard 1 – Stage 3: no body/credential columns exist; schema minimization is asserted
 * by `RoomRequestStoreTest`.
 *
 * Standard 2 – Stage 4: an immutable value with no lifecycle, dispatcher or context reference.
 * Standard 2 – Stage 5: the column set and the round trip of every column are tested
 *                       (`RoomRequestStoreTest`, `RequestStoreContractB11Test`).
 */
@Entity(
    tableName = "request_records",
    indices = [
        Index(value = ["state", "updatedAtMillis"]),
    ],
)
data class RequestRecordEntity(
    @PrimaryKey
    val requestId: String,
    val fingerprint: String,
    val state: String,
    val operation: String?,
    val repo: String?,
    val targetPath: String?,
    val branch: String?,
    val owner: String?,
    val createdAtMillis: Long,
    val updatedAtMillis: Long,
    val completedAtMillis: Long?,
    val terminalErrorCode: String?,
    val terminalErrorCategory: String?,
    val terminalErrorHttpStatus: Int?,
    val terminalErrorRetryable: Boolean?,
    val terminalErrorExecutionState: String?,
    val terminalErrorMessage: String?,
)
