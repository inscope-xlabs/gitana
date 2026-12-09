package com.inscopexlabs.gitana.bbranch.v31.github

import com.inscopexlabs.gitana.bbranch.github.FakeGitHubPort
import com.inscopexlabs.gitana.bbranch.github.GitHubProviderException
import com.inscopexlabs.gitana.bbranch.github.GitHubTreeEntry
import com.inscopexlabs.gitana.bbranch.model.RepositoryRef
import com.inscopexlabs.gitana.bbranch.v31.V31
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Tests of the reader of the head of a task branch, as the provider holds it.
 */
class GitHubTaskHeadReaderTest {

    private val taskId = "task-k9m2p4q7x1"
    private val branch = V31.taskBranch(taskId)
    private val head = "a52053232509f76c875eb3d2733c639f3e340319"

    private val fake = FakeGitHubPort()
    private val binding = RepositoryBinding().apply { bind(RepositoryRef("acme", "widgets")) }
    private val reader = GitHubTaskHeadReader(gitHub = fake, repository = binding)

    private fun seedTree() {
        fake.branches[branch] = head
        fake.seedCommitFile(head, "docs/readme.md", "The readme.\n")
        fake.seedCommitFile(head, "src/main.kt", "class Main\n")
    }

    @Test
    fun `the head carries the revision and the content of every file of the tree`() = runTest {
        seedTree()

        val result = reader.head(taskId)

        assertEquals(head, result.sha)
        assertEquals(2, result.tree.size)
        assertArrayEquals("The readme.\n".toByteArray(Charsets.UTF_8), result.tree["docs/readme.md"])
        assertArrayEquals("class Main\n".toByteArray(Charsets.UTF_8), result.tree["src/main.kt"])
    }

    @Test
    fun `a branch that does not exist is refused`() = runTest {
        val failure = runCatching { reader.head(taskId) }.exceptionOrNull()

        assertTrue(failure is IllegalStateException)
        assertTrue(failure!!.message!!.contains("does not exist"))
    }

    @Test
    fun `a symlink in the tree is refused`() = runTest {
        seedTree()
        fake.extraTreeEntries[head] = mutableListOf(
            GitHubTreeEntry(path = "link", mode = "120000", type = "blob", sha = "blob-1", sizeBytes = 0),
        )

        val failure = runCatching { reader.head(taskId) }.exceptionOrNull()

        assertTrue(failure is IllegalStateException)
        assertTrue(failure!!.message!!.contains("symlink"))
    }

    @Test
    fun `a submodule in the tree is refused`() = runTest {
        seedTree()
        fake.extraTreeEntries[head] = mutableListOf(
            GitHubTreeEntry(path = "vendor", mode = "160000", type = "commit", sha = "c1", sizeBytes = 0),
        )

        val failure = runCatching { reader.head(taskId) }.exceptionOrNull()

        assertTrue(failure is IllegalStateException)
        assertTrue(failure!!.message!!.contains("submodule"))
    }

    @Test
    fun `a tree with more entries than the limit is refused and not trimmed`() = runTest {
        seedTree()
        val limited = GitHubTaskHeadReader(
            gitHub = fake,
            repository = binding,
            treeReader = GitHubTreeReader(fake, GitHubTreeLimits(maxEntries = 1)),
        )

        val failure = runCatching { limited.head(taskId) }.exceptionOrNull()

        assertTrue(failure is IllegalStateException)
        assertTrue(failure!!.message!!.contains("more than the limit"))
    }

    @Test
    fun `a file that is larger than the limit is refused before it is read`() = runTest {
        seedTree()
        val limited = GitHubTaskHeadReader(
            gitHub = fake,
            repository = binding,
            treeReader = GitHubTreeReader(fake, GitHubTreeLimits(maxFileBytes = 4)),
        )

        val failure = runCatching { limited.head(taskId) }.exceptionOrNull()

        assertTrue(failure is IllegalStateException)
        assertTrue(failure!!.message!!.contains("more than the limit"))
    }

    @Test
    fun `a tree that the provider truncated is refused`() = runTest {
        seedTree()
        fake.truncateTree = true

        val failure = runCatching { reader.head(taskId) }.exceptionOrNull()

        assertTrue(failure is GitHubProviderException)
    }

    @Test
    fun `an adapter without a bound repository refuses`() = runTest {
        val unbound = GitHubTaskHeadReader(gitHub = fake, repository = RepositoryBinding())

        val failure = runCatching { unbound.head(taskId) }.exceptionOrNull()

        assertTrue(failure is IllegalStateException)
        assertTrue(failure!!.message!!.contains("No repository is bound"))
    }
}