// bridge/core/src/main/kotlin/com/inscopexlabs/gitana/gitbridge/core/session/SessionPlanBuilder.kt
package com.inscopexlabs.gitana.gitbridge.core.session

import com.inscopexlabs.gitana.gitbridge.contracts.error.ErrorCode
import com.inscopexlabs.gitana.gitbridge.contracts.tool.ToolOperation
import com.inscopexlabs.gitana.gitbridge.core.policy.AllowListDecision
import com.inscopexlabs.gitana.gitbridge.core.policy.BranchDecision
import com.inscopexlabs.gitana.gitbridge.core.policy.BranchProtectionLevel
import com.inscopexlabs.gitana.gitbridge.core.policy.BranchRules
import com.inscopexlabs.gitana.gitbridge.core.policy.PathNormalizationResult
import com.inscopexlabs.gitana.gitbridge.core.policy.PathNormalizer
import com.inscopexlabs.gitana.gitbridge.core.policy.PolicyConfig
import com.inscopexlabs.gitana.gitbridge.core.policy.ProtectionDecision
import com.inscopexlabs.gitana.gitbridge.core.ports.RepositoryInfo
import com.inscopexlabs.gitana.task.contract.TaskBoundary
import java.util.Locale

/** Why a plan was refused. */
enum class PlanIssueCode {
    NOT_A_REPOSITORY_TASK,
    MALFORMED_REPOSITORY,
    REPOSITORY_NOT_APPROVED,
    REPOSITORY_MISMATCH,
    REPOSITORY_NOT_PRIVATE,
    TASK_EXPIRED,
    INVALID_SLUG,
    PROTECTED_TASK_BRANCH,
    PROTECTED_TASK_DIRECTORY,
    INVALID_BASE_BRANCH,
    NO_OPERATIONS,
    OPERATION_NOT_ALLOWED,
    INVALID_STEP,
    INVALID_PATH,
    PROTECTED_PATH,
    LIMIT_OUT_OF_RANGE,
    FORBIDDEN_REQUIRED_OPERATION,
}

/** One refusal, located by [field]. [message] contains no task content. */
data class PlanIssue(
    val code: PlanIssueCode,
    val field: String,
    val message: String,
    val errorCode: ErrorCode = ErrorCode.POLICY_DENIED,
)

/** Result of [SessionPlanBuilder.build]. */
sealed class PlanBuildResult {
    data class Built(val plan: SessionPlan) : PlanBuildResult()
    data class Rejected(val issues: List<PlanIssue>) : PlanBuildResult()
}

/** Result of [SessionPlanBuilder.approvedRepository]. */
sealed class RepositoryCheck {
    /** [repository] is the lowercase `owner/name` (`RTB-D13`). */
    data class Approved(val repository: String) : RepositoryCheck()
    data class Rejected(val issue: PlanIssue) : RepositoryCheck()
}

/**
 * Standard 1 – Stage 1: derives a [SessionPlan] from a [ValidatedTask] (plan task S2).
 * Standard 1 – Stage 2: the current policy and repository facts are passed in; the builder
 *                       holds no state and performs no I/O.
 * Standard 1 – Stage 3: every rule of v2 §8.5 fails closed with a typed [PlanIssue], and all
 *                       issues found are reported together.
 * Standard 2 – Stage 4: synchronous and free of shared mutable state, so safe on any thread.
 *                       The plan it returns copies every collection it was given.
 * Standard 2 – Stage 5: rules and digest are tested directly (SessionPlanBuilderS2Test).
 */
class SessionPlanBuilder(private val pathNormalizer: PathNormalizer = PathNormalizer()) {

    /**
     * Checks the task's repository against the allow-list. Callers run this before reading the
     * repository, so that nothing is sent for an unapproved one.
     */
    fun approvedRepository(task: ValidatedTask, policy: PolicyConfig): RepositoryCheck {
        fun reject(code: PlanIssueCode, message: String, errorCode: ErrorCode = ErrorCode.POLICY_DENIED) =
            RepositoryCheck.Rejected(PlanIssue(code, "repository", message, errorCode))

        val boundary = task.contract.core.boundary as? TaskBoundary.Repository
            ?: return reject(
                PlanIssueCode.NOT_A_REPOSITORY_TASK,
                "A Session Plan needs a task bounded to one repository.",
                ErrorCode.VALIDATION_FAILED,
            )
        val name = boundary.id
        if (!REPOSITORY.matches(name) || name.substringAfter('/') in setOf(".", "..")) {
            return reject(
                PlanIssueCode.MALFORMED_REPOSITORY,
                "Expected 'owner/name'.",
                ErrorCode.VALIDATION_FAILED,
            )
        }
        val repository = name.lowercase(Locale.ROOT)
        return when (policy.repositoryAllowList.evaluate(repository)) {
            AllowListDecision.Allowed -> RepositoryCheck.Approved(repository)
            is AllowListDecision.Denied ->
                reject(PlanIssueCode.REPOSITORY_NOT_APPROVED, "The repository is not approved.")
        }
    }

