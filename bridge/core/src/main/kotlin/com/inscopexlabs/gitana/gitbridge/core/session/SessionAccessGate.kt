// bridge/core/src/main/kotlin/com/inscopexlabs/gitana/gitbridge/core/session/SessionAccessGate.kt
package com.inscopexlabs.gitana.gitbridge.core.session

import com.inscopexlabs.gitana.gitbridge.contracts.envelope.RequestEnvelope
import com.inscopexlabs.gitana.gitbridge.contracts.error.ErrorCode
import com.inscopexlabs.gitana.gitbridge.contracts.tool.ToolResult
import com.inscopexlabs.gitana.gitbridge.core.application.GuardDecision
import com.inscopexlabs.gitana.gitbridge.core.application.RequestGuard
import com.inscopexlabs.gitana.gitbridge.core.policy.PolicyConfig
import kotlinx.coroutines.CancellationException

/** Result of presenting a credential on a transport. Only [Granted] permits anything. */
sealed class AgentAccess {
    data class Granted(val guard: RequestGuard) : AgentAccess()
    data class Refused(val errorCode: ErrorCode) : AgentAccess()
}

/** Turns a transport credential into the guard its requests must pass. */
fun interface AgentAuthenticator {
    fun authenticate(secret: String, channel: PlanChannel): AgentAccess
}

/**
 * Standard 1 – Stage 1: a credential of an active session yields that session's guard
 *                       (plan task S5). Every transport uses this one gate.
 * Standard 1 – Stage 2: sessions, policy and time are injected, and outcomes are sealed types.
 * Standard 1 – Stage 3: unknown, locked, expired and wrong-path credentials are refused, and
 *                       any failure refuses the request.
 * Standard 2 – Stage 4: the gate and its guards start no coroutine and keep no session state of
 *                       their own. Each call reads the session again, so a decision never
 *                       outlives a revocation, pause or expiry, and the mutation budget is
 *                       claimed in one atomic repository update.
 * Standard 2 – Stage 5: collaborators come through the constructor. SessionGrantRulesS5Test
 *                       and SessionAccessLifecycleS5Test run the real gate on both channels.
 */
class SessionAccessGate(
    private val sessions: SessionService,
    private val policy: () -> PolicyConfig,
) : AgentAuthenticator {

    override fun authenticate(secret: String, channel: PlanChannel): AgentAccess =
        when (val access = sessions.resolve(secret, channel)) {
            is SessionAccess.Active ->
                AgentAccess.Granted(SessionGuard(access.session.id, sessions, policy))
            is SessionAccess.Refused -> AgentAccess.Refused(access.errorCode)
        }

    /**
     * The guard for a relay session that the navigation adapter has identified by one of its
     * rolling links. The adapter validates the link against the phone's capability registry first;
     * the guard still checks the session's state, grant and budget on every use.
     */
    internal fun navigationGuard(sessionId: String): RequestGuard? =
        if (sessions.snapshot(sessionId)?.session?.grant?.channel == PlanChannel.RELAY) {
            SessionGuard(sessionId, sessions, policy)
        } else {
            null
        }
}

/**
 * The guard of one session. It reads the session on every call, so a session that has expired
 * or changed state since the request arrived refuses it.
 */
private class SessionGuard(
    private val sessionId: String,
    private val sessions: SessionService,
    private val policy: () -> PolicyConfig,
) : RequestGuard {

    override val owner: String = sessionId

    override fun check(request: RequestEnvelope, canonicalPath: String?): GuardDecision =
        try {
            when (val access = sessions.access(sessionId)) {
                is SessionAccess.Refused ->
                    GuardDecision.Deny(access.errorCode, "The session cannot accept requests.")
                is SessionAccess.Active -> judge(access.session, request, canonicalPath)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            GuardDecision.Deny(ErrorCode.INTERNAL, "The access check failed.")
        }

    override fun admit(request: RequestEnvelope): GuardDecision =
        try {
            if (!request.operation.mutating || sessions.claimMutation(sessionId)) {
                GuardDecision.Permit()
            } else {
                GuardDecision.Deny(
                    ErrorCode.POLICY_DENIED,
                    "The session cannot accept another change; its limit may be used up.",
                )
            }
        } catch (e: Exception) {
            GuardDecision.Deny(ErrorCode.INTERNAL, "The access check failed.")
        }

    /**
     * Only the task branch is listed. `hasMore` is kept, because the branch may be on a later
     * page.
     */
    override fun filter(result: ToolResult): ToolResult {
        if (result !is ToolResult.BranchList) return result
        val taskBranch = (sessions.access(sessionId) as? SessionAccess.Active)?.session?.grant?.taskBranch
        return result.copy(branches = result.branches.filter { it == taskBranch })
    }

    private fun judge(session: Session, request: RequestEnvelope, canonicalPath: String?): GuardDecision {
        val violation = GrantRules.violation(
            session.grant,
            request,
            canonicalPath,
            policy().protectedPaths,
        )
        if (violation != null) return GuardDecision.Deny(ErrorCode.SCOPE_VIOLATION, violation)
        // Every agent mutation needs approval; the wait ends with the session (`RTB-D21`).
        val mutating = request.operation.mutating
        return GuardDecision.Permit(
            requiresApproval = mutating,
            sessionExpiresAtMillis = if (mutating) session.expiresAtMillis else null,
        )
    }
}
