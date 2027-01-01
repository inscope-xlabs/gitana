package com.inscopexlabs.gitana.bbranch.ui.workspace

import com.inscopexlabs.gitana.bbranch.application.InMemoryProvisionedTaskRepository
import com.inscopexlabs.gitana.bbranch.contract.Transport
import com.inscopexlabs.gitana.bbranch.github.FakeGitHubPort
import com.inscopexlabs.gitana.bbranch.github.InMemoryGitHubTokenSource
import com.inscopexlabs.gitana.bbranch.model.BuildBranchLifecycle
import com.inscopexlabs.gitana.bbranch.model.BuildBranchTask
import com.inscopexlabs.gitana.bbranch.model.DeliveryState
import com.inscopexlabs.gitana.bbranch.model.RepositoryRef
import com.inscopexlabs.gitana.bbranch.model.RepositoryState
import com.inscopexlabs.gitana.bbranch.provision.ContractProvisioner
import com.inscopexlabs.gitana.bbranch.provision.InMemoryOperationJournal
import com.inscopexlabs.gitana.bbranch.setup.AgentCapability
import com.inscopexlabs.gitana.bbranch.setup.DraftDeliverable
import com.inscopexlabs.gitana.bbranch.setup.DraftInput
import com.inscopexlabs.gitana.bbranch.setup.FakeIdentityGenerator
import com.inscopexlabs.gitana.bbranch.setup.InMemoryPublishedContractStore
import com.inscopexlabs.gitana.bbranch.setup.InMemoryTaskSetupDraftStore
import com.inscopexlabs.gitana.bbranch.setup.InMemoryTemplateStore
import com.inscopexlabs.gitana.bbranch.setup.SetupStep
import com.inscopexlabs.gitana.bbranch.setup.TaskSetupDraft
import com.inscopexlabs.gitana.bbranch.setup.TaskSetupViewModel
import com.inscopexlabs.gitana.bbranch.v31.contract.Btc12Contract
import androidx.lifecycle.SavedStateHandle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

