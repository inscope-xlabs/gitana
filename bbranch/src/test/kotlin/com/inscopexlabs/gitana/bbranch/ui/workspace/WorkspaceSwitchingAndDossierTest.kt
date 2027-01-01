package com.inscopexlabs.gitana.bbranch.ui.workspace

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.SavedStateHandle
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.inscopexlabs.gitana.bbranch.application.InMemoryProvisionedTaskRepository
import com.inscopexlabs.gitana.bbranch.application.recovery.CredentialRecoveryState
import com.inscopexlabs.gitana.bbranch.application.recovery.CredentialResumeReport
import com.inscopexlabs.gitana.bbranch.application.recovery.ParkedTaskReport
import com.inscopexlabs.gitana.bbranch.domain.TaskProfile
import com.inscopexlabs.gitana.bbranch.github.FakeGitHubPort
import com.inscopexlabs.gitana.bbranch.github.InMemoryGitHubTokenSource
import com.inscopexlabs.gitana.bbranch.model.RepositoryRef
import com.inscopexlabs.gitana.bbranch.provision.ContractProvisioner
import com.inscopexlabs.gitana.bbranch.provision.InMemoryOperationJournal
import com.inscopexlabs.gitana.bbranch.setup.AgentCapability
import com.inscopexlabs.gitana.bbranch.setup.FakeIdentityGenerator
import com.inscopexlabs.gitana.bbranch.setup.InMemoryPublishedContractStore
import com.inscopexlabs.gitana.bbranch.setup.InMemoryTaskSetupDraftStore
import com.inscopexlabs.gitana.bbranch.setup.InMemoryTemplateStore
import com.inscopexlabs.gitana.bbranch.setup.TaskSetupViewModel
import com.inscopexlabs.gitana.bbranch.ui.task.TaskTab
import com.inscopexlabs.gitana.bbranch.ui.task.TaskViewModel
import com.inscopexlabs.gitana.bbranch.v31.response.ResponseState
import com.inscopexlabs.gitana.bbranch.v31.transfer.SignOffDecision
import com.inscopexlabs.gitana.bbranch.v31.ui.V31OperatorScreen
import com.inscopexlabs.gitana.bbranch.v31.workflow.V31ActionResult
import com.inscopexlabs.gitana.bbranch.v31.workflow.V31ResponseView
import com.inscopexlabs.gitana.bbranch.v31.workflow.V31TaskView
import com.inscopexlabs.gitana.bbranch.v31.workflow.V31ViewModel
import com.inscopexlabs.gitana.bbranch.v31.workflow.V31Workflow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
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
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * Phase 5.2 verification tests (implementation-plan.md §8, UI-1..UI-9, ADD-007, PIR-015):
 * - A -> B -> C -> A task workspace switching without cross-task state leakage
 * - Restart reconstruction from repository + SavedStateHandle (tab, section, record_version)
 * - Every command carries taskId, expectedRecordVersion, and attemptId
 * - Profile section visibility (DOSSIER hides ARTIFACTS; SINGLE_BRANCH shows all 9)
 * - Token-waiting banner lists waiting taskIds accurately
 * - Dossier entry to freeze -> issue -> submit flow in V31OperatorScreen with agentVerified=false
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], qualifiers = "w411dp-h915dp-xxhdpi")
@OptIn(ExperimentalCoroutinesApi::class)
class WorkspaceSwitchingAndDossierTest {

    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var port: FakeGitHubPort
    private lateinit var repo: InMemoryProvisionedTaskRepository
    private lateinit var identity: FakeIdentityGenerator
    private lateinit var journal: InMemoryOperationJournal

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        port = FakeGitHubPort()
        repo = InMemoryProvisionedTaskRepository()
        identity = FakeIdentityGenerator()
        journal = InMemoryOperationJournal()
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun provisionTask(title: String, deliverable: String): String {
        val tokenSource = InMemoryGitHubTokenSource().apply { setToken("ghp_tok") }
        val setupVm = TaskSetupViewModel(
            savedStateHandle = SavedStateHandle(),
            draftStore = InMemoryTaskSetupDraftStore(),
            publishedStore = InMemoryPublishedContractStore(),
            templateStore = InMemoryTemplateStore(),
            gitHub = port,
            tokenSource = tokenSource,
            identity = identity,
            provisioner = ContractProvisioner(port, journal, identity),
            provisionedTaskRepository = repo,
        )
        setupVm.start(null)
        setupVm.onRepositoryChanged("acme/widgets")
        setupVm.onTokenChanged("ghp_tok")
        setupVm.onTitleChanged(title)
        setupVm.onObjectiveChanged("Deliver $deliverable")
        setupVm.onSuccessCriterionAdded("Matches contract")
        setupVm.onDeliverableAdded(deliverable)
        setupVm.onCapabilityChanged(AgentCapability.PATCH_ONLY)
        setupVm.provision()
        return setupVm.uiState.value.provisioned!!.taskId
    }

