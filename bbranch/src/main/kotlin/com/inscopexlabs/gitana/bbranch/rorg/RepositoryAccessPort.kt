package com.inscopexlabs.gitana.bbranch.rorg

/**
 * Phase 7 Build Branch port for RORG-backed repository access (`P7.2`).
 *
 * Defined inside `:bbranch` so the module stays free of a hard dependency on `:rorg`
 * internals (MOD-3). The host application (`:app`) supplies an implementation that
 * delegates to `RorgRepositoryAccessClient`.
 *
 * All types here are plain data — no RORG model classes cross the boundary.
 */

/**
 * Operator- or workflow-supplied configuration for optional RORG access on a task.
 */
data class BbranchRorgConfig(
    val enabled: Boolean = false,
    val gatewayId: String? = null,
    /** `public` or `private`. */
    val visibility: String = "public",
    /** `none` | `inherit` | `explicit:<credentialId>`. */
    val credentialSelection: String = "none",
    /** Extra path prefixes beyond the task directory defaults. */
    val extraAllowedPaths: List<String> = emptyList(),
    /** `direct` or `link`. */
    val routeMode: String = "direct",
    val ttlSeconds: Int? = null,
)

/**
 * Handoff-safe access block produced by the port. Secrets are transient.
 */
data class BbranchAccessInstructions(
    val grantId: String,
    val gatewayId: String,
    val gatewayBaseUrl: String,
    val canonicalRepoId: String,
    val repositoryUrl: String,
    val baseSha: String,
    val allowedPaths: List<String>,
    val routeMode: String,
    val expiresAtIso: String,
    val grantToken: String? = null,
    val linkBaseUrl: String? = null,
    val retrievalGuidance: String,
    val primaryEndpoints: List<String>,
) {
    override fun toString(): String =
        "BbranchAccessInstructions(grantId=$grantId, gatewayId=$gatewayId, " +
            "routeMode=$routeMode, grantToken=<REDACTED>, linkBaseUrl=<REDACTED>)"
}

sealed class BbranchAccessResult {
    data class Authorized(val instructions: BbranchAccessInstructions) : BbranchAccessResult()
    data class Unavailable(val message: String, val retryable: Boolean = false) : BbranchAccessResult()
    /** Port not wired or RORG deliberately disabled for this task. */
    data object NotConfigured : BbranchAccessResult()
}

/**
 * Port injected by the host. Default no-op keeps existing Build Branch flows working
 * when no RORG gateway is installed.
 */
fun interface RepositoryAccessPort {
    /**
     * Requests a task-scoped read grant for [taskId] against [canonicalRepoId] at [baseSha].
     * [defaultPaths] are the task-directory paths Build Branch always needs.
     */
    suspend fun authorize(
        taskId: String,
        canonicalRepoId: String,
        baseSha: String,
        ref: String?,
        defaultPaths: List<String>,
        config: BbranchRorgConfig,
    ): BbranchAccessResult

    /**
     * Best-effort revocation when a task ends. Default is a no-op.
     */
    suspend fun revokeForTask(taskId: String) { /* optional */ }
}

/**
 * Default port: RORG integration is absent. Tasks continue through existing mechanisms.
 */
object NoOpRepositoryAccessPort : RepositoryAccessPort {
    override suspend fun authorize(
        taskId: String,
        canonicalRepoId: String,
        baseSha: String,
        ref: String?,
        defaultPaths: List<String>,
        config: BbranchRorgConfig,
    ): BbranchAccessResult = BbranchAccessResult.NotConfigured
}
