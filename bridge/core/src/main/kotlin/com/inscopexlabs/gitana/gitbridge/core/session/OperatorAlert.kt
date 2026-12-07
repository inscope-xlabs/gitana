package com.inscopexlabs.gitana.gitbridge.core.session

/**
 * Operator security alert emitted when a consumed navigation capability is reused
 * improperly (`LINK_REUSE`, E8 / XGN-29 §6). Must never contain raw capability values
 * or cached reply bodies.
 */
data class CapabilityReuseAlert(
    val sessionId: String,
    val message: String,
    val atMillis: Long,
)

/** Destination for E8 operator-plane security alerts. */
fun interface OperatorAlertPort {
    fun notifyLinkReuse(alert: CapabilityReuseAlert)
}
