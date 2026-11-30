package com.inscopexlabs.gitana.gitbridge.storage.request

/**
 * Port for storing and retrieving request metadata records.
 *
 * Implementations **must never** persist request bodies or file content
 * (RTB-07). Only metadata describing the request is stored; that
 * constraint is enforced at the type level by [RequestMetadata].
 */
interface RequestStorePort {

    /** Persist the given [metadata]. Overwrites any existing record for the same id. */
    fun save(metadata: RequestMetadata)

    /** Return the record for [requestId], or `null` if none exists. */
    fun get(requestId: String): RequestMetadata?

    /** Remove the record for [requestId]. Returns `true` if a record was removed. */
    fun delete(requestId: String): Boolean
}

/**
 * Metadata describing a bridge request.
 *
 * Intentionally contains **no** request body or file content fields —
 * this makes RTB-07 violations impossible at compile time.
 */
data class RequestMetadata(
    val requestId: String,
    val operation: String,
    val targetPath: String,
    val createdAtMillis: Long,
    val status: RequestStatus = RequestStatus.PENDING
)

/** Lifecycle states for a persisted request record. */
enum class RequestStatus {
    PENDING,
    SUCCEEDED,
    FAILED,
    MANUAL_REVIEW
}
