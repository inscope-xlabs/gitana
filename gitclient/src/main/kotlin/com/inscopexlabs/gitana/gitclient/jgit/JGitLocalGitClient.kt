package com.inscopexlabs.gitana.gitclient.jgit

import com.inscopexlabs.gitana.gitclient.CommitBase
import com.inscopexlabs.gitana.gitclient.CreateBranchRequest
import com.inscopexlabs.gitana.gitclient.CreateBranchResult
import com.inscopexlabs.gitana.gitclient.GitClientException
import com.inscopexlabs.gitana.gitclient.GitClientPort
import com.inscopexlabs.gitana.gitclient.PublishTreeRequest
import com.inscopexlabs.gitana.gitclient.PublishTreeResult
import java.io.File
import org.eclipse.jgit.api.Git
import org.eclipse.jgit.lib.Constants
import org.eclipse.jgit.lib.PersonIdent
import org.eclipse.jgit.lib.Repository
import org.eclipse.jgit.storage.file.FileRepositoryBuilder

/**
 * Local **JGit** backend: real repository under [repoRoot] (e.g. app-private files dir).
 *
 * Supports orphan-style publishes via [CommitBase.EMPTY] (`git switch --orphan` equivalent).
 * Mutates only the local repository; push remains a separate, credential-gated concern.
 */
class JGitLocalGitClient(
    private val repoRoot: File,
) : GitClientPort {

    override suspend fun createBranch(request: CreateBranchRequest): CreateBranchResult {
        openGit().use { git ->
            val repo = git.repository
            val base = repo.resolve(request.baseRef)
                ?: throw GitClientException("REF_NOT_FOUND", "Could not resolve ${request.baseRef}")
            val ref = git.branchCreate()
                .setName(request.newBranch)
                .setStartPoint(base.name)
                .call()
            return CreateBranchResult(ref = ref.name, sha = base.name)
        }
    }

    override suspend fun publishTree(request: PublishTreeRequest): PublishTreeResult {
        if (request.files.isEmpty()) {
            throw GitClientException("EMPTY_TREE", "publishTree requires at least one file")
        }
        val branch = request.branch.trim().removePrefix("refs/heads/")
        ensureRepository()
        openGit().use { git ->
            val repo = git.repository
            val ident = PersonIdent(request.authorName, request.authorEmail)
            val hasHead = repo.resolve(Constants.HEAD) != null

            when (request.base) {
                CommitBase.EMPTY -> {
                    if (hasHead) {
                        git.checkout()
                            .setOrphan(true)
                            .setName(branch)
                            .call()
                    }
                    // Brand-new repo: first commit creates history; we name the branch after commit.
                }
                CommitBase.FROM_REF -> {
                    val base = request.baseRef?.trim().orEmpty()
                    if (base.isEmpty()) {
                        throw GitClientException("BASE_REF_REQUIRED", "FROM_REF requires baseRef")
                    }
                    val start = repo.resolve(base)
                        ?: throw GitClientException("REF_NOT_FOUND", "Could not resolve $base")
                    if (repo.findRef("refs/heads/$branch") == null) {
                        git.branchCreate().setName(branch).setStartPoint(start.name).call()
                    }
                    git.checkout().setName(branch).call()
                }
            }

            for (file in request.files) {
                val relative = file.path.trimStart('/').replace('\\', '/')
                if (relative.isEmpty() || relative.contains("..")) {
                    throw GitClientException("PATH_INVALID", "Refusing path ${file.path}")
                }
                val target = File(repoRoot, relative)
                target.parentFile?.mkdirs()
                target.writeBytes(file.content)
                git.add().addFilepattern(relative).call()
            }

            val commit = git.commit()
                .setMessage(request.message)
                .setAuthor(ident)
                .setCommitter(ident)
                .call()

            if (repo.findRef("refs/heads/$branch") == null) {
                git.branchCreate().setName(branch).setStartPoint(commit).call()
            }
            // Move branch tip when we committed on orphan HEAD already named [branch].
            val branchRef = repo.findRef("refs/heads/$branch")
            if (branchRef != null && branchRef.objectId != commit) {
                git.branchCreate()
                    .setName(branch)
                    .setStartPoint(commit)
                    .setForce(true)
                    .call()
            }

            return PublishTreeResult(
                branch = branch,
                commitSha = commit.name,
                treeSha = commit.tree.name,
                ref = "refs/heads/$branch",
            )
        }
    }

    private fun ensureRepository() {
        val gitDir = File(repoRoot, ".git")
        if (!gitDir.exists()) {
            repoRoot.mkdirs()
            Git.init().setDirectory(repoRoot).call().close()
        }
    }

    private fun openGit(): Git {
        ensureRepository()
        val repository: Repository = FileRepositoryBuilder()
            .setGitDir(File(repoRoot, ".git"))
            .setWorkTree(repoRoot)
            .readEnvironment()
            .build()
        return Git(repository)
    }
}
