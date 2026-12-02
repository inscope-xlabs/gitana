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
 */
class ValidatingAuditSink(private val inner: AuditSinkPort) : AuditSinkPort {

    override fun record(event: AuditEvent) {
        val fields = AuditEventValidator.violations(event)
        if (fields.isNotEmpty()) throw AuditRejectedException(fields)
        inner.record(event)
    }

    override fun probe() = inner.probe()
}
