package com.inscopexlabs.gitana.gitbridge.core.ports

import com.inscopexlabs.gitana.gitbridge.contracts.audit.AuditEvent

interface AuditSinkPort {
    fun record(event: AuditEvent)

    /** Throws if an event could not be stored now. The default assumes storage is available. */
    fun probe() = Unit
}
