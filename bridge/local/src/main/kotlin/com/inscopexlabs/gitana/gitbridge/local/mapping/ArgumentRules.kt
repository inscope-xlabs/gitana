package com.inscopexlabs.gitana.gitbridge.local.mapping

/**
 * The string constraints of `common.v1.json` and `tool-contract.v1.json`. Lengths are counted in
 * code points, as JSON Schema counts them, and are checked before any pattern runs.
 *
 * Passing these is necessary, never sufficient: paths are still normalized (RTB-49) and the
 * repository, branch and operation are still decided by policy.
 */
internal object ArgumentRules {
    private const val BRANCH =
        "(?!/)(?!.*//)(?!.*\\.\\.)(?!.*@\\{)(?!.*[\\x00-\\x20\\x7f~^:?*\\[\\\\])" +
            "(?!.*(?:^|/)\\.)(?!.*\\.lock(?:/|$))(?!.*[/.]$)(?!@$).+$"

    private val REPOSITORY = Regex("^[A-Za-z0-9][A-Za-z0-9_.-]{0,38}/[A-Za-z0-9_.-]{1,100}$")
    private val BRANCH_NAME = Regex("^$BRANCH")
    private val QUALIFIED_HEAD = Regex("^[A-Za-z0-9](?:[A-Za-z0-9-]{0,37}[A-Za-z0-9])?:$BRANCH")

    fun isRepository(value: String): Boolean = REPOSITORY.matches(value)

    fun isBranchName(value: String): Boolean = hasLength(value, 1, 255) && BRANCH_NAME.matches(value)

    /** `branch` or `owner:branch`. */
    fun isPullRequestHead(value: String): Boolean =
        isBranchName(value) || (hasLength(value, 3, 295) && QUALIFIED_HEAD.matches(value))

    fun isGitRef(value: String): Boolean = hasLength(value, 1, 255) && value.none(::isControl)

    fun isRepoPath(value: String): Boolean = hasLength(value, 1, 4096) && value.none(::isControl)

    fun hasLength(value: String, min: Int, max: Int): Boolean =
        value.codePointCount(0, value.length) in min..max

    private fun isControl(c: Char): Boolean = c < ' ' || c == '\u007f'
}
