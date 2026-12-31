package com.inscopexlabs.gitana.bbranch.delivery.patch

import androidx.lifecycle.SavedStateHandle
import com.inscopexlabs.gitana.bbranch.application.InMemoryProvisionedTaskRepository
import com.inscopexlabs.gitana.bbranch.contract.BuildTaskContract
import com.inscopexlabs.gitana.bbranch.contract.ContractBlock
import com.inscopexlabs.gitana.bbranch.contract.Deliverable
import com.inscopexlabs.gitana.bbranch.contract.DeliveryBlock
import com.inscopexlabs.gitana.bbranch.contract.PolicyBlock
import com.inscopexlabs.gitana.bbranch.contract.RepositoryBlock
import com.inscopexlabs.gitana.bbranch.contract.TaskBlock
import com.inscopexlabs.gitana.bbranch.contract.Transport
import com.inscopexlabs.gitana.bbranch.contract.TransportBlock
import com.inscopexlabs.gitana.bbranch.delivery.VerifiedArchive
import com.inscopexlabs.gitana.bbranch.github.FakeGitHubPort
import com.inscopexlabs.gitana.bbranch.github.InMemoryGitHubTokenSource
import com.inscopexlabs.gitana.bbranch.model.RepositoryRef
import com.inscopexlabs.gitana.bbranch.provision.ContractProvisioner
import com.inscopexlabs.gitana.bbranch.provision.DeliverableStatus
import com.inscopexlabs.gitana.bbranch.provision.InMemoryOperationJournal
import com.inscopexlabs.gitana.bbranch.provision.IntentFirstJournal
import com.inscopexlabs.gitana.bbranch.provision.ProvisionedTask
import com.inscopexlabs.gitana.bbranch.provision.ProvisioningState
import com.inscopexlabs.gitana.bbranch.setup.AgentCapability
import com.inscopexlabs.gitana.bbranch.setup.FakeIdentityGenerator
import com.inscopexlabs.gitana.bbranch.setup.InMemoryPublishedContractStore
import com.inscopexlabs.gitana.bbranch.setup.InMemoryTaskSetupDraftStore
import com.inscopexlabs.gitana.bbranch.setup.InMemoryTemplateStore
import com.inscopexlabs.gitana.bbranch.setup.SetupNotice
import com.inscopexlabs.gitana.bbranch.setup.TaskSetupViewModel
import com.inscopexlabs.gitana.bbranch.state.PatchDeliveryStatus
import com.inscopexlabs.gitana.bbranch.ui.task.TaskViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@OptIn(ExperimentalCoroutinesApi::class)
class PatchApplicationServiceTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val baseSha = "1111111111111111111111111111111111111111"
    private val branch = "bbranch/task-202"
    private val repoRef = RepositoryRef("acme", "widgets")

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun contract(
        requiredArtifacts: List<Deliverable> = listOf(
            Deliverable("src/Mod.kt", required = true, validation = listOf("brackets-balanced")),
            Deliverable("src/Added.kt", required = true, validation = listOf("brackets-balanced")),
        ),
    ): BuildTaskContract = BuildTaskContract(
        contract = ContractBlock(),
        task = TaskBlock(
            taskId = "task-202",
            executionId = "exec-202",
            attempt = 1,
            title = "Atomic apply test",
            objective = "Apply add+modify+delete atomically.",
            successCriteria = listOf("Single commit created"),
        ),
        repository = RepositoryBlock(
            provider = "github",
            repository = "acme/widgets",
            branch = branch,
            baseRevision = baseSha,
            templateRevision = "1",
        ),
        policy = PolicyBlock(
            approvedWritePaths = listOf("src/"),
            deniedPaths = emptyList(),
        ),
        delivery = DeliveryBlock(
            transport = TransportBlock(
                allowed = listOf(Transport.UNIFIED_DIFF_V1),
                preferred = Transport.UNIFIED_DIFF_V1,
            ),
            requiredArtifacts = requiredArtifacts,
        ),
    )

    private fun provisioned(c: BuildTaskContract): ProvisionedTask = ProvisionedTask(
        taskId = c.task.taskId,
        executionId = c.task.executionId,
        repository = c.repository.repository,
        branch = branch,
        title = c.task.title,
        baseCommitSha = baseSha,
        templateRevision = "1",
        contractDigest = c.digest(),
        writtenPaths = emptyList(),
        deliverables = c.delivery.requiredArtifacts.map {
            DeliverableStatus(it.path, it.required, it.mediaType.orEmpty(), "pending")
        },
        prompt = "prompt",
        state = ProvisioningState.RUNNING,
        branchHeadSha = baseSha,
    )

    private suspend fun admitMultiFile(port: FakeGitHubPort, c: BuildTaskContract): AdmittedPatchSet {
        port.branches[branch] = baseSha
        port.seedCommitFile(baseSha, "src/Mod.kt", "package p\nval v = 1\n", branch)
        port.seedCommitFile(baseSha, "src/Gone.kt", "old\n", branch)

        val patch = """
            --- a/src/Mod.kt
            +++ b/src/Mod.kt
            @@ -1,2 +1,2 @@
             package p
            -val v = 1
            +val v = 2
            --- /dev/null
            +++ b/src/Added.kt
            @@ -0,0 +1,2 @@
            +package p
            +val added = 42
            --- a/src/Gone.kt
            +++ /dev/null
            @@ -1,1 +0,0 @@
            -old
        """.trimIndent() + "\n"

        val admission = PatchAdmissionService(port)
        val res = admission.admit(patch, PatchInputMethod.PASTE, c, provisioned(c))
        return (res as PatchAdmissionOutcome.Accepted).admitted
    }

    @Test
    fun `applies add modify and delete in one atomic verified commit`() = runTest {
        val port = FakeGitHubPort()
        val journal = IntentFirstJournal()
        val c = contract()
        val admitted = admitMultiFile(port, c)
        val appService = PatchApplicationService(port, journal, clock = { 2000L })

        val auth = OperatorAuthorization(
            operatorLogin = "alice",
            authorizedAtMillis = 2000L,
            patchSetId = admitted.metadata.patchSetId,
            payloadSha256 = admitted.metadata.payloadSha256,
            stagedTreeDigest = admitted.preview.stagedTreeDigest,
        )
        val res = appService.apply(admitted, c, auth)
        assertTrue(res is PatchApplicationOutcome.Applied)
        val applied = res as PatchApplicationOutcome.Applied

        assertEquals(1, port.calls.count { it == "createTree" })
        assertEquals(1, port.calls.count { it == "createCommit" })
        assertEquals(1, port.calls.count { it == "updateRef" })
        assertEquals(applied.commitSha, port.readBranchHead(repoRef, branch))
        assertEquals(listOf(baseSha), port.readCommitInfo(repoRef, applied.commitSha).parents)
        assertEquals("package p\nval v = 2\n", port.downloadFile(repoRef, branch, "src/Mod.kt").decodeToString())
        assertEquals("package p\nval added = 42\n", port.downloadFile(repoRef, branch, "src/Added.kt").decodeToString())
        assertNull(port.readFileAtCommit(repoRef, applied.commitSha, "src/Gone.kt"))
        assertTrue(port.commitMessages.single().contains("delivery-transport: unified_diff_v1"))
    }

    @Test
    fun `detects branch head race and aborts without force push`() = runTest {
        val port = FakeGitHubPort()
        val c = contract()
        val admitted = admitMultiFile(port, c)
        val raceSha = "2222222222222222222222222222222222222222"
        port.branches[branch] = raceSha

        val appService = PatchApplicationService(port, InMemoryOperationJournal())
        val auth = OperatorAuthorization("alice", 2000L, admitted.metadata.patchSetId, admitted.metadata.payloadSha256, admitted.preview.stagedTreeDigest)
        val res = appService.apply(admitted, c, auth)

        assertTrue(res is PatchApplicationOutcome.Failed)
        assertEquals(PatchRejectionCode.PATCH_BRANCH_HEAD_RACE, (res as PatchApplicationOutcome.Failed).rejection.code)
        assertEquals(0, port.calls.count { it == "updateRef" })
        assertEquals(raceSha, port.branches[branch])
    }

    @Test
    fun `reconciles ambiguous provider response via operation journal without duplicate commit`() = runTest {
        val port = FakeGitHubPort()
        val journal = InMemoryOperationJournal()
        val c = contract()
        val admitted = admitMultiFile(port, c)
        port.simulateAmbiguousUpdateRefError = IllegalStateException("504 Gateway Timeout")

        val appService = PatchApplicationService(port, journal)
        val auth = OperatorAuthorization("alice", 2000L, admitted.metadata.patchSetId, admitted.metadata.payloadSha256, admitted.preview.stagedTreeDigest)

        val first = appService.apply(admitted, c, auth)
        assertTrue(first is PatchApplicationOutcome.Failed)
        assertEquals(
            PatchRejectionCode.PATCH_AMBIGUOUS_PROVIDER_RESPONSE,
            (first as PatchApplicationOutcome.Failed).rejection.code,
        )

        val second = appService.apply(admitted, c, auth)
        assertTrue(second is PatchApplicationOutcome.Applied)
        val reconciled = second as PatchApplicationOutcome.Applied
        assertTrue(reconciled.reconciled)
        assertEquals(1, port.calls.count { it == "createCommit" })
    }

    @Test
    fun `authorization digest mismatch leaves branch untouched`() = runTest {
        val port = FakeGitHubPort()
        val c = contract()
        val admitted = admitMultiFile(port, c)
        val appService = PatchApplicationService(port, InMemoryOperationJournal())

        val badAuth = OperatorAuthorization(
            operatorLogin = "alice",
            authorizedAtMillis = 2000L,
            patchSetId = admitted.metadata.patchSetId,
            payloadSha256 = "0000",
            stagedTreeDigest = admitted.preview.stagedTreeDigest,
        )
        val res = appService.apply(admitted, c, badAuth)
        assertTrue(res is PatchApplicationOutcome.Failed)
        assertEquals(PatchRejectionCode.PATCH_CONTRACT_MISMATCH, (res as PatchApplicationOutcome.Failed).rejection.code)
        assertEquals(0, port.calls.count { it == "createCommit" })
        assertEquals(baseSha, port.branches[branch])
    }

    @Test
    fun `viewmodel patch flow requires archive verification before deleting branch`() = runTest {
        val port = FakeGitHubPort()
        val journal = InMemoryOperationJournal()
        val identity = FakeIdentityGenerator()
        val repo = InMemoryProvisionedTaskRepository()
        val archiveDir = tempFolder.newFolder("archive")
        val verifiedArchive = VerifiedArchive(archiveDir, Dispatchers.Main)
        val setupVm = TaskSetupViewModel(
            savedStateHandle = SavedStateHandle(),
            draftStore = InMemoryTaskSetupDraftStore(),
            publishedStore = InMemoryPublishedContractStore(),
            templateStore = InMemoryTemplateStore(),
            gitHub = port,
            tokenSource = InMemoryGitHubTokenSource(),
            identity = identity,
            provisioner = ContractProvisioner(port, journal, identity),
            provisionedTaskRepository = repo,
        )

        setupVm.start(null)
        setupVm.onRepositoryChanged("acme/widgets")
        setupVm.onTokenChanged("ghp_token")
        setupVm.testConnection()
        setupVm.onTitleChanged("Patch greeting")
        setupVm.onObjectiveChanged("Return a patch.")
        setupVm.onSuccessCriterionAdded("The delivered file exists.")
        setupVm.onDeliverableAdded("src/Hello.kt")
        setupVm.onCapabilityChanged(AgentCapability.PATCH_ONLY)
        setupVm.provision()

        org.junit.Assert.assertNotNull(setupVm.uiState.value.failure?.toString() + " " + setupVm.uiState.value.issues, setupVm.uiState.value.provisioned)
        val provisionedTask = setupVm.uiState.value.provisioned!!

        val taskVm = TaskViewModel(
            taskId = provisionedTask.taskId,
            savedStateHandle = SavedStateHandle(),
            provisionedTaskRepository = repo,
            gitHub = port,
            archive = verifiedArchive,
            patchAdmission = PatchAdmissionService(port),
            patchApplication = PatchApplicationService(port, journal),
        )
        port.seedCommitFile(provisionedTask.branchHeadSha, "src/Hello.kt", "package h\nfun hi() = 1\n", provisionedTask.branch)

        val patch = """
            --- a/src/Hello.kt
            +++ b/src/Hello.kt
            @@ -1,2 +1,2 @@
             package h
            -fun hi() = 1
            +fun hi() = 2
        """.trimIndent() + "\n"
        val contractLine = PatchContractLine.of(taskVm.currentContract()!!.digest())
        taskVm.onPatchTextChanged(contractLine + "\n" + patch, PatchInputMethod.PASTE)
        taskVm.validatePatch()
        assertEquals(PatchDeliveryStatus.PATCH_READY_FOR_REVIEW, taskVm.uiState.value.taskState.patchStatus)

        taskVm.applyPatch()
        assertEquals(SetupNotice.PATCH_APPLIED, taskVm.uiState.value.notice)
        assertEquals(PatchDeliveryStatus.PATCH_COMMITTED, taskVm.uiState.value.taskState.patchStatus)

        // Branch deletion must stay blocked prior to archive verification.
        taskVm.deleteTaskBranch()
        assertEquals("ARCHIVE_NOT_VERIFIED", taskVm.uiState.value.failure?.code)
        assertTrue(port.branches.containsKey(provisionedTask.branch))

        taskVm.collectDelivery()
        assertEquals(SetupNotice.ARCHIVE_VERIFIED, taskVm.uiState.value.notice)
        assertEquals(PatchDeliveryStatus.ARTIFACTS_VERIFIED, taskVm.uiState.value.taskState.patchStatus)

        taskVm.deleteTaskBranch(confirmedUnmerged = true)
        assertEquals(SetupNotice.BRANCH_DELETED, taskVm.uiState.value.notice)
        assertFalse(port.branches.containsKey(provisionedTask.branch))
    }
}
