package com.inscopexlabs.gitana.bbranch.ui.task

import com.inscopexlabs.gitana.bbranch.setup.InMemoryTaskInputStore
import com.inscopexlabs.gitana.bbranch.setup.TaskInputStore
import com.inscopexlabs.gitana.bbranch.github.GitHubPullRequest
import kotlinx.coroutines.test.TestScope
import androidx.lifecycle.SavedStateHandle
import com.inscopexlabs.gitana.bbranch.ledger.AuditEntry
import com.inscopexlabs.gitana.bbranch.ledger.InMemoryAuditLedger
import com.inscopexlabs.gitana.bbranch.ledger.LedgerCategory
import com.inscopexlabs.gitana.bbranch.application.InMemoryProvisionedTaskRepository
import com.inscopexlabs.gitana.bbranch.application.PilotTaskPhase
import com.inscopexlabs.gitana.bbranch.application.ProvisionedTaskRecord
import com.inscopexlabs.gitana.bbranch.application.TaskStatusLabel
import com.inscopexlabs.gitana.bbranch.contract.BuildTaskContract
import com.inscopexlabs.gitana.bbranch.contract.Transport
import com.inscopexlabs.gitana.bbranch.delivery.DeliveryRejectionCode
import com.inscopexlabs.gitana.bbranch.delivery.EffectiveDiffChecker
import com.inscopexlabs.gitana.bbranch.delivery.GitDataCommitter
import com.inscopexlabs.gitana.bbranch.delivery.VerifiedArchive
import com.inscopexlabs.gitana.bbranch.delivery.patch.PatchAdmissionOutcome
import com.inscopexlabs.gitana.bbranch.delivery.patch.PatchAdmissionService
import com.inscopexlabs.gitana.bbranch.delivery.patch.PatchApplicationService
import com.inscopexlabs.gitana.bbranch.delivery.patch.PatchContractLine
import com.inscopexlabs.gitana.bbranch.delivery.patch.PatchInputMethod
import com.inscopexlabs.gitana.bbranch.delivery.patch.PatchRejectionCode
import com.inscopexlabs.gitana.bbranch.github.ChangedFile
import com.inscopexlabs.gitana.bbranch.github.FakeGitHubPort
import com.inscopexlabs.gitana.bbranch.github.InMemoryGitHubTokenSource
import com.inscopexlabs.gitana.bbranch.model.RepositoryRef
import com.inscopexlabs.gitana.bbranch.provision.ContractProvisioner
import com.inscopexlabs.gitana.bbranch.provision.InMemoryOperationJournal
import com.inscopexlabs.gitana.bbranch.provision.ProvisioningState
import com.inscopexlabs.gitana.bbranch.setup.AgentCapability
import com.inscopexlabs.gitana.bbranch.setup.FakeIdentityGenerator
import com.inscopexlabs.gitana.bbranch.setup.InMemoryPublishedContractStore
import com.inscopexlabs.gitana.bbranch.setup.InMemoryTaskSetupDraftStore
import com.inscopexlabs.gitana.bbranch.setup.InMemoryTemplateStore
import com.inscopexlabs.gitana.bbranch.setup.SetupNotice
import com.inscopexlabs.gitana.bbranch.setup.TaskSetupViewModel
import com.inscopexlabs.gitana.bbranch.state.DeliveryState
import com.inscopexlabs.gitana.bbranch.state.ExecutionState
import com.inscopexlabs.gitana.bbranch.state.PatchDeliveryStatus
import com.inscopexlabs.gitana.bbranch.state.RepositoryState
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
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@OptIn(ExperimentalCoroutinesApi::class)
class TaskViewModelTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val provider = FakeGitHubPort()
    private val tokenSource = InMemoryGitHubTokenSource()
    private val drafts = InMemoryTaskSetupDraftStore()
    private val published = InMemoryPublishedContractStore()
    private val templates = InMemoryTemplateStore()
    private val identity = FakeIdentityGenerator()
    private val repo = InMemoryProvisionedTaskRepository()
    private val ledger = InMemoryAuditLedger()

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun provisionTask(
        title: String = "Add the greeting",
        deliverablePath: String = "outputs/result.txt",
        capability: AgentCapability = AgentCapability.TEXT_ONLY,
    ): String {
        tokenSource.setToken("ghp_secret")
        val setupVm = TaskSetupViewModel(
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
            provisionedTaskRepository = repo,
        )
        setupVm.start(null)
        setupVm.onRepositoryChanged("acme/widgets")
        setupVm.onTokenChanged("ghp_secret")
        setupVm.onTitleChanged(title)
        setupVm.onObjectiveChanged("Write the greeting service.")
        setupVm.onSuccessCriterionAdded("The delivered file exists.")
        setupVm.onDeliverableAdded(deliverablePath)
        setupVm.onCapabilityChanged(capability)
        setupVm.provision()
        return setupVm.uiState.value.provisioned!!.taskId
    }

    private fun taskViewModel(
        taskId: String,
        archive: VerifiedArchive? = VerifiedArchive(tempFolder.newFolder()),
    ): TaskViewModel = TaskViewModel(
        taskId = taskId,
        savedStateHandle = SavedStateHandle(),
        provisionedTaskRepository = repo,
        gitHub = provider,
        clipboard = { true },
        share = { _, _ -> true },
        committer = GitDataCommitter(provider, InMemoryOperationJournal()),
        archive = archive,
        patchAdmission = PatchAdmissionService(provider),
        patchApplication = PatchApplicationService(provider, InMemoryOperationJournal()),
        ledger = ledger,
    )

    private fun gitTaskViewModel(taskId: String): TaskViewModel = TaskViewModel(
        taskId = taskId,
        savedStateHandle = SavedStateHandle(),
        provisionedTaskRepository = repo,
        gitHub = provider,
        diffChecker = EffectiveDiffChecker(provider),
    )

    @Test
    fun `the instructions are copied and the execution stands at submitted`() = runTest {
        val taskId = provisionTask()
        val vm = taskViewModel(taskId)
        advanceUntilIdle()

        vm.copyInstructions()
        advanceUntilIdle()

        assertEquals(ProvisioningState.SUBMITTED, vm.uiState.value.provisioned?.state)
        assertEquals(SetupNotice.INSTRUCTIONS_COPIED, vm.uiState.value.notice)
        assertEquals(TaskStatusLabel.SUBMITTED, vm.uiState.value.taskStatusLabel)
    }

    @Test
    fun `the agent is marked as started and then as working`() = runTest {
        val taskId = provisionTask()
        val vm = taskViewModel(taskId)
        advanceUntilIdle()

        vm.markAgentStarted()
        advanceUntilIdle()
        assertEquals(ProvisioningState.ACCEPTED, vm.uiState.value.provisioned?.state)

        vm.markAgentStarted()
        advanceUntilIdle()
        assertEquals(ProvisioningState.RUNNING, vm.uiState.value.provisioned?.state)
    }

    @Test
    fun `the delivery is checked against the stored frozen contract`() = runTest {
        val taskId = provisionTask()
        // Mutate draft after provisioning to confirm TaskViewModel ignores drafts and reads frozenContractJson.
        val draft = drafts.load(taskId)!!
        drafts.save(draft.copy(title = "Modified draft title"))

        val vm = taskViewModel(taskId)
        advanceUntilIdle()
        val contract = vm.currentContract()!!
        assertEquals("Add the greeting", contract.task.title)
        assertNotNull(contract.frozenJson)

        vm.onDeliveryTextChanged(envelopeOf(contract))
        vm.validateDelivery()

        val outcome = vm.uiState.value.deliveryOutcome
        assertNotNull(outcome)
        assertTrue(outcome!!.accepted)
        assertEquals(1, outcome.files.size)
        assertEquals(TaskPrimaryAction.COMMIT, vm.uiState.value.primaryAction)
    }

    @Test
    fun `a refused delivery offers a correction prompt`() = runTest {
        val taskId = provisionTask(deliverablePath = "src/main/kotlin/Hello.kt")
        val vm = taskViewModel(taskId)
        advanceUntilIdle()
        val contract = vm.currentContract()!!

        vm.onDeliveryTextChanged(envelopeOf(contract).replace("hello", "hello {"))
        vm.validateDelivery()
        vm.buildCorrectionPrompt()

        val outcome = vm.uiState.value.deliveryOutcome
        assertNotNull(outcome)
        assertFalse(outcome!!.accepted)
        assertNotNull(vm.uiState.value.correctionPrompt)
        assertEquals(TaskPrimaryAction.CHECK_DELIVERY, vm.uiState.value.primaryAction)
    }

    @Test
    fun `primary action advances across handoff, check, commit, and collect`() = runTest {
        val archiveWorker = VerifiedArchive(
            rootDirectory = tempFolder.newFolder(),
            dispatcher = UnconfinedTestDispatcher(testScheduler),
        )
        val taskId = provisionTask()
        val vm = taskViewModel(taskId, archive = archiveWorker)
        advanceUntilIdle()
        val contract = vm.currentContract()!!

        assertEquals(TaskStatusLabel.PROVISIONED, vm.uiState.value.taskStatusLabel)
        assertEquals(TaskPrimaryAction.COPY_HANDOFF, vm.uiState.value.primaryAction)

        vm.onDeliveryTextChanged(envelopeOf(contract))
        assertEquals(TaskStatusLabel.SUBMITTED, vm.uiState.value.taskStatusLabel)
        assertEquals(TaskPrimaryAction.CHECK_DELIVERY, vm.uiState.value.primaryAction)

        vm.validateDelivery()
        assertEquals(TaskPrimaryAction.COMMIT, vm.uiState.value.primaryAction)

        vm.commitDelivery()
        advanceUntilIdle()
        assertEquals(TaskStatusLabel.COMMITTED, vm.uiState.value.taskStatusLabel)
        assertEquals(TaskPrimaryAction.COLLECT_FILES, vm.uiState.value.primaryAction)

        vm.collectDelivery()
        advanceUntilIdle()
        assertNull(vm.uiState.value.primaryAction)
    }

    @Test
    fun `input for task A never reaches task B`() = runTest {
        val taskA = provisionTask(title = "Task A")
        val taskB = provisionTask(title = "Task B")
        assertNotEquals(taskA, taskB)

        val vmA = taskViewModel(taskA)
        val vmB = taskViewModel(taskB)
        advanceUntilIdle()

        vmA.onSharedDeliveryText("delivery payload belonging only to A")
        advanceUntilIdle()

        assertEquals("delivery payload belonging only to A", vmA.uiState.value.deliveryText)
        assertEquals(TaskTab.DELIVERY, vmA.uiState.value.selectedTab)
        assertEquals("", vmB.uiState.value.deliveryText)
        assertEquals(TaskPrimaryAction.COPY_HANDOFF, vmB.uiState.value.primaryAction)
    }

    @Test
    fun `provisioned progress, handoff, commit, archive, and branch deletion survive ViewModel restart`() = runTest {
        val archiveWorker = VerifiedArchive(
            rootDirectory = tempFolder.newFolder(),
            dispatcher = UnconfinedTestDispatcher(testScheduler),
        )
        provider.authenticatedUser = "octocat"

        val taskId = provisionTask(title = "Stage 2 survival task")
        val vm1 = taskViewModel(taskId, archive = archiveWorker)
        advanceUntilIdle()
        assertNotNull(vm1.uiState.value.provisioned)
        assertEquals(PilotTaskPhase.ACTIVE, vm1.uiState.value.taskPhase)
        assertEquals(TaskStatusLabel.PROVISIONED, vm1.uiState.value.taskStatusLabel)

        vm1.markAgentStarted()
        advanceUntilIdle()
        assertEquals(ProvisioningState.ACCEPTED, vm1.uiState.value.provisioned!!.state)
        assertEquals(TaskStatusLabel.SUBMITTED, vm1.uiState.value.taskStatusLabel)

        val vm2 = taskViewModel(taskId, archive = archiveWorker)
        advanceUntilIdle()
        assertEquals(ProvisioningState.ACCEPTED, vm2.uiState.value.provisioned!!.state)
        assertEquals(vm1.uiState.value.provisioned!!.prompt, vm2.uiState.value.provisioned!!.prompt)
        assertEquals(vm1.uiState.value.provisioned!!.writtenPaths, vm2.uiState.value.provisioned!!.writtenPaths)
        assertEquals(TaskStatusLabel.SUBMITTED, vm2.uiState.value.taskStatusLabel)

        vm2.onDeliveryTextChanged(envelopeOf(vm2.currentContract()!!))
        vm2.validateDelivery()
        vm2.commitDelivery()
        advanceUntilIdle()
        assertEquals(DeliveryState.DELIVERED, vm2.uiState.value.taskState.delivery)
        assertEquals(TaskStatusLabel.COMMITTED, vm2.uiState.value.taskStatusLabel)

        vm2.collectDelivery()
        advanceUntilIdle()
        assertTrue(vm2.uiState.value.archiveVerification?.verified == true)
        assertEquals(PilotTaskPhase.COMPLETE, vm2.uiState.value.taskPhase)

        vm2.deleteTaskBranch(confirmedUnmerged = true)
        advanceUntilIdle()
        assertEquals(RepositoryState.BRANCH_DELETED, vm2.uiState.value.taskState.repository)

        val vm3 = taskViewModel(taskId, archive = archiveWorker)
        advanceUntilIdle()
        assertEquals(DeliveryState.DELIVERED, vm3.uiState.value.taskState.delivery)
        assertEquals(ExecutionState.COMPLETED, vm3.uiState.value.taskState.execution)
        assertEquals(RepositoryState.BRANCH_DELETED, vm3.uiState.value.taskState.repository)
        assertTrue(vm3.uiState.value.archiveVerification?.verified == true)
        assertEquals(vm2.uiState.value.commitSha, vm3.uiState.value.commitSha)
        assertEquals(vm2.uiState.value.attestation, vm3.uiState.value.attestation)
        assertEquals(PilotTaskPhase.COMPLETE, vm3.uiState.value.taskPhase)
        assertEquals(TaskStatusLabel.COMMITTED, vm3.uiState.value.taskStatusLabel)
    }

    @Test
    fun `uncommitted saved delivery is re-validated on reload and never trusts a saved accepted flag`() = runTest {
        val taskId = provisionTask(title = "Revalidation task")
        val saved = repo.load(taskId)!!
        repo.update(
            taskId = taskId,
            expectedRecordVersion = saved.recordVersion,
            eventKind = "tamper_for_test",
            eventDetail = "Inject invalid payload with saved CHECKS_PASSED",
        ) { current ->
            current.copy(
                deliveryText = "corrupted non-envelope delivery",
                taskState = current.taskState.copy(delivery = DeliveryState.CHECKS_PASSED),
            )
        }

        val vm2 = taskViewModel(taskId)
        advanceUntilIdle()

        assertNotNull(vm2.uiState.value.deliveryOutcome)
        assertFalse(vm2.uiState.value.deliveryOutcome!!.accepted)
        assertEquals(DeliveryState.CHECKS_FAILED, vm2.uiState.value.taskState.delivery)
    }

    @Test
    fun `uncommitted saved patch is re-admitted on reload without trusting cached flag`() = runTest {
        val taskId = provisionTask(
            title = "Patch reload",
            deliverablePath = "src/Hello.kt",
            capability = AgentCapability.PATCH_ONLY,
        )
        val saved = repo.load(taskId)!!
        repo.update(
            taskId = taskId,
            expectedRecordVersion = saved.recordVersion,
            eventKind = "tamper_patch",
            eventDetail = "Inject invalid patch with saved PATCH_READY_FOR_REVIEW",
        ) { current ->
            current.copy(
                patchText = "not a valid diff",
                patchInputMethod = PatchInputMethod.PASTE,
                patchAttempt = 1,
                taskState = current.taskState.copy(
                    delivery = DeliveryState.CHECKS_PASSED,
                    patchStatus = PatchDeliveryStatus.PATCH_READY_FOR_REVIEW,
                ),
            )
        }

        val vm2 = taskViewModel(taskId)
        advanceUntilIdle()

        assertNull(vm2.uiState.value.admittedPatch)
        assertEquals(PatchDeliveryStatus.PATCH_REJECTED, vm2.uiState.value.taskState.patchStatus)
        assertEquals(DeliveryState.CHECKS_FAILED, vm2.uiState.value.taskState.delivery)
        assertEquals(Transport.UNIFIED_DIFF_V1, vm2.activeDeliveryTransport())
    }

    @Test
    fun `unchecked pasted input survives a restart`() = runTest {
        val textTask = provisionTask()
        val first = taskViewModel(textTask)
        advanceUntilIdle()
        first.onDeliveryTextChanged("pasted but not checked")
        advanceUntilIdle()

        val second = taskViewModel(textTask)
        advanceUntilIdle()
        assertEquals("pasted but not checked", second.uiState.value.deliveryText)
        assertEquals(DeliveryState.PENDING, second.uiState.value.taskState.delivery)

        second.onPatchTextChanged("--- /dev/null", PatchInputMethod.PASTE)
        advanceUntilIdle()

        val third = taskViewModel(textTask)
        advanceUntilIdle()
        assertEquals("--- /dev/null", third.uiState.value.patchText)
        assertNull(third.uiState.value.admittedPatch)
        assertTrue(third.uiState.value.patchRejections.isEmpty())
    }

    @Test
    fun `the branch check reports when the agent has pushed nothing`() = runTest {
        val taskId = provisionTask(capability = AgentCapability.RUNS_GIT)
        val vm = gitTaskViewModel(taskId)
        advanceUntilIdle()

        vm.refreshTierA()
        advanceUntilIdle()

        assertEquals("TIER_A_NO_CHANGES", vm.uiState.value.failure?.code)
        assertFalse(provider.calls.contains("compareChanges"))
    }

    @Test
    fun `the branch check judges what the agent pushed after provisioning`() = runTest {
        val taskId = provisionTask(capability = AgentCapability.RUNS_GIT)
        val vm = gitTaskViewModel(taskId)
        advanceUntilIdle()
        val task = vm.uiState.value.provisioned!!
        provider.seedBranch(RepositoryRef("acme", "widgets"), task.branch, "agent-head")
        provider.changesAnswer = listOf(ChangedFile("secrets/leak.txt", "added"))

        vm.refreshTierA()
        advanceUntilIdle()

        assertEquals("TIER_A_VIOLATION", vm.uiState.value.failure?.code)
        assertEquals(DeliveryState.CHECKS_FAILED, vm.uiState.value.taskState.delivery)
    }

    @Test
    fun `delivery prepared against revision 1 digest is rejected once task updates to revision 2`() = runTest {
        tokenSource.setToken("ghp_secret")
        val setupVm = TaskSetupViewModel(
            savedStateHandle = SavedStateHandle(),
            draftStore = drafts,
            publishedStore = published,
            templateStore = templates,
            gitHub = provider,
            tokenSource = tokenSource,
            identity = identity,
            provisioner = ContractProvisioner(provider, InMemoryOperationJournal(), identity),
            provisionedTaskRepository = repo,
        )
        setupVm.start(null)
        setupVm.onRepositoryChanged("acme/widgets")
        setupVm.onTokenChanged("ghp_secret")
        setupVm.onTitleChanged("Greeting v1")
        setupVm.onObjectiveChanged("Deliver output file.")
        setupVm.onSuccessCriterionAdded("File exists.")
        setupVm.onDeliverableAdded("outputs/result.txt")
        setupVm.onCapabilityChanged(AgentCapability.TEXT_ONLY)
        setupVm.provision()
        advanceUntilIdle()
        val taskId = setupVm.uiState.value.provisioned!!.taskId

        val taskVm = taskViewModel(taskId)
        advanceUntilIdle()
        val rev1Contract = taskVm.currentContract()!!
        val staleRev1Envelope = envelopeOf(rev1Contract)

        // Update the task to contract revision 2
        val editVm = TaskSetupViewModel(
            savedStateHandle = SavedStateHandle(),
            draftStore = drafts,
            publishedStore = published,
            templateStore = templates,
            gitHub = provider,
            tokenSource = tokenSource,
            identity = identity,
            provisioner = ContractProvisioner(provider, InMemoryOperationJournal(), identity),
            provisionedTaskRepository = repo,
        )
        editVm.start(null, editTaskId = taskId)
        advanceUntilIdle()
        editVm.onTitleChanged("Greeting v2")
        editVm.updateTask()
        advanceUntilIdle()

        // Reload TaskViewModel as BridgeNavHost does after onProvisioned return
        taskVm.reload()
        advanceUntilIdle()
        assertEquals(SetupNotice.TASK_UPDATED, taskVm.uiState.value.notice)
        val rev2Contract = taskVm.currentContract()!!
        assertNotEquals(rev1Contract.digest(), rev2Contract.digest())

        // Delivery quoting revision 1 digest must be rejected
        taskVm.onDeliveryTextChanged(staleRev1Envelope)
        taskVm.validateDelivery()
        val rev1Outcome = taskVm.uiState.value.deliveryOutcome!!
        assertFalse(rev1Outcome.accepted)
        assertTrue(rev1Outcome.rejections.any { it.code == DeliveryRejectionCode.REJECTED_CONTRACT_MISMATCH })
        assertEquals(DeliveryState.CHECKS_FAILED, taskVm.uiState.value.taskState.delivery)

        // Delivery quoting revision 2 digest is accepted
        taskVm.onDeliveryTextChanged(envelopeOf(rev2Contract))
        taskVm.validateDelivery()
        assertTrue(taskVm.uiState.value.deliveryOutcome!!.accepted)

        // Patch admission against revision 1 contract against updated revision 2 task is rejected
        val patchOutcome = PatchAdmissionService(provider).admit(
            rawPatchText = "--- /dev/null\n+++ b/outputs/result.txt\n@@ -0,0 +1 @@\n+hello\n",
            inputMethod = PatchInputMethod.PASTE,
            contract = rev1Contract,
            provisionedTask = taskVm.uiState.value.provisioned,
        ) as PatchAdmissionOutcome.Rejected
        assertEquals(PatchRejectionCode.PATCH_CONTRACT_MISMATCH, patchOutcome.rejections.first().code)
    }

    @Test
    fun `the steps of a text delivery are recorded in the audit ledger in order`() = runTest {
        val taskId = provisionTask()
        val vm = taskViewModel(taskId)
        advanceUntilIdle()
        val contract = vm.currentContract()!!

        vm.markAgentStarted()
        advanceUntilIdle()
        vm.onDeliveryTextChanged(envelopeOf(contract))
        advanceUntilIdle()
        vm.validateDelivery()
        advanceUntilIdle()
        vm.commitDelivery()
        advanceUntilIdle()

        val entries = ledger.entries(taskId)
        val events = entries.map { it.event }
        assertTrue(events.toString(), events.indexOf("agent_started") in 0 until events.indexOf("delivery_validated"))
        assertTrue(events.toString(), events.indexOf("delivery_validated") in 0 until events.indexOf("delivery_committed"))
        assertFalse("the autosave of unchecked input is not recorded", "delivery_input_changed" in events)

        val started = entries.first { it.event == "agent_started" }
        assertEquals(LedgerCategory.USER_ACTION, started.category)
        assertEquals(AuditEntry.ACTOR_USER, started.actor)

        val committed = entries.first { it.event == "delivery_committed" }
        assertEquals(LedgerCategory.PROCESS, committed.category)
        assertEquals("commit=" + vm.uiState.value.commitSha, committed.detail)

        assertTrue(ledger.verify(taskId).intact)
    }

    @Test
    fun `a rejected and then an admitted patch are recorded with the patch identity`() = runTest {
        val taskId = provisionTask(capability = AgentCapability.PATCH_ONLY)
        val vm = taskViewModel(taskId)
        advanceUntilIdle()
        val digest = vm.currentContract()!!.digest()
        val diff = "--- /dev/null\n+++ b/outputs/result.txt\n@@ -0,0 +1 @@\n+hello\n"

        vm.onPatchTextChanged(diff, PatchInputMethod.PASTE)
        vm.validatePatch()
        advanceUntilIdle()
        vm.onPatchTextChanged(PatchContractLine.of(digest) + "\n\n" + diff, PatchInputMethod.PASTE)
        vm.validatePatch()
        advanceUntilIdle()

        val patchEntries = ledger.entries(taskId).filter { it.event.startsWith("patch_") }
        assertEquals(listOf("patch_rejected", "patch_validated"), patchEntries.map { it.event })
        patchEntries.forEach {
            assertTrue(it.detail.toString(), it.detail.orEmpty().contains("patchSetId=") && it.detail.orEmpty().contains("payloadSha256="))
        }
    }

    @Test
    fun `a patch must name the current contract when the handoff asks for it`() = runTest {
        val vm = taskViewModel(provisionTask(capability = AgentCapability.PATCH_ONLY))
        advanceUntilIdle()
        val digest = vm.currentContract()!!.digest()
        val diff = "--- /dev/null\n+++ b/outputs/result.txt\n@@ -0,0 +1 @@\n+hello\n"
        assertTrue(vm.uiState.value.provisioned!!.prompt.contains(PatchContractLine.HANDOFF_HEADING))

        listOf(diff, PatchContractLine.of("0".repeat(64)) + "\n" + diff).forEach { refused ->
            vm.onPatchTextChanged(refused, PatchInputMethod.PASTE)
            vm.validatePatch()
            advanceUntilIdle()
            assertEquals(
                PatchRejectionCode.PATCH_CONTRACT_MISMATCH,
                vm.uiState.value.patchRejections.first().code,
            )
        }

        vm.onPatchTextChanged(PatchContractLine.of(digest) + "\n\n" + diff, PatchInputMethod.PASTE)
        vm.validatePatch()
        advanceUntilIdle()
        assertTrue(vm.uiState.value.patchRejections.isEmpty())
        assertEquals(DeliveryState.CHECKS_PASSED, vm.uiState.value.taskState.delivery)
    }

    @Test
    fun `a provisioned task can be copied to a new draft without changing it`() = runTest {
        val taskId = provisionTask(title = "Copy me", capability = AgentCapability.PATCH_ONLY)
        val before = repo.load(taskId)!!
        val setupVm = TaskSetupViewModel(
            savedStateHandle = SavedStateHandle(),
            draftStore = drafts,
            publishedStore = published,
            templateStore = templates,
            gitHub = provider,
            tokenSource = tokenSource,
            identity = identity,
            provisionedTaskRepository = repo,
        )

        var copiedId = ""
        setupVm.copyProvisionedTask(taskId) { copiedId = it }
        advanceUntilIdle()

        assertNotEquals(taskId, copiedId)
        assertEquals("Copy me", drafts.load(copiedId)!!.title)
        assertEquals(before.recordVersion, repo.load(taskId)!!.recordVersion)
    }

    @Test
    fun `an unmerged branch is kept until the delete is confirmed`() = runTest {
        val (vm, branch) = collectedTask()

        vm.deleteTaskBranch()
        advanceUntilIdle()
        assertEquals(UnmergedDelete.NOT_MERGED, vm.uiState.value.unmergedDelete)
        assertTrue(provider.branchExists(RepositoryRef("acme", "widgets"), branch))

        vm.deleteTaskBranch(confirmedUnmerged = true)
        advanceUntilIdle()
        assertNull(vm.uiState.value.unmergedDelete)
        assertEquals(SetupNotice.BRANCH_DELETED, vm.uiState.value.notice)
    }

    @Test
    fun `a branch whose head was merged is deleted without a second confirmation`() = runTest {
        val (vm, branch) = collectedTask()
        val repository = RepositoryRef("acme", "widgets")
        provider.openedPullRequests += repository to GitHubPullRequest(
            number = 1,
            url = "",
            headSha = provider.readBranchHead(repository, branch)!!,
            baseSha = "",
            state = "closed",
            headRef = branch,
            baseRef = "main",
            merged = true,
        )

        vm.deleteTaskBranch()
        advanceUntilIdle()

        assertNull(vm.uiState.value.unmergedDelete)
        assertEquals(SetupNotice.BRANCH_DELETED, vm.uiState.value.notice)
    }

    @Test
    fun `a copy keeps its inputs after the task branch is gone`() = runTest {
        val inputStore = InMemoryTaskInputStore()
        val setupVm = setupViewModel(inputStore)
        val taskId = provisionWithInput(setupVm)
        // The fake keeps files after a delete, so make the branch unreadable as well.
        provider.deleteBranch(RepositoryRef("acme", "widgets"), repo.load(taskId)!!.provisioned.branch)
        provider.corruptDownloads = true

        var copiedId = ""
        setupVm.copyProvisionedTask(taskId) { copiedId = it }
        advanceUntilIdle()

        assertEquals("plan: alpha", drafts.load(copiedId)!!.inputs.single().content)
    }

    @Test
    fun `a copy is refused when an input cannot be read`() = runTest {
        val taskId = provisionWithInput(setupViewModel(InMemoryTaskInputStore()))
        provider.deleteBranch(RepositoryRef("acme", "widgets"), repo.load(taskId)!!.provisioned.branch)
        provider.corruptDownloads = true
        // A device that never kept the inputs has only the branch to read from.
        val other = setupViewModel(InMemoryTaskInputStore())

        var copiedId = ""
        var refusal = ""
        other.copyProvisionedTask(taskId, onRefused = { refusal = it }) { copiedId = it }
        advanceUntilIdle()

        assertEquals("", copiedId)
        assertTrue(refusal.contains("run-config.md"))
        assertEquals("INPUT_NOT_AVAILABLE", other.uiState.value.failure?.code)
    }

    private fun setupViewModel(inputStore: TaskInputStore): TaskSetupViewModel = TaskSetupViewModel(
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
        provisionedTaskRepository = repo,
        inputStore = inputStore,
    )

    private fun provisionWithInput(setupVm: TaskSetupViewModel): String {
        tokenSource.setToken("ghp_secret")
        setupVm.start(null)
        setupVm.onRepositoryChanged("acme/widgets")
        setupVm.onTokenChanged("ghp_secret")
        setupVm.onTitleChanged("With an input")
        setupVm.onObjectiveChanged("Write the greeting service.")
        setupVm.onSuccessCriterionAdded("The delivered file exists.")
        setupVm.onDeliverableAdded("outputs/result.txt")
        setupVm.onInputAdded("run-config.md", "plan: alpha")
        setupVm.onCapabilityChanged(AgentCapability.TEXT_ONLY)
        setupVm.provision()
        return setupVm.uiState.value.provisioned!!.taskId
    }

    /** A task whose delivery is committed and verified on the device, and its branch. */
    private fun TestScope.collectedTask(): Pair<TaskViewModel, String> {
        val taskId = provisionTask()
        val vm = taskViewModel(
            taskId,
            archive = VerifiedArchive(
                rootDirectory = tempFolder.newFolder(),
                dispatcher = UnconfinedTestDispatcher(testScheduler),
            ),
        )
        advanceUntilIdle()
        vm.onDeliveryTextChanged(envelopeOf(vm.currentContract()!!))
        vm.validateDelivery()
        vm.commitDelivery()
        advanceUntilIdle()
        vm.collectDelivery()
        advanceUntilIdle()
        return vm to vm.uiState.value.provisioned!!.branch
    }
}

private fun envelopeOf(contract: BuildTaskContract): String {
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
