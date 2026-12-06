package com.inscopexlabs.gitana.bbranch.setup

import androidx.lifecycle.SavedStateHandle
import com.inscopexlabs.gitana.bbranch.contract.ContractIssueCode
import com.inscopexlabs.gitana.bbranch.contract.Transport
import com.inscopexlabs.gitana.bbranch.github.FakeGitHubPort
import com.inscopexlabs.gitana.bbranch.github.GitHubTokenSource
import com.inscopexlabs.gitana.bbranch.github.InMemoryGitHubTokenSource
import com.inscopexlabs.gitana.bbranch.github.RepositoryAccess
import com.inscopexlabs.gitana.bbranch.model.RepositoryRef
import com.inscopexlabs.gitana.bbranch.provision.ContractProvisioner
import com.inscopexlabs.gitana.bbranch.provision.InMemoryOperationJournal
import com.inscopexlabs.gitana.bbranch.provision.ProvisioningState
import com.inscopexlabs.gitana.bbranch.task.TaskIdentityGenerator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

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

    private fun viewModel() = TaskSetupViewModel(
        savedStateHandle = SavedStateHandle(),
        draftStore = drafts,
        publishedStore = published,
        templateStore = templates,
        gitHub = provider,
        tokenSource = tokenSource,
        identity = identity,
        provisioner = ContractProvisioner(
            gitHub = provider,
            journal = InMemoryOperationJournal(),
            identity = identity,
        ),
        clipboard = { true },
        share = { _, _ -> true },
    )

    @Test
    fun `the wizard opens with a new draft on the first step`() = runTest {
        val viewModel = viewModel()

        viewModel.start(null)

        val state = viewModel.uiState.value
        assertTrue(state.loaded)
        assertEquals(SetupStep.REPOSITORY, state.step)
        assertEquals("task-1", state.draft.id)
    }

    @Test
    fun `a change of the draft is written to the store`() = runTest {
        val viewModel = viewModel()
        viewModel.start(null)

        viewModel.onTitleChanged("Add the greeting")

        assertEquals("Add the greeting", drafts.load("task-1")?.title)
    }

    @Test
    fun `the token is never written to the store`() = runTest {
        val viewModel = viewModel()
        viewModel.start(null)

        viewModel.onTokenChanged("ghp_secret_value")

        assertEquals("ghp_secret_value", tokenSource.currentToken())
        val stored = drafts.load("task-1")
        assertNotNull(stored)
        // The draft has no field for a token at all, so the token cannot reach the store.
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
    fun `a contract with a problem is not published`() = runTest {
        val viewModel = viewModel()
        viewModel.start(null)
        viewModel.onRepositoryChanged("acme/widgets")
        viewModel.onTokenChanged("ghp_secret")
        viewModel.onTitleChanged("Add the greeting")
        viewModel.onObjectiveChanged("Write the greeting service.")

        viewModel.publish()

        val state = viewModel.uiState.value
        assertNull(state.published)
        assertEquals("CONTRACT_INVALID", state.failure?.code)
        assertTrue(state.issues.any { it.code == ContractIssueCode.NO_DELIVERABLES.name })
        assertTrue(state.issues.any { it.step == SetupStep.DELIVERABLES })
    }

    @Test
    fun `a valid contract is published and frozen with its digest`() = runTest {
        val viewModel = viewModel()
        viewModel.start(null)
        viewModel.onRepositoryChanged("acme/widgets")
        viewModel.onTokenChanged("ghp_secret")
        viewModel.onTitleChanged("Add the greeting")
        viewModel.onObjectiveChanged("Write the greeting service.")
        viewModel.onDeliverableAdded("src/main/kotlin/Hello.kt")

        viewModel.publish()

        val state = viewModel.uiState.value
        assertNotNull(state.published)
        assertEquals(64, state.published!!.digest.length)
        assertEquals(state.published!!.digest, published.load("task-1")?.digest)
        assertEquals(SetupNotice.CONTRACT_PUBLISHED, state.notice)
        assertEquals(state.published!!.digest, drafts.load("task-1")?.publishedDigest)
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
        resumed.start("task-1")

        assertEquals("Add the greeting", resumed.uiState.value.draft.title)
        assertEquals(SetupStep.CAPABILITIES, resumed.uiState.value.step)
    }

    @Test
    fun `a draft is copied under a new identity`() = runTest {
        val viewModel = viewModel()
        viewModel.start(null)
        viewModel.onTitleChanged("Add the greeting")
        viewModel.onDeliverableAdded("src/main/kotlin/Hello.kt")

        val copy = viewModel()
        copy.start(null)
        copy.copyFromDraft("task-1")

        assertEquals("Add the greeting", copy.uiState.value.draft.title)
        assertEquals(1, copy.uiState.value.draft.deliverables.size)
        assertTrue(copy.uiState.value.draft.id != "task-1")
    }

    @Test
    fun `the task branch is provisioned from the frozen contract`() = runTest {
        val viewModel = viewModel()
        viewModel.start(null)
        viewModel.onRepositoryChanged("acme/widgets")
        viewModel.onTokenChanged("ghp_secret")
        viewModel.onTitleChanged("Add the greeting")
        viewModel.onObjectiveChanged("Write the greeting service.")
        viewModel.onDeliverableAdded("src/main/kotlin/Hello.kt")

        viewModel.provision()

        val provisioned = viewModel.uiState.value.provisioned
        assertNotNull(provisioned)
        assertEquals("bbranch/task-1", provisioned!!.branch)
        assertEquals(ProvisioningState.PROVISIONED, provisioned.state)
        assertEquals(64, provisioned.contractDigest.length)
        assertTrue(provider.branches.containsKey("bbranch/task-1"))
        assertTrue(provider.files.keys.any { it.endsWith("/TASK.md") })
    }

    @Test
    fun `the instructions are copied and the execution stands at submitted`() = runTest {
        val viewModel = viewModel()
        viewModel.start(null)
        viewModel.onRepositoryChanged("acme/widgets")
        viewModel.onTokenChanged("ghp_secret")
        viewModel.onTitleChanged("Add the greeting")
        viewModel.onObjectiveChanged("Write the greeting service.")
        viewModel.onDeliverableAdded("src/main/kotlin/Hello.kt")
        viewModel.provision()

        viewModel.copyInstructions()

        assertEquals(ProvisioningState.SUBMITTED, viewModel.uiState.value.provisioned?.state)
        assertEquals(SetupNotice.INSTRUCTIONS_COPIED, viewModel.uiState.value.notice)
    }

    @Test
    fun `the agent is marked as started and then as working`() = runTest {
        val viewModel = viewModel()
        viewModel.start(null)
        viewModel.onRepositoryChanged("acme/widgets")
        viewModel.onTokenChanged("ghp_secret")
        viewModel.onTitleChanged("Add the greeting")
        viewModel.onObjectiveChanged("Write the greeting service.")
        viewModel.onDeliverableAdded("src/main/kotlin/Hello.kt")
        viewModel.provision()

        viewModel.markAgentStarted()
        assertEquals(ProvisioningState.ACCEPTED, viewModel.uiState.value.provisioned?.state)

        viewModel.markAgentStarted()
        assertEquals(ProvisioningState.RUNNING, viewModel.uiState.value.provisioned?.state)
    }

    @Test
    fun `the delivery is checked against the frozen contract`() = runTest {
        val viewModel = viewModel()
        viewModel.start(null)
        viewModel.onRepositoryChanged("acme/widgets")
        viewModel.onTokenChanged("ghp_secret")
        viewModel.onTitleChanged("Add the greeting")
        viewModel.onObjectiveChanged("Write the greeting service.")
        viewModel.onDeliverableAdded("src/main/kotlin/Hello.kt")
        val contract = viewModel.currentContract()

        viewModel.onDeliveryTextChanged(envelopeOf(contract))
        viewModel.validateDelivery()

        val outcome = viewModel.uiState.value.deliveryOutcome
        assertNotNull(outcome)
        assertTrue(outcome!!.accepted)
        assertEquals(1, outcome.files.size)
    }

    @Test
    fun `a refused delivery offers a correction prompt`() = runTest {
        val viewModel = viewModel()
        viewModel.start(null)
        viewModel.onRepositoryChanged("acme/widgets")
        viewModel.onTokenChanged("ghp_secret")
        viewModel.onTitleChanged("Add the greeting")
        viewModel.onObjectiveChanged("Write the greeting service.")
        viewModel.onDeliverableAdded("src/main/kotlin/Hello.kt")
        val contract = viewModel.currentContract()

        viewModel.onDeliveryTextChanged(envelopeOf(contract).replace("hello", "hello {"))
        viewModel.validateDelivery()
        viewModel.buildCorrectionPrompt()

        val outcome = viewModel.uiState.value.deliveryOutcome
        assertNotNull(outcome)
        assertTrue(!outcome!!.accepted)
        assertNotNull(viewModel.uiState.value.correctionPrompt)
    }

    @Test
    fun `a new draft shows nothing of the task that was open before`() = runTest {
        val viewModel = viewModel()
        viewModel.start(null)
        viewModel.onRepositoryChanged("acme/widgets")
        viewModel.onTokenChanged("ghp_secret")
        viewModel.onTitleChanged("Add the greeting")
        viewModel.onObjectiveChanged("Write the greeting service.")
        viewModel.onDeliverableAdded("src/main/kotlin/Hello.kt")
        viewModel.provision()
        viewModel.goTo(SetupStep.REVIEW)
        viewModel.onDeliveryTextChanged("the reply of the first agent")
        assertNotNull(viewModel.uiState.value.provisioned)

        viewModel.start(null)

        val state = viewModel.uiState.value
        assertTrue(state.draft.id != "task-1")
        assertNull(state.provisioned)
        assertEquals("", state.deliveryText)
        assertNull(state.deliveryOutcome)
        // The step of the first task is not carried over to the new one.
        assertEquals(SetupStep.REPOSITORY, state.step)
    }

    @Test
    fun `coming back to the draft that is open keeps its live task`() = runTest {
        val viewModel = viewModel()
        viewModel.start(null)
        viewModel.onRepositoryChanged("acme/widgets")
        viewModel.onTokenChanged("ghp_secret")
        viewModel.onTitleChanged("Add the greeting")
        viewModel.onObjectiveChanged("Write the greeting service.")
        viewModel.onDeliverableAdded("src/main/kotlin/Hello.kt")
        viewModel.provision()
        viewModel.goTo(SetupStep.REVIEW)
        viewModel.onDeliveryTextChanged("the reply of the agent")

        // The shell opens the same draft again, for example for a text shared into the app.
        viewModel.start("task-1")

        val state = viewModel.uiState.value
        assertEquals("task-1", state.draft.id)
        assertNotNull(state.provisioned)
        assertEquals("the reply of the agent", state.deliveryText)
        assertEquals(SetupStep.REVIEW, state.step)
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
}

/**
 * The envelope of a delivery that matches the contract.
 */
private fun envelopeOf(contract: com.inscopexlabs.gitana.bbranch.contract.BuildTaskContract): String {
    val path = contract.delivery.requiredArtifacts[0].path
    val manifest = "{\"files\":[{\"path\":\"" + path + "\",\"media_type\":\"text/plain\"}]}"
    return listOf(
        "--- BEGIN GITANA DELIVERY v1 ---",
        "contract: " + contract.contract.name,
        "contract_version: " + contract.contract.version,
        "contract_digest: " + contract.digest(),
        "task_id: " + contract.task.taskId,
        "execution_id: " + contract.task.executionId,
        "manifest: " + manifest,
        "--- FILE " + path + " ---",
        "hello",
        "--- END FILE " + path + " ---",
        "--- END GITANA DELIVERY v1 ---",
    ).joinToString("\n")
}

/**
 * The identity generator of the tests, so that the identifiers of a test are stable.
 */
class FakeIdentityGenerator : TaskIdentityGenerator {

    private var counter = 0

    override fun newTaskId(): String {
        counter += 1
        return "task-" + counter
    }

    override fun newExecutionId(taskId: String): String {
        counter += 1
        return "exec-" + counter
    }

    override fun branchName(taskId: String): String = "bbranch/" + taskId

    override fun taskDirectory(taskId: String): String = ".bbranch/tasks/" + taskId

    override fun outputDirectory(taskId: String): String = taskDirectory(taskId) + "/outputs"

    override fun outputPath(taskId: String, fileName: String): String = outputDirectory(taskId) + "/" + fileName

    override fun rejectionReason(taskId: String, path: String): String? = null

    override fun rejectionReasonForFileName(fileName: String): String? = null
}
