package com.inscopexlabs.gitana.gitbridge.rorg

import com.inscopexlabs.gitana.bbranch.rorg.BbranchAccessInstructions
import com.inscopexlabs.gitana.bbranch.rorg.BbranchAccessResult
import com.inscopexlabs.gitana.bbranch.rorg.BbranchRorgConfig
import com.inscopexlabs.gitana.bbranch.rorg.RepositoryAccessPort
import com.inscopexlabs.gitana.bbranch.task.AgentPromptBuilder
import com.inscopexlabs.gitana.gitbridge.core.rorg.BridgeRorgReadRequest
import com.inscopexlabs.gitana.gitbridge.core.rorg.BridgeRorgReadResult
import com.inscopexlabs.gitana.gitbridge.core.rorg.RorgReadAccessPort
import kotlinx.coroutines.CancellationException

/** Whether the task or session behind a grant may still use it. */
enum class TaskAccessState { ACTIVE, PAUSED, ENDED, UNKNOWN }

/** The task or bridge session that access is requested for. */
data class AccessTarget(
    val taskKey: String,
    /** `owner/name`. */
    val repository: String,
    val branch: String,
    val defaultPaths: List<String>,
    val bridgeSession: Boolean = false,
)

data class AccessChoice(val id: String, val label: String)

data class AccessForm(
    val gatewayId: String?,
    val branch: String,
    val privateRepository: Boolean = false,
    /** Null lets RORG inherit the single eligible credential. */
    val credentialId: String? = null,
    val linkMode: Boolean = false,
    val extraPaths: String = "",
    /** For agents without network access: fetch the listed files and hand over their text. */
    val pasteMode: Boolean = false,
)

/** One paste delivery: the files to fetch and the access needed to fetch them. */
data class PasteRequest(
    val taskKey: String,
    val gatewayId: String?,
    val canonicalRepoId: String,
    val visibility: String,
    val credentialSelection: String,
    val baseSha: String,
    val ref: String,
    val files: List<String>,
)

sealed class AccessIssue {
    /** [token] is null in link mode. Neither value is stored. */
    class Issued(val instructions: String, val token: String?) : AccessIssue() {
        override fun toString() = "Issued(<redacted>)"
    }

    data class Refused(val message: String) : AccessIssue()
}

/** A grant that may still work, reduced to what the lifecycle needs. */
data class LiveGrant(val taskKey: String, val suspended: Boolean)

