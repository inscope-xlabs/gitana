package com.inscopexlabs.gitana.bbranch.provision

import com.inscopexlabs.gitana.bbranch.contract.BuildTaskContract
import com.inscopexlabs.gitana.bbranch.contract.ContractFixtures
import com.inscopexlabs.gitana.bbranch.contract.Deliverable
import com.inscopexlabs.gitana.bbranch.contract.InputBlock
import com.inscopexlabs.gitana.bbranch.contract.Transport
import com.inscopexlabs.gitana.bbranch.contract.TransportBlock
import com.inscopexlabs.gitana.bbranch.github.BBranchGitHubPort
import com.inscopexlabs.gitana.bbranch.github.FakeGitHubPort
import com.inscopexlabs.gitana.bbranch.github.GitHubBranch
import com.inscopexlabs.gitana.bbranch.model.RepositoryRef
import com.inscopexlabs.gitana.bbranch.task.DefaultTaskIdentityGenerator
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Standard 2, Stage 5: the provisioning is covered against the fake provider, so that the
 * branch, the files and the read back are proven without a network.
 */
class ContractProvisionerTest {

    private val provider = FakeGitHubPort()
    private val journal = InMemoryOperationJournal()

    private fun provisioner() = ContractProvisioner(
        gitHub = provider,
        journal = journal,
        identity = DefaultTaskIdentityGenerator(),
    )

    @Test
    fun `the branch is created and the task files are written onto it`() = runTest {
        val contract = ContractFixtures.valid()

        val task = provisioner().provision(contract)

        assertEquals("bbranch/task-abc123", task.branch)
        assertEquals("acme/widgets", task.repository)
        assertEquals("1111111111111111111111111111111111111111", task.baseCommitSha)
        assertEquals(contract.digest(), task.contractDigest)
        assertTrue(provider.branches.containsKey("bbranch/task-abc123"))
        assertTrue(provider.files.containsKey("bbranch/task-abc123|.bbranch/tasks/task-abc123/contract.json"))
        assertTrue(provider.files.containsKey("bbranch/task-abc123|.bbranch/tasks/task-abc123/task.json"))
        assertTrue(provider.files.containsKey("bbranch/task-abc123|.bbranch/tasks/task-abc123/TASK.md"))
    }

    @Test
    fun `the branch carries no fixed result path and no gitkeep`() = runTest {
        provisioner().provision(ContractFixtures.valid())

        val written = provider.files.keys.toList()
        assertTrue(written.none { it.contains("outputs") })
        assertTrue(written.none { it.contains(".gitkeep") })
    }

    @Test
    fun `the copy of the contract on the branch is the frozen contract`() = runTest {
        val contract = ContractFixtures.valid()

        provisioner().provision(contract)

        val copy = provider.files.getValue("bbranch/task-abc123|.bbranch/tasks/task-abc123/contract.json")
        assertEquals(contract.canonicalJson(), copy.toString(Charsets.UTF_8))
    }

    @Test
    fun `the attached inputs are written onto the branch with their digest`() = runTest {
        val contract = ContractFixtures.valid().copy(
            inputs = listOf(
                InputBlock(
                    id = "input-1",
                    path = "notes.txt",
                    mediaType = "text/plain",
                    trust = "untrusted",
                    digest = "abc",
                ),
            ),
        )

        val task = provisioner().provision(contract, mapOf("notes.txt" to "hello"))

        assertTrue(task.writtenPaths.contains(".bbranch/tasks/task-abc123/inputs/notes.txt"))
        assertEquals(
            "hello",
            provider.files.getValue("bbranch/task-abc123|.bbranch/tasks/task-abc123/inputs/notes.txt")
                .toString(Charsets.UTF_8),
        )
    }

    @Test
    fun `the provisioning does not create a second branch for the same task`() = runTest {
        val contract = ContractFixtures.valid()
        val provisioner = provisioner()

        provisioner.provision(contract)
        provisioner.provision(contract)

        assertEquals(1, provider.calls.count { it == "createBranch" })
        assertTrue(provider.branches.containsKey("bbranch/task-abc123"))
    }

