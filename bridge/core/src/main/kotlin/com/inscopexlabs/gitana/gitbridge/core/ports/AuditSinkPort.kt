package com.inscopexlabs.gitana.gitbridge.core.ports

import com.inscopexlabs.gitana.gitbridge.contracts.audit.AuditEvent

/**
 * Persistence port for metadata-only [AuditEvent] records (`RTB-07`, `F2`).
 *
 * Standard 2 – Stage 4: suspending operations so implementations offload I/O off the main thread
 *                       and propagate [kotlinx.coroutines.CancellationException].
 * Standard 2 – Stage 5: interface boundary decoupling core audit emission from Room/Android.
 */
interface AuditSinkPort {
    suspend fun record(event: AuditEvent)

    /** Throws if an event could not be stored now. The default assumes storage is available. */
    suspend fun probe() = Unit
}
