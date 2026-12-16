package com.inscopexlabs.gitana.bbranch.v31.workflow

import com.inscopexlabs.gitana.bbranch.github.InMemoryGitHubPort
import com.inscopexlabs.gitana.bbranch.model.RepositoryRef
import com.inscopexlabs.gitana.bbranch.provision.InMemoryOperationJournal
import com.inscopexlabs.gitana.bbranch.v31.V31
import com.inscopexlabs.gitana.bbranch.v31.V31Fixture
import com.inscopexlabs.gitana.bbranch.v31.delivery.DeliveryManager
import com.inscopexlabs.gitana.bbranch.v31.delivery.InMemoryDeliveryBranchCommitter
import com.inscopexlabs.gitana.bbranch.v31.delivery.InMemoryPullRequestClient
import com.inscopexlabs.gitana.bbranch.v31.delivery.InMemoryTargetBranchReader
import com.inscopexlabs.gitana.bbranch.v31.delivery.SecretScanStatus
import com.inscopexlabs.gitana.bbranch.v31.delivery.StructuralAcceptanceRunner
import com.inscopexlabs.gitana.bbranch.v31.github.GitHubTreeReader
import com.inscopexlabs.gitana.bbranch.v31.provision.DossierProvisioner
import com.inscopexlabs.gitana.bbranch.v31.records.InMemoryTrustedRecordStore
import com.inscopexlabs.gitana.bbranch.v31.response.ResponseBranchProvisioner
import com.inscopexlabs.gitana.bbranch.v31.response.ResponseIntake
import com.inscopexlabs.gitana.bbranch.v31.response.ResponseState
import com.inscopexlabs.gitana.bbranch.v31.transfer.InMemoryOperatorDirectory
import com.inscopexlabs.gitana.bbranch.v31.transfer.InMemoryOperatorIdentityVerifier
import com.inscopexlabs.gitana.bbranch.v31.transfer.InMemoryTaskHeadReader
import com.inscopexlabs.gitana.bbranch.v31.transfer.InMemoryTransferCommitter
import com.inscopexlabs.gitana.bbranch.v31.transfer.InMemoryTransferLock
import com.inscopexlabs.gitana.bbranch.v31.transfer.OperatorIdentity
import com.inscopexlabs.gitana.bbranch.v31.transfer.OperatorRole
import com.inscopexlabs.gitana.bbranch.v31.transfer.SignOffAuthority
import com.inscopexlabs.gitana.bbranch.v31.transfer.SignOffDecision
import com.inscopexlabs.gitana.bbranch.v31.transfer.TransferExecutor
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

/**
 * The tests of the workflow of the operator, on the real services and an in-memory provider.
 */
class V31WorkflowServiceTest {

    private val repository = RepositoryRef("inscope-xlabs", "gitana")
    private val taskId = V31Fixture.TASK_ID
    private val deliverable = ".build-branch/response/deliverables/fix.patch"
    private val clean = V31SecretScan { SecretScanStatus.CLEAN }
    private val operator = OperatorIdentity.ofGithub("operator", "4242", "2026-12-09T09:00:00Z")
    private val token = "tok-operator"
    private val creatorToken = "tok-creator"
    private val creator = OperatorIdentity.ofGithub("octocat", "9876543", "2026-12-09T09:00:00Z")

    private class Rig(
        val port: InMemoryGitHubPort,
        val store: InMemoryTrustedRecordStore,
        val committer: InMemoryTransferCommitter,
        val service: V31WorkflowService,
    )

