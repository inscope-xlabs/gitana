// bridge/local/src/test/kotlin/com/inscopexlabs/gitana/gitbridge/local/FakeAgentAuthenticator.kt
package com.inscopexlabs.gitana.gitbridge.local

import com.inscopexlabs.gitana.gitbridge.contracts.envelope.RequestEnvelope
import com.inscopexlabs.gitana.gitbridge.contracts.error.ErrorCode
import com.inscopexlabs.gitana.gitbridge.contracts.tool.ToolResult
import com.inscopexlabs.gitana.gitbridge.core.application.GuardDecision
import com.inscopexlabs.gitana.gitbridge.core.application.RequestGuard
import com.inscopexlabs.gitana.gitbridge.core.session.AgentAccess
import com.inscopexlabs.gitana.gitbridge.core.session.AgentAuthenticator
import com.inscopexlabs.gitana.gitbridge.core.session.PlanChannel

/** Accepts one local token and gives it a guard that narrows nothing. */
internal class FakeAgentAuthenticator(private val validToken: String) : AgentAuthenticator {
    val guard: RequestGuard = object : RequestGuard {
        override val owner: String = "session-under-test"

        override fun check(request: RequestEnvelope, canonicalPath: String?): GuardDecision =
            GuardDecision.Permit()

        override fun admit(request: RequestEnvelope): GuardDecision = GuardDecision.Permit()

        override fun filter(result: ToolResult): ToolResult = result
    }

    override fun authenticate(secret: String, channel: PlanChannel): AgentAccess =
        if (channel == PlanChannel.LOCAL && secret == validToken) {
            AgentAccess.Granted(guard)
        } else {
            AgentAccess.Refused(ErrorCode.AUTH_FAILED)
        }
}
