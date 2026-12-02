package com.inscopexlabs.gitana.gitbridge.storage.audit

/**
 * Raised when durable audit storage is unavailable, refuses a record, or reads a corrupt row.
 *
 * Audit failures fail closed: the caller learns that the event was not written instead of
 * silently losing the record (`RTB-56`, `RTB-T29`).
 */
class AuditStorageException(
    message: String,
    cause: Throwable? = null,
) : RuntimeException(message, cause)
