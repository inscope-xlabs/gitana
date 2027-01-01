package com.inscopexlabs.gitana.bbranch.ui.dashboard

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onChildAt
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.inscopexlabs.gitana.bbranch.application.CreateTaskCommand
import com.inscopexlabs.gitana.bbranch.application.InMemoryTaskTransitionBoundary
import com.inscopexlabs.gitana.bbranch.application.IssueAttemptCommand
import com.inscopexlabs.gitana.bbranch.application.PhaseTransitionEvidence
import com.inscopexlabs.gitana.bbranch.application.RecordOperationCommand
import com.inscopexlabs.gitana.bbranch.application.RoomTaskTransitionBoundary
import com.inscopexlabs.gitana.bbranch.application.TaskTransitionBoundary
import com.inscopexlabs.gitana.bbranch.application.TransitionOperationCommand
import com.inscopexlabs.gitana.bbranch.application.TransitionPhaseCommand
import com.inscopexlabs.gitana.bbranch.data.database.BuildBranchDatabase
import com.inscopexlabs.gitana.bbranch.domain.OperationState
import com.inscopexlabs.gitana.bbranch.domain.OperationTransitionContext
import com.inscopexlabs.gitana.bbranch.domain.TaskPhase
import com.inscopexlabs.gitana.bbranch.domain.TaskProfile
import com.inscopexlabs.gitana.bbranch.domain.TransitionActor
import com.inscopexlabs.gitana.bbranch.domain.TransitionResult
import com.inscopexlabs.gitana.bbranch.github.FakeGitHubPort
import com.inscopexlabs.gitana.bbranch.github.InMemoryGitHubTokenSource
import com.inscopexlabs.gitana.bbranch.github.NoOpCredentialPersistence
import com.inscopexlabs.gitana.bbranch.setup.InMemoryTaskSetupDraftStore
import com.inscopexlabs.gitana.bbranch.storage.InMemoryArtifactStore
import com.inscopexlabs.gitana.bbranch.storage.InMemoryTaskRecordStore
import com.inscopexlabs.gitana.bbranch.task.AgentPromptBuilder
import com.inscopexlabs.gitana.bbranch.task.DefaultTaskIdentityGenerator
import com.inscopexlabs.gitana.bbranch.ui.BuildBranchScreen
import com.inscopexlabs.gitana.bbranch.ui.BuildBranchViewModel
import com.inscopexlabs.gitana.bbranch.ui.HomeTaskKind
import com.inscopexlabs.gitana.bbranch.workflow.BuildBranchCoordinator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * Integration tests for the Phase 5.1 dashboard:
 * - Room & in-memory `listAllTasks()` enrichment (including dossier, terminal, and archived tasks)
 * - Non-destructive archive/unarchive round-trip via `TaskTransitionBoundary` (LIF-2, Q16 A)
 * - SavedStateHandle persistence of filter/search/sort
 * - Compose UI interactions for search, filter chips, sort menu, filtered empty state, archive dialog, and dossier tap routing
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], qualifiers = "w411dp-h915dp-xxhdpi")
@OptIn(ExperimentalCoroutinesApi::class)
class DashboardViewModelAndScreenTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val provider = FakeGitHubPort()

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun newViewModel(
        boundary: TaskTransitionBoundary,
        savedStateHandle: SavedStateHandle = SavedStateHandle(),
    ): BuildBranchViewModel {
        val coordinator = BuildBranchCoordinator(
            gitHub = provider,
            artifacts = InMemoryArtifactStore(),
            identity = DefaultTaskIdentityGenerator(),
            promptBuilder = AgentPromptBuilder(),
            dispatcher = UnconfinedTestDispatcher(),
            records = InMemoryTaskRecordStore(),
            clock = { 5_000L },
            newCorrelationId = { "cid" },
            transitionBoundary = boundary,
        )
        return BuildBranchViewModel(
            savedStateHandle = savedStateHandle,
            coordinator = coordinator,
            tokenSource = InMemoryGitHubTokenSource(),
            clipboard = { true },
            draftStore = InMemoryTaskSetupDraftStore(),
            credentialPersistence = NoOpCredentialPersistence(),
            provisionedTaskRepository = null,
            transitionBoundary = boundary,
        )
    }

    private fun <T> requireApplied(result: TransitionResult<T>): T = when (result) {
        is TransitionResult.Applied -> result.value
        is TransitionResult.Rejected -> throw AssertionError("Expected transition Applied but got Rejected: ${result.error.message}")
    }

    private suspend fun seedCompleteTask(
        boundary: TaskTransitionBoundary,
        taskId: String,
        title: String,
        repo: String,
    ) {
        val baseSha = "a".repeat(40)
        val digest = "d".repeat(64)
        var v = requireApplied(
            boundary.createTask(
                CreateTaskCommand(
                    taskId = taskId,
                    profile = TaskProfile.SINGLE_BRANCH,
                    title = title,
                    repositorySlug = repo,
                    baseSha = baseSha,
                    creatorSubject = "op-1",
                ),
            ),
        ).recordVersion

        v = requireApplied(
            boundary.transitionPhase(
                TransitionPhaseCommand(
                    taskId = taskId,
                    expectedPhase = TaskPhase.DRAFT,
                    expectedRecordVersion = v,
                    targetPhase = TaskPhase.FROZEN,
                    actor = TransitionActor.OPERATOR,
                    context = PhaseTransitionEvidence(
                        contractValidated = true,
                        contractRevision = 1,
                        contractDigest = digest,
                        operatorSubject = "op-1",
                    ),
                ),
            ),
        ).recordVersion

        v = requireApplied(
            boundary.transitionPhase(
                TransitionPhaseCommand(
                    taskId = taskId,
                    expectedPhase = TaskPhase.FROZEN,
                    expectedRecordVersion = v,
                    targetPhase = TaskPhase.ACTIVE,
                    actor = TransitionActor.SYSTEM,
                    context = PhaseTransitionEvidence(
                        workspaceVerified = true,
                        branchHeadSha = baseSha,
                        provisioningOperationIds = listOf("prov-$taskId"),
                    ),
                ),
            ),
        ).recordVersion

        v = requireApplied(
            boundary.transitionPhase(
                TransitionPhaseCommand(
                    taskId = taskId,
                    expectedPhase = TaskPhase.ACTIVE,
                    expectedRecordVersion = v,
                    targetPhase = TaskPhase.COLLECTING,
                    actor = TransitionActor.SYSTEM,
                    context = PhaseTransitionEvidence(submissionId = "sub-1"),
                ),
            ),
        ).recordVersion

        v = requireApplied(
            boundary.transitionPhase(
                TransitionPhaseCommand(
                    taskId = taskId,
                    expectedPhase = TaskPhase.COLLECTING,
                    expectedRecordVersion = v,
                    targetPhase = TaskPhase.DELIVERING,
                    actor = TransitionActor.OPERATOR,
                    context = PhaseTransitionEvidence(
                        acceptedWorkExists = true,
                        dependenciesSatisfied = true,
                        deliveryAuthorizationId = "auth-1",
                    ),
                ),
            ),
        ).recordVersion

        requireApplied(
            boundary.transitionPhase(
                TransitionPhaseCommand(
                    taskId = taskId,
                    expectedPhase = TaskPhase.DELIVERING,
                    expectedRecordVersion = v,
                    targetPhase = TaskPhase.COMPLETE,
                    actor = TransitionActor.SYSTEM,
                    context = PhaseTransitionEvidence(deliveryConfirmed = true, deliveryRecordId = "del-1"),
                ),
            ),
        )
    }

    private suspend fun seedActiveDossierWithAttention(
        boundary: TaskTransitionBoundary,
        taskId: String,
        title: String,
        repo: String,
    ) {
        val baseSha = "b".repeat(40)
        val digest = "e".repeat(64)
        var v = requireApplied(
            boundary.createTask(
                CreateTaskCommand(
                    taskId = taskId,
                    profile = TaskProfile.DOSSIER,
                    title = title,
                    repositorySlug = repo,
                    baseSha = baseSha,
                    creatorSubject = "op-1",
                ),
            ),
        ).recordVersion

        v = requireApplied(
            boundary.transitionPhase(
                TransitionPhaseCommand(
                    taskId = taskId,
                    expectedPhase = TaskPhase.DRAFT,
                    expectedRecordVersion = v,
                    targetPhase = TaskPhase.FROZEN,
                    actor = TransitionActor.OPERATOR,
                    context = PhaseTransitionEvidence(
                        contractValidated = true,
                        contractRevision = 1,
                        contractDigest = digest,
                        dossierGateF1Passed = true,
                        operatorMatchesCreator = true,
                        operatorSubject = "op-1",
                    ),
                ),
            ),
        ).recordVersion

        v = requireApplied(
            boundary.transitionPhase(
                TransitionPhaseCommand(
                    taskId = taskId,
                    expectedPhase = TaskPhase.FROZEN,
                    expectedRecordVersion = v,
                    targetPhase = TaskPhase.ACTIVE,
                    actor = TransitionActor.SYSTEM,
                    context = PhaseTransitionEvidence(
                        workspaceVerified = true,
                        branchHeadSha = baseSha,
                        provisioningOperationIds = listOf("prov-$taskId"),
                    ),
                ),
            ),
        ).recordVersion

        v = requireApplied(
            boundary.issueAttempt(
                IssueAttemptCommand(
                    taskId = taskId,
                    expectedRecordVersion = v,
                    attemptId = "att-1",
                    contractRevision = 1,
                    contractDigest = digest,
                    issueBaseSha = baseSha,
                    handoffEvidenceId = "ho-1",
                ),
            ),
        ).recordVersion

        v = requireApplied(
            boundary.recordOperation(
                RecordOperationCommand(
                    taskId = taskId,
                    expectedRecordVersion = v,
                    operationId = "op-unknown-1",
                    operationType = "branch_create",
                    initialState = OperationState.STARTED,
                    intentRecorded = true,
                ),
            ),
        ).recordVersion

        requireApplied(
            boundary.transitionOperation(
                TransitionOperationCommand(
                    taskId = taskId,
                    expectedRecordVersion = v,
                    operationId = "op-unknown-1",
                    expectedState = OperationState.STARTED,
                    targetState = OperationState.OUTCOME_UNKNOWN,
                    actor = TransitionActor.SYSTEM,
                    evidence = OperationTransitionContext(
                        restartOrUnconfirmable = true,
                        reason = "Simulated timeout",
                    ),
                ),
            ),
        )
    }

    @Test
    fun `dashboard filters search sort archive and unarchive work end to end without deleting data`() {
        var now = 1_000L
        val boundary = InMemoryTaskTransitionBoundary(clock = { now += 100L; now })
        runBlocking {
            seedCompleteTask(boundary, "task-done", "Zebra Finished", "acme/alpha")
            seedActiveDossierWithAttention(boundary, "task-dossier", "Alpha Dossier", "acme/omega")
        }

        val openedOperators = mutableListOf<Triple<String, String, String>>()
        val vm = newViewModel(boundary)
        composeRule.setContent {
            BuildBranchScreen(
                viewModel = vm,
                onOpenOperator = { id, owner, repo -> openedOperators += Triple(id, owner, repo) },
            )
        }
        composeRule.waitForIdle()

        // Both tasks appear with enriched metadata (dossier profile pill + attention banner).
        composeRule.onNodeWithTag("bbranch_home_item_task-dossier").assertIsDisplayed()
        composeRule.onNodeWithTag("bbranch_home_item_task-done").assertIsDisplayed()
        composeRule.onNodeWithTag("bbranch_home_profile_task-dossier", useUnmergedTree = true)
            .assertTextContains("Dossier")
        composeRule.onNodeWithTag("bbranch_home_attention_task-dossier", useUnmergedTree = true)
            .assertIsDisplayed()
        composeRule.onNode(
            matcher = hasAnyAncestor(hasTestTag("bbranch_home_attention_task-dossier")) and
                hasText("Unresolved operation outcome", substring = true),
            useUnmergedTree = true,
        ).assertExists()

        // Default sort is Recent (task-dossier was mutated later).
        composeRule.onNodeWithTag("bbranch_home_list").onChildAt(0)
            .assertTextContains("Alpha Dossier", substring = true)

        // Sort by Repository puts acme/alpha ("Zebra Finished") before acme/omega ("Alpha Dossier").
        composeRule.onNodeWithTag("bbranch_dashboard_sort_button").performClick()
        composeRule.onNodeWithTag("bbranch_dashboard_sort_repository").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("bbranch_home_list").onChildAt(0)
            .assertTextContains("Zebra Finished", substring = true)

        // Search matches repository/task ID and filtered-empty state clears cleanly.
        composeRule.onNodeWithTag("bbranch_dashboard_search").performTextInput("nomatch-xyz")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("bbranch_home_filtered_empty").assertIsDisplayed()
        composeRule.onNodeWithTag("bbranch_dashboard_clear_filters").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("bbranch_home_item_task-done").assertIsDisplayed()

        // Active task has no Archive button (LIF-2); terminal task does.
        composeRule.onNodeWithTag("bbranch_task_archive_task-dossier").assertDoesNotExist()
        composeRule.onNodeWithTag("bbranch_task_archive_task-done").performClick()
        composeRule.waitForIdle()

        // Confirmation dialog cancels safely first.
        composeRule.onNodeWithTag("bbranch_archive_task_dialog").assertIsDisplayed()
        composeRule.onNodeWithTag("bbranch_archive_task_cancel").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("bbranch_home_item_task-done").assertIsDisplayed()

        // Confirm archive hides task from All without deleting it from the boundary.
        composeRule.onNodeWithTag("bbranch_task_archive_task-done").performClick()
        composeRule.onNodeWithTag("bbranch_archive_task_confirm").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("bbranch_home_item_task-done").assertDoesNotExist()
        val storedAfterArchive = runBlocking { boundary.getSnapshot("task-done") }
        assertNotNull(storedAfterArchive)
        assertTrue(storedAfterArchive!!.archived)

        // Switch to Archived filter -> task is listed with Unarchive action.
        composeRule.onNodeWithTag("bbranch_dashboard_filters")
            .performScrollToNode(hasTestTag("bbranch_filter_archived"))
        composeRule.onNodeWithTag("bbranch_filter_archived").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("bbranch_home_item_task-done").assertIsDisplayed()
        composeRule.onNodeWithTag("bbranch_task_unarchive_task-done").performClick()
        composeRule.waitForIdle()

        // Return to All -> restored task is back and unarchived.
        composeRule.onNodeWithTag("bbranch_dashboard_filters")
            .performScrollToNode(hasTestTag("bbranch_filter_all"))
        composeRule.onNodeWithTag("bbranch_filter_all").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("bbranch_home_item_task-done").assertIsDisplayed()
        assertEquals(false, runBlocking { boundary.getSnapshot("task-done")?.archived })

        // Tapping a dossier task routes to operator callback with parsed owner/repo.
        composeRule.onNodeWithTag("bbranch_home_item_task-dossier").performClick()
        composeRule.waitForIdle()
        assertEquals(listOf(Triple("task-dossier", "acme", "omega")), openedOperators)
    }

    @Test
    fun `room transition boundary listAllTasks returns archived and dossier tasks and persists query state`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = BuildBranchDatabase.buildInMemory(context)
        try {
            var now = 1_000L
            val boundary = RoomTaskTransitionBoundary(db, clock = { now += 50L; now })
            runBlocking {
                seedCompleteTask(boundary, "room-done", "Room Complete", "acme/one")
                seedActiveDossierWithAttention(boundary, "room-dossier", "Room Dossier", "acme/two")
            }

            val handle = SavedStateHandle()
            val vm = newViewModel(boundary, savedStateHandle = handle)
            composeRule.setContent { BuildBranchScreen(viewModel = vm) }
            composeRule.waitForIdle()

            composeRule.waitUntil(timeoutMillis = 5_000L) { vm.homeTasks.value.size == 2 }
            assertEquals(2, vm.homeTasks.value.size)
            val dossierItem = vm.homeTasks.value.first { it.id == "room-dossier" }
            assertEquals(HomeTaskKind.DOSSIER, dossierItem.kind)
            assertEquals(TaskProfile.DOSSIER, dossierItem.profile)

            vm.archiveTask("room-done")
            composeRule.waitUntil(timeoutMillis = 5_000L) {
                vm.homeTasks.value.firstOrNull { it.id == "room-done" }?.archived == true
            }
            assertEquals(1, runBlocking { boundary.listActiveTasks().size })
            assertEquals(2, runBlocking { boundary.listAllTasks().size })
            assertEquals(true, vm.homeTasks.value.first { it.id == "room-done" }.archived)

            vm.onDashboardFilterSelected(DashboardFilter.ARCHIVED)
            vm.onDashboardSearchQueryChanged("room-done")
            vm.onDashboardSortSelected(DashboardSort.TITLE)

            val recreated = newViewModel(boundary, savedStateHandle = handle)
            assertEquals(DashboardFilter.ARCHIVED, recreated.dashboardQuery.value.filter)
            assertEquals("room-done", recreated.dashboardQuery.value.searchQuery)
            assertEquals(DashboardSort.TITLE, recreated.dashboardQuery.value.sort)
        } finally {
            db.close()
        }
    }
}
