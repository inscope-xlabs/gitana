// bridge/core/src/main/kotlin/com/inscopexlabs/gitana/gitbridge/core/policy/ProtectedPaths.kt
package com.inscopexlabs.gitana.gitbridge.core.policy

/**
 * Standard 1 – Stage 1: basic `glob` matching on protected path patterns.
 * Standard 1 – Stage 2: rule set is injected via constructor, immutable.
 * Standard 1 – Stage 3: null/blank paths, malformed patterns and empty rule
 *                       sets are all handled explicitly.
 * Standard 2 – Stage 4: The matcher is a pure decision function: it starts no
 *                       coroutine, owns no scope and performs no IO, so it never
 *                       outlives the call that asked for a decision.
 * Standard 2 – Stage 5: The rule set is constructor-injected and immutable, and
 *                       the priority order is asserted to be independent of the
 *                       rule order
 *                       ([ProtectedPathsAndBranchRulesTest]).
 *
 * A rule's [mode] tells the caller (PolicyEngine, B5) how the matching path
 * must be treated. `ProtectedPaths` itself is a pure decision function – it
 * never performs IO and never throws.
 */
data class ProtectedPathRule(
    val pattern: String,                       // glob, repo‑relative
    val reason: String,
    val mode: ProtectionMode = ProtectionMode.REQUIRES_APPROVAL,
) {
    init {
        require(pattern.isNotBlank()) { "Protected path pattern must not be blank" }
        require(pattern.none { it.code in 0x00..0x1f || it.code == 0x7f || it == '\\' }) {
            "Protected path pattern contains invalid characters: '$pattern'"
        }
    }
}

enum class ProtectionMode {
    /** The path is explicitly permitted unless overridden by a stricter rule. */
    ALLOWED,

    /** The path may be written, but the caller must obtain approval first. */
    REQUIRES_APPROVAL,

    /** The path may never be written through the bridge. */
    BLOCKED,
    ;

    internal fun rank(): Int = when (this) {
        ALLOWED -> 0
        REQUIRES_APPROVAL -> 1
        BLOCKED -> 2
    }
}

sealed class ProtectionDecision {
    object NotProtected : ProtectionDecision()
    data class Protected(val rule: ProtectedPathRule) : ProtectionDecision()
}

class ProtectedPaths(
    rules: List<ProtectedPathRule> = DEFAULT_RULES,
    private val pathNormalizer: PathNormalizer = PathNormalizer(),
) {
    val rules: List<ProtectedPathRule> = rules.toList()

    // Pre-compile in deterministic rank/pattern order so evaluation is permutation-invariant.
    private val compiled: List<Pair<Regex, ProtectedPathRule>> =
        this.rules
            .sortedWith(
                compareByDescending<ProtectedPathRule> { it.mode.rank() }
                    .thenBy { it.pattern }
                    .thenBy { it.reason },
            )
            .map { it.pattern.toRegex() to it }

    /**
     * Evaluates [normalizedPath] (canonicalized via [PathNormalizer]) against the
     * configured rules.
     *
     * Priority is strictly monotonic and permutation-invariant:
     *   1. BLOCKED
     *   2. REQUIRES_APPROVAL
     *   3. ALLOWED
     * Any non-matching input, or any input whose winning rule is ALLOWED,
     * yields [ProtectionDecision.NotProtected]. Null, blank, or unparseable
     * paths fail closed with [ProtectionMode.BLOCKED].
     */
    fun evaluate(normalizedPath: String?): ProtectionDecision {
        if (normalizedPath.isNullOrBlank()) {
            // Stage 3: null/blank paths fail closed as BLOCKED.
            return ProtectionDecision.Protected(SAFE_FALLBACK)
        }
        val canonicalPath = when (val normalized = pathNormalizer.normalize(normalizedPath)) {
            is PathNormalizationResult.Normalized -> normalized.path
            is PathNormalizationResult.Rejected -> return ProtectionDecision.Protected(SAFE_FALLBACK)
        }

        var best: ProtectedPathRule? = null
        for ((regex, rule) in compiled) {
            if (!regex.matches(canonicalPath)) continue
            if (best == null || rule.mode.rank() > best.mode.rank()) {
                best = rule
            }
        }
        return if (best == null || best.mode == ProtectionMode.ALLOWED) {
            ProtectionDecision.NotProtected
        } else {
            ProtectionDecision.Protected(best)
        }
    }

    companion object {
        /** RTB-D15 / DV-RTB-PROTECTED-PATHS defaults. Overridable via PolicyConfig (B4). */
        val DEFAULT_RULES: List<ProtectedPathRule> = listOf(
            ProtectedPathRule(".git/**",              "Git metadata",                     ProtectionMode.BLOCKED),
            ProtectedPathRule(".gitana/**",           "Bridge policy and config files",   ProtectionMode.BLOCKED),
            ProtectedPathRule(".github/workflows/**", "CI workflow definitions",          ProtectionMode.REQUIRES_APPROVAL),
            ProtectedPathRule(".github/actions/**",   "CI action definitions",            ProtectionMode.REQUIRES_APPROVAL),
            ProtectedPathRule("CODEOWNERS",           "Code ownership file",              ProtectionMode.REQUIRES_APPROVAL),
        )

        /** Applied when a null, blank, or non-normalizable path slips through. */
        private val SAFE_FALLBACK = ProtectedPathRule(
            pattern = "**",
            reason = "Unparseable path – denying by default",
            mode = ProtectionMode.BLOCKED,
        )
    }
}

// ---------------------------------------------------------------------
// Shared glob helper – used by both ProtectedPaths and BranchRules.
// ---------------------------------------------------------------------
internal fun String.toRegex(): Regex {
    val glob = this
    val sb = StringBuilder("^")
    var i = 0
    while (i < glob.length) {
        val c = glob[i]
        when {
            c == '*' && i + 1 < glob.length && glob[i + 1] == '*' -> {
                var end = i + 2
                while (end < glob.length && glob[end] == '*') end++
                val atStart = (i == 0)
                val precededBySlash = (i > 0 && glob[i - 1] == '/')
                val atEnd = (end == glob.length)
                val followedBySlash = (end < glob.length && glob[end] == '/')

                when {
                    atStart && atEnd -> {
                        sb.append(".*")
                        i = end
                    }
                    (atStart || precededBySlash) && followedBySlash -> {
                        sb.append("(?:[^/]+/)*")
                        i = end + 1
                    }
                    precededBySlash && atEnd -> {
                        sb.append(".*")
                        i = end
                    }
                    else -> {
                        sb.append("[^/]*")
                        i = end
                    }
                }
            }
            c == '*' -> {
                sb.append("[^/]*")
                i++
            }
            c == '?' -> {
                sb.append("[^/]")
                i++
            }
            c in "\\.^$|+()[]{}" -> {
                sb.append('\\').append(c)
                i++
            }
            else -> {
                sb.append(c)
                i++
            }
        }
    }
    sb.append('$')
    return Regex(sb.toString())
}