    private fun buildTaskVm(taskId: String, savedStateHandle: SavedStateHandle = SavedStateHandle()): TaskViewModel =
        TaskViewModel(
            taskId = taskId,
            savedStateHandle = savedStateHandle,
            provisionedTaskRepository = repo,
            gitHub = port,
            clipboard = { true },
            share = { _, _ -> true },
        )

    @Test
    fun switchBetweenThreeTasksPreservesIsolationAndRestoresAfterRestart() {
        val taskA = provisionTask("Task A", "src/A.kt")
        val taskB = provisionTask("Task B", "src/B.kt")
        val taskC = provisionTask("Task C", "src/C.kt")

        val handleA = SavedStateHandle()
        val handleB = SavedStateHandle()
        val handleC = SavedStateHandle()

        val vmA = buildTaskVm(taskA, handleA)
        val vmB = buildTaskVm(taskB, handleB)
        val vmC = buildTaskVm(taskC, handleC)

        // Mutate A, B, C differently to prove A -> B -> C -> A isolation.
        vmA.selectTab(TaskTab.DETAILS)
        vmA.selectSection(WorkspaceSection.CONTRACT)
        vmA.copyInstructions()
        val versionAAfterCopy = vmA.uiState.value.recordVersion

        vmB.selectTab(TaskTab.DELIVERY)
        vmB.selectSection(WorkspaceSection.BRANCHES)
        val versionB = vmB.uiState.value.recordVersion

        vmC.selectTab(TaskTab.HANDOFF)
        vmC.selectSection(WorkspaceSection.HISTORY)

        // Returning to A shows A's exact state and command meta, never B's or C's.
        assertEquals(taskA, vmA.uiState.value.taskId)
        assertEquals(TaskTab.DETAILS, vmA.uiState.value.selectedTab)
        assertEquals(WorkspaceSection.CONTRACT, vmA.uiState.value.selectedSection)
        assertEquals(taskA, vmA.uiState.value.lastCommandMeta?.taskId)
        assertNotNull(vmA.uiState.value.lastCommandMeta?.expectedRecordVersion)
        assertEquals(versionB, vmB.uiState.value.recordVersion)

        // Simulate process death & restart for Task A using SavedStateHandle + persistent repository.
        val restartedVmA = buildTaskVm(taskA, handleA)
        assertEquals(taskA, restartedVmA.uiState.value.taskId)
        assertEquals(TaskTab.DETAILS, restartedVmA.uiState.value.selectedTab)
        assertEquals(WorkspaceSection.CONTRACT, restartedVmA.uiState.value.selectedSection)
        assertEquals(versionAAfterCopy, restartedVmA.uiState.value.recordVersion)
    }

    @Test
    fun visibleSectionsHideArtifactsForDossierAndKeepAllNineForSingleBranch() {
        val single = visibleWorkspaceSections(TaskProfile.SINGLE_BRANCH)
        val dossier = visibleWorkspaceSections(TaskProfile.DOSSIER)

        assertEquals(9, single.size)
        assertTrue(WorkspaceSection.ARTIFACTS in single)
        assertEquals(8, dossier.size)
        assertFalse(WorkspaceSection.ARTIFACTS in dossier)
    }

