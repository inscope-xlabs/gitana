package com.inscopexlabs.gitana.bbranch.v31.github

import com.inscopexlabs.gitana.bbranch.github.FakeGitHubPort
import com.inscopexlabs.gitana.bbranch.model.RepositoryRef
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Tests of the reader of the head of the target branch, as the provider holds it.
 */
class GitHubTargetBranchReaderTest {

    private val repo = RepositoryRef("acme", "widgets")
    private val otherRepo = RepositoryRef("globex", "gadgets")
    private val head = "d444444444444444444444444444444444444444"
    private val fake = FakeGitHubPort()
    private val reader = GitHubTargetBranchReader(gitHub = fake)

    @Test
    fun `the head carries the revision, the content and the mode of every file`() = runTest {
        fake.branches["main"] = head
        fake.seedCommitFile(head, "docs/readme.md", "The readme.\n")
        fake.seedCommitFile(head, "src/main.kt", "class Main\n")

        val result = reader.head(repo, "main")

        assertEquals("main", result.branch)
        assertEquals(head, result.sha)
        assertEquals(2, result.tree.size)
        assertArrayEquals("The readme.\n".toByteArray(Charsets.UTF_8), result.tree["docs/readme.md"])
        assertEquals("100644", result.modes["src/main.kt"])
    }

    @Test
    fun `a target branch that does not exist is refused`() = runTest {
        val failure = runCatching { reader.head(repo, "main") }.exceptionOrNull()

        assertTrue(failure is IllegalStateException)
        assertTrue(failure!!.message!!.contains("does not exist"))
    }

    @Test
    fun `one reader reads target branches on distinct repositories independently`() = runTest {
        val isolated = FakeGitHubPort(isolateRepositories = true)
        val isolatedReader = GitHubTargetBranchReader(gitHub = isolated)
        val otherHead = "e555555555555555555555555555555555555555"
        isolated.seedBranch(repo, "main", head)
        isolated.seedCommitFile(repo, head, "docs/readme.md", "Widgets.\n")
        isolated.seedBranch(otherRepo, "main", otherHead)
        isolated.seedCommitFile(otherRepo, otherHead, "docs/readme.md", "Gadgets.\n")

        val first = isolatedReader.head(repo, "main")
        val second = isolatedReader.head(otherRepo, "main")

        assertEquals(head, first.sha)
        assertEquals("Widgets.\n", first.tree.getValue("docs/readme.md").toString(Charsets.UTF_8))
        assertEquals(otherHead, second.sha)
        assertEquals("Gadgets.\n", second.tree.getValue("docs/readme.md").toString(Charsets.UTF_8))
    }
}