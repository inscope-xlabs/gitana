package com.inscopexlabs.gitana.bbranch.setup

import com.inscopexlabs.gitana.bbranch.ledger.AuditEntry
import com.inscopexlabs.gitana.bbranch.ledger.AuditLedger
import com.inscopexlabs.gitana.bbranch.ledger.InMemoryAuditLedger
import com.inscopexlabs.gitana.bbranch.ledger.LedgerCategory
import androidx.lifecycle.SavedStateHandle
import com.inscopexlabs.gitana.bbranch.application.InMemoryProvisionedTaskRepository
import com.inscopexlabs.gitana.bbranch.contract.ContractIssueCode
import com.inscopexlabs.gitana.bbranch.contract.Json
import com.inscopexlabs.gitana.bbranch.contract.Transport
import com.inscopexlabs.gitana.bbranch.contract.asObject
import com.inscopexlabs.gitana.bbranch.contract.obj
import com.inscopexlabs.gitana.bbranch.contract.sha256Hex
import com.inscopexlabs.gitana.bbranch.contract.string
import com.inscopexlabs.gitana.bbranch.github.CredentialPersistence
import com.inscopexlabs.gitana.bbranch.github.CredentialStatus
import com.inscopexlabs.gitana.bbranch.github.FakeGitHubPort
import com.inscopexlabs.gitana.bbranch.github.GitHubProviderException
import com.inscopexlabs.gitana.bbranch.github.GitHubTokenSource
import com.inscopexlabs.gitana.bbranch.github.InMemoryGitHubTokenSource
import com.inscopexlabs.gitana.bbranch.github.NoOpCredentialPersistence
import com.inscopexlabs.gitana.bbranch.github.PersistentGitHubTokenSource
import com.inscopexlabs.gitana.bbranch.github.RepositoryAccess
import com.inscopexlabs.gitana.bbranch.github.SecureTokenStore
import com.inscopexlabs.gitana.bbranch.github.TokenDeleteResult
import com.inscopexlabs.gitana.bbranch.github.TokenReadResult
import com.inscopexlabs.gitana.bbranch.github.TokenWriteResult
import com.inscopexlabs.gitana.bbranch.model.RepositoryRef
import com.inscopexlabs.gitana.bbranch.provision.ContractProvisioner
import com.inscopexlabs.gitana.bbranch.provision.FileOperationJournal
import com.inscopexlabs.gitana.bbranch.provision.InMemoryOperationJournal
import com.inscopexlabs.gitana.bbranch.provision.OperationIntent
import com.inscopexlabs.gitana.bbranch.provision.OperationJournal
import com.inscopexlabs.gitana.bbranch.provision.OperationType
import com.inscopexlabs.gitana.bbranch.provision.ProvisioningState
import com.inscopexlabs.gitana.bbranch.provision.TaskUpdateRefusalReason
import com.inscopexlabs.gitana.bbranch.task.TaskIdentityGenerator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * Standard 2, Stage 5: the wizard is driven with fakes, so that the whole flow of the
 * setup is covered without a network and without a device.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class TaskSetupViewModelTest {

    private val provider = FakeGitHubPort()
    private val tokenSource: GitHubTokenSource = InMemoryGitHubTokenSource()
    private val drafts = InMemoryTaskSetupDraftStore()
    private val published = InMemoryPublishedContractStore()
    private val templates = InMemoryTemplateStore()
    private val identity = FakeIdentityGenerator()

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @get:Rule
    val tempFolder = TemporaryFolder()

    private class FakeSecureStore : SecureTokenStore {
        var readResult: TokenReadResult = TokenReadResult.Absent
        var writeResult: TokenWriteResult = TokenWriteResult.Saved
        var deleteResult: TokenDeleteResult = TokenDeleteResult.Deleted
        var writeCount: Int = 0
        var deleteCount: Int = 0
        var savedToken: String? = null

        override suspend fun read(): TokenReadResult = readResult

        override suspend fun write(token: String): TokenWriteResult {
            writeCount += 1
            if (writeResult is TokenWriteResult.Saved) {
                savedToken = token
                readResult = TokenReadResult.Present(token)
            }
            return writeResult
        }

        override suspend fun delete(): TokenDeleteResult {
            deleteCount += 1
            if (deleteResult is TokenDeleteResult.Deleted) {
                savedToken = null
                readResult = TokenReadResult.Absent
            }
            return deleteResult
        }
    }

    private val ledger = InMemoryAuditLedger()

    private fun viewModel(
        savedStateHandle: SavedStateHandle = SavedStateHandle(),
        historyStore: RepositoryHistoryStore? = null,
        tokenSource: GitHubTokenSource = this.tokenSource,
        credentialPersistence: CredentialPersistence = NoOpCredentialPersistence(),
        provisionedTaskRepository: com.inscopexlabs.gitana.bbranch.application.ProvisionedTaskRepository? = null,
        journal: OperationJournal = InMemoryOperationJournal(),
        ledger: AuditLedger = this.ledger,
    ) = TaskSetupViewModel(
        savedStateHandle = savedStateHandle,
        draftStore = drafts,
        publishedStore = published,
        templateStore = templates,
        repositoryHistory = historyStore,
        gitHub = provider,
        tokenSource = tokenSource,
        identity = identity,
        provisioner = ContractProvisioner(
            gitHub = provider,
            journal = journal,
            identity = identity,
        ),
        credentialPersistence = credentialPersistence,
        provisionedTaskRepository = provisionedTaskRepository,
        operationJournal = journal,
        ledger = ledger,
    )

    @Test
    fun `the wizard opens with a new draft on the first step`() = runTest {
        val viewModel = viewModel()

        viewModel.start(null)

        val state = viewModel.uiState.value
        assertTrue(state.loaded)
        assertEquals(SetupStep.REPOSITORY, state.step)
        assertEquals("task-0000000001", state.draft.id)
    }

    @Test
    fun `a change of the draft is written to the store`() = runTest {
        val viewModel = viewModel()
        viewModel.start(null)

        viewModel.onTitleChanged("Add the greeting")

        assertEquals("Add the greeting", drafts.load("task-0000000001")?.title)
    }

    @Test
    fun `the token is never written to the store`() = runTest {
        val viewModel = viewModel()
        viewModel.start(null)

        viewModel.onTokenChanged("ghp_secret_value")

        assertEquals("ghp_secret_value", tokenSource.currentToken())
        val stored = drafts.load("task-0000000001")
        assertNotNull(stored)
        assertEquals("", stored!!.title)
        assertEquals("", stored.repository)
        assertEquals("", stored.objective)
        assertTrue(stored.deliverables.isEmpty())
    }

    @Test
    fun `a template fills the objective, the files and the criteria`() = runTest {
        val viewModel = viewModel()
        viewModel.start(null)

        viewModel.applyTemplate(TaskTemplates.MULTI_FILE_FEATURE.id)

        val draft = viewModel.uiState.value.draft
        assertEquals("Implement the feature that the task describes, across the files it touches.", draft.objective)
        assertEquals(3, draft.deliverables.size)
        assertEquals(3, draft.successCriteria.size)
        assertEquals("text/x-kotlin", draft.deliverables[0].mediaType)
    }

    @Test
    fun `the answer about the agent decides the transport of the contract`() = runTest {
        val viewModel = viewModel()
        viewModel.start(null)

        viewModel.onCapabilityChanged(AgentCapability.RUNS_GIT)

        val transport = viewModel.currentContract().delivery.transport
        assertEquals(Transport.GIT_PUSH, transport.preferred)
        assertTrue(transport.allowed.contains(Transport.STRUCTURED_TEXT_V1))
    }

    @Test
    fun `a file that was added is inferred from its extension`() = runTest {
        val viewModel = viewModel()
        viewModel.start(null)

        viewModel.onSuccessCriterionAdded("The delivered file exists.")
        viewModel.onDeliverableAdded("src/main/kotlin/Hello.kt")

        val deliverable = viewModel.uiState.value.draft.deliverables[0]
        assertEquals("text/x-kotlin", deliverable.mediaType)
        assertEquals("brackets-balanced", deliverable.validator)
        assertEquals("utf-8", deliverable.encoding)
        assertEquals(65536L, deliverable.maxBytes)
    }

    @Test
    fun `a file with an unknown extension is offered as plain text`() = runTest {
        val viewModel = viewModel()
        viewModel.start(null)

        viewModel.onSuccessCriterionAdded("The delivered file exists.")
        viewModel.onDeliverableAdded("notes.unknown")

        val deliverable = viewModel.uiState.value.draft.deliverables[0]
        assertEquals("text/plain", deliverable.mediaType)
        assertEquals("utf8-valid", deliverable.validator)
    }

    @Test
    fun `a step with a problem cannot be left`() = runTest {
        val viewModel = viewModel()
        viewModel.start(null)

        viewModel.next()

        assertEquals(SetupStep.REPOSITORY, viewModel.uiState.value.step)
        assertEquals("STEP_BLOCKED", viewModel.uiState.value.failure?.code)
    }

    @Test
    fun `a contract with a problem is not frozen or provisioned`() = runTest {
        val viewModel = viewModel()
        viewModel.start(null)
        viewModel.onRepositoryChanged("acme/widgets")
        viewModel.onTokenChanged("ghp_secret")
        viewModel.onTitleChanged("Add the greeting")
        viewModel.onObjectiveChanged("Write the greeting service.")

        viewModel.provision()

        val state = viewModel.uiState.value
        assertNull(state.published)
        assertNull(state.provisioned)
        assertNull(state.provisionedTaskIdToOpen)
        assertEquals("CONTRACT_INVALID", state.failure?.code)
        assertTrue(state.issues.any { it.code == ContractIssueCode.NO_DELIVERABLES.name })
        assertTrue(state.issues.any { it.step == SetupStep.DELIVERABLES })
    }

    @Test
    fun `provision freezes as BTC 1_3 with verified operator, provisions branch, saves to repo, and emits taskId`() = runTest {
        val repo = InMemoryProvisionedTaskRepository()
        val viewModel = viewModel(provisionedTaskRepository = repo)
        viewModel.start(null)
        viewModel.onRepositoryChanged("acme/widgets")
        viewModel.onTokenChanged("ghp_secret")
        viewModel.onTitleChanged("Add the greeting")
        viewModel.onObjectiveChanged("Write the greeting service.")
        viewModel.onSuccessCriterionAdded("The delivered file exists.")
        viewModel.onDeliverableAdded("src/main/kotlin/Hello.kt")

        viewModel.provision()
        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertNotNull(state.failure?.toString(), state.published)
        assertNotNull(state.provisioned)
        val publishedContract = state.published!!
        val document = Json.parse(publishedContract.contractJson).asObject()!!
        assertEquals("1.3", document.obj("contract")?.string("version"))
        assertEquals("github:9876543:operator", document.obj("contract")?.string("created_by"))
        assertEquals(
            sha256Hex(publishedContract.contractJson.toByteArray(Charsets.UTF_8)),
            publishedContract.digest,
        )
        assertEquals(publishedContract.digest, state.provisioned!!.contractDigest)
        assertEquals("bbranch/task-0000000001", state.provisioned!!.branch)
        assertEquals(ProvisioningState.PROVISIONED, state.provisioned!!.state)
        assertEquals("task-0000000001", state.provisionedTaskIdToOpen)
        assertTrue(provider.branches.containsKey("bbranch/task-0000000001"))
        assertTrue(provider.files.keys.any { it.endsWith("/TASK.md") })

        val persisted = repo.load("task-0000000001")
        assertNotNull(persisted)
        assertEquals(publishedContract.contractJson, persisted!!.frozenContractJson)
    }

    @Test
    fun `a task frozen before BTC 1_3 opens read-only and is not frozen again`() = runTest {
        val legacy = PublishedContract(
            taskId = "task-0000000001",
            repository = "acme/widgets",
            branch = "bbranch/task-0000000001",
            title = "Old task",
            contractJson = "{\"contract\":{\"name\":\"build-task\",\"version\":\"1.1\"}}",
            digest = "0".repeat(64),
            publishedAtMillis = 1L,
        )
        published.save(legacy)
        drafts.save(
            TaskSetupDraft(
                id = "task-0000000001",
                executionId = "exec-0000000002",
                repository = "acme/widgets",
                title = "Add the greeting",
                objective = "Write the greeting service.",
                successCriteria = listOf("The delivered file exists."),
                deliverables = listOf(DraftDeliverable(path = "src/main/kotlin/Hello.kt")),
                publishedDigest = legacy.digest,
                step = SetupStep.REVIEW,
            ),
        )
        val viewModel = viewModel()
        viewModel.start("task-0000000001")
        viewModel.onTokenChanged("ghp_secret")

        viewModel.provision()

        assertEquals("LEGACY_READ_ONLY", viewModel.uiState.value.failure?.code)
        assertEquals(legacy, published.load("task-0000000001"))
    }

    @Test
    fun `without a verified operator the contract is not frozen and stays on step 5`() = runTest {
        provider.userFailure = IllegalStateException("The provider is unreachable.")
        val viewModel = viewModel()
        viewModel.start(null)
        viewModel.onRepositoryChanged("acme/widgets")
        viewModel.onTokenChanged("ghp_secret")
        viewModel.onTitleChanged("Add the greeting")
        viewModel.onObjectiveChanged("Write the greeting service.")
        viewModel.onSuccessCriterionAdded("The delivered file exists.")
        viewModel.onDeliverableAdded("src/main/kotlin/Hello.kt")
        viewModel.goTo(SetupStep.REVIEW)

        viewModel.provision()
        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertEquals(SetupStep.REVIEW, state.step)
        assertNull(state.published)
        assertNull(state.provisioned)
        assertNull(state.provisionedTaskIdToOpen)
        assertEquals("OPERATOR_NOT_VERIFIED", state.failure?.code)
        assertNull(published.load("task-0000000001"))
    }

    @Test
    fun `the wizard steps, the freeze and the provisioning are recorded in one ledger for the task`() = runTest {
        val repo = InMemoryProvisionedTaskRepository()
        val viewModel = viewModel(provisionedTaskRepository = repo)
        viewModel.start(null)
        viewModel.onRepositoryChanged("acme/widgets")
        viewModel.onTokenChanged("ghp_secret")
        viewModel.onTitleChanged("Add the greeting")
        viewModel.onObjectiveChanged("Write the greeting service.")
        viewModel.onSuccessCriterionAdded("The delivered file exists.")
        viewModel.onDeliverableAdded("src/main/kotlin/Hello.kt")
        viewModel.goTo(SetupStep.REVIEW)
        viewModel.provision()
        advanceUntilIdle()

        val taskId = viewModel.uiState.value.provisionedTaskIdToOpen!!
        val entries = ledger.entries(taskId)
        val events = entries.map { it.event }
        assertTrue(events.toString(), events.indexOf("wizard_step") in 0 until events.indexOf("provision_started"))
        assertTrue(events.toString(), events.indexOf("provision_started") in 0 until events.indexOf("contract_frozen"))
        assertTrue(events.toString(), events.indexOf("contract_frozen") in 0 until events.indexOf("task_provisioned"))
        val frozen = entries.first { it.event == "contract_frozen" }
        assertEquals("digest=" + viewModel.uiState.value.published!!.digest, frozen.detail)
        assertTrue(entries.first { it.event == "task_provisioned" }.detail.orEmpty().contains("branch=bbranch/$taskId"))
        assertTrue(ledger.verify(taskId).intact)
        assertTrue(
            "no entry may contain the token",
            entries.none { listOfNotNull(it.summary, it.detail).any { text -> text.contains("ghp_secret") } },
        )
    }

    @Test
    fun `a failed provisioning is recorded as a notification`() = runTest {
        val viewModel = viewModel()
        viewModel.start(null)
        viewModel.onRepositoryChanged("acme/widgets")
        viewModel.onTokenChanged("ghp_secret")
        viewModel.onTitleChanged("Original title")
        viewModel.onObjectiveChanged("Write the greeting service.")
        viewModel.onSuccessCriterionAdded("The delivered file exists.")
        viewModel.onDeliverableAdded("src/main/kotlin/Hello.kt")
        val draftId = viewModel.uiState.value.draft.id
        provider.writeFailure = GitHubProviderException(500, "Branch write failed")

        viewModel.provision()
        advanceUntilIdle()

        val failed = ledger.entries(draftId).single { it.event == "provision_failed" }
        assertEquals(LedgerCategory.NOTIFICATION, failed.category)
        assertTrue(failed.detail.orEmpty().isNotBlank())
        assertFalse(failed.detail.orEmpty().contains("ghp_secret"))
    }

    @Test
    fun `discarding a draft is recorded under the draft id after the draft is gone`() = runTest {
        val viewModel = viewModel()
        viewModel.start(null)
        val draftId = viewModel.uiState.value.draft.id
        viewModel.onTitleChanged("Draft to discard")

        viewModel.discardDraftAndClose { }
        advanceUntilIdle()

        val entry = ledger.entries(draftId).single { it.event == "draft_discarded" }
        assertEquals(AuditEntry.ACTOR_USER, entry.actor)
        assertNull(drafts.load(draftId))
    }

    @Test
    fun `provision failure stays on step 5 and any subsequent edit clears publishedDigest`() = runTest {
        val viewModel = viewModel()
        viewModel.start(null)
        viewModel.onRepositoryChanged("acme/widgets")
        viewModel.onTokenChanged("ghp_secret")
        viewModel.onTitleChanged("Original title")
        viewModel.onObjectiveChanged("Write the greeting service.")
        viewModel.onSuccessCriterionAdded("The delivered file exists.")
        viewModel.onDeliverableAdded("src/main/kotlin/Hello.kt")
        viewModel.goTo(SetupStep.REVIEW)

        // Freeze succeeds (verified user & base SHA readable), then fail branch creation.
        provider.writeFailure = GitHubProviderException(500, "Branch write failed")
        viewModel.provision()
        advanceUntilIdle()

        val failedState = viewModel.uiState.value
        assertEquals(SetupStep.REVIEW, failedState.step)
        assertNotNull(failedState.failure)
        assertNull(failedState.provisioned)
        assertNull(failedState.provisionedTaskIdToOpen)
        val priorDigest = failedState.draft.publishedDigest
        assertNotNull(priorDigest)

        // Editing any field after failed provision clears publishedDigest so old frozen bytes are never reused.
        viewModel.onTitleChanged("Updated title after failure")
        val editedState = viewModel.uiState.value
        assertNull(editedState.draft.publishedDigest)
        assertNull(editedState.published)
        assertNull(drafts.load(editedState.draft.id)?.publishedDigest)

        // Retry with fixed provider freezes fresh bytes matching the updated title.
        provider.writeFailure = null
        viewModel.provision()
        advanceUntilIdle()

        val recoveredState = viewModel.uiState.value
        assertNotNull(recoveredState.provisioned)
        assertEquals("Updated title after failure", recoveredState.published?.title)
        assertTrue(recoveredState.draft.publishedDigest != priorDigest)
        assertEquals(recoveredState.draft.id, recoveredState.provisionedTaskIdToOpen)
    }

    @Test
    fun `the connection check says what is missing`() = runTest {
        provider.access = RepositoryAccess(
            repository = RepositoryRef("acme", "widgets"),
            exists = true,
            isPrivate = true,
            canRead = true,
            canWrite = false,
            defaultBranch = "main",
            headSha = "abc",
            message = "The token cannot write the contents of the repository.",
            missingPermission = "Contents: read and write",
        )
        val viewModel = viewModel()
        viewModel.start(null)
        viewModel.onRepositoryChanged("acme/widgets")
        viewModel.onTokenChanged("ghp_secret")

        viewModel.testConnection()

        val access = viewModel.uiState.value.access
        assertNotNull(access)
        assertTrue(!access!!.ready)
        assertEquals("Contents: read and write", access.missingPermission)
    }

    @Test
    fun `a draft is resumed with the step it was left on`() = runTest {
        val viewModel = viewModel()
        viewModel.start(null)
        viewModel.onTitleChanged("Add the greeting")
        viewModel.goTo(SetupStep.CAPABILITIES)

        val resumed = viewModel()
        resumed.start("task-0000000001")

        assertEquals("Add the greeting", resumed.uiState.value.draft.title)
        assertEquals(SetupStep.CAPABILITIES, resumed.uiState.value.step)
    }

    @Test
    fun `a draft is copied under a new identity`() = runTest {
        val viewModel = viewModel()
        viewModel.start(null)
        viewModel.onTitleChanged("Add the greeting")
        viewModel.onSuccessCriterionAdded("The delivered file exists.")
        viewModel.onDeliverableAdded("src/main/kotlin/Hello.kt")

        val copy = viewModel()
        copy.start(null)
        copy.copyFromDraft("task-0000000001")

        assertEquals("Add the greeting", copy.uiState.value.draft.title)
        assertEquals(1, copy.uiState.value.draft.deliverables.size)
        assertTrue(copy.uiState.value.draft.id != "task-0000000001")
    }

    @Test
    fun `a new draft shows nothing of the task that was open before`() = runTest {
        val viewModel = viewModel()
        viewModel.start(null)
        viewModel.onRepositoryChanged("acme/widgets")
        viewModel.onTokenChanged("ghp_secret")
        viewModel.onTitleChanged("Add the greeting")
        viewModel.onObjectiveChanged("Write the greeting service.")
        viewModel.onSuccessCriterionAdded("The delivered file exists.")
        viewModel.onDeliverableAdded("src/main/kotlin/Hello.kt")
        viewModel.goTo(SetupStep.REVIEW)
        viewModel.provision()
        assertNotNull(viewModel.uiState.value.provisioned)

        viewModel.start(null)

        val state = viewModel.uiState.value
        assertTrue(state.draft.id != "task-0000000001")
        assertNull(state.provisioned)
        assertNull(state.published)
        assertNull(state.provisionedTaskIdToOpen)
        assertEquals(SetupStep.REPOSITORY, state.step)
    }

    @Test
    fun `coming back to the draft that is open keeps its live draft edits`() = runTest {
        val viewModel = viewModel()
        viewModel.start(null)
        viewModel.onRepositoryChanged("acme/widgets")
        viewModel.onTokenChanged("ghp_secret")
        viewModel.onTitleChanged("Add the greeting")
        viewModel.onObjectiveChanged("Write the greeting service.")
        viewModel.onSuccessCriterionAdded("The delivered file exists.")
        viewModel.onDeliverableAdded("src/main/kotlin/Hello.kt")
        viewModel.goTo(SetupStep.DELIVERABLES)

        viewModel.start("task-0000000001")

        val state = viewModel.uiState.value
        assertEquals("task-0000000001", state.draft.id)
        assertEquals("Add the greeting", state.draft.title)
        assertEquals(SetupStep.DELIVERABLES, state.step)
    }

    @Test
    fun `a task created from a saved service type needs no retyping`() = runTest {
        val viewModel = viewModel()
        viewModel.start(null)
        viewModel.onTitleChanged("Plan run")
        viewModel.onObjectiveChanged("Advance one item.")
        viewModel.onDescriptionChanged("Follow the procedure.")
        viewModel.onSuccessCriterionAdded("The report is complete.")
        viewModel.onDeliverableAdded("service-tasks/register.md")
        viewModel.onInputAdded("run-config.md", "series: upgrade")
        viewModel.onApprovedWritePathsChanged("service-tasks/register.md\nbbranch/src/")
        viewModel.onDeniedPathsChanged(".git/\n.bbranch/")
        viewModel.saveAsServiceType("Plan run")
        val saved = drafts.load(viewModel.uiState.value.draft.id)!!

        val second = viewModel()
        second.start(null)
        second.applyTemplate("service-plan-run")
        val draft = second.uiState.value.draft

        assertEquals(saved.title, draft.title)
        assertEquals(saved.objective, draft.objective)
        assertEquals(saved.description, draft.description)
        assertEquals(saved.successCriteria, draft.successCriteria)
        assertEquals(saved.deliverables, draft.deliverables)
        assertEquals(saved.inputs, draft.inputs)
        assertEquals(saved.approvedWritePaths, draft.approvedWritePaths)
        assertEquals(saved.deniedPaths, draft.deniedPaths)
        assertEquals(
            listOf(Transport.UNIFIED_DIFF_V1),
            TaskSetupContractBuilder.transport(draft).allowed,
        )
    }

    @Test
    fun `leaving a service type takes back its paths, inputs and delivery`() = runTest {
        val viewModel = viewModel()
        viewModel.start(null)
        viewModel.onInputAdded("run-config.md", "series: upgrade")
        viewModel.onApprovedWritePathsChanged("bbranch/src/")
        viewModel.saveAsServiceType("Plan run")
        viewModel.applyTemplate("service-plan-run")

        viewModel.applyTemplate(TaskTemplates.SINGLE_DOCUMENT.id)

        val draft = viewModel.uiState.value.draft
        assertTrue(draft.inputs.isEmpty())
        assertTrue(draft.approvedWritePaths.isEmpty())
        assertEquals(AgentCapability.UNSURE, draft.capability)
    }

    @Test
    fun `an ordinary saved template leaves the inputs, paths and capability alone`() = runTest {
        val viewModel = viewModel()
        viewModel.start(null)
        viewModel.saveAsTemplate("Plain")
        viewModel.onInputAdded("notes.txt", "keep me")
        viewModel.onApprovedWritePathsChanged("docs/")
        viewModel.onCapabilityChanged(AgentCapability.TEXT_ONLY)

        viewModel.applyTemplate("saved-plain")

        val draft = viewModel.uiState.value.draft
        assertEquals(listOf("notes.txt"), draft.inputs.map { it.path })
        assertEquals(listOf("docs/"), draft.approvedWritePaths)
        assertEquals(AgentCapability.TEXT_ONLY, draft.capability)
    }

    @Test
    fun `a template that the operator saves comes back`() = runTest {
        val viewModel = viewModel()
        viewModel.start(null)
        viewModel.onTitleChanged("Add the greeting")

        viewModel.saveAsTemplate("My greeting")

        assertEquals(1, templates.list().size)
        assertEquals("My greeting", templates.list()[0].name)
        assertEquals("Add the greeting", templates.list()[0].title)
    }

    @Test
    fun `corrupt and unsupported repository history surface explicit status and recover on reload`() = runTest {
        val root = tempFolder.newFolder()
        val historyDir = File(root, "repositories").apply { mkdirs() }
        val historyFile = File(historyDir, "history.json")
        historyFile.writeText("{malformed-json")
        val historyStore = FileRepositoryHistoryStore(
            rootDirectory = root,
            dispatcher = UnconfinedTestDispatcher(testScheduler),
            clock = { 500L },
        )

        val vm = viewModel(historyStore = historyStore)
        vm.start(null)
        advanceUntilIdle()

        assertEquals(RepositoryHistoryStatus.CORRUPT, vm.uiState.value.repositoryHistoryStatus)
        assertNotNull(vm.uiState.value.repositoryHistoryErrorMessage)
        assertTrue(vm.uiState.value.repositoryHistory.isEmpty())

        historyFile.writeText("""{"version":42,"repositories":[{"repository":"acme/future","last_used_at_millis":1}]}""")
        vm.reloadHistory()
        advanceUntilIdle()

        assertEquals(RepositoryHistoryStatus.UNSUPPORTED, vm.uiState.value.repositoryHistoryStatus)
        assertNotNull(vm.uiState.value.repositoryHistoryErrorMessage)

        historyStore.record("acme/repaired")
        vm.reloadHistory()
        advanceUntilIdle()

        assertEquals(RepositoryHistoryStatus.OK, vm.uiState.value.repositoryHistoryStatus)
        assertNull(vm.uiState.value.repositoryHistoryErrorMessage)
        assertEquals(listOf("acme/repaired"), vm.uiState.value.repositoryHistory.map { it.repository })
    }

    @Test
    fun `typed token stays memory only until saveToken and failed replace preserves prior saved token`() = runTest {
        val store = FakeSecureStore()
        val persistentSource = PersistentGitHubTokenSource(store)
        val handle = SavedStateHandle()
        val vm = viewModel(
            savedStateHandle = handle,
            tokenSource = persistentSource,
            credentialPersistence = persistentSource,
        )
        vm.start(null)
        advanceUntilIdle()

        vm.onTokenChanged("ghp_session_only")
        advanceUntilIdle()
        assertEquals(0, store.writeCount)
        assertEquals("ghp_session_only", persistentSource.currentToken())
        assertTrue(vm.uiState.value.hasUnsavedTokenInput)
        assertFalse(handle.keys().any { k -> handle.get<Any?>(k)?.toString()?.contains("ghp_session_only") == true })
        assertFalse(vm.uiState.value.toString().contains("ghp_session_only"))

        vm.saveToken()
        advanceUntilIdle()
        assertEquals(1, store.writeCount)
        assertEquals("ghp_session_only", store.savedToken)
        assertEquals("", vm.token.value)
        assertFalse(vm.uiState.value.hasUnsavedTokenInput)
        assertEquals(SetupNotice.TOKEN_SAVED, vm.uiState.value.notice)
        assertEquals(CredentialStatus.SAVED_AVAILABLE, vm.uiState.value.credentialStatus)

        vm.onTokenChanged("ghp_failed_replacement")
        store.writeResult = TokenWriteResult.Failed("Keystore unavailable", keyUnavailable = true)
        vm.saveToken()
        advanceUntilIdle()

        assertEquals("CREDENTIAL_NOT_SAVED", vm.uiState.value.failure?.code)
        assertEquals("ghp_session_only", store.savedToken)
        assertEquals(CredentialStatus.SAVED_AVAILABLE, vm.uiState.value.credentialStatus)
        assertTrue(vm.uiState.value.hasSavedToken)
    }

    @Test
    fun `forgetSavedToken removes persisted credential and clears token from memory`() = runTest {
        val store = FakeSecureStore().apply {
            savedToken = "ghp_existing_secret"
            readResult = TokenReadResult.Present("ghp_existing_secret")
        }
        val persistentSource = PersistentGitHubTokenSource(store)
        val vm = viewModel(
            tokenSource = persistentSource,
            credentialPersistence = persistentSource,
        )
        vm.start(null)
        advanceUntilIdle()
        assertEquals("ghp_existing_secret", persistentSource.currentToken())

        vm.forgetSavedToken()
        advanceUntilIdle()

        assertEquals(1, store.deleteCount)
        assertNull(store.savedToken)
        assertNull(persistentSource.currentToken())
        assertEquals(CredentialStatus.NO_SAVED_TOKEN, vm.uiState.value.credentialStatus)
        assertFalse(vm.uiState.value.hasSavedToken)
        assertEquals(SetupNotice.TOKEN_REMOVED, vm.uiState.value.notice)
    }

    @Test
    fun `http 401 on testConnection reports GITHUB_AUTH_FAILED and marks credential rejected`() = runTest {
        val store = FakeSecureStore().apply {
            savedToken = "ghp_revoked"
            readResult = TokenReadResult.Present("ghp_revoked")
        }
        val persistentSource = PersistentGitHubTokenSource(store)
        provider.failure = GitHubProviderException(401, "Bad credentials")
        val vm = viewModel(
            tokenSource = persistentSource,
            credentialPersistence = persistentSource,
        )
        vm.start(null)
        advanceUntilIdle()
        vm.onRepositoryChanged("acme/widgets")

        vm.testConnection()
        advanceUntilIdle()

        assertEquals("GITHUB_AUTH_FAILED", vm.uiState.value.failure?.code)
        assertFalse(vm.uiState.value.failure!!.retryable)
        assertEquals(CredentialStatus.REJECTED_BY_GITHUB, vm.uiState.value.credentialStatus)
        assertEquals(0, store.deleteCount)
        assertTrue(vm.uiState.value.hasSavedToken)
    }

    @Test
    fun `closeAndKeepDraft saves the active draft and allows resuming at the saved step`() = runTest {
        val vm = viewModel()
        vm.start(null)
        vm.onRepositoryChanged("acme/widgets")
        vm.onTitleChanged("Closed draft")
        vm.goTo(SetupStep.DELIVERABLES)

        var closed = false
        vm.closeAndKeepDraft { closed = true }
        advanceUntilIdle()

        assertTrue(closed)
        assertFalse(vm.uiState.value.loaded)
        val stored = drafts.load("task-0000000001")
        assertNotNull(stored)
        assertEquals("Closed draft", stored!!.title)
        assertEquals(SetupStep.DELIVERABLES, stored.step)

        vm.start("task-0000000001")
        advanceUntilIdle()
        assertTrue(vm.uiState.value.loaded)
        assertEquals(SetupStep.DELIVERABLES, vm.uiState.value.step)
        assertEquals("Closed draft", vm.uiState.value.draft.title)
    }

    @Test
    fun `discardDraftAndClose deletes only that draft and leaves other drafts and provisioned tasks intact`() = runTest {
        drafts.save(TaskSetupDraft(id = "other-draft", title = "Keep me"))
        val repo = InMemoryProvisionedTaskRepository()
        val vm = viewModel(provisionedTaskRepository = repo)
        vm.start(null)
        val activeId = vm.uiState.value.draft.id
        vm.onTitleChanged("Draft to discard")

        var closed = false
        vm.discardDraftAndClose { closed = true }
        advanceUntilIdle()

        assertTrue(closed)
        assertNull(drafts.load(activeId))
        assertEquals("Keep me", drafts.load("other-draft")?.title)
        assertFalse(vm.uiState.value.loaded)
    }

    @Test
    fun `edit mode loads frozen copy without saving draft, locks repository, and close leaves task unchanged`() = runTest {
        val repo = InMemoryProvisionedTaskRepository()
        val setupVm = viewModel(provisionedTaskRepository = repo)
        setupVm.start(null)
        setupVm.onRepositoryChanged("acme/widgets")
        setupVm.onTokenChanged("ghp_secret")
        setupVm.onTitleChanged("Original title")
        setupVm.onObjectiveChanged("Original objective")
        setupVm.onSuccessCriterionAdded("Original criterion")
        setupVm.onDeliverableAdded("outputs/result.txt")
        setupVm.provision()
        advanceUntilIdle()
        val taskId = setupVm.uiState.value.provisioned!!.taskId
        val beforeRecord = repo.load(taskId)!!
        val draftsBefore = drafts.list().size

        val editVm = viewModel(provisionedTaskRepository = repo)
        editVm.start(draftId = null, editTaskId = taskId)
        advanceUntilIdle()

        assertTrue(editVm.uiState.value.isEditingProvisioned)
        assertEquals(SetupStep.REPOSITORY, editVm.uiState.value.step)
        assertEquals("acme/widgets", editVm.uiState.value.draft.repository)
        assertEquals("Original title", editVm.uiState.value.draft.title)
        assertEquals(draftsBefore, drafts.list().size)

        // Repository edits are ignored in edit mode
        editVm.onRepositoryChanged("other/repo")
        editVm.onRepositorySelected("other/repo")
        assertEquals("acme/widgets", editVm.uiState.value.draft.repository)

        // Mutate editable fields in memory, then Close without updating
        editVm.onTitleChanged("Edited unsaved title")
        var closed = false
        editVm.closeAndKeepDraft { closed = true }
        advanceUntilIdle()

        assertTrue(closed)
        assertEquals(beforeRecord, repo.load(taskId))
        assertEquals(draftsBefore, drafts.list().size)
    }

    @Test
    fun `updateTask creates revision 2 keeping revision 1, rewrites same branch, and emits voiding handoff`() = runTest {
        val repo = InMemoryProvisionedTaskRepository()
        val vm = viewModel(provisionedTaskRepository = repo)
        vm.start(null)
        vm.onRepositoryChanged("acme/widgets")
        vm.onTokenChanged("ghp_secret")
        vm.onTitleChanged("Initial title")
        vm.onObjectiveChanged("Initial objective")
        vm.onSuccessCriterionAdded("Initial criterion")
        vm.onDeliverableAdded("outputs/v1.txt")
        vm.provision()
        advanceUntilIdle()
        val taskId = vm.uiState.value.provisioned!!.taskId
        val rev1Record = repo.load(taskId)!!
        val rev1Digest = rev1Record.provisioned.contractDigest
        val rev1Head = rev1Record.provisioned.branchHeadSha

        // Simulate existing pasted delivery that should be cleared when contract is superseded
        repo.update(
            taskId = taskId,
            expectedRecordVersion = rev1Record.recordVersion,
            eventKind = "delivery_pasted",
            eventDetail = "Uncommitted v1 delivery",
        ) { it.copy(deliveryText = "stale v1 delivery") }

        val editVm = viewModel(provisionedTaskRepository = repo)
        editVm.start(draftId = null, editTaskId = taskId)
        advanceUntilIdle()
        editVm.onTitleChanged("Revised title")
        editVm.onObjectiveChanged("Revised objective")
        editVm.goTo(SetupStep.REVIEW)

        editVm.updateTask()
        advanceUntilIdle()

        val state = editVm.uiState.value
        assertNull(state.failure?.toString(), state.failure)
        assertNull(state.updateRefusal)
        assertFalse(state.isEditingProvisioned)
        assertEquals(SetupNotice.TASK_UPDATED, state.notice)
        assertEquals(taskId, state.provisionedTaskIdToOpen)

        val revisions = repo.listContractRevisions(taskId)
        assertEquals(listOf(2, 1), revisions.map { it.revision })
        assertEquals(rev1Digest, revisions[1].digest)
        assertTrue(revisions[0].digest != rev1Digest)

        val updated = repo.load(taskId)!!
        assertEquals("Revised title", updated.provisioned.title)
        assertEquals(revisions[0].digest, updated.provisioned.contractDigest)
        assertEquals(rev1Record.provisioned.branch, updated.provisioned.branch)
        assertTrue(updated.provisioned.branchHeadSha != rev1Head)
        assertTrue(updated.provisioned.prompt.contains(rev1Digest))
        assertTrue(updated.provisioned.prompt.contains("VOID"))
        assertEquals("", updated.deliveryText)
        assertEquals(1, provider.calls.count { it == "createBranch" })
    }

    @Test
    fun `updateTask refuses committed delivery, unfinished intent, unknown restart outcome, moved head, and missing branch and offers copyAsNewTask`() = runTest {
        val repo = InMemoryProvisionedTaskRepository()
        val journalDir = tempFolder.newFolder("journal")
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val fileJournal = FileOperationJournal(journalDir, dispatcher)
        val setupVm = viewModel(provisionedTaskRepository = repo, journal = fileJournal)
        setupVm.start(null)
        setupVm.onRepositoryChanged("acme/widgets")
        setupVm.onTokenChanged("ghp_secret")
        setupVm.onTitleChanged("Base task")
        setupVm.onObjectiveChanged("Original objective")
        setupVm.onSuccessCriterionAdded("Criterion 1")
        setupVm.onDeliverableAdded("outputs/out.txt")
        setupVm.provision()
        advanceUntilIdle()
        val taskId = setupVm.uiState.value.provisioned!!.taskId
        val branch = setupVm.uiState.value.provisioned!!.branch
        val headV1 = setupVm.uiState.value.provisioned!!.branchHeadSha

        // 1. Refuses when remote branch head moved
        provider.seedBranch(RepositoryRef("acme", "widgets"), branch, "b".repeat(40))
        val movedVm = viewModel(provisionedTaskRepository = repo, journal = fileJournal)
        movedVm.start(null, editTaskId = taskId)
        movedVm.onTitleChanged("Attempt after moved head")
        movedVm.updateTask()
        advanceUntilIdle()
        assertEquals(TaskUpdateRefusalReason.BRANCH_HEAD_MISMATCH, movedVm.uiState.value.updateRefusal?.reason)
        assertEquals(1, repo.listContractRevisions(taskId).size)

        // Copy as new task after refusal unlocks repository and creates a brand-new local draft
        movedVm.copyAsNewTask()
        advanceUntilIdle()
        val copiedState = movedVm.uiState.value
        assertFalse(copiedState.isEditingProvisioned)
        assertNull(copiedState.updateRefusal)
        assertNull(copiedState.failure)
        assertEquals(SetupStep.REPOSITORY, copiedState.step)
        assertNull(copiedState.draft.publishedDigest)
        assertTrue(copiedState.draft.id != taskId)
        assertEquals("Attempt after moved head", copiedState.draft.title)
        movedVm.onRepositoryChanged("acme/other-repo")
        assertEquals("acme/other-repo", movedVm.uiState.value.draft.repository)

        // 2. Refuses when remote branch is missing
        provider.branches.remove(branch)
        val missingVm = viewModel(provisionedTaskRepository = repo, journal = fileJournal)
        missingVm.start(null, editTaskId = taskId)
        missingVm.onTitleChanged("Attempt missing branch")
        missingVm.updateTask()
        advanceUntilIdle()
        assertEquals(TaskUpdateRefusalReason.BRANCH_MISSING, missingVm.uiState.value.updateRefusal?.reason)

        // Restore branch head for subsequent journal & committed delivery refusal checks
        provider.seedBranch(RepositoryRef("acme", "widgets"), branch, headV1)

        // 3a. Refuses when OperationJournal has a pending intent
        fileJournal.recordIntent(
            OperationIntent(
                operationId = "commit-$taskId-pending",
                taskId = taskId,
                operationType = OperationType.COMMIT,
                repository = "acme/widgets",
                branch = branch,
                baseSha = headV1,
                recordedAtMillis = 100L,
            ),
        )
        val intentVm = viewModel(provisionedTaskRepository = repo, journal = fileJournal)
        intentVm.start(null, editTaskId = taskId)
        intentVm.onTitleChanged("Attempt during pending intent")
        intentVm.updateTask()
        advanceUntilIdle()
        assertEquals(TaskUpdateRefusalReason.UNFINISHED_OPERATION, intentVm.uiState.value.updateRefusal?.reason)

        // 3b. Refuses when a new journal instance marks the interrupted intent as OUTCOME_UNKNOWN
        val restartedJournal = FileOperationJournal(journalDir, dispatcher)
        restartedJournal.markUncertainOnRestart()
        val unknownVm = viewModel(provisionedTaskRepository = repo, journal = restartedJournal)
        unknownVm.start(null, editTaskId = taskId)
        unknownVm.onTitleChanged("Attempt after unknown restart")
        unknownVm.updateTask()
        advanceUntilIdle()
        assertEquals(TaskUpdateRefusalReason.UNFINISHED_OPERATION, unknownVm.uiState.value.updateRefusal?.reason)

        // 4. Refuses when delivery is already committed
        val currentRecord = repo.load(taskId)!!
        repo.update(
            taskId = taskId,
            expectedRecordVersion = currentRecord.recordVersion,
            eventKind = "delivery_committed",
            eventDetail = "Committed",
        ) { it.copy(commitSha = "c".repeat(40)) }
        val cleanJournal = InMemoryOperationJournal()
        val committedVm = viewModel(provisionedTaskRepository = repo, journal = cleanJournal)
        committedVm.start(null, editTaskId = taskId)
        committedVm.onTitleChanged("Attempt after commit")
        committedVm.updateTask()
        advanceUntilIdle()
        assertEquals(TaskUpdateRefusalReason.DELIVERY_COMMITTED, committedVm.uiState.value.updateRefusal?.reason)
        assertEquals(1, repo.listContractRevisions(taskId).size)
    }

    @Test
    fun `single-document template covers the retired no-wizard single-output task use`() = runTest {
        val repo = InMemoryProvisionedTaskRepository()
        val viewModel = viewModel(provisionedTaskRepository = repo)
        viewModel.start(null)
        advanceUntilIdle()

        viewModel.onRepositoryChanged("acme/widgets")
        viewModel.onTokenChanged("ghp_secret")
        viewModel.onTitleChanged("Summarize architecture")
        viewModel.applyTemplate(TaskTemplates.SINGLE_DOCUMENT.id)
        viewModel.onObjectiveChanged("Summarize the module boundaries in one markdown document.")
        advanceUntilIdle()

        val draft = viewModel.uiState.value.draft
        assertEquals(1, draft.deliverables.size)
        assertEquals("docs/result.md", draft.deliverables.single().path)
        assertEquals("markdown-basic", draft.deliverables.single().validator)
        assertEquals(1, draft.successCriteria.size)

        viewModel.provision()
        advanceUntilIdle()

        val provisioned = viewModel.uiState.value.provisioned
        assertNotNull(provisioned)
        assertEquals("acme/widgets", provisioned!!.repository)
        assertEquals("Summarize architecture", provisioned.title)
        assertEquals(listOf("docs/result.md"), provisioned.deliverables.map { it.path })
        assertNotNull(repo.load(provisioned.taskId))
    }
}

/**
 * The identity generator of the tests, so that the identifiers of a test are stable.
 */
class FakeIdentityGenerator : TaskIdentityGenerator {

    private var counter = 0

    override fun newTaskId(): String {
        counter += 1
        return "task-" + counter.toString().padStart(10, '0')
    }

    override fun newExecutionId(taskId: String): String {
        counter += 1
        return "exec-" + counter.toString().padStart(10, '0')
    }

    override fun branchName(taskId: String): String = "bbranch/" + taskId

    override fun taskDirectory(taskId: String): String = ".bbranch/tasks/" + taskId

    override fun outputDirectory(taskId: String): String = taskDirectory(taskId) + "/outputs"

    override fun outputPath(taskId: String, fileName: String): String = outputDirectory(taskId) + "/" + fileName

    override fun rejectionReason(taskId: String, path: String): String? = null

    override fun rejectionReasonForFileName(fileName: String): String? = null
}