    @Test
    fun tokenWaitingBannerListsOnlyTokenBlockedTasks() {
        val report = CredentialResumeReport(
            credentialState = CredentialRecoveryState.TOKEN_REJECTED,
            parkedTasks = listOf(
                ParkedTaskReport("task-2", RepositoryRef("a", "b"), CredentialRecoveryState.TOKEN_REJECTED, listOf("op-1"), "AUTH", "401"),
                ParkedTaskReport("task-1", RepositoryRef("a", "b"), CredentialRecoveryState.NO_TOKEN, listOf("op-2"), "AUTH", "missing"),
                ParkedTaskReport("task-3", RepositoryRef("a", "b"), CredentialRecoveryState.OFFLINE, listOf("op-3"), "NET", "offline"),
            ),
            resumedRun = null,
            resumedTaskIds = emptyList(),
        )

        val globalBanner = TokenWaitingBannerState.fromReport(report)
        assertNotNull(globalBanner)
        assertTrue(globalBanner!!.isVisible)
        assertEquals(listOf("task-1", "task-2"), globalBanner.waitingTaskIds)

        assertNull(TokenWaitingBannerState.fromReport(report, taskIdFilter = "task-3"))
        assertEquals(listOf("task-1", "task-2"), TokenWaitingBannerState.fromReport(report, taskIdFilter = "task-1")?.waitingTaskIds)
    }

    @Test
    fun dossierEndToEndFreezeIssueAndSubmitCarriesIdsAndNeverSetsAgentVerified() {
        val workflow = RecordingDossierWorkflow()
        val vm = V31ViewModel(
            workflow = workflow,
            repository = RepositoryRef("", ""),
            taskId = "",
        )

        composeRule.setContent {
            V31OperatorScreen(
                viewModel = vm,
                onBack = {},
            )
        }

        // ARTIFACTS section chip must be hidden for DOSSIER profile.
        composeRule.onNodeWithTag("bbranch_workspace_section_chip_artifacts").assertDoesNotExist()
        composeRule.onNodeWithTag("bbranch_workspace_section_chip_contract").assertIsDisplayed()

        // 1. Enter operator token and create/freeze dossier task.
        composeRule.onNodeWithTag("v31_operator_token_field").performScrollTo().performTextInput("ghp_operator")
        composeRule.onNodeWithTag("v31_freeze_repo_field").performScrollTo().performTextInput("acme/dossier")
        composeRule.onNodeWithTag("v31_freeze_contract_field").performScrollTo().performTextInput("""{"task":{"task_id":"d-1"}}""")
        composeRule.onNodeWithTag("v31_freeze_add_file_button").performScrollTo().performClick()
        composeRule.onNodeWithTag("v31_freeze_file_0_path").performScrollTo().performTextInput("dossier/brief.md")
        composeRule.onNodeWithTag("v31_freeze_file_0_content").performScrollTo().performTextInput("# Brief")
        composeRule.onNodeWithTag("v31_freeze_submit_button").performScrollTo().assertIsEnabled().performClick()

        composeRule.waitUntil(timeoutMillis = 5_000) { workflow.freezeCalled && vm.state.value.task.frozen }
        assertEquals("d-1", vm.state.value.frozenTaskId)
        assertEquals("d-1", vm.state.value.lastCommandMeta?.taskId)

        // 2. Issue a response.
        composeRule.onNodeWithTag("v31_issue_agent_id_field").performScrollTo().performTextInput("worker-1")
        composeRule.onNodeWithTag("v31_issue_assignment_id_field").performScrollTo().performTextInput("assign-1")
        composeRule.onNodeWithTag("v31_issue_response_button").performScrollTo().assertIsEnabled().performClick()

        composeRule.waitUntil(timeoutMillis = 5_000) { vm.state.value.task.responses.size == 1 }
        val responseId = vm.state.value.task.responses.single().responseId

        // 3. Submit response files — must pass agentVerified = false (UI-3, no checkbox bypass).
        composeRule.onNodeWithTag("v31_submit_add_file_$responseId").performScrollTo().performClick()
        composeRule.onNodeWithTag("v31_submit_file_${responseId}_0_path").performScrollTo().performTextInput("out/answer.md")
        composeRule.onNodeWithTag("v31_submit_file_${responseId}_0_content").performScrollTo().performTextInput("Done")
        composeRule.onNodeWithTag("v31_submit_response_$responseId").performScrollTo().assertIsEnabled().performClick()

        composeRule.waitUntil(timeoutMillis = 5_000) { workflow.lastSubmittedResponseId == responseId }
        assertEquals(responseId, vm.state.value.lastCommandMeta?.attemptId)
        assertEquals("d-1", vm.state.value.lastCommandMeta?.taskId)
        assertFalse(workflow.lastSubmittedAgentVerified!!)
    }

