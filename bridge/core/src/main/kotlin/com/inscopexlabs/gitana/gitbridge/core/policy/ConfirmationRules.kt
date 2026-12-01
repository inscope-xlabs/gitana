// bridge/core/src/main/kotlin/com/inscopexlabs/gitana/gitbridge/core/policy/ConfirmationRules.kt
package com.inscopexlabs.gitana.gitbridge.core.policy

import com.inscopexlabs.gitana.gitbridge.contracts.tool.ToolOperation

/**
 * Standard 1 – Stage 1: Canonical tool operation confirmation defaults aligned
 *                       with `ToolOperation.wireName` (`RTB-D05`, `RTB-34`, `RTB-35`).
 * Standard 1 – Stage 2: Rules are injected via constructor, held in an immutable map
 *                       keyed by exact wire operation name; callers receive a sealed
 *                       [ConfirmationDecision].
 * Standard 1 – Stage 3: Null, blank, and non-contract unknown operations always fail
 *                       closed as [ConfirmationDecision.Blocked] — never allowed or
 *                       merely sent for approval.
 * Standard 2 – Stage 4: The lookup is a pure function: it starts no coroutine, owns no
 *                       scope and blocks on nothing, so it is safe to call from the
 *                       pipeline on any dispatcher.
 * Standard 2 – Stage 5: The rules are constructor-injected and immutable and the
 *                       decision is a sealed type, so every level is asserted directly
 *                       in tests with no Android runtime and no network
 *                       ([PolicyEngineTest]).
 */
enum class ConfirmationLevel {
    /** Operation may proceed without any user interaction (outside session mutation rules). */
    NONE,

    /** Operation requires explicit approval from the user (via ApprovalGate, B6). */
    REQUIRED,

    /** Operation is denied outright by policy. */
    BLOCKED,
}

data class ConfirmationRule(
    val operation: String,
    val level: ConfirmationLevel,
    val reason: String = "",
) {
    init {
        require(operation.isNotBlank()) { "Operation must not be blank" }
    }
}

sealed class ConfirmationDecision {
    object Allowed : ConfirmationDecision()
    data class RequiresConfirmation(val rule: ConfirmationRule) : ConfirmationDecision()
    data class Blocked(val rule: ConfirmationRule) : ConfirmationDecision()
}

class ConfirmationRules(
    rules: List<ConfirmationRule> = DEFAULT_RULES,
    /**
     * Level applied to a valid [ToolOperation] that has no explicit entry in [rules].
     * Defaults to [ConfirmationLevel.BLOCKED] (fail-closed). Non-contract operation
     * names are always rejected as [ConfirmationDecision.Blocked] regardless of this setting.
     */
    val unknownOperationLevel: ConfirmationLevel = ConfirmationLevel.BLOCKED,
) {
    val rules: List<ConfirmationRule> = rules.toList()

    private val byOperation: Map<String, ConfirmationRule> =
        this.rules.associateBy { it.operation }

    fun evaluate(operation: String?): ConfirmationDecision {
        if (operation.isNullOrBlank()) {
            return ConfirmationDecision.Blocked(BLANK_OPERATION_RULE)
        }
        val canonicalOperation = ToolOperation.fromWireName(operation)
            ?: return ConfirmationDecision.Blocked(
                ConfirmationRule(
                    operation = operation,
                    level = ConfirmationLevel.BLOCKED,
                    reason = "Unknown operation '$operation' is not part of ToolOperation contract",
                ),
            )

        val rule = byOperation[canonicalOperation.wireName] ?: return when (unknownOperationLevel) {
            ConfirmationLevel.BLOCKED -> ConfirmationDecision.Blocked(
                ConfirmationRule(
                    operation = canonicalOperation.wireName,
                    level = ConfirmationLevel.BLOCKED,
                    reason = "Operation '${canonicalOperation.wireName}' has no configured confirmation rule (fail-closed)",
                ),
            )
            ConfirmationLevel.REQUIRED -> ConfirmationDecision.RequiresConfirmation(
                ConfirmationRule(
                    operation = canonicalOperation.wireName,
                    level = ConfirmationLevel.REQUIRED,
                    reason = "Operation '${canonicalOperation.wireName}' requires explicit confirmation",
                ),
            )
            ConfirmationLevel.NONE -> ConfirmationDecision.Allowed
        }

        return when (rule.level) {
            ConfirmationLevel.NONE -> ConfirmationDecision.Allowed
            ConfirmationLevel.REQUIRED -> ConfirmationDecision.RequiresConfirmation(rule)
            ConfirmationLevel.BLOCKED -> ConfirmationDecision.Blocked(rule)
        }
    }

    companion object {
        /**
         * Canonical confirmation defaults aligned exclusively with [ToolOperation.wireName]
         * (`RTB-D05`, `DV-RTB-CONFIRM-DELETE`, `DV-RTB-CONFIRM-PR`). Overridable via
         * `PolicyConfig` (B4/B11).
         */
        val DEFAULT_RULES: List<ConfirmationRule> = listOf(
            // Read operations – no confirmation by default.
            ConfirmationRule(ToolOperation.LIST_BRANCHES.wireName, ConfirmationLevel.NONE),
            ConfirmationRule(ToolOperation.READ_FILE.wireName, ConfirmationLevel.NONE),

            // Mutating operations – configurable defaults.
            ConfirmationRule(ToolOperation.CREATE_BRANCH.wireName, ConfirmationLevel.REQUIRED, "Creates a branch"),
            ConfirmationRule(ToolOperation.WRITE_FILE.wireName, ConfirmationLevel.REQUIRED, "Writes a file"),
            ConfirmationRule(ToolOperation.DELETE_FILE.wireName, ConfirmationLevel.REQUIRED, "Deletes a file"),
            ConfirmationRule(ToolOperation.CREATE_PULL_REQUEST.wireName, ConfirmationLevel.REQUIRED, "Creates a pull request"),
        )

        private val BLANK_OPERATION_RULE = ConfirmationRule(
            operation = "<blank>",
            level = ConfirmationLevel.BLOCKED,
            reason = "Operation must not be null or blank",
        )
    }
}