    private fun rig(
        scan: V31SecretScan? = clean,
        withOperator: Boolean = false,
        withTransfer: Boolean = false,
        withDelivery: Boolean = false,
    ): Rig {
        val port = InMemoryGitHubPort().apply { hexCommitShas = true }
        val store = InMemoryTrustedRecordStore()
        val journal = InMemoryOperationJournal()
        val committer = InMemoryTransferCommitter()
        val taskHeads = InMemoryTaskHeadReader(committer)
        val signOff = if (withOperator) {
            SignOffAuthority(
                store = store,
                directory = InMemoryOperatorDirectory(mapOf(operator.subject to setOf(OperatorRole.SIGNER))),
                verifier = InMemoryOperatorIdentityVerifier(mapOf(token to operator)),
            )
        } else {
            null
        }
        val executor = if (withTransfer) {
            TransferExecutor(
                lock = InMemoryTransferLock(),
                committer = committer,
                store = store,
                heads = taskHeads,
            )
        } else {
            null
        }
        val delivery = if (withDelivery) {
            DeliveryManager(
                targetHeads = InMemoryTargetBranchReader(),
                taskHeads = taskHeads,
                deliveryCommitter = InMemoryDeliveryBranchCommitter(),
                pullRequests = InMemoryPullRequestClient(),
                store = store,
            )
        } else {
            null
        }
        val service = V31WorkflowService(
            gitHub = port,
            store = store,
            dossierProvisioner = DossierProvisioner(port, journal),
            responseBranchProvisioner = ResponseBranchProvisioner(port),
            responseIntake = ResponseIntake(port, journal),
            signOffAuthority = signOff,
            operatorVerifier = InMemoryOperatorIdentityVerifier(mapOf(creatorToken to creator, token to operator)),
            rebuildAuthority = null,
            transferExecutor = executor,
            deliveryManager = delivery,
            secretScan = scan,
            acceptanceRunner = if (withDelivery) StructuralAcceptanceRunner { Instant.parse("2026-12-09T10:00:00Z") } else null,
            clock = { Instant.parse("2026-12-09T10:00:00Z") },
            ids = { "0123456789abcdef0123456789abcdef" },
        )
        return Rig(port, store, committer, service)
    }

    private suspend fun Rig.freeze() = service.freeze(repository, V31Fixture.contractText(), V31Fixture.dossierContent(), creatorToken)

    private suspend fun Rig.issue() = service.issueResponse(repository, taskId, "claude-code-cli", V31Fixture.ASSIGNMENT_ID)

    private val patchText = """
        diff --git a/bbranch/src/main/kotlin/Gate2.kt b/bbranch/src/main/kotlin/Gate2.kt
        new file mode 100644
        --- /dev/null
        +++ b/bbranch/src/main/kotlin/Gate2.kt
        @@ -0,0 +1,1 @@
        +class Gate2
    """.trimIndent() + "\n"

    private fun exitReport(responseId: String, issueBase: String): String = """
        report_version: 1
        task_id: "$taskId"
        response_id: "$responseId"
        assignment_id: "${V31Fixture.ASSIGNMENT_ID}"
        contract_sha: "${V31Fixture.contract().contractSha}"
        issue_base_sha: "$issueBase"
        transport: "unified_diff_v1"
        status: "complete"
        deliverables:
          - deliverable_path: "$deliverable"
        summary: "The gate refuses a delivery that carries the dossier namespace."
        generated_at: "2026-12-09T10:00:00Z"
    """.trimIndent() + "\n"

    private suspend fun Rig.handOver(responseId: String): V31ActionResult {
        val base = port.readBranchHead(repository, V31.taskBranch(taskId))!!
        return service.submitResponse(
            repository,
            taskId,
            responseId,
            mapOf(
                deliverable to patchText.toByteArray(Charsets.UTF_8),
                V31.REPORTS_ROOT + "exit.yaml" to exitReport(responseId, base).toByteArray(Charsets.UTF_8),
            ),
        )
    }

    @Test
    fun `a freeze by an operator who is not the creator named in the contract is refused`() = runBlocking {
        val rig = rig()
        val result = rig.service.freeze(repository, V31Fixture.contractText(), V31Fixture.dossierContent(), token)
        assertFalse(result.ok)
        assertTrue(result.messages.joinToString(), result.messages.joinToString().contains("verified operator"))
        assertFalse(rig.service.view(taskId).frozen)
    }

    @Test
    fun `a freeze with a token that cannot be verified is refused`() = runBlocking {
        val rig = rig()
        val result = rig.service.freeze(repository, V31Fixture.contractText(), V31Fixture.dossierContent(), "tok-unknown")
        assertFalse(result.ok)
        assertFalse(rig.service.view(taskId).frozen)
    }

    @Test
    fun `a task is not frozen without a secret scanner and nothing is written`() = runBlocking {
        val rig = rig(scan = null)
        val result = rig.freeze()
        assertFalse(result.ok)
        assertTrue(result.messages.any { it.contains("SECRET_SCANNER_NOT_CLEAN") })
        assertFalse(rig.service.view(taskId).frozen)
        assertNull(rig.port.readBranchHead(repository, V31.taskBranch(taskId)))
    }

