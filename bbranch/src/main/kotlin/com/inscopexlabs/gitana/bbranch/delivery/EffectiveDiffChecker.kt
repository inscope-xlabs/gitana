package com.inscopexlabs.gitana.bbranch.delivery

import com.inscopexlabs.gitana.bbranch.contract.BuildTaskContract
import com.inscopexlabs.gitana.bbranch.contract.PathPolicy
import com.inscopexlabs.gitana.bbranch.contract.ValidatorRegistry
import com.inscopexlabs.gitana.bbranch.contract.sha256Hex
import com.inscopexlabs.gitana.bbranch.github.BBranchGitHubPort
import com.inscopexlabs.gitana.bbranch.github.ChangedFile
import com.inscopexlabs.gitana.bbranch.model.RepositoryRef

/**
 * The result of the check of the effective changes of a tier A agent.
 *
 * @property changes the changes that the agent made.
 * @property violations the changes that break the frozen policy.
 * @property files the content of the files that the agent changed.
 */
data class EffectiveDiffResult(
    val changes: List<ChangedFile>,
    val violations: List<DeliveryRejection>,
    val files: Map<String, ByteArray>,
) {
    /** True when the agent may hand the work in. */
    val accepted: Boolean get() = violations.isEmpty()
}

/**
 * The check of the effective changes of a tier A agent.
 *
 * An agent that runs git pushes its work itself. The changes are compared against the
 * commit the branch was cut from, and every change is checked against the frozen policy:
 * the additions, the modifications, the deletions, the renames, the symlinks and the
 * submodules. The files that survive are checked with the same size and validator checks
 * as a tier C delivery, so that both tiers meet the same bar (addendum, stage 5).
 */
class EffectiveDiffChecker(
    private val gitHub: BBranchGitHubPort,
    private val registry: ValidatorRegistry = ValidatorRegistry.builtIn(),
) {

    /**
     * Checks the changes of the agent.
     *
     * @param repository the repository in the owner/name form.
     * @param branch the branch of the task.
     * @param baseSha the commit the branch was cut from.
     * @param headSha the commit the agent pushed.
     * @param contract the frozen contract of the task.
     */
    suspend fun check(
        repository: RepositoryRef,
        branch: String,
        baseSha: String,
        headSha: String,
        contract: BuildTaskContract,
    ): EffectiveDiffResult {
        val changes = gitHub.compareChanges(repository, baseSha, headSha)
        val violations = mutableListOf<DeliveryRejection>()
        val declared = contract.delivery.requiredArtifacts.associate { it.path to it }
        changes.forEach { change ->
            val violation = violationOf(change, contract, declared)
            if (violation != null) {
                violations += violation
            }
        }
        val files = mutableMapOf<String, ByteArray>()
        changes.filter { it.status != "removed" }.forEach { change ->
            if (violations.none { it.path == change.path }) {
                files[change.path] = gitHub.downloadFile(repository, branch, change.path)
            }
        }
        files.forEach { (path, bytes) ->
            val deliverable = declared[path]
            val cap = deliverable?.maxBytes
            if (cap != null && bytes.size.toLong() > cap) {
                violations += DeliveryRejection(
                    code = DeliveryRejectionCode.REJECTED_TOO_LARGE,
                    component = "limits",
                    operation = "check",
                    retryable = false,
                    correlationId = "tier-a",
                    message = "The file " + path + " is " + bytes.size + " bytes and its cap is " + cap + " bytes.",
                    path = path,
                )
            }
            deliverable?.validation?.forEach { name ->
                val validator = registry.find(name) ?: return@forEach
                val outcome = validator.validate(bytes)
                if (!outcome.passed) {
                    violations += DeliveryRejection(
                        code = DeliveryRejectionCode.REJECTED_VALIDATION_FAILED,
                        component = "validator",
                        operation = "validate",
                        retryable = true,
                        correlationId = "tier-a",
                        message = outcome.message,
                        path = path,
                        line = outcome.line,
                    )
                }
            }
        }
        return EffectiveDiffResult(changes = changes, violations = violations, files = files)
    }

    /**
     * The violation of one change, or null when the change is allowed.
     */
    private fun violationOf(
        change: ChangedFile,
        contract: BuildTaskContract,
        declared: Map<String, com.inscopexlabs.gitana.bbranch.contract.Deliverable>,
    ): DeliveryRejection? {
        if (PathPolicy.isSymlink(change.mode)) {
            return refusal(
                "The path " + change.path + " is a symbolic link, and the task may not write one.",
                change.path,
            )
        }
        if (PathPolicy.isSubmodule(change.mode)) {
            return refusal(
                "The path " + change.path + " is a submodule, and the task may not write one.",
                change.path,
            )
        }
        if (change.status == "removed") {
            return refusal(
                "The agent removed " + change.path + ", and the task may not delete a file.",
                change.path,
            )
        }
        if (change.status == "renamed" || change.previousPath != null) {
            return refusal(
                "The agent renamed " + (change.previousPath ?: change.path) +
                    " to " + change.path + ", and the task may not rename a file.",
                change.path,
            )
        }
        if (!declared.containsKey(change.path)) {
            return refusal(
                "The agent wrote " + change.path + ", which the task does not declare.",
                change.path,
            )
        }
        if (PathPolicy.isDenied(change.path, contract.policy.deniedPaths)) {
            return refusal(
                "The path " + change.path + " lies inside a denied location.",
                change.path,
            )
        }
        if (!PathPolicy.isWithinApproved(change.path, contract.policy.approvedWritePaths)) {
            return refusal(
                "The path " + change.path + " lies outside the approved write paths.",
                change.path,
            )
        }
        return null
    }

    private fun refusal(message: String, path: String) = DeliveryRejection(
        code = DeliveryRejectionCode.REJECTED_PATH_UNSAFE,
        component = "policy",
        operation = "check",
        retryable = false,
        correlationId = "tier-a",
        message = message,
        path = path,
    )

    /**
     * The digest of the bytes that arrived, for the manifest.
     */
    fun digestOf(bytes: ByteArray): String = sha256Hex(bytes)
}
