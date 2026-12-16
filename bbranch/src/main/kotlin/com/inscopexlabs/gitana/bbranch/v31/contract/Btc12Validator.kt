package com.inscopexlabs.gitana.bbranch.v31.contract

import com.inscopexlabs.gitana.bbranch.contract.PathPolicy
import com.inscopexlabs.gitana.bbranch.contract.long
import com.inscopexlabs.gitana.bbranch.contract.obj
import com.inscopexlabs.gitana.bbranch.v31.schema.CompiledSchema
import com.inscopexlabs.gitana.bbranch.v31.schema.V31Schemas

/**
 * The stable codes of the problems of a contract.
 *
 * The codes are part of the contract with the operator interface and MUST NOT change
 * meaning.
 */
enum class Btc12IssueCode {
    /** The contract does not satisfy the normative schema. */
    SCHEMA_VIOLATION,

    /** The branch of the task is not the branch that the task id names. */
    BRANCH_BINDING,

    /** A path of the contract cannot be canonicalised. */
    PATH_UNSAFE,

    /** Two paths of the contract claim the same file. */
    DUPLICATE_PATH,

    /** A path of the contract lies outside the approved write paths. */
    PATH_OUTSIDE_APPROVED,

    /** A path of the contract lies inside a denied path. */
    PATH_DENIED,

    /** The criteria of the acceptance block differ from the criteria of the task. */
    CRITERIA_MISMATCH,

    /** The budgets of the contract contradict one another. */
    BUDGET_INCONSISTENT,

    /** The task depends on itself. */
    DEPENDENCY_SELF_REFERENCE,

    /** The required and the blocked tasks overlap. */
    DEPENDENCY_OVERLAP,

    /** The supersession of the contract is incomplete. */
    SUPERSESSION_INCOMPLETE,

    /** A declared category does not agree with the acceptance block. */
    CATEGORY_MISMATCH,
}

/**
 * One problem of a contract.
 *
 * @property code the stable code of the problem.
 * @property field the field of the contract that carries the problem.
 * @property message what is wrong, in the words of the operator.
 */
data class Btc12Issue(val code: Btc12IssueCode, val field: String, val message: String)

/**
 * The validator of a contract of a POC v3.1 task.
 *
 * The validator runs the normative schema of Phase 0 and then the cross field rules of
 * section 5.2 of the Phase 0 specification, which JSON Schema cannot express. Every rule
 * fails closed: a rule that cannot be decided refuses the contract.
 */
object Btc12Validator {

    /**
     * Validates a contract.
     *
     * @return the problems of the contract; an empty list means that the contract is valid.
     */
    fun validate(contract: Btc12Contract, schema: CompiledSchema? = null): List<Btc12Issue> {
        val issues = mutableListOf<Btc12Issue>()
        val current = contract.version == "1.3"
        val compiled = schema ?: V31Schemas.load(if (current) V31Schemas.BTC_13 else V31Schemas.BTC_12)
        if (current && contract.profile != "dossier") {
            issues += Btc12Issue(
                Btc12IssueCode.SCHEMA_VIOLATION,
                "contract.profile",
                "The dossier flow takes only the dossier profile of BTC 1.3.",
            )
        }
        for (violation in compiled.validate(contract.document)) {
            issues += Btc12Issue(Btc12IssueCode.SCHEMA_VIOLATION, violation.path, violation.message)
        }
        if (issues.any { it.code == Btc12IssueCode.SCHEMA_VIOLATION }) {
            // A contract that does not satisfy the schema cannot be read further: the
            // cross field rules would read fields that the schema has already refused.
            return issues
        }
        issues += checkBranchBinding(contract)
        issues += checkArtifactPaths(contract)
        issues += checkTargetPaths(contract)
        issues += checkCriteria(contract)
        issues += checkBudgets(contract)
        issues += checkDependencies(contract)
        issues += checkSupersession(contract)
        issues += checkCategories(contract)
        return issues
    }

    /** Rule 1 of section 5.2: the branch of the task is bound to the task id. */
    private fun checkBranchBinding(contract: Btc12Contract): List<Btc12Issue> {
        val taskId = contract.taskId ?: return emptyList()
        val branch = contract.branch ?: return emptyList()
        if (branch != "task/" + taskId) {
            return listOf(
                Btc12Issue(
                    Btc12IssueCode.BRANCH_BINDING,
                    "repository.branch",
                    "The branch must be task/" + taskId + " but is " + branch + ".",
                ),
            )
        }
        return emptyList()
    }