    /** Builds a plan, or reports why none can be built. [nowMillis] is used for task expiry. */
    fun build(
        task: ValidatedTask,
        repository: RepositoryInfo,
        options: PlanOptions,
        policy: PolicyConfig,
        nowMillis: Long,
    ): PlanBuildResult {
        val name = when (val check = approvedRepository(task, policy)) {
            is RepositoryCheck.Approved -> check.repository
            is RepositoryCheck.Rejected -> return PlanBuildResult.Rejected(listOf(check.issue))
        }
        val core = task.contract.core
        val issues = mutableListOf<PlanIssue>()
        fun add(code: PlanIssueCode, field: String, message: String, errorCode: ErrorCode = ErrorCode.POLICY_DENIED) {
            issues += PlanIssue(code, field, message, errorCode)
        }

        if (repository.fullName.lowercase(Locale.ROOT) != name) {
            add(PlanIssueCode.REPOSITORY_MISMATCH, "repository", "Only the current repository name is accepted.")
        }
        if (!repository.isPrivate) {
            add(
                PlanIssueCode.REPOSITORY_NOT_PRIVATE,
                "repository",
                "The repository is not private.",
                ErrorCode.REPO_NOT_PRIVATE,
            )
        }

        if (core.authority.expiresAtMillis?.let { it <= nowMillis } == true) {
            add(PlanIssueCode.TASK_EXPIRED, "authority.expiresAtMillis", "The task's authority has expired.")
        }
        if (core.constraints.deadlineMillis?.let { it <= nowMillis } == true) {
            add(PlanIssueCode.TASK_EXPIRED, "constraints.deadlineMillis", "The task's deadline has passed.")
        }

        val slug = slugOf(task.taskId)
        if (slug == null) {
            add(
                PlanIssueCode.INVALID_SLUG,
                "taskId",
                "The task ID yields an empty name or one over $MAX_SLUG_LENGTH characters.",
                ErrorCode.VALIDATION_FAILED,
            )
        }
        val taskBranch = slug?.let { "agent/$it" }
        if (taskBranch != null && !isUnprotectedBranch(policy.branchRules, taskBranch)) {
            add(PlanIssueCode.PROTECTED_TASK_BRANCH, "taskBranch", "The task branch is protected.")
        }
        val taskDirectory = slug?.let { "tasks/$it" }
        if (taskDirectory != null &&
            (isProtected(policy, taskDirectory) || isProtected(policy, "$taskDirectory/$TASK_FILE"))
        ) {
            add(PlanIssueCode.PROTECTED_TASK_DIRECTORY, "taskDirectory", "The task directory is protected.")
        }

        val baseBranch = options.baseBranch ?: repository.defaultBranch
        if (!isBranchName(baseBranch) || baseBranch == taskBranch) {
            add(
                PlanIssueCode.INVALID_BASE_BRANCH,
                "baseBranch",
                "The base branch must be a valid branch name other than the task branch.",
                ErrorCode.VALIDATION_FAILED,
            )
        }

        // P1: bootstrap commits TASK.md on a new task branch, so a task that forbids write_file or
        // create_branch fails closed here before planning or bootstrap can run.
        val forbiddenRequired = listOf(ToolOperation.WRITE_FILE.wireName, ToolOperation.CREATE_BRANCH.wireName)
            .filter { it in core.authority.forbiddenOperations }
        if (forbiddenRequired.isNotEmpty()) {
            add(
                PlanIssueCode.FORBIDDEN_REQUIRED_OPERATION,
                "authority.forbiddenOperations",
                "Bootstrap requires ${forbiddenRequired.joinToString(" and ")}, which the task forbids. Edit the task to allow bootstrap.",
            )
        }

        // effectiveOperations already removes forbidden operations, so forbidden always wins.
        val permitted = AGENT_OPERATIONS.filter { it.wireName in core.authority.effectiveOperations }
        val operations = options.operations ?: permitted.toSet()
        if (!permitted.containsAll(operations)) {
            add(
                PlanIssueCode.OPERATION_NOT_ALLOWED,
                "operations",
                "An operation is not allowed by the task or is never allowed to an agent.",
            )
        }
        if (operations.isEmpty()) {
            add(PlanIssueCode.NO_OPERATIONS, "operations", "The plan allows no operation.")
        }

        val steps = options.steps
            ?: AGENT_OPERATIONS.filter { it in operations }.map { PlanStep(it) }
        if ((steps.isEmpty() && operations.isNotEmpty()) || steps.any { it.operation !in operations }) {
            add(
                PlanIssueCode.INVALID_STEP,
                "steps",
                "Steps are required and may only use the plan's operations.",
                ErrorCode.VALIDATION_FAILED,
            )
        }

        val readablePaths = mutableListOf<String>()
        val requested = options.readablePaths ?: listOfNotNull(taskDirectory)
        requested.forEachIndexed { index, raw ->
            val path = when (val result = pathNormalizer.normalize(raw)) {
                is PathNormalizationResult.Normalized -> result.path
                is PathNormalizationResult.Rejected -> null
            }
            if (path == null || !isEncodable(path)) {
                add(
                    PlanIssueCode.INVALID_PATH,
                    "readablePaths[$index]",
                    "Not a canonical repository path.",
                    ErrorCode.VALIDATION_FAILED,
                )
            } else if (isProtected(policy, path)) {
                add(PlanIssueCode.PROTECTED_PATH, "readablePaths[$index]", "The path is protected.")
            } else {
                readablePaths += path
            }
        }

        val limits = options.limits
        fun range(value: Long, min: Long, max: Long, field: String) {
            if (value < min || value > max) {
                add(
                    PlanIssueCode.LIMIT_OUT_OF_RANGE,
                    field,
                    "Must be from $min to $max.",
                    ErrorCode.VALIDATION_FAILED,
                )
            }
        }
        range(limits.maxMutations.toLong(), 0, PlanLimits.MAX_MUTATIONS.toLong(), "limits.maxMutations")
        range(limits.maxCommands.toLong(), 1, PlanLimits.MAX_COMMANDS.toLong(), "limits.maxCommands")
        range(limits.maxDraftBytes.toLong(), 1, PlanLimits.MAX_DRAFT_BYTES.toLong(), "limits.maxDraftBytes")
        range(options.lifetimeSeconds, 1, PlanLimits.MAX_LIFETIME_SECONDS, "lifetimeSeconds")

        if (issues.isNotEmpty() || slug == null) return PlanBuildResult.Rejected(issues)
        return PlanBuildResult.Built(
            SessionPlan(
                taskId = task.taskId,
                taskRevision = task.revision,
                repository = name,
                baseBranch = baseBranch,
                slug = slug,
                operations = operations,
                readablePaths = readablePaths,
                steps = steps,
                limits = limits,
                lifetimeSeconds = options.lifetimeSeconds,
                channel = options.channel,
            ),
        )
    }

