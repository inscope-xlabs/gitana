package com.inscopexlabs.gitana.gitclient

/**
 * A single path to publish. [content] is the raw file bytes (never log these).
 */
data class StagedFile(
    val path: String,
    val content: ByteArray,
    /** Git mode: 100644 file, 100755 executable, 120000 symlink. */
    val mode: String = "100644",
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is StagedFile) return false
        return path == other.path && mode == other.mode && content.contentEquals(other.content)
    }

    override fun hashCode(): Int {
        var result = path.hashCode()
        result = 31 * result + content.contentHashCode()
        result = 31 * result + mode.hashCode()
        return result
    }

    override fun toString(): String =
        "StagedFile(path=$path, mode=$mode, content=<${content.size} bytes>)"
}

/**
 * How the new commit relates to existing history.
 */
enum class CommitBase {
    /** Commit has no parents (orphan / asset-branch style). */
    EMPTY,

    /** Commit's tree replaces the tip of [PublishTreeRequest.baseRef] (parent = that tip). */
    FROM_REF,
}

/**
 * Publish many paths as a single commit on [branch].
 *
 * @property repository owner/name for remote backends; ignored by pure-local if not pushing.
 * @property branch branch name without refs/heads/ prefix.
 * @property message commit message.
 * @property files paths relative to repo root (no leading slash).
 * @property base when [CommitBase.FROM_REF], [baseRef] is required.
 * @property baseRef branch, tag, or SHA used as parent when [base] is [CommitBase.FROM_REF].
 * @property authorName optional author; backends may supply a default.
 * @property authorEmail optional author email.
 */
data class PublishTreeRequest(
    val repository: String,
    val branch: String,
    val message: String,
    val files: List<StagedFile>,
    val base: CommitBase = CommitBase.EMPTY,
    val baseRef: String? = null,
    val authorName: String = "Gitana",
    val authorEmail: String = "gitana@local",
)

data class PublishTreeResult(
    val branch: String,
    val commitSha: String,
    val treeSha: String,
    val ref: String,
)

data class CreateBranchRequest(
    val repository: String,
    val newBranch: String,
    /** Existing branch/tag/SHA to point at. Required unless creating an empty orphan via publish. */
    val baseRef: String,
)

data class CreateBranchResult(
    val ref: String,
    val sha: String,
)
