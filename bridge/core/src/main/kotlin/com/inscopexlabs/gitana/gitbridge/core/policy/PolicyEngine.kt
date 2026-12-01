// bridge/core/src/main/kotlin/com/inscopexlabs/gitana/gitbridge/core/policy/PolicyEngine.kt
package com.inscopexlabs.gitana.gitbridge.core.policy

import com.inscopexlabs.gitana.gitbridge.contracts.envelope.RequestEnvelope
import com.inscopexlabs.gitana.gitbridge.contracts.error.ErrorCode
import com.inscopexlabs.gitana.gitbridge.contracts.tool.CreateBranchArgs
import com.inscopexlabs.gitana.gitbridge.contracts.tool.CreatePullRequestArgs
import com.inscopexlabs.gitana.gitbridge.contracts.tool.DeleteFileArgs
import com.inscopexlabs.gitana.gitbridge.contracts.tool.ListBranchesArgs
import com.inscopexlabs.gitana.gitbridge.contracts.tool.ReadFileArgs
import com.inscopexlabs.gitana.gitbridge.contracts.tool.ToolArguments
import com.inscopexlabs.gitana.gitbridge.contracts.tool.ToolOperation
import com.inscopexlabs.gitana.gitbridge.contracts.tool.WriteFileArgs
import kotlinx.coroutines.CancellationException

/**
 * Standard 1 – Stage 1: Happy-path decisions for allow-listed repos, safe paths,
 *                       safe branches, and pathless operations.
 * Standard 1 – Stage 2: Enforces the deterministic 6-step B5 evaluation sequence:
 *                       1. Repository allow-list
 *                       2. Path normalization (when operation requires a path)
 *                       3. Protected branch rules
 *                       4. Protected path rules (when operation requires a path)
 *                       5. Operation permission
 *                       6. Confirmation requirement (including active-session mutations)
 * Standard 1 – Stage 3: Fail-closed handling for unapproved/malformed repos,
 *                       unknown/blank operations, mismatched operation/arguments,
 *                       missing/invalid paths on path-dependent ops, blocked branches,
 *                       blocked paths, blocked ops, and unexpected exceptions.
 * Standard 2 – Stage 4: The decision runs in the caller's scope. The engine starts no
 *                       coroutine, owns no scope and blocks on nothing, so a cancelled
 *                       request cancels the evaluation with it and the engine holds no
 *                       work of its own to leak.
 * Standard 2 – Stage 5: The configuration, the allow-list and the rules are
 *                       constructor-injected and read through the injected source, so
 *                       every branch of the six-step evaluation is driven in tests by
 *                       fakes and no GitHub or approval call is made
 *                       ([PolicyEngineTest]).
 */
interface PolicyEngine {
    /**
     * Evaluates [request] with [sessionActive] defaulting to `false`.
     * Callers inside an active task session (`RTB-D20`) should call the
     * 3-parameter overload so session mutation approval rules apply.
     */
    suspend fun evaluate(request: RequestEnvelope, canonicalPath: String?): PolicyDecision

    suspend fun evaluate(
        request: RequestEnvelope,
        canonicalPath: String?,
        sessionActive: Boolean,
    ): PolicyDecision = evaluate(request, canonicalPath)
}

data class PolicyDecision(
    val allowed: Boolean,
    val requiresApproval: Boolean = false,
    val reason: String = "",
    val errorCode: ErrorCode = ErrorCode.POLICY_DENIED,
)

