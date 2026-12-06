package com.inscopexlabs.gitana.bbranch.delivery

import com.inscopexlabs.gitana.bbranch.contract.ContractFixtures
import com.inscopexlabs.gitana.bbranch.github.ChangedFile
import com.inscopexlabs.gitana.bbranch.github.FakeGitHubPort
import com.inscopexlabs.gitana.bbranch.model.RepositoryRef
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Standard 2, Stage 5: the effective diff of a tier A agent is covered, because both
 * tiers have to meet the same bar.
 */
class EffectiveDiffCheckerTest {

    private val provider = FakeGitHubPort()
    private val repository = RepositoryRef("acme", "widgets")

    private fun checker() = EffectiveDiffChecker(gitHub = provider)

    @Test
    fun `a change that the task declares is accepted`() = runTest {
        provider.changesAnswer = listOf(
            ChangedFile(path = "src/main/kotlin/Hello.kt", status = "added"),
        )
        provider.files["bbranch/task-abc123|src/main/kotlin/Hello.kt"] = "fun main() {}\n".toByteArray()

        val result = checker().check(
            repository = repository,
            branch = "bbranch/task-abc123",
            baseSha = "base",
            headSha = "head",
            contract = ContractFixtures.valid(),
        )

        assertTrue(result.accepted)
        assertEquals(1, result.changes.size)
    }

    @Test
    fun `a file that the task does not declare is a violation`() = runTest {
        provider.changesAnswer = listOf(
            ChangedFile(path = "outputs/result.md", status = "added"),
        )

        val result = checker().check(
            repository = repository,
            branch = "bbranch/task-abc123",
            baseSha = "base",
            headSha = "head",
            contract = ContractFixtures.valid(),
        )

        assertFalse(result.accepted)
        assertEquals(1, result.violations.size)
        assertEquals(DeliveryRejectionCode.REJECTED_PATH_UNSAFE, result.violations[0].code)
    }

    @Test
    fun `a deletion is a violation`() = runTest {
        provider.changesAnswer = listOf(
            ChangedFile(path = "src/main/kotlin/Hello.kt", status = "removed"),
        )

        val result = checker().check(
            repository = repository,
            branch = "bbranch/task-abc123",
            baseSha = "base",
            headSha = "head",
            contract = ContractFixtures.valid(),
        )

        assertFalse(result.accepted)
    }

    @Test
    fun `a rename is a violation`() = runTest {
        provider.changesAnswer = listOf(
            ChangedFile(path = "src/main/kotlin/Other.kt", status = "renamed", previousPath = "src/main/kotlin/Hello.kt"),
        )

        val result = checker().check(
            repository = repository,
            branch = "bbranch/task-abc123",
            baseSha = "base",
            headSha = "head",
            contract = ContractFixtures.valid(),
        )

        assertFalse(result.accepted)
    }

    @Test
    fun `a symlink is a violation`() = runTest {
        provider.changesAnswer = listOf(
            ChangedFile(path = "src/main/kotlin/Hello.kt", status = "added", mode = "120000"),
        )

        val result = checker().check(
            repository = repository,
            branch = "bbranch/task-abc123",
            baseSha = "base",
            headSha = "head",
            contract = ContractFixtures.valid(),
        )

        assertFalse(result.accepted)
    }

    @Test
    fun `a submodule is a violation`() = runTest {
        provider.changesAnswer = listOf(
            ChangedFile(path = "src/main/kotlin/Hello.kt", status = "added", mode = "160000"),
        )

        val result = checker().check(
            repository = repository,
            branch = "bbranch/task-abc123",
            baseSha = "base",
            headSha = "head",
            contract = ContractFixtures.valid(),
        )

        assertFalse(result.accepted)
    }
}
