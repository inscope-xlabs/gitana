// bridge/core/src/main/kotlin/com/inscopexlabs/gitana/gitbridge/core/policy/BranchRules.kt
package com.inscopexlabs.gitana.gitbridge.core.policy

/**
 * Standard 1 – Stage 1: basic glob matching on branch names.
 * Standard 1 – Stage 2: rule set and default level injected via constructor.
 * Standard 1 – Stage 3: null/blank branch, malformed patterns and empty rule
 *                       sets are all handled explicitly.
 * Standard 2 – Stage 4: The matcher is a pure decision function: it starts no
 *                       coroutine, owns no scope and performs no IO, so it never
 *                       outlives the call that asked for a decision.
 * Standard 2 – Stage 5: The rule set and the default level are
 *                       constructor-injected and immutable, and the strongest-match
 *                       order is asserted to be independent of the rule order
 *                       ([ProtectedPathsAndBranchRulesTest]).
 *
 * Semantics:
 *  - When several rules match, the *strongest* protection wins:
 *        BLOCKED > REQUIRES_APPROVAL > ALLOWED
 *  - When no rule matches, [defaultLevel] is returned (constructor arg).
 */
data class BranchRule(
    val pattern: String,                    // glob over full branch name
    val level: BranchProtectionLevel,
    val reason: String = "",
) {
    init {
        require(pattern.isNotBlank()) { "Branch pattern must not be blank" }
        require(pattern.none { it.isWhitespace() || it.code in 0x00..0x1f || it.code == 0x7f || it == '\\' }) {
            "Branch pattern contains invalid characters: '$pattern'"
        }
    }
}

enum class BranchProtectionLevel {
    ALLOWED,
    REQUIRES_APPROVAL,
    BLOCKED,
}

sealed class BranchDecision {
    data class Matched(
        val rule: BranchRule,
        val level: BranchProtectionLevel,
    ) : BranchDecision()

    data class Default(
        val level: BranchProtectionLevel,
    ) : BranchDecision()
}

class BranchRules(
    rules: List<BranchRule> = DEFAULT_RULES,
    val defaultLevel: BranchProtectionLevel = BranchProtectionLevel.ALLOWED,
) {
    val rules: List<BranchRule> = rules.toList()

    // Deterministic rank/pattern ordering makes evaluation permutation-invariant.
    private val compiled: List<Pair<Regex, BranchRule>> =
        this.rules
            .sortedWith(
                compareByDescending<BranchRule> { it.level.rank() }
                    .thenBy { it.pattern }
                    .thenBy { it.reason },
            )
            .map { it.pattern.toRegex() to it }

    fun evaluate(branch: String?): BranchDecision {
        val normalizedBranch = normalizeBranchName(branch)
            ?: return BranchDecision.Default(BranchProtectionLevel.BLOCKED)

        var best: BranchRule? = null
        for ((regex, rule) in compiled) {
            if (!regex.matches(normalizedBranch)) continue
            if (best == null || rule.level.rank() > best.level.rank()) {
                best = rule
            }
        }
        return if (best != null) {
            BranchDecision.Matched(best, best.level)
        } else {
            BranchDecision.Default(defaultLevel)
        }
    }

    private fun normalizeBranchName(branch: String?): String? {
        if (branch.isNullOrBlank() || branch.length > 255) return null
        val stripped = if (branch.startsWith(REFS_HEADS_PREFIX)) {
            branch.removePrefix(REFS_HEADS_PREFIX)
        } else {
            branch
        }
        if (!VALID_BRANCH_REF_REGEX.matches(stripped)) return null
        return stripped
    }

    private fun BranchProtectionLevel.rank(): Int = when (this) {
        BranchProtectionLevel.ALLOWED            -> 0
        BranchProtectionLevel.REQUIRES_APPROVAL  -> 1
        BranchProtectionLevel.BLOCKED            -> 2
    }

    companion object {
        private const val REFS_HEADS_PREFIX = "refs/heads/"

        // Matches git-check-ref-format rules from common.v1.json#/$defs/BranchName.
        private val VALID_BRANCH_REF_REGEX = Regex(
            "^(?!/)(?!.*//)(?!.*\\.\\.)(?!.*@\\{)(?!.*[\\x00-\\x20\\x7f~^:?*\\[\\\\])(?!.*(?:^|/)\\.)(?!.*\\.lock(?:/|$))(?!.*[/.]$)(?!@$).+$",
        )

        /** RTB-D15 / DV-RTB-PROTECTED-BRANCHES defaults. Overridable via PolicyConfig (B4). */
        val DEFAULT_RULES: List<BranchRule> = listOf(
            BranchRule("main",       BranchProtectionLevel.REQUIRES_APPROVAL, "Primary branch"),
            BranchRule("master",     BranchProtectionLevel.REQUIRES_APPROVAL, "Primary branch"),
            BranchRule("release/*",  BranchProtectionLevel.REQUIRES_APPROVAL, "Release branch"),
            BranchRule("hotfix/*",   BranchProtectionLevel.REQUIRES_APPROVAL, "Hotfix branch"),
        )
    }
}