class PolicyEngineImpl(
    private val configProvider: () -> PolicyConfig,
    private val pathNormalizer: PathNormalizer,
) : PolicyEngine {

    constructor(configProvider: () -> PolicyConfig) : this(configProvider, PathNormalizer())

    override suspend fun evaluate(
        request: RequestEnvelope,
        canonicalPath: String?,
    ): PolicyDecision = evaluate(request, canonicalPath, sessionActive = false)

    override suspend fun evaluate(
        request: RequestEnvelope,
        canonicalPath: String?,
        sessionActive: Boolean,
    ): PolicyDecision = try {
        evaluateInternal(request, canonicalPath, sessionActive)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        // Stage 3: policy evaluation must never crash the pipeline.
        deny(
            reason = "Policy evaluation failed: ${e.message ?: e::class.simpleName}",
            code = ErrorCode.INTERNAL,
        )
    }

    /**
     * Evaluates a raw wire operation request before/without `ToolOperation` enum binding,
     * ensuring unknown or blank wire operations always fail closed and are never allowed
     * or forwarded for approval.
     */
    fun evaluateWireOperation(
        operationWireName: String?,
        repo: String?,
        rawPath: String? = null,
        branch: String? = null,
        sessionActive: Boolean = false,
    ): PolicyDecision = try {
        val config = configProvider()

        // 1. Repository allow-list (fail-closed).
        when (val allow = config.repositoryAllowList.evaluate(repo)) {
            is AllowListDecision.Denied -> return deny(allow.reason, allow.errorCode)
            AllowListDecision.Allowed -> Unit
        }

        if (operationWireName.isNullOrBlank()) {
            return deny("Operation must not be null or blank", ErrorCode.VALIDATION_FAILED)
        }
        val operation = ToolOperation.fromWireName(operationWireName)
            ?: return deny(
                "Unknown operation '$operationWireName' is denied",
                ErrorCode.VALIDATION_FAILED,
            )

        if (operation == ToolOperation.LIST_BRANCHES && branch != null) {
            return deny(
                "Operation '${operation.wireName}' does not accept a target branch",
                ErrorCode.VALIDATION_FAILED,
            )
        }

        evaluateParsed(
            config = config,
            operation = operation,
            rawOrCanonicalPath = rawPath,
            branch = branch,
            sessionActive = sessionActive,
        )
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        deny(
            reason = "Policy evaluation failed: ${e.message ?: e::class.simpleName}",
            code = ErrorCode.INTERNAL,
        )
    }

    private fun evaluateInternal(
        request: RequestEnvelope,
        canonicalPath: String?,
        sessionActive: Boolean,
    ): PolicyDecision {
        val config = configProvider()

        // 1. Repository allow-list (fail-closed in RepositoryAllowList).
        when (val allow = config.repositoryAllowList.evaluate(request.arguments.repo)) {
            is AllowListDecision.Denied -> return deny(allow.reason, allow.errorCode)
            AllowListDecision.Allowed -> Unit
        }

        // Validate operation <-> arguments pairing and contract invariants.
        val argError = validateOperationAndArguments(request.operation, request.arguments)
        if (argError != null) {
            return deny(argError, ErrorCode.VALIDATION_FAILED)
        }

        return evaluateParsed(
            config = config,
            operation = request.operation,
            rawOrCanonicalPath = canonicalPath,
            branch = extractTargetBranch(request),
            sessionActive = sessionActive,
        )
    }

    private fun evaluateParsed(
        config: PolicyConfig,
        operation: ToolOperation,
        rawOrCanonicalPath: String?,
        branch: String?,
        sessionActive: Boolean,
    ): PolicyDecision {
        // 2. Path normalization when the operation requires a path.
        val effectivePath: String? = if (requiresPath(operation)) {
            if (rawOrCanonicalPath.isNullOrBlank()) {
                return deny("Path is required and could not be canonicalized", ErrorCode.VALIDATION_FAILED)
            }
            when (val normalized = pathNormalizer.normalize(rawOrCanonicalPath)) {
                is PathNormalizationResult.Normalized -> normalized.path
                is PathNormalizationResult.Rejected -> return deny(normalized.reason, normalized.errorCode)
            }
        } else {
            null
        }

        // 3. Protected branch rules.
        var branchRequiresApproval = false
        if (branch != null) {
            val level = when (val bd = config.branchRules.evaluate(branch)) {
                is BranchDecision.Matched -> bd.level
                is BranchDecision.Default -> bd.level
            }
            when (level) {
                BranchProtectionLevel.BLOCKED -> return deny(
                    "Branch '$branch' is blocked by policy",
                    ErrorCode.POLICY_DENIED,
                )
                BranchProtectionLevel.REQUIRES_APPROVAL -> branchRequiresApproval = true
                BranchProtectionLevel.ALLOWED -> Unit
            }
        }

        // 4. Protected paths when the operation is path-dependent.
        var pathRequiresApproval = false
        if (effectivePath != null) {
            val pathDecision = config.protectedPaths.evaluate(effectivePath)
            if (pathDecision is ProtectionDecision.Protected) {
                when (pathDecision.rule.mode) {
                    ProtectionMode.BLOCKED -> return deny(
                        "Path '$effectivePath' is blocked: ${pathDecision.rule.reason}",
                        ErrorCode.POLICY_DENIED,
                    )
                    ProtectionMode.REQUIRES_APPROVAL -> pathRequiresApproval = true
                    ProtectionMode.ALLOWED -> Unit
                }
            }
        }

        // 5. Operation permission (blocked/unknown operations denied before approval gating).
        val confirmation = config.confirmationRules.evaluate(operation.wireName)
        if (confirmation is ConfirmationDecision.Blocked) {
            return deny(
                "Operation '${operation.wireName}' is blocked: ${confirmation.rule.reason}",
                ErrorCode.POLICY_DENIED,
            )
        }

        // 6. Confirmation requirement (operation rules + path + branch + active session mutations).
        val operationRequiresApproval = confirmation is ConfirmationDecision.RequiresConfirmation
        val sessionRequiresApproval = sessionActive && operation.mutating
        val requiresApproval =
            operationRequiresApproval || pathRequiresApproval || branchRequiresApproval || sessionRequiresApproval

        return if (requiresApproval) {
            PolicyDecision(
                allowed = true,
                requiresApproval = true,
                reason = reasonForApproval(
                    operationRequiresApproval = operationRequiresApproval,
                    pathRequiresApproval = pathRequiresApproval,
                    branchRequiresApproval = branchRequiresApproval,
                    sessionRequiresApproval = sessionRequiresApproval,
                ),
            )
        } else {
            PolicyDecision(allowed = true, requiresApproval = false)
        }
    }

    private fun validateOperationAndArguments(
        operation: ToolOperation,
        arguments: ToolArguments,
    ): String? = when (operation) {
        ToolOperation.LIST_BRANCHES -> when (arguments) {
            !is ListBranchesArgs ->
                "Arguments '${arguments::class.simpleName}' are incompatible with operation '${operation.wireName}'"
            else -> {
                val page = arguments.page
                val perPage = arguments.perPage
                when {
                    page != null && page < 1 -> "list_branches page must be >= 1"
                    perPage != null && perPage !in 1..100 -> "list_branches per_page must be in 1..100"
                    else -> null
                }
            }
        }

        ToolOperation.CREATE_BRANCH -> when (arguments) {
            !is CreateBranchArgs ->
                "Arguments '${arguments::class.simpleName}' are incompatible with operation '${operation.wireName}'"
            else -> when {
                !isValidBranchName(arguments.base) ->
                    "Invalid base branch '${arguments.base}' for create_branch"
                else -> null
            }
        }

        ToolOperation.READ_FILE -> if (arguments !is ReadFileArgs) {
            "Arguments '${arguments::class.simpleName}' are incompatible with operation '${operation.wireName}'"
        } else {
            null
        }

        ToolOperation.WRITE_FILE -> when (arguments) {
            !is WriteFileArgs ->
                "Arguments '${arguments::class.simpleName}' are incompatible with operation '${operation.wireName}'"
            else -> if (arguments.message.isBlank()) {
                "Commit message must not be blank for write_file"
            } else {
                null
            }
        }

        ToolOperation.DELETE_FILE -> when (arguments) {
            !is DeleteFileArgs ->
                "Arguments '${arguments::class.simpleName}' are incompatible with operation '${operation.wireName}'"
            else -> if (arguments.message.isBlank()) {
                "Commit message must not be blank for delete_file"
            } else {
                null
            }
        }

        ToolOperation.CREATE_PULL_REQUEST -> when (arguments) {
            !is CreatePullRequestArgs ->
                "Arguments '${arguments::class.simpleName}' are incompatible with operation '${operation.wireName}'"
            else -> when {
                arguments.title.isBlank() -> "Pull request title must not be blank"
                !isValidPullRequestHead(arguments.head) ->
                    "Invalid pull request head '${arguments.head}'"
                else -> null
            }
        }
    }

    private fun extractTargetBranch(request: RequestEnvelope): String? = when (val args = request.arguments) {
        is ReadFileArgs -> args.ref
        is WriteFileArgs -> args.branch
        is DeleteFileArgs -> args.branch
        is CreateBranchArgs -> args.newBranch
        is CreatePullRequestArgs -> args.base
        is ListBranchesArgs -> null
    }

    private fun deny(reason: String, code: ErrorCode) = PolicyDecision(
        allowed = false,
        requiresApproval = false,
        reason = reason,
        errorCode = code,
    )

    private fun reasonForApproval(
        operationRequiresApproval: Boolean,
        pathRequiresApproval: Boolean,
        branchRequiresApproval: Boolean,
        sessionRequiresApproval: Boolean,
    ): String = buildList {
        if (operationRequiresApproval) add("operation requires confirmation")
        if (pathRequiresApproval) add("protected path requires approval")
        if (branchRequiresApproval) add("branch requires approval")
        if (sessionRequiresApproval) add("active session requires approval for mutations")
    }.joinToString("; ")

    companion object {
        private val VALID_BRANCH_REGEX = Regex(
            "^(?!/)(?!.*//)(?!.*\\.\\.)(?!.*@\\{)(?!.*[\\x00-\\x20\\x7f~^:?*\\[\\\\])(?!.*(?:^|/)\\.)(?!.*\\.lock(?:/|$))(?!.*[/.]$)(?!@$).+$",
        )
        private val QUALIFIED_PR_HEAD_REGEX = Regex(
            "^[A-Za-z0-9](?:[A-Za-z0-9-]{0,37}[A-Za-z0-9])?:(?!/)(?!.*//)(?!.*\\.\\.)(?!.*@\\{)(?!.*[\\x00-\\x20\\x7f~^:?*\\[\\\\])(?!.*(?:^|/)\\.)(?!.*\\.lock(?:/|$))(?!.*[/.]$)(?!@$).+$",
        )

        /** True only for operations that operate on a repository file path. */
        fun requiresPath(operation: ToolOperation): Boolean = when (operation) {
            ToolOperation.READ_FILE,
            ToolOperation.WRITE_FILE,
            ToolOperation.DELETE_FILE -> true

            ToolOperation.LIST_BRANCHES,
            ToolOperation.CREATE_BRANCH,
            ToolOperation.CREATE_PULL_REQUEST -> false
        }

        private fun isValidBranchName(branch: String): Boolean {
            if (branch.isBlank() || branch.length > 255) return false
            val stripped = branch.removePrefix("refs/heads/")
            return VALID_BRANCH_REGEX.matches(stripped)
        }

        private fun isValidPullRequestHead(head: String): Boolean {
            if (head.isBlank() || head.length > 295) return false
            return VALID_BRANCH_REGEX.matches(head) || QUALIFIED_PR_HEAD_REGEX.matches(head)
        }
    }
}