/** Connects Build Branch tasks and bridge sessions to RORG grants (Phase 7). */
class RorgTaskAccess(
    private val taskPort: RepositoryAccessPort,
    private val sessionPort: RorgReadAccessPort,
    val gateways: suspend () -> List<AccessChoice>,
    val credentials: suspend (gatewayId: String, repository: String) -> List<AccessChoice>,
    private val branchHead: suspend (repository: String, branch: String) -> String?,
    val bbranchTarget: suspend (taskId: String) -> AccessTarget?,
    private val liveGrants: suspend () -> List<LiveGrant>,
    private val bbranchState: suspend (taskId: String) -> TaskAccessState,
    private val suspendGrants: suspend (taskKey: String) -> Unit,
    private val resumeGrants: suspend (taskKey: String) -> Unit,
    private val retryPending: suspend () -> Unit,
    private val pasteBundle: suspend (PasteRequest) -> AccessIssue,
) {
    suspend fun grant(target: AccessTarget, form: AccessForm): AccessIssue {
        val branch = form.branch.trim()
        val extra = form.extraPaths.split(',').map { it.trim().trim('/') }.filter { it.isNotEmpty() }
        // A paste carries only the files named; default task folders are not expanded.
        val defaults = if (form.pasteMode) emptyList() else target.defaultPaths.map { it.trim('/') }
        val paths = (defaults + extra).filter { it.isNotEmpty() }.distinct()
        if (paths.isEmpty()) {
            return AccessIssue.Refused(
                if (form.pasteMode) "Enter at least one file to paste." else "Enter at least one path the agent may read.",
            )
        }
        return try {
            val head = branchHead(target.repository, branch)
                ?: return AccessIssue.Refused("The branch '$branch' could not be read.")
            val selection = when {
                !form.privateRepository -> "none"
                form.credentialId == null -> "inherit"
                else -> "explicit:${form.credentialId}"
            }
            val visibility = if (form.privateRepository) "private" else "public"
            val routeMode = if (form.linkMode) "link" else "direct"
            val repoId = "github:${target.repository}"
            if (form.pasteMode) {
                pasteBundle(
                    PasteRequest(target.taskKey, form.gatewayId, repoId, visibility, selection, head, branch, paths),
                )
            } else if (target.bridgeSession) {
                sessionGrant(
                    BridgeRorgReadRequest(
                        taskId = target.taskKey,
                        canonicalRepoId = repoId,
                        visibility = visibility,
                        baseSha = head,
                        allowedPaths = paths,
                        gatewayId = form.gatewayId,
                        ref = branch,
                        credentialSelection = selection,
                        routeMode = routeMode,
                        ttlSeconds = null,
                    ),
                )
            } else {
                taskGrant(
                    taskPort.authorize(
                        taskId = target.taskKey,
                        canonicalRepoId = repoId,
                        baseSha = head,
                        ref = branch,
                        defaultPaths = paths,
                        config = BbranchRorgConfig(
                            enabled = true,
                            gatewayId = form.gatewayId,
                            visibility = visibility,
                            credentialSelection = selection,
                            routeMode = routeMode,
                        ),
                    ),
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            AccessIssue.Refused("Repository access could not be granted.")
        }
    }

    suspend fun revoke(target: AccessTarget) {
        if (target.bridgeSession) sessionPort.revokeTask(target.taskKey) else taskPort.revokeForTask(target.taskKey)
    }

    /**
     * Brings grants in line with their tasks: ended tasks are revoked, paused sessions are
     * suspended, resumed ones restored, and unconfirmed gateway changes retried.
     */
    suspend fun reconcile(sessionState: suspend (sessionId: String) -> TaskAccessState) {
        guarded { retryPending() }
        guarded {
            for ((key, grants) in liveGrants().groupBy { it.taskKey }) {
                guarded {
                    val session = key.startsWith(SESSION_PREFIX)
                    val state = if (session) sessionState(key.removePrefix(SESSION_PREFIX)) else bbranchState(key)
                    when (state) {
                        TaskAccessState.ENDED ->
                            if (session) sessionPort.revokeTask(key) else taskPort.revokeForTask(key)
                        TaskAccessState.PAUSED -> if (grants.any { !it.suspended }) suspendGrants(key)
                        TaskAccessState.ACTIVE -> if (grants.any { it.suspended }) resumeGrants(key)
                        TaskAccessState.UNKNOWN -> Unit
                    }
                }
            }
        }
    }

    private suspend fun guarded(block: suspend () -> Unit) {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // The next reconciliation tries again.
        }
    }

    private fun taskGrant(result: BbranchAccessResult): AccessIssue = when (result) {
        is BbranchAccessResult.Authorized -> issued(result.instructions)
        is BbranchAccessResult.Unavailable -> AccessIssue.Refused(result.message)
        BbranchAccessResult.NotConfigured -> AccessIssue.Refused("No repository gateway is configured.")
    }

    private suspend fun sessionGrant(request: BridgeRorgReadRequest): AccessIssue =
        when (val result = sessionPort.authorizeRead(request)) {
            is BridgeRorgReadResult.Granted -> {
                val g = result.grant
                issued(
                    BbranchAccessInstructions(
                        grantId = g.grantId,
                        gatewayId = g.gatewayId,
                        gatewayBaseUrl = g.gatewayBaseUrl,
                        canonicalRepoId = g.canonicalRepoId,
                        repositoryUrl = "https://github.com/" + g.canonicalRepoId.substringAfter(':'),
                        baseSha = g.baseSha,
                        allowedPaths = g.allowedPaths,
                        routeMode = g.routeMode,
                        expiresAtIso = g.expiresAtIso,
                        grantToken = g.grantToken,
                        linkBaseUrl = g.linkBaseUrl,
                        retrievalGuidance = if (g.routeMode == "link") {
                            "Use only the link base URL. Do not send an Authorization header."
                        } else {
                            "Send the header: Authorization: Bearer <grant-token>"
                        },
                        primaryEndpoints = g.primaryEndpoints,
                    ),
                )
            }
            is BridgeRorgReadResult.Denied -> AccessIssue.Refused(result.message)
            BridgeRorgReadResult.NotAvailable -> AccessIssue.Refused("No verified repository gateway is available.")
        }

    private fun issued(access: BbranchAccessInstructions) = AccessIssue.Issued(
        instructions = AgentPromptBuilder().formatRorgAccessBlock(access),
        token = access.grantToken.takeIf { access.routeMode == "direct" },
    )

    companion object {
        const val SESSION_PREFIX = "gb."
    }
}