    @Test
    fun `a clean scan freezes the task and writes its dossier`() = runBlocking {
        val rig = rig()
        val result = rig.freeze()
        assertEquals(emptyList<String>(), if (result.ok) emptyList() else result.messages)
        val view = rig.service.view(taskId)
        assertTrue(view.frozen)
        assertEquals(V31Fixture.BASE_SHA, view.baseSha)
        assertNotNull(rig.port.readBranchHead(repository, V31.taskBranch(taskId)))
    }

    @Test
    fun `freezing the same task twice is idempotent`() = runBlocking {
        val rig = rig()
        assertTrue(rig.freeze().ok)
        assertTrue(rig.freeze().ok)
        val baselines = rig.store.all().count { it.kind == "task-baseline" }
        assertEquals(1, baselines)
    }

    @Test
    fun `responses are issued in numbered order`() = runBlocking {
        val rig = rig()
        assertTrue(rig.freeze().ok)
        val first = rig.issue()
        val second = rig.issue()
        assertTrue(first.messages.joinToString(), first.ok)
        assertEquals("resp-0001-01234567", first.data["response_id"])
        assertTrue(second.ok)
        assertEquals("resp-0002-01234567", second.data["response_id"])
        assertEquals(
            listOf(ResponseState.ISSUED, ResponseState.ISSUED),
            rig.service.view(taskId).responses.map { it.state },
        )
    }

    @Test
    fun `a response needs a frozen task and a well formed assignment`() = runBlocking {
        val rig = rig()
        assertFalse(rig.issue().ok)
        assertTrue(rig.freeze().ok)
        val bad = rig.service.issueResponse(repository, taskId, "claude-code-cli", "assignment-1")
        assertFalse(bad.ok)
        assertTrue(rig.service.view(taskId).responses.isEmpty())
    }

    @Test
    fun `a valid response is validated and waits for an operator`() = runBlocking {
        val rig = rig()
        assertTrue(rig.freeze().ok)
        val responseId = rig.issue().data.getValue("response_id")
        val result = rig.handOver(responseId)
        assertTrue(result.messages.joinToString(), result.ok)
        val response = rig.service.view(taskId).responses.single()
        assertEquals(ResponseState.VALIDATED, response.state)
        assertEquals(1, response.revision)
        assertTrue(response.failedGates.isEmpty())
    }

    @Test
    fun `a response that breaks the write roots is refused and stays issued`() = runBlocking {
        val rig = rig()
        assertTrue(rig.freeze().ok)
        val responseId = rig.issue().data.getValue("response_id")
        val result = rig.service.submitResponse(
            repository,
            taskId,
            responseId,
            mapOf("bbranch/src/main/kotlin/Evil.kt" to "class Evil\n".toByteArray(Charsets.UTF_8)),
        )
        assertFalse(result.ok)
        assertEquals(ResponseState.ISSUED, rig.service.view(taskId).responses.single().state)
    }

    @Test
    fun `a second submission of the same response is refused`() = runBlocking {
        val rig = rig()
        assertTrue(rig.freeze().ok)
        val responseId = rig.issue().data.getValue("response_id")
        assertTrue(rig.handOver(responseId).ok)
        assertFalse(rig.handOver(responseId).ok)
    }

    @Test
    fun `actions that need an operator or an adapter refuse with the reason`() = runBlocking {
        val rig = rig()
        assertTrue(rig.freeze().ok)
        val responseId = rig.issue().data.getValue("response_id")
        assertTrue(rig.handOver(responseId).ok)
        val signOff = rig.service.signOff(taskId, responseId, token, SignOffDecision.ACCEPT)
        assertFalse(signOff.ok)
        assertTrue(signOff.messages.single().contains("operator"))
        assertFalse(rig.service.transfer(repository, taskId, responseId).ok)
        assertFalse(rig.service.deliver(repository, taskId).ok)
        assertFalse(rig.service.authorizeRebuild(taskId, "a".repeat(40), token, "main moved").ok)
    }

