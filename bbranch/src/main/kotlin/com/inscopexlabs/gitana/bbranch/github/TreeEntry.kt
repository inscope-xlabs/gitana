package com.inscopexlabs.gitana.bbranch.github

/**
 * One entry of a tree that is written through the Git Data API.
 *
 * @property path the repository relative path of the entry.
 * @property mode the mode of the entry; "100644" for a regular file.
 * @property type the type of the entry; "blob" for a file.
 * @property sha the identifier of the blob, or null to delete the path from the base tree.
 */
data class TreeEntry(
    val path: String,
    val mode: String,
    val type: String,
    val sha: String?,
)

/**
 * Commit metadata read back from the provider's Git Data API.
 *
 * @property sha the commit identifier.
 * @property treeSha the tree identifier the commit points at.
 * @property parents the parent commit identifiers of this commit.
 */
data class GitHubCommitInfo(
    val sha: String,
    val treeSha: String,
    val parents: List<String>,
)

/**
 * One change of a file between two commits.
 *
 * @property path the repository relative path of the file.
 * @property status what happened to the file; added, modified, removed or renamed.
 * @property previousPath the path the file had before, when it was renamed.
 * @property mode the mode of the entry; a symlink is "120000" and a submodule is "160000".
 */
data class ChangedFile(
    val path: String,
    val status: String,
    val previousPath: String? = null,
    val mode: String = "100644",
)
