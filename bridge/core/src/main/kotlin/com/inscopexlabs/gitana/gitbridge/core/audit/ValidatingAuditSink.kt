package com.inscopexlabs.gitana.gitbridge.core.audit

import com.inscopexlabs.gitana.gitbridge.contracts.audit.AuditEvent
import com.inscopexlabs.gitana.gitbridge.core.ports.AuditSinkPort

/** Raised when an event is refused before it is stored. [fields] names the fields, never values. */
class AuditRejectedException(val fields: List<String>) :
    RuntimeException("Audit event refused: ${fields.joinToString()}")

/**
 * Stores an event only if [AuditEventValidator] accepts it (plan task F2).
 *
 * Standard 1 – Stage 1: passes an acceptable event to [inner].
 * Standard 1 – Stage 2: [inner] is injected, so the Room sink and a test sink are both wrapped.
 * Standard 1 – Stage 3: a refused event never reaches [inner]; the exception carries field names
 *                       only, so a refusal cannot leak the value it refused (RTB-09, RTB-54).
 * Standard 2 – Stage 4: suspends directly in the caller's scope with no blocking or owned scope.
 * Standard 2 – Stage 5: wraps any [AuditSinkPort] for isolated unit tests.
 */
class ValidatingAuditSink(private val inner: AuditSinkPort) : AuditSinkPort {

    override suspend fun record(event: AuditEvent) {
        val fields = AuditEventValidator.violations(event)
        if (fields.isNotEmpty()) throw AuditRejectedException(fields)
        inner.record(event)
    }

    override suspend fun probe() = inner.probe()
}