    @Test
    fun `a sign-off needs a validated response and a verified operator`() = runBlocking {
        val rig = rig(withOperator = true)
        assertTrue(rig.freeze().ok)
        val responseId = rig.issue().data.getValue("response_id")
        assertFalse(rig.service.signOff(taskId, responseId, token, SignOffDecision.ACCEPT).ok)
        assertTrue(rig.handOver(responseId).ok)
        assertFalse(rig.service.signOff(taskId, responseId, "tok-stranger", SignOffDecision.ACCEPT).ok)
        assertEquals(ResponseState.VALIDATED, rig.service.view(taskId).responses.single().state)
        val accepted = rig.service.signOff(taskId, responseId, token, SignOffDecision.ACCEPT)
        assertTrue(accepted.messages.joinToString(), accepted.ok)
        val response = rig.service.view(taskId).responses.single()
        assertEquals(ResponseState.SIGNED_OFF, response.state)
        assertEquals("accept", response.signOffDecision)
    }

    @Test
    fun `a rejected response cannot be transferred`() = runBlocking {
        val rig = rig(withOperator = true, withTransfer = true)
        assertTrue(rig.freeze().ok)
        val responseId = rig.issue().data.getValue("response_id")
        assertTrue(rig.handOver(responseId).ok)
        val rejected = rig.service.signOff(taskId, responseId, token, SignOffDecision.REJECT, "Not what was asked.")
        assertTrue(rejected.messages.joinToString(), rejected.ok)
        assertEquals(ResponseState.REJECTED, rig.service.view(taskId).responses.single().state)
        assertFalse(rig.service.transfer(repository, taskId, responseId).ok)
    }

    @Test
    fun `a signed-off response is transferred into the task`() = runBlocking {
        val rig = rig(withOperator = true, withTransfer = true)
        assertTrue(rig.freeze().ok)
        val head = rig.port.readBranchHead(repository, V31.taskBranch(taskId))!!
        rig.committer.seed(repository, taskId, head, GitHubTreeReader(rig.port).read(repository, head).tree)
        val responseId = rig.issue().data.getValue("response_id")
        assertTrue(rig.handOver(responseId).ok)
        assertTrue(rig.service.signOff(taskId, responseId, token, SignOffDecision.ACCEPT).ok)
        val moved = rig.service.transfer(repository, taskId, responseId)
        assertTrue(moved.messages.joinToString(), moved.ok)
        assertEquals(ResponseState.TRANSFERRED, rig.service.view(taskId).responses.single().state)
        assertTrue(rig.committer.tree(repository, taskId).containsKey("bbranch/src/main/kotlin/Gate2.kt"))
    }

    @Test
    fun `a caller passing another repository is refused against the frozen baseline`() = runBlocking {
        val rig = rig(withOperator = true, withTransfer = true, withDelivery = true)
        assertTrue(rig.freeze().ok)
        val wrongRepo = RepositoryRef("other-owner", "other-repo")
        val responseId = rig.issue().data.getValue("response_id")
        assertTrue(rig.handOver(responseId).ok)
        assertTrue(rig.service.signOff(taskId, responseId, token, SignOffDecision.ACCEPT).ok)

        val issued = rig.service.issueResponse(wrongRepo, taskId, "claude-code-cli", V31Fixture.ASSIGNMENT_ID)
        val transferred = rig.service.transfer(wrongRepo, taskId, responseId)
        val delivered = rig.service.deliver(wrongRepo, taskId)

        assertFalse(issued.ok)
        assertTrue(issued.messages.single().contains("belongs to inscope-xlabs/gitana"))
        assertFalse(transferred.ok)
        assertTrue(transferred.messages.single().contains("belongs to inscope-xlabs/gitana"))
        assertFalse(delivered.ok)
        assertTrue(delivered.messages.single().contains("belongs to inscope-xlabs/gitana"))
    }

    @Test
    fun `a caller cannot mark a submission as verified by the agent`() = runBlocking {
        val r = rig()
        r.freeze()
        val responseId = r.issue().data.getValue("response_id")
        val base = r.port.readBranchHead(repository, V31.taskBranch(taskId))!!
        r.service.submitResponse(
            repository,
            taskId,
            responseId,
            mapOf(
                deliverable to patchText.toByteArray(Charsets.UTF_8),
                V31.REPORTS_ROOT + "exit.yaml" to exitReport(responseId, base).toByteArray(Charsets.UTF_8),
            ),
            agentVerified = true,
        )
        val submission = V31Ledger(r.store).latestSubmission(taskId, responseId)
        assertNotNull(submission)
        assertFalse(submission!!.agentVerified)
    }
}
