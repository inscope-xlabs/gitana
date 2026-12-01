// bridge/core/src/main/kotlin/com/inscopexlabs/gitana/gitbridge/core/policy/RepositoryAllowList.kt
package com.inscopexlabs.gitana.gitbridge.core.policy

import com.inscopexlabs.gitana.gitbridge.contracts.error.ErrorCode
import java.util.Locale

/**
 * Standard 1 – Stage 1: Exact canonical evaluation for allow-listed `owner/repo` records.
 * Standard 1 – Stage 2: Canonical lowercase entries are validated and deduplicated once
 *                       into an immutable set.
 * Standard 1 – Stage 3: Malformed, wildcard, ambiguous, or non-canonical identifiers fail
 *                       closed with [ErrorCode.VALIDATION_FAILED]; empty allow-lists and
 *                       unknown repositories fail closed with [ErrorCode.POLICY_DENIED].
 * Standard 2 – Stage 4: The evaluation is a pure function: it starts no coroutine, owns no
 *                       scope and blocks on nothing, so it is safe to call from the
 *                       pipeline on any dispatcher.
 * Standard 2 – Stage 5: The entries are constructor-injected and immutable, and the
 *                       canonicalization and the fail-closed behaviour are asserted
 *                       directly in tests with no Android runtime
 *                       ([RepositoryAllowListAndPolicyConfigTest]).
 *
 * Security posture: **fail-closed** (`RTB-D13`, `common.v1.json#/$defs/RepositoryFullName`).
 */
sealed class AllowListDecision {

    /** The repository is allowed to be operated on. */
    object Allowed : AllowListDecision()

    /** The repository is not allowed. [reason] is safe to surface to the caller. */
    data class Denied(
        val reason: String,
        val errorCode: ErrorCode = ErrorCode.POLICY_DENIED,
    ) : AllowListDecision()
}

/** Result of canonicalizing a repository identifier (`owner/name`) per RTB-D13. */
sealed class RepoCanonicalizationResult {
    data class Canonical(
        val canonicalName: String,
        val owner: String,
        val name: String,
    ) : RepoCanonicalizationResult()

    data class Rejected(
        val reason: String,
        val errorCode: ErrorCode = ErrorCode.VALIDATION_FAILED,
    ) : RepoCanonicalizationResult()
}

/**
 * One allow-listed canonical repository record (`owner/repo`).
 *
 * Case-equivalent forms such as `Example-Org/Sandbox` and `example-org/sandbox`
 * normalize to the same lowercase [canonicalName]. Wildcards and malformed or
 * ambiguous identifiers are rejected at construction.
 */
data class RepositoryAllowListEntry(
    val pattern: String,
    val note: String = "",
) {
    val canonicalName: String

    init {
        val result = RepositoryAllowList.canonicalize(pattern)
        require(result is RepoCanonicalizationResult.Canonical) {
            (result as RepoCanonicalizationResult.Rejected).reason
        }
        canonicalName = result.canonicalName
    }
}

class RepositoryAllowList(
    entries: List<RepositoryAllowListEntry> = emptyList(),
) {
    val entries: List<RepositoryAllowListEntry> = entries
        .distinctBy { it.canonicalName }

    val canonicalRepositories: Set<String> = this.entries
        .mapTo(LinkedHashSet(this.entries.size)) { it.canonicalName }

    fun isEmpty(): Boolean = canonicalRepositories.isEmpty()

    /**
     * Evaluates [repoFullName] against the configured canonical allow-list.
     *
     *  - Malformed, wildcard, URL, `.git`-suffixed, whitespace, or non-ASCII
     *    identifiers return [AllowListDecision.Denied] with [ErrorCode.VALIDATION_FAILED].
     *  - Valid canonical identifiers absent from the allow-list (or when the
     *    allow-list is empty) return [AllowListDecision.Denied] with [ErrorCode.POLICY_DENIED].
     */
    fun evaluate(repoFullName: String?): AllowListDecision {
        val canonical = when (val result = canonicalize(repoFullName)) {
            is RepoCanonicalizationResult.Canonical -> result.canonicalName
            is RepoCanonicalizationResult.Rejected ->
                return AllowListDecision.Denied(result.reason, result.errorCode)
        }

        if (canonicalRepositories.isEmpty()) {
            return AllowListDecision.Denied(
                reason = "Repository allow-list is empty (fail-closed)",
                errorCode = ErrorCode.POLICY_DENIED,
            )
        }

        if (canonical in canonicalRepositories) {
            return AllowListDecision.Allowed
        }

        return AllowListDecision.Denied(
            reason = "Repository '$canonical' is not present in the allow-list",
            errorCode = ErrorCode.POLICY_DENIED,
        )
    }

    companion object {
        // Matches common.v1.json#/$defs/RepositoryFullName strictly using ASCII characters.
        private val REPOSITORY_FULL_NAME_REGEX = Regex(
            "^[A-Za-z0-9][A-Za-z0-9_.-]{0,38}/[A-Za-z0-9_.-]{1,100}$",
        )

        /**
         * Canonicalizes [repoFullName] per `RTB-D13`: lowercase `owner/repo`,
         * rejecting wildcards, URLs, `.git` suffixes, dot/dot-dot names,
         * whitespace, non-ASCII characters, and any non-canonical form.
         */
        fun canonicalize(repoFullName: String?): RepoCanonicalizationResult {
            if (repoFullName.isNullOrBlank()) {
                return RepoCanonicalizationResult.Rejected("Repository name is null or blank")
            }
            if (repoFullName.any { it.isWhitespace() || it.code in 0x00..0x1f || it.code == 0x7f }) {
                return RepoCanonicalizationResult.Rejected(
                    "Repository name contains whitespace or control characters",
                )
            }
            if (!REPOSITORY_FULL_NAME_REGEX.matches(repoFullName)) {
                return RepoCanonicalizationResult.Rejected(
                    "Repository name is not a valid canonical 'owner/repo': '$repoFullName'",
                )
            }

            val slashIndex = repoFullName.indexOf('/')
            val ownerRaw = repoFullName.substring(0, slashIndex)
            val nameRaw = repoFullName.substring(slashIndex + 1)

            if (".." in ownerRaw || ".." in nameRaw || nameRaw == "." || nameRaw == "..") {
                return RepoCanonicalizationResult.Rejected(
                    "Repository name contains ambiguous dot segment: '$repoFullName'",
                )
            }
            if (nameRaw.endsWith(".git", ignoreCase = true)) {
                return RepoCanonicalizationResult.Rejected(
                    "Repository name must not include '.git' suffix: '$repoFullName'",
                )
            }

            val owner = ownerRaw.lowercase(Locale.ROOT)
            val name = nameRaw.lowercase(Locale.ROOT)
            return RepoCanonicalizationResult.Canonical(
                canonicalName = "$owner/$name",
                owner = owner,
                name = name,
            )
        }

        /**
         * Fail-closed default: an empty allow-list denies every repository.
         * Used by [PolicyConfig.default] until an operator configures approved repositories.
         */
        val EMPTY = RepositoryAllowList(emptyList())
    }
}
