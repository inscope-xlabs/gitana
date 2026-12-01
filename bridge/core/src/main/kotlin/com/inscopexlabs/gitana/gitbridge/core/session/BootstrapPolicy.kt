// bridge/core/src/main/kotlin/com/inscopexlabs/gitana/gitbridge/core/session/BootstrapPolicy.kt
package com.inscopexlabs.gitana.gitbridge.core.session

import com.inscopexlabs.gitana.gitbridge.contracts.envelope.RequestEnvelope
import com.inscopexlabs.gitana.gitbridge.contracts.error.ErrorCode
import com.inscopexlabs.gitana.gitbridge.core.policy.AllowListDecision
import com.inscopexlabs.gitana.gitbridge.core.policy.BranchDecision
import com.inscopexlabs.gitana.gitbridge.core.policy.BranchProtectionLevel
import com.inscopexlabs.gitana.gitbridge.core.policy.ConfirmationDecision
import com.inscopexlabs.gitana.gitbridge.core.policy.PolicyConfig
import com.inscopexlabs.gitana.gitbridge.core.policy.PolicyDecision
import com.inscopexlabs.gitana.gitbridge.core.policy.PolicyEngine
import com.inscopexlabs.gitana.gitbridge.core.policy.ProtectionDecision
import kotlinx.coroutines.CancellationException

/**
 * Standard 1 – Stage 1: allows one bootstrap write of an approved plan.
 * Standard 1 – Stage 2: built for a single [expected] request over the current policy.
 * Standard 1 – Stage 3: any other request, an unapproved repository, a blocked operation, a
 *                       protected task branch or a protected path is denied, as is a policy
 *                       that cannot be read.
 *
 * Plan approval satisfies the approval gate for the two bootstrap writes (plan task S3), so an
 * allowed request asks for no further approval. Agent requests never pass through this class.
 */
internal class BootstrapPolicy(
    private val expected: RequestEnvelope,
    private val taskBranch: String,
    private val policy: () -> PolicyConfig,
) : PolicyEngine {

    override suspend fun evaluate(request: RequestEnvelope, canonicalPath: String?): PolicyDecision =
        try {
            check(request, canonicalPath)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            deny("Policy evaluation failed", ErrorCode.INTERNAL)
        }

    private fun check(request: RequestEnvelope, canonicalPath: String?): PolicyDecision {
        if (request != expected) return deny("Not a bootstrap write of this plan")
        val config = policy()
        if (config.repositoryAllowList.evaluate(request.arguments.repo) !is AllowListDecision.Allowed) {
            return deny("The repository is not approved")
        }
        if (config.confirmationRules.evaluate(request.operation.wireName) is ConfirmationDecision.Blocked) {
            return deny("The operation is blocked")
        }
        val level = when (val decision = config.branchRules.evaluate(taskBranch)) {
            is BranchDecision.Matched -> decision.level
            is BranchDecision.Default -> decision.level
        }
        if (level != BranchProtectionLevel.ALLOWED) return deny("The task branch is protected")
        if (canonicalPath != null &&
            config.protectedPaths.evaluate(canonicalPath) is ProtectionDecision.Protected
        ) {
            return deny("The path is protected")
        }
        return PolicyDecision(allowed = true)
    }

    private fun deny(reason: String, code: ErrorCode = ErrorCode.POLICY_DENIED) =
        PolicyDecision(allowed = false, reason = reason, errorCode = code)
}