    @Test
    fun `every external step carries an operation id in the journal`() = runTest {
        provisioner().provision(ContractFixtures.valid())

        val operations = journal.doneOperations()
        assertTrue(operations.contains("provision-task-abc123-branch"))
        assertTrue(operations.any { it.startsWith("provision-task-abc123-write-") })
    }

    @Test
    fun `a file that the provider changed is reported as a failure`() = runTest {
        val contract = ContractFixtures.valid()
        val provisioner = provisioner()
        provider.corruptDownloads = true

        val failure = runCatching { provisioner.provision(contract) }.exceptionOrNull()

        assertTrue(failure != null)
    }

    @Test
    fun `the checklist of the task starts with every file pending`() = runTest {
        val contract = ContractFixtures.withThreeDeliverables()

        val task = provisioner().provision(contract)

        assertEquals(3, task.deliverables.size)
        assertTrue(task.deliverables.all { it.state == "pending" })
    }

    @Test
    fun `an agent that may push gets the instructions of the branch`() = runTest {
        val contract = ContractFixtures.valid()

        val task = provisioner().provision(contract)

        assertTrue(task.prompt.contains("bbranch/task-abc123"))
        assertTrue(task.prompt.contains("src/main/kotlin/Hello.kt"))
        assertTrue(task.prompt.contains(contract.digest()))
    }

    @Test
    fun `an agent that may only reply with text gets the envelope`() = runTest {
        val contract = ContractFixtures.valid().copy(
            delivery = ContractFixtures.valid().delivery.copy(
                transport = TransportBlock(
                    allowed = listOf(Transport.STRUCTURED_TEXT_V1),
                    preferred = Transport.STRUCTURED_TEXT_V1,
                ),
                requiredArtifacts = listOf(
                    Deliverable(
                        path = "docs/notes.md",
                        mediaType = "text/markdown",
                        required = true,
                        encoding = "utf-8",
                        validation = listOf("markdown-basic"),
                        maxBytes = 131072L,
                        description = "",
                    ),
                ),
            ),
        )

        val task = provisioner().provision(contract)

        assertTrue(task.prompt.contains(AgentHandoffPromptBuilder.ENVELOPE_BEGIN))
        assertTrue(task.prompt.contains("docs/notes.md"))
        assertTrue(task.prompt.contains(contract.digest()))
    }

    @Test
    fun `the contract of the task is the one that was frozen`() = runTest {
        val contract: BuildTaskContract = ContractFixtures.withThreeDeliverables()

        val task = provisioner().provision(contract)

        assertEquals(contract.digest(), task.contractDigest)
        assertTrue(journal.pendingIntents().isEmpty())
    }

    @Test
    fun `an intent is recorded before creating the contract branch`() = runTest {
        val contract = ContractFixtures.valid()
        var intentSeenBeforeCreateBranch: OperationIntent? = null
        val port = object : BBranchGitHubPort by provider {
            override suspend fun createBranch(
                repository: RepositoryRef,
                branch: String,
                baseSha: String,
            ): GitHubBranch {
                intentSeenBeforeCreateBranch = journal.intent("provision-task-abc123-branch")
                throw IllegalStateException("createBranch failed")
            }
        }
        val failingProvisioner = ContractProvisioner(
            gitHub = port,
            journal = journal,
            identity = DefaultTaskIdentityGenerator(),
        )

        val failure = runCatching { failingProvisioner.provision(contract) }.exceptionOrNull()

        assertNotNull(failure)
        assertNotNull(intentSeenBeforeCreateBranch)
        assertEquals(OperationType.CREATE_BRANCH, intentSeenBeforeCreateBranch!!.operationType)
        assertEquals("acme/widgets", intentSeenBeforeCreateBranch!!.repository)
        assertEquals("bbranch/task-abc123", intentSeenBeforeCreateBranch!!.branch)
        assertEquals("1111111111111111111111111111111111111111", intentSeenBeforeCreateBranch!!.baseSha)
        assertFalse(journal.isDone("provision-task-abc123-branch"))
        assertEquals(listOf(intentSeenBeforeCreateBranch), journal.pendingIntents())
    }
}