/**
 * Verifies task duplication across all task kinds (ADD-009, UI-9, PIR-017, Q18 A).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class TaskDuplicatorTest {

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun fromDraftCopiesAdvancedLimitsTransportAndPolicyPathsWithFreshIds() {
        val source = TaskSetupDraft(
            id = "task-orig",
            executionId = "exec-orig",
            templateId = "tmpl-1",
            repository = "acme/widgets",
            title = "Original draft",
            objective = "Ship widget feature",
            description = "Detailed description",
            successCriteria = listOf("Tests pass"),
            deliverables = listOf(DraftDeliverable(path = "src/Widget.kt", required = true, mediaType = "text/plain")),
            inputs = listOf(DraftInput(id = "in-1", path = "spec.md", content = "# Spec")),
            capability = AgentCapability.PATCH_ONLY,
            executionMaxDurationSeconds = 3600,
            executionMaxAttempts = 4,
            transportAllowed = listOf(Transport.UNIFIED_DIFF_V1, Transport.STRUCTURED_TEXT_V1),
            transportPreferred = Transport.UNIFIED_DIFF_V1,
            transportFallbackOrder = listOf(Transport.STRUCTURED_TEXT_V1),
            approvedWritePaths = listOf("src/"),
            deniedPaths = listOf(".github/"),
            advancedOpen = true,
            step = SetupStep.REVIEW,
            publishedDigest = "sha256:abc123",
            updatedAtMillis = 100L,
        )

        val copy = TaskDuplicator.fromDraft(
            source = source,
            newTaskId = "task-copy",
            newExecutionId = "exec-copy",
            nowMillis = 999L,
            targetStep = SetupStep.TASK,
        )

        assertEquals("task-copy", copy.id)
        assertEquals("exec-copy", copy.executionId)
        assertEquals(999L, copy.updatedAtMillis)
        assertNull(copy.publishedDigest)
        assertFalse(copy.advancedOpen)
        assertEquals(SetupStep.TASK, copy.step)
        assertEquals(3600, copy.executionMaxDurationSeconds)
        assertEquals(4, copy.executionMaxAttempts)
        assertEquals(listOf(Transport.UNIFIED_DIFF_V1, Transport.STRUCTURED_TEXT_V1), copy.transportAllowed)
        assertEquals(Transport.UNIFIED_DIFF_V1, copy.transportPreferred)
        assertEquals(listOf(Transport.STRUCTURED_TEXT_V1), copy.transportFallbackOrder)
        assertEquals(listOf("src/"), copy.approvedWritePaths)
        assertEquals(listOf(".github/"), copy.deniedPaths)
        assertEquals(source.title, copy.title)
        assertEquals(source.objective, copy.objective)
        assertEquals(source.repository, copy.repository)
    }

    @Test
    fun copyFromDraftInViewModelPreservesAdvancedFields() = runTest {
        val draftStore = InMemoryTaskSetupDraftStore()
        val source = TaskSetupDraft(
            id = "draft-src",
            executionId = "exec-src",
            repository = "acme/widgets",
            title = "Draft source",
            objective = "Objective",
            executionMaxDurationSeconds = 1800,
            executionMaxAttempts = 3,
            transportAllowed = listOf(Transport.UNIFIED_DIFF_V1),
            transportPreferred = Transport.UNIFIED_DIFF_V1,
            transportFallbackOrder = listOf(Transport.UNIFIED_DIFF_V1),
            approvedWritePaths = listOf("app/src/"),
            deniedPaths = listOf("secrets/"),
            publishedDigest = "sha256:old",
        )
        draftStore.save(source)

        val vm = TaskSetupViewModel(
            savedStateHandle = SavedStateHandle(),
            draftStore = draftStore,
            publishedStore = InMemoryPublishedContractStore(),
            templateStore = InMemoryTemplateStore(),
            gitHub = FakeGitHubPort(),
            tokenSource = InMemoryGitHubTokenSource(),
            identity = FakeIdentityGenerator(),
            provisioner = ContractProvisioner(FakeGitHubPort(), InMemoryOperationJournal(), FakeIdentityGenerator()),
        )
        vm.start(null)
        vm.copyFromDraft("draft-src")

        val copied = vm.uiState.value.draft
        assertNotEquals("draft-src", copied.id)
        assertNotEquals("exec-src", copied.executionId)
        assertNull(copied.publishedDigest)
        assertEquals(1800, copied.executionMaxDurationSeconds)
        assertEquals(3, copied.executionMaxAttempts)
        assertEquals(listOf("app/src/"), copied.approvedWritePaths)
        assertEquals(listOf("secrets/"), copied.deniedPaths)
        assertEquals(Transport.UNIFIED_DIFF_V1, copied.transportPreferred)
    }

    @Test
    fun fromProvisionedRecordResetsStepAndPublishedDigestWithoutHistory() = runTest {
        val port = FakeGitHubPort()
        val repo = InMemoryProvisionedTaskRepository()
        val identity = FakeIdentityGenerator()
        val journal = InMemoryOperationJournal()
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
        setupVm.onTitleChanged("Provisioned source")
        setupVm.onObjectiveChanged("Ship contract.")
        setupVm.onSuccessCriterionAdded("Criterion 1")
        setupVm.onDeliverableAdded("out/result.md")
        setupVm.onCapabilityChanged(AgentCapability.PATCH_ONLY)
        setupVm.provision()

        val origId = setupVm.uiState.value.provisioned!!.taskId
        val record = repo.load(origId)!!

        val copy = TaskDuplicator.fromProvisionedRecord(
            record = record,
            newTaskId = "task-dup-1",
            newExecutionId = "exec-dup-1",
            nowMillis = 555L,
        )

        assertEquals("task-dup-1", copy.id)
        assertEquals("exec-dup-1", copy.executionId)
        assertEquals(SetupStep.REPOSITORY, copy.step)
        assertNull(copy.publishedDigest)
        assertEquals("acme/widgets", copy.repository)
        assertEquals("Provisioned source", copy.title)
        assertEquals(listOf("out/result.md"), copy.deliverables.map { it.path })
    }

    @Test
    fun fromDossierContractParsesBtcDocumentAndDropsExecutionHistory() {
        val yaml = """
            contract:
              version: "1.3"
              profile: dossier
              created_by: op-1
            task:
              task_id: dossier-orig-1
              title: Audit dossier task
              objective: Verify policy rules
              description: Full review
              success_criteria:
                - All gates pass
            repository:
              repository: acme/dossier-repo
              branch: bbranch/dossier-orig-1
              base_sha: deadbeef
            execution:
              max_duration_seconds: 5400
              max_attempts: 2
            delivery:
              transport:
                allowed:
                  - unified_diff_v1
                  - structured_text_v1
                preferred: unified_diff_v1
                fallback_order:
                  - structured_text_v1
              required_artifacts:
                - path: docs/report.md
                  required: true
                  media_type: text/markdown
            policy:
              approved_write_paths:
                - docs/
              denied_paths:
                - .github/workflows/
        """.trimIndent()
        val parsed = Btc12Contract.parse(yaml)

        val copy = TaskDuplicator.fromDossierContract(
            contract = parsed,
            newTaskId = "dossier-copy-2",
            newExecutionId = "exec-copy-2",
            nowMillis = 777L,
        )

        assertEquals("dossier-copy-2", copy.id)
        assertEquals("exec-copy-2", copy.executionId)
        assertEquals(SetupStep.REPOSITORY, copy.step)
        assertNull(copy.publishedDigest)
        assertEquals("acme/dossier-repo", copy.repository)
        assertEquals("Audit dossier task", copy.title)
        assertEquals(5400, copy.executionMaxDurationSeconds)
        assertEquals(2, copy.executionMaxAttempts)
        assertEquals(Transport.UNIFIED_DIFF_V1, copy.transportPreferred)
        assertEquals(listOf("docs/"), copy.approvedWritePaths)
        assertEquals(listOf(".github/workflows/"), copy.deniedPaths)
        assertEquals(listOf("docs/report.md"), copy.deliverables.map { it.path })
    }

    @Test
    fun fromLegacyTaskCreatesCleanDraftWithFreshIds() {
        val legacy = BuildBranchTask(
            taskId = "legacy-1",
            executionId = "exec-legacy-1",
            repository = RepositoryRef("acme", "legacy"),
            branch = "bbranch/legacy-1",
            title = "Legacy report",
            objective = "Generate summary",
            outputFileName = "summary.md",
            baseCommitSha = "abc123",
            lifecycle = BuildBranchLifecycle.READY_FOR_AGENT,
            repositoryState = RepositoryState.BRANCH_CREATED,
            deliveryState = DeliveryState.PENDING,
            contractDigest = "sha256:legacy",
            createdAtMillis = 123L,
        )

        val copy = TaskDuplicator.fromLegacyTask(
            task = legacy,
            newTaskId = "task-new-from-legacy",
            newExecutionId = "exec-new-from-legacy",
            nowMillis = 888L,
        )

        assertEquals("task-new-from-legacy", copy.id)
        assertEquals("exec-new-from-legacy", copy.executionId)
        assertEquals("acme/legacy", copy.repository)
        assertEquals("Legacy report", copy.title)
        assertEquals("Generate summary", copy.objective)
        assertEquals(SetupStep.REPOSITORY, copy.step)
        assertNull(copy.publishedDigest)
        assertEquals(listOf(legacy.outputPath), copy.deliverables.map { it.path })
        assertEquals(listOf(legacy.outputPath), copy.approvedWritePaths)
    }
}