    /** Rule 2 of section 5.2: every required artefact is an authorised path. */
    private fun checkArtifactPaths(contract: Btc12Contract): List<Btc12Issue> {
        val issues = mutableListOf<Btc12Issue>()
        val seen = mutableSetOf<String>()
        for (path in contract.requiredArtifactPaths) {
            val rejection = PathPolicy.rejectionReason(path)
            if (rejection != null) {
                issues += Btc12Issue(Btc12IssueCode.PATH_UNSAFE, "delivery.required_artifacts", rejection)
                continue
            }
            if (!seen.add(PathPolicy.duplicateKey(path))) {
                issues += Btc12Issue(
                    Btc12IssueCode.DUPLICATE_PATH,
                    "delivery.required_artifacts",
                    "Two artefacts claim the path " + path + ".",
                )
                continue
            }
            if (PathPolicy.isDenied(path, contract.deniedPaths)) {
                issues += Btc12Issue(
                    Btc12IssueCode.PATH_DENIED,
                    "delivery.required_artifacts",
                    "The artefact " + path + " lies inside a denied path.",
                )
                continue
            }
            if (!PathPolicy.isWithinApproved(path, contract.approvedWritePaths)) {
                issues += Btc12Issue(
                    Btc12IssueCode.PATH_OUTSIDE_APPROVED,
                    "delivery.required_artifacts",
                    "The artefact " + path + " lies outside the approved write paths.",
                )
            }
        }
        return issues
    }

    /** Rule 3 of section 5.2: every target path of the acceptance block is authorised. */
    private fun checkTargetPaths(contract: Btc12Contract): List<Btc12Issue> {
        val issues = mutableListOf<Btc12Issue>()
        for (path in contract.targetPaths) {
            // A target path may name a directory, so a trailing separator is allowed.
            val rejection = PathPolicy.rejectionReason(path, allowDirectory = true)
            if (rejection != null) {
                issues += Btc12Issue(Btc12IssueCode.PATH_UNSAFE, "acceptance.target_paths", rejection)
                continue
            }
            if (PathPolicy.isDenied(path, contract.deniedPaths)) {
                issues += Btc12Issue(
                    Btc12IssueCode.PATH_DENIED,
                    "acceptance.target_paths",
                    "The target path " + path + " lies inside a denied path.",
                )
                continue
            }
            if (!PathPolicy.isWithinApproved(path, contract.approvedWritePaths)) {
                issues += Btc12Issue(
                    Btc12IssueCode.PATH_OUTSIDE_APPROVED,
                    "acceptance.target_paths",
                    "The target path " + path + " lies outside the approved write paths.",
                )
            }
        }
        return issues
    }

    /** Rule 4 of section 5.2: the criteria of the task and of the acceptance block agree. */
    private fun checkCriteria(contract: Btc12Contract): List<Btc12Issue> {
        if (contract.successCriteria == contract.acceptanceCriteria) {
            return emptyList()
        }
        return listOf(
            Btc12Issue(
                Btc12IssueCode.CRITERIA_MISMATCH,
                "acceptance.criteria",
                "The criteria of the acceptance block differ from the success criteria of the task.",
            ),
        )
    }

    /** Rule 5 of section 5.2: the budgets agree with one another and with the delivery. */
    private fun checkBudgets(contract: Btc12Contract): List<Btc12Issue> {
        val budgets = contract.budgets ?: return emptyList()
        val issues = mutableListOf<Btc12Issue>()
        val delivery = contract.document.obj("delivery")
        val limits = delivery?.obj("limits")
        val maxTotal = limits?.long("max_total_bytes")
        val maxPatch = limits?.long("max_patch_bytes")

        if (budgets.contextEntryBytesMax > budgets.contextBytesTotal) {
            issues += Btc12Issue(
                Btc12IssueCode.BUDGET_INCONSISTENT,
                "budgets.context_entry_bytes_max",
                "The entry ceiling is larger than the context ceiling.",
            )
        }
        for ((name, value) in listOf(
            "budgets.spec_bytes" to budgets.specBytes,
            "budgets.instructions_bytes" to budgets.instructionsBytes,
            "budgets.policy_bytes" to budgets.policyBytes,
            "budgets.invariants_bytes" to budgets.invariantsBytes,
            "budgets.context_bytes_total" to budgets.contextBytesTotal,
            "budgets.handoff_bytes_max" to budgets.handoffBytesMax,
        )) {
            if (value > budgets.dossierBytesTotal) {
                issues += Btc12Issue(
                    Btc12IssueCode.BUDGET_INCONSISTENT,
                    name,
                    "The ceiling is larger than the ceiling of the whole dossier.",
                )
            }
        }
        if (maxTotal != null && budgets.deliverablesBytes > maxTotal) {
            issues += Btc12Issue(
                Btc12IssueCode.BUDGET_INCONSISTENT,
                "budgets.deliverables_bytes",
                "The deliverable ceiling is larger than the total ceiling of the delivery.",
            )
        }
        if (maxPatch != null && maxPatch > budgets.deliverablesBytes) {
            issues += Btc12Issue(
                Btc12IssueCode.BUDGET_INCONSISTENT,
                "delivery.limits.max_patch_bytes",
                "The patch ceiling is larger than the deliverable ceiling.",
            )
        }
        val artifactCaps = contract.requiredArtifactMaxBytes
        for (cap in artifactCaps) {
            if (cap > budgets.deliverablesBytes) {
                issues += Btc12Issue(
                    Btc12IssueCode.BUDGET_INCONSISTENT,
                    "delivery.required_artifacts",
                    "The size cap of an artefact is larger than the deliverable ceiling.",
                )
            }
        }
        if (maxTotal != null && artifactCaps.sum() > maxTotal) {
            issues += Btc12Issue(
                Btc12IssueCode.BUDGET_INCONSISTENT,
                "delivery.required_artifacts",
                "The size caps of the artefacts exceed the total ceiling of the delivery.",
            )
        }
        return issues
    }

