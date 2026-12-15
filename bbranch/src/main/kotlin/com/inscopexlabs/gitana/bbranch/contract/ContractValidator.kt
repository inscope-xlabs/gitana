package com.inscopexlabs.gitana.bbranch.contract

/**
 * The stable codes of the problems of a contract.
 *
 * The codes are part of the contract with the operator interface and MUST NOT change
 * meaning (addendum, stage 4: the error model of spec v3, section 15.2).
 */
enum class ContractIssueCode {
    /** The contract is not a readable document. */
    MALFORMED_CONTRACT,

    /** No deliverable is declared. */
    NO_DELIVERABLES,

    /** No success criterion is declared; BTC 1.3 requires at least one. */
    NO_SUCCESS_CRITERIA,

    /** Two deliverables claim the same path. */
    DUPLICATE_PATH,

    /** The path of a deliverable is unsafe or cannot be canonicalised. */
    PATH_UNSAFE,

    /** The path of a deliverable lies outside the approved write paths. */
    PATH_OUTSIDE_APPROVED,

    /** The path of a deliverable lies inside a denied path. */
    PATH_DENIED,

    /** The contract names a validator that this version of Gitana does not know. */
    UNKNOWN_VALIDATOR,

    /** The size cap of a deliverable is larger than the total cap of the delivery. */
    MAX_BYTES_ABOVE_CAP,

    /** The transport allowlist of the delivery is empty. */
    EMPTY_TRANSPORT,

    /** The contract names a transport that this version of Gitana does not know. */
    UNKNOWN_TRANSPORT,

    /** The major version of the contract is not supported. */
    UNSUPPORTED_MAJOR_VERSION,

    /** The minor version of the contract is newer than this version of Gitana knows. */
    UNSUPPORTED_MINOR_VERSION,

    /** The contract holds a field of a security critical block that is not known. */
    UNKNOWN_SECURITY_FIELD,

    /** The branch of the task is not one that Gitana may create. */
    BRANCH_NOT_ALLOWED,

    /** The media type of a deliverable could not be determined. */
    MEDIA_TYPE_MISSING,
}

/**
 * One problem of a contract.
 *
 * @property code the stable code of the problem.
 * @property field the field of the contract that carries the problem.
 * @property message what is wrong, in plain language.
 * @property fix what the operator can do about it.
 * @property step the step of the setup that owns the field.
 */
data class ContractIssue(
    val code: ContractIssueCode,
    val field: String,
    val message: String,
    val fix: String? = null,
    val step: String? = null,
)

/**
 * The validation of a contract at the moment the operator publishes it.
 *
 * Every problem is named, points at the field that carries it and carries a fix, so that
 * the setup wizard can show it on the step that owns the field (addendum, stage 1).
 *
 * Standard 1, Stage 3: every way a contract can be broken is named, and nothing is
 * refused without a reason that the operator can act on.
 */
