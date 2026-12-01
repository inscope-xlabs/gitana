// bridge/core/src/test/kotlin/com/inscopexlabs/gitana/gitbridge/core/application/OpenGuard.kt
package com.inscopexlabs.gitana.gitbridge.core.application

import com.inscopexlabs.gitana.gitbridge.contracts.envelope.RequestEnvelope
import com.inscopexlabs.gitana.gitbridge.contracts.envelope.ResponseEnvelope
import com.inscopexlabs.gitana.gitbridge.contracts.tool.ToolResult

/** A guard that narrows nothing, for tests of the pipeline and service themselves. */
object OpenGuard : RequestGuard {
    override val owner: String = "test"

    override fun check(request: RequestEnvelope, canonicalPath: String?): GuardDecision =
        GuardDecision.Permit()

    override fun admit(request: RequestEnvelope): GuardDecision = GuardDecision.Permit()

    override fun filter(result: ToolResult): ToolResult = result
}

suspend fun BridgeService.submit(request: RequestEnvelope): ResponseEnvelope = submit(request, OpenGuard)