    /** Rule 6 of section 5.2: the dependencies never name the task itself and never overlap. */
    private fun checkDependencies(contract: Btc12Contract): List<Btc12Issue> {
        val issues = mutableListOf<Btc12Issue>()
        val taskId = contract.taskId
        if (taskId != null && contract.requires.contains(taskId)) {
            issues += Btc12Issue(
                Btc12IssueCode.DEPENDENCY_SELF_REFERENCE,
                "dependencies.requires",
                "The task requires itself.",
            )
        }
        if (taskId != null && contract.blocks.contains(taskId)) {
            issues += Btc12Issue(
                Btc12IssueCode.DEPENDENCY_SELF_REFERENCE,
                "dependencies.blocks",
                "The task blocks itself.",
            )
        }
        val overlap = contract.requires.intersect(contract.blocks.toSet())
        if (overlap.isNotEmpty()) {
            issues += Btc12Issue(
                Btc12IssueCode.DEPENDENCY_OVERLAP,
                "dependencies.blocks",
                "The required and the blocked tasks overlap at " + overlap.joinToString(", ") + ".",
            )
        }
        return issues
    }

    /** Rule 7 of section 5.2: the supersession of a contract comes in pairs. */
    private fun checkSupersession(contract: Btc12Contract): List<Btc12Issue> {
        val task = contract.supersedesTaskId
        val digest = contract.supersedesContractSha
        if ((task == null) != (digest == null)) {
            return listOf(
                Btc12Issue(
                    Btc12IssueCode.SUPERSESSION_INCOMPLETE,
                    "contract.supersedes_task_id",
                    "A superseding contract names both the superseded task and the superseded digest.",
                ),
            )
        }
        if (task != null && task == contract.taskId) {
            return listOf(
                Btc12Issue(
                    Btc12IssueCode.SUPERSESSION_INCOMPLETE,
                    "contract.supersedes_task_id",
                    "A contract cannot supersede itself.",
                ),
            )
        }
        return emptyList()
    }

    /** Rule 8 of section 5.2: the categories agree with the acceptance block. */
    private fun checkCategories(contract: Btc12Contract): List<Btc12Issue> {
        val issues = mutableListOf<Btc12Issue>()
        val categories = contract.categories
        val checkable = categories["invariants_checkable"]
        val invariants = contract.checkableInvariants
        if (invariants.isNotEmpty() && checkable?.status != "applicable") {
            issues += Btc12Issue(
                Btc12IssueCode.CATEGORY_MISMATCH,
                "dossier.categories.invariants_checkable",
                "The task declares checkable invariants, so the category must be applicable.",
            )
        }
        val declaredPaths = checkable?.files?.map { it.path } ?: emptyList()
        for (invariant in invariants) {
            if (!declaredPaths.contains(invariant.path)) {
                issues += Btc12Issue(
                    Btc12IssueCode.CATEGORY_MISMATCH,
                    "acceptance.checkable_invariants",
                    "The invariant " + invariant.path + " is not declared in the dossier.",
                )
                continue
            }
            val declared = checkable?.files?.firstOrNull { it.path == invariant.path }
            val claimed = invariant.sha256
            if (claimed != null && declared != null && claimed != declared.sha256) {
                issues += Btc12Issue(
                    Btc12IssueCode.CATEGORY_MISMATCH,
                    "acceptance.checkable_invariants",
                    "The digest of the invariant " + invariant.path + " differs from the declared digest.",
                )
            }
        }
        return issues
    }
}
