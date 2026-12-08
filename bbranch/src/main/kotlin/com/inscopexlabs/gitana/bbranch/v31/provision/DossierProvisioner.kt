package com.inscopexlabs.gitana.bbranch.v31.provision

import com.inscopexlabs.gitana.bbranch.delivery.GitDataCommitter
import com.inscopexlabs.gitana.bbranch.model.RepositoryRef
import com.inscopexlabs.gitana.bbranch.v31.V31
import com.inscopexlabs.gitana.bbranch.v31.contract.Btc12Contract
import com.inscopexlabs.gitana.bbranch.v31.dossier.DossierBuilder
import com.inscopexlabs.gitana.bbranch.v31.dossier.DossierTree
import com.inscopexlabs.gitana.bbranch.v31.dossier.GitTreeSha

/**
 * The result of the provisioning of a dossier.
 *
 * @property treeSha the identity of the tree of the dossier, as the provider holds it.
 * @property commitSha the identifier of the commit that carries the dossier.
 * @property paths the paths that were written.
 * @property problems the reasons why the dossier was not written.
 */
data class DossierProvisionResult(
    val treeSha: String,
    val commitSha: String,
    val paths: List<String>,
    val problems: List<String>,
)

/**
 * The provisioner of a dossier.
 *
 * The provisioner writes the dossier of a task onto the branch of the task in one commit,
 * on top of the revision that the task is based on, and reports the identity of the tree
 * that it wrote. The identity is the SHA-1 of the Git tree object of the dossier, which
 * the device computes from the content it writes and the provider holds afterwards, so
 * the freeze gate can record a number that both sides agree on.
 *
 * The commit is idempotent: the operation id carries the digest of the contract, so a
 * retry of a dossier that is already there writes nothing.
 */
class DossierProvisioner(
    private val gitHub: com.inscopexlabs.gitana.bbranch.github.BBranchGitHubPort,
    private val journal: com.inscopexlabs.gitana.bbranch.provision.OperationJournal,
) {

    /**
     * Writes the dossier of a task onto the branch of the task.
     *
     * @param repository the repository in the owner/name form.
     * @param contractText the authored contract.
     * @param files the authored files of the categories of the dossier, by their path.
     * @return the identity of the tree, the commit that carries it, or the reasons why
     *   nothing was written.
     */
    suspend fun provision(
        repository: RepositoryRef,
        contractText: String,
        files: Map<String, ByteArray>,
    ): DossierProvisionResult {
        val build = DossierBuilder().build(contractText, files)
        val tree = build.tree
        if (tree == null) {
            return DossierProvisionResult("", "", emptyList(), build.problems)
        }
        val contract = Btc12Contract.parse(contractText)
        val taskId = contract.taskId ?: return DossierProvisionResult("", "", emptyList(), listOf("The contract names no task."))
        val baseSha = contract.baseSha ?: return DossierProvisionResult("", "", emptyList(), listOf("The contract names no base revision."))

        val content = tree.files.associate { file -> file.path to file.bytes }
        val committer = GitDataCommitter(gitHub, journal)
        val commit = committer.commit(
            repository = repository,
            branch = V31.taskBranch(taskId),
            files = content,
            message = message(contract, tree),
            parentSha = baseSha,
            operationId = "dossier-" + contract.contractSha,
        )
        return DossierProvisionResult(
            treeSha = treeShaOf(tree),
            commitSha = commit.sha,
            paths = commit.paths,
            problems = emptyList(),
        )
    }

    /**
     * The identity of the tree of the dossier.
     *
     * The identity is the identity of the tree object of the dossier alone, so that it does
     * not change when the rest of the branch moves.
     */
    fun treeShaOf(tree: DossierTree): String {
        val relative = tree.files.associate { file ->
            file.path.removePrefix(V31.DOSSIER_NAMESPACE) to file.bytes
        }
        return GitTreeSha.treeSha(relative)
    }

    /** The message of the commit that carries the dossier. */
    private fun message(contract: Btc12Contract, tree: DossierTree): String {
        val lines = mutableListOf<String>()
        lines += "Add the dossier of the task " + (contract.taskId ?: "")
        lines += ""
        lines += "Build-Branch-Task: " + (contract.taskId ?: "")
        lines += "Build-Branch-Contract-SHA: " + contract.contractSha
        lines += "Build-Branch-Base-SHA: " + (contract.baseSha ?: "")
        lines += "Build-Branch-Dossier-Files: " + tree.files.size.toString()
        return lines.joinToString("\n") + "\n"
    }
}
