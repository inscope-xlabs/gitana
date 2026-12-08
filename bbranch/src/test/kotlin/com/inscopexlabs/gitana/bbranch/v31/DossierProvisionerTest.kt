package com.inscopexlabs.gitana.bbranch.v31

import com.inscopexlabs.gitana.bbranch.github.InMemoryGitHubPort
import com.inscopexlabs.gitana.bbranch.model.RepositoryRef
import com.inscopexlabs.gitana.bbranch.provision.InMemoryOperationJournal
import com.inscopexlabs.gitana.bbranch.v31.dossier.GitTreeSha
import com.inscopexlabs.gitana.bbranch.v31.provision.DossierProvisioner
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The tests of the provisioner of a dossier.
 */
class DossierProvisionerTest {

    private val repository = RepositoryRef("inscope-xlabs", "gitana")

    @Test
    fun `the dossier is written onto the branch of the task`() = runBlocking {
        val port = InMemoryGitHubPort()
        val provisioner = DossierProvisioner(port, InMemoryOperationJournal())
        val result = provisioner.provision(
            repository = repository,
            contractText = V31Fixture.contractText(),
            files = V31Fixture.dossierContent(),
        )
        assertEquals(emptyList<String>(), result.problems)
        assertEquals(40, result.treeSha.length)
        assertTrue(result.commitSha.isNotEmpty())
        assertTrue(result.paths.contains(V31.CONTRACT_PATH))
        assertEquals(result.commitSha, port.readBranchHead(repository, V31Fixture.BRANCH))
    }

    @Test
    fun `a draft that disagrees with the contract is refused`() = runBlocking {
        val port = InMemoryGitHubPort()
        val provisioner = DossierProvisioner(port, InMemoryOperationJournal())
        val files = V31Fixture.dossierContent().toMutableMap()
        files[".build-branch/dossier/spec/spec.md"] = "changed\n".toByteArray(Charsets.UTF_8)
        val result = provisioner.provision(
            repository = repository,
            contractText = V31Fixture.contractText(),
            files = files,
        )
        assertTrue(result.problems.isNotEmpty())
        assertEquals("", result.commitSha)
    }

    @Test
    fun `the identity of the tree follows the content`() {
        val files = mapOf("a.md" to "one\n".toByteArray(Charsets.UTF_8))
        val other = mapOf("a.md" to "two\n".toByteArray(Charsets.UTF_8))
        assertEquals(40, GitTreeSha.treeSha(files).length)
        assertTrue(GitTreeSha.treeSha(files) != GitTreeSha.treeSha(other))
        assertEquals(GitTreeSha.treeSha(files), GitTreeSha.treeSha(files))
    }

    @Test
    fun `the identity of a blob follows the content`() {
        val one = GitTreeSha.blobSha("one\n".toByteArray(Charsets.UTF_8))
        assertEquals(40, one.length)
        assertTrue(one != GitTreeSha.blobSha("two\n".toByteArray(Charsets.UTF_8)))
    }
}