    private class RecordingDossierWorkflow : V31Workflow {
        var freezeCalled = false
        var lastSubmittedResponseId: String? = null
        var lastSubmittedAgentVerified: Boolean? = null
        private var current = V31TaskView.empty("")

        override suspend fun view(taskId: String): V31TaskView =
            if (current.taskId == taskId) current else V31TaskView.empty(taskId)

        override suspend fun freeze(
            repository: RepositoryRef,
            contractText: String,
            files: Map<String, ByteArray>,
            token: String,
        ): V31ActionResult {
            freezeCalled = true
            current = V31TaskView(
                taskId = "d-1",
                frozen = true,
                baseSha = "abc123",
                taskBranch = "bbranch/d-1",
                responses = emptyList(),
                delivered = false,
                pullRequestUrl = null,
                pausedForStaleMain = false,
                rebuildAuthorized = false,
            )
            return V31ActionResult.done(listOf("Frozen"), mapOf("task_id" to "d-1", "commit_sha" to "def456"))
        }

        override suspend fun issueResponse(
            repository: RepositoryRef,
            taskId: String,
            agentId: String,
            assignmentId: String,
        ): V31ActionResult {
            val response = V31ResponseView(
                responseId = "resp-1",
                agentId = agentId,
                state = ResponseState.ISSUED,
                revision = 0,
                commitSha = null,
                failedGates = emptyList(),
                signOffDecision = null,
                conflictReason = null,
            )
            current = current.copy(responses = current.responses + response)
            return V31ActionResult.done(listOf("Issued"), mapOf("response_id" to "resp-1"))
        }

        override suspend fun submitResponse(
            repository: RepositoryRef,
            taskId: String,
            responseId: String,
            files: Map<String, ByteArray>,
            agentVerified: Boolean,
        ): V31ActionResult {
            lastSubmittedResponseId = responseId
            lastSubmittedAgentVerified = agentVerified
            current = current.copy(
                responses = current.responses.map {
                    if (it.responseId == responseId) it.copy(state = ResponseState.SUBMITTED, revision = 1) else it
                },
            )
            return V31ActionResult.done(listOf("Submitted"))
        }

        override suspend fun signOff(
            taskId: String,
            responseId: String,
            token: String,
            decision: SignOffDecision,
            reason: String?,
        ): V31ActionResult = V31ActionResult.refused("unused")

        override suspend fun transfer(repository: RepositoryRef, taskId: String, responseId: String): V31ActionResult =
            V31ActionResult.refused("unused")

        override suspend fun deliver(repository: RepositoryRef, taskId: String, targetBranch: String): V31ActionResult =
            V31ActionResult.refused("unused")

        override suspend fun authorizeRebuild(taskId: String, newBaseSha: String, token: String, reason: String): V31ActionResult =
            V31ActionResult.refused("unused")
    }
}
