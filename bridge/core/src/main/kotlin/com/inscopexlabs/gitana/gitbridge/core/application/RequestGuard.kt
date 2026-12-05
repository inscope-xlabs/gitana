// bridge/core/src/main/kotlin/com/inscopexlabs/gitana/gitbridge/core/application/RequestGuard.kt
package com.inscopexlabs.gitana.gitbridge.core.application

import com.inscopexlabs.gitana.gitbridge.contracts.envelope.RequestEnvelope
import com.inscopexlabs.gitana.gitbridge.contracts.error.ErrorCode
import com.inscopexlabs.gitana.gitbridge.contracts.tool.ToolResult

/** Whether a [RequestGuard] lets a request continue. */
sealed class GuardDecision {

    /**
     * @property requiresApproval approval is needed whatever the policy says.
     * @property sessionExpiresAtMillis when the owner's session ends, which also ends an
     *           approval wait.
     */
    data class Permit(
        val requiresApproval: Boolean = false,
        val sessionExpiresAtMillis: Long? = null,
    ) : GuardDecision()

    data class Deny(val errorCode: ErrorCode, val reason: String) : GuardDecision()
}

/**
 * Standard 1 – Stage 1: narrows what one authenticated agent may do with a request.
 * Standard 1 – Stage 2: an interface, so [RequestPipeline] depends on no session type.
 * Standard 1 – Stage 3: every answer is a typed decision. A guard that throws stops the
 *                       request.
 *
 * Standard 2 – Stage 4: every function is synchronous and may be called from any thread, so an
 *                       implementation must be thread-safe and must not block.
 * Standard 2 – Stage 5: the pipeline and service are tested against fake guards.
 *
 * A guard only narrows: policy and approval still apply after it. [BridgeService] requires
 * one for every agent request.
 */
interface RequestGuard {

    /** Identifies who may read or cancel the request. */
    val owner: String

    /**
     * Judged before policy, again after approval, once more immediately before dispatch and, for
     * a read, again before its result is released.
     */
    fun check(request: RequestEnvelope, canonicalPath: String?): GuardDecision

    /** Claims the request's place in the owner's budget. Called once, when it is accepted. */
    fun admit(request: RequestEnvelope): GuardDecision

    /** Reduces [result] to what the owner may see. */
    fun filter(result: ToolResult): ToolResult
}
