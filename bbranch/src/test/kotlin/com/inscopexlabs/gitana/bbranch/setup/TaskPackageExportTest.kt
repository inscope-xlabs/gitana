package com.inscopexlabs.gitana.bbranch.setup

import androidx.lifecycle.SavedStateHandle
import com.inscopexlabs.gitana.bbranch.application.InMemoryProvisionedTaskRepository
import com.inscopexlabs.gitana.bbranch.contract.Json
import com.inscopexlabs.gitana.bbranch.contract.JsonValue
import com.inscopexlabs.gitana.bbranch.github.FakeGitHubPort
import com.inscopexlabs.gitana.bbranch.github.GitHubProviderException
import com.inscopexlabs.gitana.bbranch.github.InMemoryGitHubTokenSource
import com.inscopexlabs.gitana.bbranch.provision.ContractProvisioner
import com.inscopexlabs.gitana.bbranch.provision.InMemoryOperationJournal
import com.inscopexlabs.gitana.bbranch.ui.task.TaskViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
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
import org.junit.Test

/**
 * Stage 6.3 domain and ViewModel tests for [TaskPackageExporter] and [TaskViewModel] export flows.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class TaskPackageExportTest {

    private val forbiddenKeys = setOf(
        "task_id",
        "taskId",
        "execution_id",
        "executionId",
        "id",
        "attempt",
        "branch",
        "commit_sha",
        "commitSha",
        "base_sha",
        "baseSha",
        "base_revision",
        "digest",
        "published_digest",
        "created_by",
        "creator",
        "created_at",
        "token",
        "approved_write_paths",
        "denied_paths",
        "protected_actions",
        "policy",
        "transport",
        "transport_allowed",
        "transport_preferred",
        "transport_fallback_order",
        "execution",
        "execution_max_duration_seconds",
        "execution_max_attempts",
        "limits",
        "progress",
        "history",
        "step",
        "updated_at_millis",
        "trust",
        "validator",
        "validation",
        "encoding",
    )

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun collectKeys(value: JsonValue, out: MutableList<String>) {
        when (value) {
            is JsonValue.Obj -> {
                value.fields.forEach { (k, v) ->
                    out += k
                    collectKeys(v, out)
                }
            }
            is JsonValue.Arr -> value.items.forEach { collectKeys(it, out) }
            else -> Unit
        }
    }

    private fun assertNoForbiddenFields(renderedJson: String) {
        val parsed = Json.parse(renderedJson)
        val keys = mutableListOf<String>()
        collectKeys(parsed, keys)
        val found = keys.filter { it in forbiddenKeys }
        assertTrue("Unexpected forbidden fields in exported package: $found", found.isEmpty())
    }

    @Test
    fun `exporting a draft then importing preserves all user-entered fields with zero forbidden fields`() {
        val sourceDraft = TaskSetupDraft(
            id = "draft-src",
            executionId = "exec-src",
            repository = "acme/widgets",
            title = "Write Architecture Note",
            objective = "Summarize the repository module layout.",
            description = "Produce one concise markdown file only.",
            successCriteria = listOf("Lists every module", "Explains dependencies"),
            deliverables = listOf(
                DraftDeliverable(
                    path = "docs/arch.md",
                    required = true,
                    description = "Architecture summary",
                    mediaType = "text/markdown",
                    validator = "markdown-basic",
                    encoding = "utf-8",
                    maxBytes = 4096L,
                ),
            ),
            inputs = listOf(
                DraftInput(
                    id = "input-1",
                    path = "facts.md",
                    content = "Modules: app, bbranch, bridge.",
                    digest = TaskSetupContractBuilder.digestOf("Modules: app, bbranch, bridge."),
                ),
            ),
            capability = AgentCapability.PATCH_ONLY,
            step = SetupStep.REVIEW,
            publishedDigest = "a".repeat(64),
            updatedAtMillis = 9_999L,
        )

        val result = TaskPackageExporter.fromDraft(sourceDraft)
        assertTrue("Expected Ready but got $result", result is TaskPackageExportPrepareResult.Ready)
        val prep = (result as TaskPackageExportPrepareResult.Ready).preparation
        assertTrue(prep.omittedOverrides.isEmpty())
        assertNoForbiddenFields(prep.renderedJson)

        val reimported = TaskPackage.parse(prep.renderedJson)
        assertTrue("Expected parse Success but got $reimported", reimported is TaskPackageParseResult.Success)
        val roundTripped = (reimported as TaskPackageParseResult.Success).taskPackage.toDrafts(FakeIdentityGenerator()).single()

        assertEquals(sourceDraft.repository, roundTripped.repository)
        assertEquals(sourceDraft.title, roundTripped.title)
        assertEquals(sourceDraft.objective, roundTripped.objective)
        assertEquals(sourceDraft.description, roundTripped.description)
        assertEquals(sourceDraft.successCriteria, roundTripped.successCriteria)
        assertEquals(sourceDraft.capability, roundTripped.capability)
        assertEquals(sourceDraft.deliverables.map { it.path to it.description }, roundTripped.deliverables.map { it.path to it.description })
        assertEquals(sourceDraft.deliverables.map { it.maxBytes }, roundTripped.deliverables.map { it.maxBytes })
        assertEquals(sourceDraft.inputs.map { it.path to it.content }, roundTripped.inputs.map { it.path to it.content })
    }

    @Test
    fun `exporting a draft with advanced overrides reports which overrides will be left out`() {
        val draft = TaskSetupDraft(
            id = "draft-overrides",
            repository = "acme/widgets",
            title = "Override Task",
            objective = "Test override reporting.",
            successCriteria = listOf("Check"),
            deliverables = listOf(
                DraftDeliverable(
                    path = "docs/out.md",
                    required = true,
                    validator = "custom-validator",
                ),
            ),
            capability = AgentCapability.TEXT_ONLY,
            executionMaxDurationSeconds = 1800,
            executionMaxAttempts = 3,
            transportAllowed = listOf("git_push"),
            transportPreferred = "git_push",
            approvedWritePaths = listOf("docs/"),
            deniedPaths = listOf(".git/", "secrets/"),
        )

        val result = TaskPackageExporter.fromDraft(draft) as TaskPackageExportPrepareResult.Ready
        val omitted = result.preparation.omittedOverrides
        assertTrue(omitted.any { it.contains("duration", ignoreCase = true) })
        assertTrue(omitted.any { it.contains("attempts", ignoreCase = true) })
        assertTrue(omitted.any { it.contains("transport", ignoreCase = true) })
        assertTrue(omitted.any { it.contains("approved write", ignoreCase = true) })
        assertTrue(omitted.any { it.contains("denied path", ignoreCase = true) })
        assertTrue(omitted.any { it.contains("validator", ignoreCase = true) })
        assertNoForbiddenFields(result.preparation.renderedJson)
    }

    @Test
    fun `exporting a provisioned task reads inputs from frozen contract, round-trips, and changes no task`() = runBlocking {
        val port = FakeGitHubPort()
        val repo = InMemoryProvisionedTaskRepository()
        val identity = FakeIdentityGenerator()
        val journal = InMemoryOperationJournal()
        val tokenSource = InMemoryGitHubTokenSource().apply { setToken("ghp_secret") }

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
        setupVm.onTokenChanged("ghp_secret")
        setupVm.onTitleChanged("Provisioned Export Task")
        setupVm.onObjectiveChanged("Deliver status report.")
        setupVm.onDescriptionChanged("Read attached notes.")
        setupVm.onSuccessCriterionAdded("Report is accurate.")
        setupVm.onDeliverableAdded("docs/report.md")
        setupVm.onInputAdded("context.md", "Attached repository context.")
        setupVm.onCapabilityChanged(AgentCapability.PATCH_ONLY)
        setupVm.provision()

        val provisioned = setupVm.uiState.value.provisioned!!
        val beforeRecord = repo.load(provisioned.taskId)!!
        val beforeRevisions = repo.listContractRevisions(provisioned.taskId)
        val beforeBranches = port.branches.toMap()
        val beforeWrites = port.writtenFiles.toList()
        val beforeCommits = port.commitMessages.toList()

        var copiedJson: String? = null
        var sharedTitle: String? = null
        var sharedJson: String? = null
        val taskVm = TaskViewModel(
            taskId = provisioned.taskId,
            savedStateHandle = SavedStateHandle(),
            provisionedTaskRepository = repo,
            gitHub = port,
            clipboard = { text -> copiedJson = text; true },
            share = { title, text -> sharedTitle = title; sharedJson = text; true },
            identity = identity,
        )

        taskVm.requestExport()
        val prep = taskVm.uiState.value.pendingExport
        assertNotNull("Expected pendingExport to be ready", prep)
        assertTrue(prep!!.omittedOverrides.isEmpty())
        assertNoForbiddenFields(prep.renderedJson)

        taskVm.copyPendingExport()
        assertEquals(SetupNotice.TASK_EXPORTED_COPIED, taskVm.uiState.value.notice)
        assertNull(taskVm.uiState.value.pendingExport)
        assertNotNull(copiedJson)

        taskVm.requestExport()
        taskVm.sharePendingExport()
        assertEquals(SetupNotice.TASK_EXPORTED_SHARED, taskVm.uiState.value.notice)
        assertEquals("Provisioned Export Task", sharedTitle)
        assertEquals(copiedJson, sharedJson)

        // Verify round-trip via TaskPackage.parse preserves all user-entered fields including input content.
        val reparsed = (TaskPackage.parse(copiedJson!!) as TaskPackageParseResult.Success)
            .taskPackage
            .toDrafts(FakeIdentityGenerator())
            .single()
        assertEquals("acme/widgets", reparsed.repository)
        assertEquals("Provisioned Export Task", reparsed.title)
        assertEquals("Deliver status report.", reparsed.objective)
        assertEquals("Read attached notes.", reparsed.description)
        assertEquals(listOf("Report is accurate."), reparsed.successCriteria)
        assertEquals(listOf("docs/report.md"), reparsed.deliverables.map { it.path })
        assertEquals(listOf("context.md" to "Attached repository context."), reparsed.inputs.map { it.path to it.content })
        assertEquals(AgentCapability.PATCH_ONLY, reparsed.capability)

        // Verify exporting changed neither the persisted task record nor GitHub state.
        assertEquals(beforeRecord, repo.load(provisioned.taskId))
        assertEquals(beforeRevisions, repo.listContractRevisions(provisioned.taskId))
        assertEquals(beforeBranches, port.branches.toMap())
        assertEquals(beforeWrites, port.writtenFiles.toList())
        assertEquals(beforeCommits, port.commitMessages.toList())
        assertFalse(port.calls.contains("createCommit"))
        assertFalse(port.calls.contains("updateRef"))
        assertFalse(port.calls.contains("deleteBranch"))
    }

    @Test
    fun `export refuses and names missing input file when provisioned input cannot be read`() = runBlocking {
        val port = FakeGitHubPort()
        val repo = InMemoryProvisionedTaskRepository()
        val identity = FakeIdentityGenerator()
        val journal = InMemoryOperationJournal()
        val tokenSource = InMemoryGitHubTokenSource().apply { setToken("ghp_secret") }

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
        setupVm.onTokenChanged("ghp_secret")
        setupVm.onTitleChanged("Missing Input Task")
        setupVm.onObjectiveChanged("Needs unreadable input.")
        setupVm.onSuccessCriterionAdded("Done.")
        setupVm.onDeliverableAdded("docs/out.md")
        setupVm.onInputAdded("secret-context.md", "Original content")
        setupVm.provision()

        val taskId = setupVm.uiState.value.provisioned!!.taskId
        // Simulate GitHub failing to read the input file on export.
        port.failure = GitHubProviderException(404, "Not Found")

        var copied = false
        var shared = false
        val taskVm = TaskViewModel(
            taskId = taskId,
            savedStateHandle = SavedStateHandle(),
            provisionedTaskRepository = repo,
            gitHub = port,
            clipboard = { copied = true; true },
            share = { _, _ -> shared = true; true },
            identity = identity,
        )

        taskVm.requestExport()

        assertNull(taskVm.uiState.value.pendingExport)
        val failure = taskVm.uiState.value.failure
        assertNotNull(failure)
        assertEquals("EXPORT_REFUSED", failure!!.code)
        assertTrue(
            "Error must name the unreadable input file: ${failure.message}",
            failure.message.contains("secret-context.md"),
        )
        assertFalse(copied)
        assertFalse(shared)
    }
}