    /** `RTB-D19` slug rule, or null when the result is empty or too long. */
    private fun slugOf(taskId: String): String? =
        taskId.lowercase(Locale.ROOT)
            .replace(NON_SLUG, "-")
            .trim('-')
            .takeIf { it.isNotEmpty() && it.length <= MAX_SLUG_LENGTH }

    /** A task branch must match no protecting rule and no protecting default. */
    private fun isUnprotectedBranch(rules: BranchRules, branch: String): Boolean =
        when (val decision = rules.evaluate(branch)) {
            is BranchDecision.Matched -> decision.level == BranchProtectionLevel.ALLOWED
            is BranchDecision.Default -> decision.level == BranchProtectionLevel.ALLOWED
        }

    /** With no rules and an allowing default, only a malformed name is blocked. */
    private fun isBranchName(branch: String): Boolean =
        !branch.startsWith("refs/") && isEncodable(branch) &&
            isUnprotectedBranch(BranchRules(emptyList()), branch)

    /**
     * An unpaired surrogate has no UTF-8 form: it would be digested as a replacement
     * character, so that two different plans could share one digest and one approval.
     */
    private fun isEncodable(value: String): Boolean = Charsets.UTF_8.newEncoder().canEncode(value)

    /** True when [path] is protected itself or protects what is directly beneath it. */
    private fun isProtected(policy: PolicyConfig, path: String): Boolean =
        listOf(path, "$path/_").any { policy.protectedPaths.evaluate(it) is ProtectionDecision.Protected }

    private companion object {
        const val MAX_SLUG_LENGTH = 64
        const val TASK_FILE = "TASK.md"
        val NON_SLUG = Regex("[^a-z0-9]+")

        /** `RepositoryFullName` in `common.v1.json`. */
        val REPOSITORY = Regex("[A-Za-z0-9][A-Za-z0-9_.-]{0,38}/[A-Za-z0-9_.-]{1,100}")

        /**
         * Operations an agent may ever be granted, in default step order. `create_branch` and
         * `delete_file` are denied to the agent (v2 §8.5).
         */
        val AGENT_OPERATIONS = listOf(
            ToolOperation.LIST_BRANCHES,
            ToolOperation.READ_FILE,
            ToolOperation.WRITE_FILE,
            ToolOperation.CREATE_PULL_REQUEST,
        )
    }
}