class ContractValidator(
    private val registry: ValidatorRegistry = ValidatorRegistry.builtIn(),
) {

    /**
     * Checks the contract.
     *
     * @return the problems of the contract; an empty list means that the contract may be
     * published.
     */
    fun validate(contract: BuildTaskContract): List<ContractIssue> {
        val issues = mutableListOf<ContractIssue>()
        checkVersion(contract, issues)
        checkTransport(contract, issues)
        checkLimits(contract, issues)
        checkBranch(contract, issues)
        checkDeliverables(contract, issues)
        checkSuccessCriteria(contract, issues)
        return issues
    }

    /** Reports whether the contract may be published. */
    fun isValid(contract: BuildTaskContract): Boolean = validate(contract).isEmpty()

    private fun checkVersion(contract: BuildTaskContract, issues: MutableList<ContractIssue>) {
        val version = contract.contract.version
        val parts = version.split(".")
        val major = parts.getOrNull(0)?.toIntOrNull()
        val minor = parts.getOrNull(1)?.toIntOrNull()
        if (major == null || minor == null) {
            issues += ContractIssue(
                ContractIssueCode.UNSUPPORTED_MAJOR_VERSION,
                "contract.version",
                "The version of the contract is not readable.",
                fix = "Use the version " + CONTRACT_VERSION + ".",
                step = "review",
            )
            return
        }
        if (major != SUPPORTED_CONTRACT_MAJOR) {
            issues += ContractIssue(
                ContractIssueCode.UNSUPPORTED_MAJOR_VERSION,
                "contract.version",
                "The major version " + major + " of the contract is not supported.",
                fix = "Use the version " + CONTRACT_VERSION + ".",
                step = "review",
            )
        }
        if (minor > SUPPORTED_CONTRACT_MINOR) {
            issues += ContractIssue(
                ContractIssueCode.UNSUPPORTED_MINOR_VERSION,
                "contract.version",
                "The contract uses the minor version " + minor + ", which this Gitana does not know.",
                fix = "Publish the task with a Gitana that knows the version, or remove the fields it added.",
                step = "review",
            )
        }
    }

    private fun checkTransport(contract: BuildTaskContract, issues: MutableList<ContractIssue>) {
        val transport = contract.delivery.transport
        if (transport.allowed.isEmpty()) {
            issues += ContractIssue(
                ContractIssueCode.EMPTY_TRANSPORT,
                "delivery.transport.allowed",
                "The task does not allow any transport, so no delivery could arrive.",
                fix = "Answer the question what your agent can do.",
                step = "capabilities",
            )
            return
        }
        transport.allowed.filter { it !in Transport.KNOWN }.sorted().forEach { unknown ->
            issues += ContractIssue(
                ContractIssueCode.UNKNOWN_TRANSPORT,
                "delivery.transport.allowed",
                "The transport " + unknown + " is not known to this Gitana.",
                fix = "Use git_push, structured_text_v1 or unified_diff_v1.",
                step = "capabilities",
            )
        }
        if (transport.preferred.isNotEmpty() && transport.preferred !in transport.allowed) {
            issues += ContractIssue(
                ContractIssueCode.UNKNOWN_TRANSPORT,
                "delivery.transport.preferred",
                "The preferred transport " + transport.preferred + " is not in the allowlist.",
                fix = "Choose one of the allowed transports.",
                step = "capabilities",
            )
        }
        transport.fallbackOrder.filter { it !in transport.allowed }.sorted().forEach { disallowed ->
            issues += ContractIssue(
                ContractIssueCode.UNKNOWN_TRANSPORT,
                "delivery.transport.fallback_order",
                "The fallback transport " + disallowed + " is not in the allowlist.",
                fix = "Only list transports that are present in delivery.transport.allowed.",
                step = "capabilities",
            )
        }
    }

    private fun checkLimits(contract: BuildTaskContract, issues: MutableList<ContractIssue>) {
        val limits = contract.delivery.limits
        if (limits.maxTotalBytes <= 0L) {
            issues += ContractIssue(
                ContractIssueCode.MAX_BYTES_ABOVE_CAP,
                "delivery.limits.max_total_bytes",
                "The total byte limit must be positive.",
                fix = "Set delivery.limits.max_total_bytes to a positive number.",
                step = "capabilities",
            )
        }
        if (limits.maxPatchBytes != null && limits.maxPatchBytes <= 0L) {
            issues += ContractIssue(
                ContractIssueCode.MAX_BYTES_ABOVE_CAP,
                "delivery.limits.max_patch_bytes",
                "The patch byte limit must be positive.",
                fix = "Set delivery.limits.max_patch_bytes to a positive number.",
                step = "capabilities",
            )
        }
        if (limits.maxPatchFiles != null && limits.maxPatchFiles <= 0) {
            issues += ContractIssue(
                ContractIssueCode.MAX_BYTES_ABOVE_CAP,
                "delivery.limits.max_patch_files",
                "The patch file limit must be positive.",
                fix = "Set delivery.limits.max_patch_files to a positive number.",
                step = "capabilities",
            )
        }
    }

    private fun checkBranch(contract: BuildTaskContract, issues: MutableList<ContractIssue>) {
        val branch = contract.repository.branch
        if (branch.isBlank()) {
            issues += ContractIssue(
                ContractIssueCode.BRANCH_NOT_ALLOWED,
                "repository.branch",
                "The task has no branch.",
                fix = "Publish the task again, so that Gitana names the branch.",
                step = "review",
            )
            return
        }
        if (!branch.startsWith("bbranch/")) {
            issues += ContractIssue(
                ContractIssueCode.BRANCH_NOT_ALLOWED,
                "repository.branch",
                "The branch " + branch + " is not a task branch of Gitana.",
                fix = "Use a branch that starts with bbranch/.",
                step = "review",
            )
        }
    }

    private fun checkSuccessCriteria(contract: BuildTaskContract, issues: MutableList<ContractIssue>) {
        if (contract.task.successCriteria.none { it.isNotBlank() }) {
            issues += ContractIssue(
                ContractIssueCode.NO_SUCCESS_CRITERIA,
                "task.success_criteria",
                "The task declares no success criterion, so the operator has nothing to confirm.",
                fix = "Add at least one statement that tells when the task is done.",
                step = "task",
            )
        }
    }

    private fun checkDeliverables(contract: BuildTaskContract, issues: MutableList<ContractIssue>) {
        val artifacts = contract.delivery.requiredArtifacts
        if (artifacts.isEmpty()) {
            issues += ContractIssue(
                ContractIssueCode.NO_DELIVERABLES,
                "delivery.required_artifacts",
                "The task declares no deliverable, so there is nothing to collect.",
                fix = "Add at least one file.",
                step = "deliverables",
            )
            return
        }
        val seen = mutableSetOf<String>()
        artifacts.forEachIndexed { index, artifact ->
            val field = "delivery.required_artifacts[" + index + "]"
            val path = artifact.path
            val unsafe = PathPolicy.rejectionReason(path)
            if (unsafe != null) {
                issues += ContractIssue(
                    ContractIssueCode.PATH_UNSAFE,
                    field + ".path",
                    "The path " + path + " cannot be used: " + unsafe,
                    fix = "Use a plain relative path without a parent directory.",
                    step = "deliverables",
                )
                return@forEachIndexed
            }
            val key = PathPolicy.duplicateKey(path)
            if (!seen.add(key)) {
                issues += ContractIssue(
                    ContractIssueCode.DUPLICATE_PATH,
                    field + ".path",
                    "The path " + path + " is already used by another deliverable.",
                    fix = "Give every deliverable its own path.",
                    step = "deliverables",
                )
            }
            if (PathPolicy.isDenied(path, contract.policy.deniedPaths)) {
                issues += ContractIssue(
                    ContractIssueCode.PATH_DENIED,
                    field + ".path",
                    "The path " + path + " lies inside a denied location.",
                    fix = "Move the file outside of the denied locations.",
                    step = "deliverables",
                )
            } else if (!PathPolicy.isWithinApproved(path, contract.policy.approvedWritePaths)) {
                issues += ContractIssue(
                    ContractIssueCode.PATH_OUTSIDE_APPROVED,
                    field + ".path",
                    "The path " + path + " lies outside the approved write paths.",
                    fix = "Widen the approved write paths, or move the file into them.",
                    step = "deliverables",
                )
            }
            artifact.validation.filter { registry.find(it) == null }.sorted().forEach { unknown ->
                issues += ContractIssue(
                    ContractIssueCode.UNKNOWN_VALIDATOR,
                    field + ".validation",
                    "The validator " + unknown + " is not known to this Gitana.",
                    fix = "Use one of: " + registry.knownIds().joinToString(", ") + ".",
                    step = "deliverables",
                )
            }
            if (artifact.maxBytes != null && artifact.maxBytes > contract.delivery.limits.maxTotalBytes) {
                issues += ContractIssue(
                    ContractIssueCode.MAX_BYTES_ABOVE_CAP,
                    field + ".max_bytes",
                    "The size cap of " + artifact.path + " is larger than the total cap of the delivery.",
                    fix = "Lower the cap of the file, or raise the total cap of the delivery.",
                    step = "deliverables",
                )
            }
            if (artifact.mediaType.isNullOrBlank()) {
                issues += ContractIssue(
                    ContractIssueCode.MEDIA_TYPE_MISSING,
                    field + ".media_type",
                    "The media type of " + artifact.path + " is unknown.",
                    fix = "Choose a media type, or use a known extension.",
                    step = "deliverables",
                )
            }
        }
        val total = artifacts.sumOf { artifact -> artifact.maxBytes ?: 0L }
        if (total > contract.delivery.limits.maxTotalBytes) {
            issues += ContractIssue(
                ContractIssueCode.MAX_BYTES_ABOVE_CAP,
                "delivery.limits.max_total_bytes",
                "The size caps of the deliverables add up to more than the total cap of the delivery.",
                fix = "Lower the caps of the files, or raise the total cap.",
                step = "deliverables",
            )
        }
    }
}
