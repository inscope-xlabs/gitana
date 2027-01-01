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
import com.inscopexlabs.gitana.bbranch.github.GitHubFileEntry
import com.inscopexlabs.gitana.bbranch.model.RepositoryRef
import com.inscopexlabs.gitana.bbranch.task.DefaultTaskIdentityGenerator
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException

/**
 * Standard 2, Stage 5: the provisioning is covered against the fake provider, so that the
 * branch, the files and the read back are proven without a network.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ContractProvisionerTest {

    @get:Rule
    val temporaryFolder = TemporaryFolder()

    private val provider = FakeGitHubPort()
    private val journal = InMemoryOperationJournal()

    private fun provisioner() = ContractProvisioner(
        gitHub = provider,
        journal = journal,
        identity = DefaultTaskIdentityGenerator(),
    )

    @Test
    fun `every journalled step announces its intent first`() = runTest {
        val strict = IntentFirstJournal()

        ContractProvisioner(provider, strict, DefaultTaskIdentityGenerator())
            .provision(ContractFixtures.valid())

        assertTrue(strict.doneOperations().isNotEmpty())
    }

    @Test
    fun `adopting an existing branch announces its intent first`() = runTest {
        val strict = IntentFirstJournal()
        provider.branches["bbranch/task-abc123"] = "1111111111111111111111111111111111111111"

        ContractProvisioner(provider, strict, DefaultTaskIdentityGenerator())
            .provision(ContractFixtures.valid())

        assertTrue(strict.isDone("provision-task-abc123-branch"))
    }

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
    fun `the branch carries the agent instructions and the handoff links the commit that holds them`() = runTest {
        val path = ".bbranch/tasks/task-abc123/AGENTS.md"

        val task = provisioner().provision(ContractFixtures.valid())

        assertTrue(task.writtenPaths.contains(path))
        assertEquals(
            TaskFileRenderer.renderAgentsMarkdown(),
            provider.files.getValue("bbranch/task-abc123|" + path).toString(Charsets.UTF_8),
        )
        assertTrue(
            task.prompt.contains(
                "https://raw.githubusercontent.com/acme/widgets/" + task.branchHeadSha + "/" + path,
            ),
        )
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

    @Test
    fun `an existing branch pointing at the base sha is verified and adopted`() = runTest {
        val contract = ContractFixtures.valid()
        val repository = RepositoryRef("acme", "widgets")
        provider.seedBranch(repository, "bbranch/task-abc123", contract.repository.baseRevision)

        val task = provisioner().provision(contract)

        assertEquals(0, provider.calls.count { it == "createBranch" })
        assertEquals("bbranch/task-abc123", task.branch)
        assertTrue(journal.isDone("provision-task-abc123-branch"))
        assertTrue(provider.files.containsKey("bbranch/task-abc123|.bbranch/tasks/task-abc123/contract.json"))
        assertTrue(provider.files.containsKey("bbranch/task-abc123|.bbranch/tasks/task-abc123/TASK.md"))
    }

    @Test
    fun `a foreign branch with a different head is refused and left untouched`() = runTest {
        val contract = ContractFixtures.valid()
        val repository = RepositoryRef("acme", "widgets")
        val foreignSha = "9999999999999999999999999999999999999999"
        provider.seedBranch(repository, "bbranch/task-abc123", foreignSha)
        provider.files["bbranch/task-abc123|README.md"] = "foreign work".toByteArray(Charsets.UTF_8)

        val failure = runCatching { provisioner().provision(contract) }.exceptionOrNull()

        assertNotNull(failure)
        assertTrue(failure!!.message!!.contains("not recorded in the operation journal"))
        assertEquals(0, provider.calls.count { it == "createBranch" })
        assertEquals(0, provider.calls.count { it == "writeFile" })
        assertEquals(foreignSha, provider.branchHead(repository, "bbranch/task-abc123"))
        assertEquals("foreign work", provider.files["bbranch/task-abc123|README.md"]!!.toString(Charsets.UTF_8))
        assertFalse(provider.files.containsKey("bbranch/task-abc123|.bbranch/tasks/task-abc123/contract.json"))
        assertFalse(journal.isDone("provision-task-abc123-branch"))
    }

    @Test
    fun `partial provisioning resumes across restarts when every commit above base is in the journal`() = runTest {
        val contract = ContractFixtures.valid()
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val fileJournal = FileOperationJournal(temporaryFolder.root, dispatcher)
        var failTaskMd = true
        val port = object : BBranchGitHubPort by provider {
            override suspend fun writeFile(
                repository: RepositoryRef,
                branch: String,
                path: String,
                content: String,
            ): GitHubFileEntry {
                if (failTaskMd && path.endsWith("/TASK.md")) {
                    throw IOException("interrupted before writing TASK.md")
                }
                return provider.writeFile(repository, branch, path, content)
            }
        }
        val firstRun = ContractProvisioner(
            gitHub = port,
            journal = fileJournal,
            identity = DefaultTaskIdentityGenerator(),
        )

        val firstFailure = runCatching { firstRun.provision(contract) }.exceptionOrNull()
        assertNotNull(firstFailure)
        val intermediateHead = provider.branchHead(RepositoryRef("acme", "widgets"), "bbranch/task-abc123")
        assertNotNull(intermediateHead)
        assertTrue(intermediateHead != contract.repository.baseRevision)
        assertEquals(2, provider.calls.count { it == "writeFile" })

        failTaskMd = false
        val resumedJournal = FileOperationJournal(temporaryFolder.root, dispatcher)
        val secondRun = ContractProvisioner(
            gitHub = port,
            journal = resumedJournal,
            identity = DefaultTaskIdentityGenerator(),
        )

        val resumedTask = secondRun.provision(contract)

        assertEquals(1, provider.calls.count { it == "createBranch" })
        assertEquals(7, provider.calls.count { it == "writeFile" })
        assertTrue(resumedTask.branchHeadSha != intermediateHead)
        assertTrue(provider.files.containsKey("bbranch/task-abc123|.bbranch/tasks/task-abc123/TASK.md"))
        assertTrue(resumedJournal.isDone("provision-task-abc123-branch"))
    }

    @Test
    fun `a write that landed before it was recorded is adopted on retry`() = runTest {
        val contract = ContractFixtures.valid()
        var interrupt = true
        val port = object : BBranchGitHubPort by provider {
            override suspend fun writeFile(
                repository: RepositoryRef,
                branch: String,
                path: String,
                content: String,
            ): GitHubFileEntry {
                val entry = provider.writeFile(repository, branch, path, content)
                if (interrupt && path.endsWith("/TASK.md")) {
                    throw IOException("the process ended after the write and before the record")
                }
                return entry
            }
        }
        val provisioner = ContractProvisioner(port, journal, DefaultTaskIdentityGenerator())
        assertNotNull(runCatching { provisioner.provision(contract) }.exceptionOrNull())
        interrupt = false

        val task = provisioner.provision(contract)

        assertEquals("bbranch/task-abc123", task.branch)
        assertEquals(1, provider.calls.count { it == "createBranch" })
        assertEquals(7, provider.calls.count { it == "writeFile" })
    }

    @Test
    fun `an interrupted write with different content is not adopted`() = runTest {
        val contract = ContractFixtures.valid()
        var interrupt = true
        val port = object : BBranchGitHubPort by provider {
            override suspend fun writeFile(
                repository: RepositoryRef,
                branch: String,
                path: String,
                content: String,
            ): GitHubFileEntry {
                if (interrupt && path.endsWith("/TASK.md")) {
                    provider.writeFile(repository, branch, path, "someone else wrote this")
                    throw IOException("interrupted")
                }
                return provider.writeFile(repository, branch, path, content)
            }
        }
        val provisioner = ContractProvisioner(port, journal, DefaultTaskIdentityGenerator())
        assertNotNull(runCatching { provisioner.provision(contract) }.exceptionOrNull())
        interrupt = false

        val failure = runCatching { provisioner.provision(contract) }.exceptionOrNull()

        assertTrue(failure is IllegalStateException)
    }

    @Test
    fun `resuming fails when an unrecorded commit was added above the journaled commits`() = runTest {
        val contract = ContractFixtures.valid()
        val repository = RepositoryRef("acme", "widgets")
        var failTaskJson = true
        val port = object : BBranchGitHubPort by provider {
            override suspend fun writeFile(
                repository: RepositoryRef,
                branch: String,
                path: String,
                content: String,
            ): GitHubFileEntry {
                if (failTaskJson && path.endsWith("/task.json")) {
                    throw IOException("interrupted")
                }
                return provider.writeFile(repository, branch, path, content)
            }
        }
        val firstRun = ContractProvisioner(port, journal, DefaultTaskIdentityGenerator())
        assertNotNull(runCatching { firstRun.provision(contract) }.exceptionOrNull())

        val headAfterContractJson = provider.branchHead(repository, "bbranch/task-abc123")!!
        val tree = provider.createTree(repository, "base", emptyList())
        val externalCommit = provider.createCommit(repository, "external work", tree, listOf(headAfterContractJson))
        provider.updateRef(repository, "bbranch/task-abc123", externalCommit)

        failTaskJson = false
        val failure = runCatching { firstRun.provision(contract) }.exceptionOrNull()

        assertNotNull(failure)
        assertTrue(failure!!.message!!.contains(externalCommit))
        assertEquals(externalCommit, provider.branchHead(repository, "bbranch/task-abc123"))
        assertFalse(provider.files.containsKey("bbranch/task-abc123|.bbranch/tasks/task-abc123/task.json"))
    }

    @Test
    fun `update rewrites task files in one atomic commit on the same branch removes deleted inputs and voids old handoff`() = runTest {
        val repository = RepositoryRef("acme", "widgets")
        val initialContract = ContractFixtures.valid().copy(
            inputs = listOf(
                InputBlock(
                    id = "input-1",
                    path = "old.txt",
                    mediaType = "text/plain",
                    trust = "untrusted",
                    digest = "d1",
                ),
            ),
        )
        val firstTask = provisioner().provision(initialContract, mapOf("old.txt" to "old content"))
        val headAfterV1 = firstTask.branchHeadSha
        val callsBeforeUpdate = provider.calls.size

        val updatedContract = initialContract.copy(
            task = initialContract.task.copy(title = "Updated greeting title"),
            inputs = listOf(
                InputBlock(
                    id = "input-2",
                    path = "new.txt",
                    mediaType = "text/plain",
                    trust = "untrusted",
                    digest = "d2",
                ),
            ),
        )
        val updatedTask = provisioner().update(
            contract = updatedContract,
            expectedBranchHeadSha = headAfterV1,
            revision = 2,
            previousDigestVoided = firstTask.contractDigest,
            previousWrittenPaths = firstTask.writtenPaths,
            inputs = mapOf("new.txt" to "new content"),
        )

        val updateCalls = provider.calls.drop(callsBeforeUpdate)
        assertEquals(0, updateCalls.count { it == "createBranch" })
        assertEquals(0, updateCalls.count { it == "writeFile" })
        assertEquals(1, updateCalls.count { it == "createCommit" })
        assertEquals(1, updateCalls.count { it == "updateRef" })
        assertEquals("bbranch/task-abc123", updatedTask.branch)
        assertTrue(updatedTask.branchHeadSha != headAfterV1)
        assertEquals(listOf(headAfterV1), provider.commitInfo(repository, updatedTask.branchHeadSha)?.parents)
        assertEquals(
            updatedContract.canonicalJson(),
            provider.fileContent(repository, "bbranch/task-abc123", ".bbranch/tasks/task-abc123/contract.json")
                ?.toString(Charsets.UTF_8),
        )
        assertEquals(
            "new content",
            provider.fileContent(repository, "bbranch/task-abc123", ".bbranch/tasks/task-abc123/inputs/new.txt")
                ?.toString(Charsets.UTF_8),
        )
        assertEquals(
            null,
            provider.fileContent(repository, "bbranch/task-abc123", ".bbranch/tasks/task-abc123/inputs/old.txt"),
        )
        assertFalse(updatedTask.writtenPaths.contains(".bbranch/tasks/task-abc123/inputs/old.txt"))
        assertTrue(updatedTask.prompt.contains(firstTask.contractDigest))
        assertTrue(updatedTask.prompt.contains("VOID"))
        assertTrue(updatedTask.prompt.contains("Revision 2"))
    }

    @Test
    fun `update refuses when remote branch head moved or branch is missing`() = runTest {
        val repository = RepositoryRef("acme", "widgets")
        val initialContract = ContractFixtures.valid()
        val firstTask = provisioner().provision(initialContract)
        val movedHead = "e".repeat(40)
        provider.seedBranch(repository, firstTask.branch, movedHead)

        val mismatch = runCatching {
            provisioner().update(
                contract = initialContract,
                expectedBranchHeadSha = firstTask.branchHeadSha,
                revision = 2,
                previousDigestVoided = firstTask.contractDigest,
                previousWrittenPaths = firstTask.writtenPaths,
            )
        }.exceptionOrNull() as? TaskUpdateRefusedException
        assertNotNull(mismatch)
        assertEquals(TaskUpdateRefusalReason.BRANCH_HEAD_MISMATCH, mismatch!!.refusal.reason)
        assertEquals(movedHead, provider.branchHead(repository, firstTask.branch))

        provider.branches.remove(firstTask.branch)
        val missing = runCatching {
            provisioner().update(
                contract = initialContract,
                expectedBranchHeadSha = firstTask.branchHeadSha,
                revision = 2,
                previousDigestVoided = firstTask.contractDigest,
                previousWrittenPaths = firstTask.writtenPaths,
            )
        }.exceptionOrNull() as? TaskUpdateRefusedException
        assertNotNull(missing)
        assertEquals(TaskUpdateRefusalReason.BRANCH_MISSING, missing!!.refusal.reason)
    }
}
