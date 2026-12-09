package com.inscopexlabs.gitana.bbranch.v31.github

import com.inscopexlabs.gitana.bbranch.contract.PathPolicy
import com.inscopexlabs.gitana.bbranch.github.BBranchGitHubPort
import com.inscopexlabs.gitana.bbranch.github.GitHubTreeEntry
import com.inscopexlabs.gitana.bbranch.model.RepositoryRef

/**
 * The limits that the reading of a tree obeys.
 *
 * The limits are not a tuning knob: they are the point at which the reading of a tree
 * fails closed. A tree that is too large is refused, never truncated, because a part of a
 * tree that is read as if it were the whole tree is a wrong answer that looks right.
 *
 * @property maxEntries the number of entries a tree may hold.
 * @property maxFileBytes the size of a single file.
 * @property maxTotalBytes the size of the whole tree.
 * @property maxPathLength the length of a path.
 * @property maxDepth the number of segments of a path.
 */
data class GitHubTreeLimits(
    val maxEntries: Int = 2_000,
    val maxFileBytes: Long = 1_048_576,
    val maxTotalBytes: Long = 16_777_216,
    val maxPathLength: Int = PathPolicy.MAX_PATH_LENGTH,
    val maxDepth: Int = 32,
)

/**
 * The tree of a commit, with the mode of every file.
 *
 * @property tree the content of every regular file, by its path.
 * @property modes the mode of every regular file, by its path.
 */
data class GitHubTreeSnapshot(
    val tree: Map<String, ByteArray>,
    val modes: Map<String, String>,
)

/**
 * The reader of the tree of a commit, through the Git Data API.
 *
 * The reader refuses a symlink and a submodule, because the addendum forbids them in the
 * tree of a task, and it refuses a tree that is too large, because a tree that is read in
 * part is not the tree of the commit. Every limit fails the reading; none of them trims
 * the answer.
 *
 * @property gitHub the provider port.
 * @property limits the limits that the reading obeys.
 */
class GitHubTreeReader(
    private val gitHub: BBranchGitHubPort,
    private val limits: GitHubTreeLimits = GitHubTreeLimits(),
) {

    /**
     * Reads the tree of a commit.
     *
     * @param repository the repository in the owner/name form.
     * @param commitSha the commit whose tree is read.
     * @return the content and the mode of every regular file of the tree.
     */
    suspend fun read(repository: RepositoryRef, commitSha: String): GitHubTreeSnapshot {
        val entries = gitHub.readTreeAtCommit(repository, commitSha)
        if (entries.size > limits.maxEntries) {
            throw IllegalStateException(
                "The tree of the commit " + commitSha + " holds " + entries.size +
                    " entries, which is more than the limit of " + limits.maxEntries + ".",
            )
        }
        val blobs = mutableListOf<GitHubTreeEntry>()
        var total = 0L
        for (entry in entries) {
            if (entry.type == "tree") {
                continue
            }
            if (entry.type == "commit" || entry.mode == SUBMODULE_MODE) {
                throw IllegalStateException(
                    "The path " + entry.path + " is a submodule, which the POC refuses.",
                )
            }
            if (entry.mode == SYMLINK_MODE) {
                throw IllegalStateException(
                    "The path " + entry.path + " is a symlink, which the POC refuses.",
                )
            }
            if (entry.path.length > limits.maxPathLength) {
                throw IllegalStateException(
                    "The path " + entry.path + " is longer than the limit of " +
                        limits.maxPathLength + " characters.",
                )
            }
            val depth = entry.path.split("/").count { segment -> segment.isNotEmpty() }
            if (depth > limits.maxDepth) {
                throw IllegalStateException(
                    "The path " + entry.path + " is deeper than the limit of " + limits.maxDepth + ".",
                )
            }
            if (entry.sizeBytes > limits.maxFileBytes) {
                throw IllegalStateException(
                    "The file " + entry.path + " holds " + entry.sizeBytes +
                        " bytes, which is more than the limit of " + limits.maxFileBytes + ".",
                )
            }
            total += entry.sizeBytes
            if (total > limits.maxTotalBytes) {
                throw IllegalStateException(
                    "The tree of the commit " + commitSha + " holds more than the limit of " +
                        limits.maxTotalBytes + " bytes.",
                )
            }
            blobs += entry
        }
        val tree = linkedMapOf<String, ByteArray>()
        val modes = linkedMapOf<String, String>()
        for (entry in blobs) {
            val bytes = gitHub.readFileAtCommit(repository, commitSha, entry.path)
                ?: throw IllegalStateException(
                    "The path " + entry.path + " is in the tree of the commit " + commitSha +
                        " but its content could not be read.",
                )
            if (bytes.size.toLong() > limits.maxFileBytes) {
                throw IllegalStateException(
                    "The file " + entry.path + " holds " + bytes.size +
                        " bytes, which is more than the limit of " + limits.maxFileBytes + ".",
                )
            }
            tree[entry.path] = bytes
            modes[entry.path] = entry.mode
        }
        return GitHubTreeSnapshot(tree = tree, modes = modes)
    }

    companion object {

        /** The mode of a symlink. */
        const val SYMLINK_MODE: String = "120000"

        /** The mode of a submodule. */
        const val SUBMODULE_MODE: String = "160000"
    }
}
