package com.inscopexlabs.gitana.bbranch.v31.response

import com.inscopexlabs.gitana.bbranch.github.BBranchGitHubPort
import com.inscopexlabs.gitana.bbranch.github.GitHubBranch
import com.inscopexlabs.gitana.bbranch.github.InMemoryGitHubPort
import com.inscopexlabs.gitana.bbranch.model.RepositoryRef
import com.inscopexlabs.gitana.bbranch.provision.InMemoryOperationJournal
import com.inscopexlabs.gitana.bbranch.provision.OperationIntent
import com.inscopexlabs.gitana.bbranch.provision.OperationType
import com.inscopexlabs.gitana.bbranch.v31.V31
import com.inscopexlabs.gitana.bbranch.v31.V31Fixture
import com.inscopexlabs.gitana.bbranch.v31.credential.BrokerPolicy
import com.inscopexlabs.gitana.bbranch.v31.credential.ResponseGrant
import com.inscopexlabs.gitana.bbranch.v31.credential.WriteRequest
import com.inscopexlabs.gitana.bbranch.v31.freeze.FreezeGate
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The tests of the isolation of a response.
 */
class ResponseIsolationTest {

    private val repository = RepositoryRef("inscope-xlabs", "gitana")

    private val responseId = "resp-0001-7f3a9c2e"

    private fun issuance(): ResponseIssuance = ResponseIssuance(
        taskId = V31Fixture.TASK_ID,
        responseId = responseId,
        agentId = "claude-code-cli",
        assignmentId = V31Fixture.ASSIGNMENT_ID,
        contractSha = V31Fixture.contract().contractSha,
        dossierManifestSha = V31Fixture.manifest().manifestSha,
        taskIssueHeadSha = V31Fixture.BASE_SHA,
        issueBaseSha = V31Fixture.BASE_SHA,
        permittedBranch = V31.responseBranch(V31Fixture.TASK_ID, responseId),
        permittedWriteRoots = ResponseWritePolicy.WRITABLE_ROOTS,
        credentialId = "cred-8d4e2f1a9c0b",
        issuedAt = "2026-12-08T13:00:00Z",
        credentialExpiresAt = "2026-12-08T14:00:00Z",
        expectedDeliveryMode = "unified_diff_v1",
    )

    private fun grant(): ResponseGrant = ResponseGrant(
        credentialId = "cred-8d4e2f1a9c0b",
        agentId = "claude-code-cli",
        assignmentId = V31Fixture.ASSIGNMENT_ID,
        repository = repository.fullName,
        branch = V31.responseBranch(V31Fixture.TASK_ID, responseId),
        writeRoots = ResponseWritePolicy.WRITABLE_ROOTS,
        issuedAt = "2026-12-08T13:00:00Z",
        expiresAt = "2026-12-08T14:00:00Z",
    )

    private fun request(ref: String, paths: List<String>): WriteRequest =
        WriteRequest(repository = repository.fullName, ref = ref, paths = paths)

    @Test
    fun `the branch of a response is created from the recorded issue base`() = runBlocking {
        val port = InMemoryGitHubPort()
        port.createBranch(repository, V31Fixture.BRANCH, V31Fixture.BASE_SHA)
        val provisioner = ResponseBranchProvisioner(port)
        val result = provisioner.issue(repository, issuance(), "2026-12-08T14:00:00Z")
        assertEquals(emptyList<String>(), result.problems)
        assertEquals(V31.responseBranch(V31Fixture.TASK_ID, responseId), result.branch)
        assertEquals(V31Fixture.BASE_SHA, result.head)
        assertEquals(V31Fixture.BASE_SHA, port.readBranchHead(repository, result.branch))
    }

    @Test
    fun `a task branch that moved after the issuance is refused`() = runBlocking {
        val port = InMemoryGitHubPort()
        port.createBranch(repository, V31Fixture.BRANCH, "1111111111111111111111111111111111111111")
        val provisioner = ResponseBranchProvisioner(port)
        val result = provisioner.issue(repository, issuance(), "2026-12-08T14:00:00Z")
        assertTrue(result.problems.isNotEmpty())
        assertEquals("", result.branch)
    }

    @Test
    fun `a write to the branch of the response is allowed`() {
        val decision = BrokerPolicy.decide(
            grant(),
            request(grant().branch, listOf(".build-branch/response/deliverables/fix.patch")),
            "2026-12-08T13:30:00Z",
        )
        assertTrue(decision.allowed)
    }

    @Test
    fun `a write to the branch of the task is refused`() {
        val decision = BrokerPolicy.decide(
            grant(),
            request(V31Fixture.BRANCH, listOf(".build-branch/response/deliverables/fix.patch")),
            "2026-12-08T13:30:00Z",
        )
        assertFalse(decision.allowed)
    }

    @Test
    fun `a write to another response branch is refused`() {
        val other = V31.responseBranch(V31Fixture.TASK_ID, "resp-0002-1a2b3c4d")
        val decision = BrokerPolicy.decide(
            grant(),
            request(other, listOf(".build-branch/response/deliverables/fix.patch")),
            "2026-12-08T13:30:00Z",
        )
        assertFalse(decision.allowed)
    }

    @Test
    fun `a write to the delivery branch or to the main branch is refused`() {
        for (ref in listOf(V31.deliveryBranch(V31Fixture.TASK_ID), "refs/heads/main")) {
            val decision = BrokerPolicy.decide(
                grant(),
                request(ref, listOf(".build-branch/response/deliverables/fix.patch")),
                "2026-12-08T13:30:00Z",
            )
            assertFalse(decision.allowed)
        }
    }

    @Test
    fun `a force push and a deletion are refused`() {
        val forced = BrokerPolicy.decide(
            grant(),
            WriteRequest(repository.fullName, grant().branch, listOf(".build-branch/response/reports/exit.yaml"), force = true),
            "2026-12-08T13:30:00Z",
        )
        assertFalse(forced.allowed)
        val deleted = BrokerPolicy.decide(
            grant(),
            WriteRequest(repository.fullName, grant().branch, emptyList(), delete = true),
            "2026-12-08T13:30:00Z",
        )
        assertFalse(deleted.allowed)
    }

    @Test
    fun `an expired and a revoked credential are refused`() {
        val expired = BrokerPolicy.decide(
            grant(),
            request(grant().branch, listOf(".build-branch/response/deliverables/fix.patch")),
            "2026-12-08T15:00:00Z",
        )
        assertFalse(expired.allowed)
        val revoked = BrokerPolicy.decide(
            grant().copy(revoked = true),
            request(grant().branch, listOf(".build-branch/response/deliverables/fix.patch")),
            "2026-12-08T13:30:00Z",
        )
        assertFalse(revoked.allowed)
    }

    @Test
    fun `a write outside the roots is refused`() {
        val decision = BrokerPolicy.decide(
            grant(),
            request(grant().branch, listOf("bbranch/src/main/kotlin/Gate.kt")),
            "2026-12-08T13:30:00Z",
        )
        assertFalse(decision.allowed)
    }

    @Test
    fun `a path that tries to escape a root is refused`() {
        val decision = BrokerPolicy.decide(
            grant(),
            request(grant().branch, listOf(".build-branch/response/deliverables/../../dossier/contract.yaml")),
            "2026-12-08T13:30:00Z",
        )
        assertFalse(decision.allowed)
    }

    @Test
    fun `a dossier that the response changed is refused at the intake`() = runBlocking {
        val port = InMemoryGitHubPort()
        port.createBranch(repository, V31Fixture.BRANCH, V31Fixture.BASE_SHA)
        val provisioner = ResponseBranchProvisioner(port)
        provisioner.issue(repository, issuance(), "2026-12-08T14:00:00Z")
        val baseline = FreezeGate.evaluate(V31Fixture.freezeInput()).baseline
        assertTrue(baseline != null)
        val changed = V31Fixture.dossierContent().toMutableMap()
        changed[V31.CONTRACT_PATH] = V31Fixture.contractText().toByteArray(Charsets.UTF_8)
        changed[".build-branch/dossier/spec/spec.md"] = "changed\n".toByteArray(Charsets.UTF_8)
        val intake = ResponseIntake(port, InMemoryOperationJournal())
        val result = intake.submit(
            repository = repository,
            issuance = issuance(),
            files = mapOf(".build-branch/response/deliverables/fix.patch" to "diff\n".toByteArray(Charsets.UTF_8)),
            inheritedDossier = com.inscopexlabs.gitana.bbranch.v31.dossier.DossierTree.of(changed),
            baseline = baseline,
            agentVerified = false,
        )
        assertTrue(result.problems.isNotEmpty())
        assertEquals("", result.commitSha)
    }

    @Test
    fun `a response that an agent handed over is written and the agent is recorded as unverified`() = runBlocking {
        val port = InMemoryGitHubPort()
        port.createBranch(repository, V31Fixture.BRANCH, V31Fixture.BASE_SHA)
        val provisioner = ResponseBranchProvisioner(port)
        provisioner.issue(repository, issuance(), "2026-12-08T14:00:00Z")
        val baseline = FreezeGate.evaluate(V31Fixture.freezeInput()).baseline
        val intake = ResponseIntake(port, InMemoryOperationJournal())
        val result = intake.submit(
            repository = repository,
            issuance = issuance(),
            files = mapOf(".build-branch/response/deliverables/fix.patch" to "diff\n".toByteArray(Charsets.UTF_8)),
            inheritedDossier = V31Fixture.dossier(),
            baseline = baseline,
            agentVerified = false,
        )
        assertEquals(emptyList<String>(), result.problems)
        assertFalse(result.agentVerified)
        assertTrue(result.commitSha.isNotEmpty())
    }

    @Test
    fun `a response that writes outside the roots is refused`() = runBlocking {
        val port = InMemoryGitHubPort()
        port.createBranch(repository, V31Fixture.BRANCH, V31Fixture.BASE_SHA)
        val provisioner = ResponseBranchProvisioner(port)
        provisioner.issue(repository, issuance(), "2026-12-08T14:00:00Z")
        val baseline = FreezeGate.evaluate(V31Fixture.freezeInput()).baseline
        val intake = ResponseIntake(port, InMemoryOperationJournal())
        val result = intake.submit(
            repository = repository,
            issuance = issuance(),
            files = mapOf("bbranch/src/main/kotlin/Gate.kt" to "class Gate\n".toByteArray(Charsets.UTF_8)),
            inheritedDossier = V31Fixture.dossier(),
            baseline = baseline,
            agentVerified = true,
        )
        assertTrue(result.problems.isNotEmpty())
    }

    @Test
    fun `the lifecycle allows the moves of a response and refuses the others`() {
        assertTrue(ResponseLifecycle.mayMove(ResponseState.ISSUED, ResponseState.IN_PROGRESS))
        assertTrue(ResponseLifecycle.mayMove(ResponseState.SUBMITTED, ResponseState.VALIDATED))
        assertTrue(ResponseLifecycle.mayMove(ResponseState.SIGNED_OFF, ResponseState.QUEUED))
        assertFalse(ResponseLifecycle.mayMove(ResponseState.ISSUED, ResponseState.TRANSFERRED))
        assertFalse(ResponseLifecycle.mayMove(ResponseState.ARCHIVED, ResponseState.ISSUED))
        val refused = ResponseLifecycle.move(responseId, ResponseState.ISSUED, ResponseState.TRANSFERRED, "operator", "2026-12-08T13:00:00Z")
        assertTrue(refused.isFailure)
    }

    @Test
    fun `an intent is recorded before creating the response branch and cleared on success`() = runBlocking {
        val backing = InMemoryGitHubPort()
        backing.createBranch(repository, V31Fixture.BRANCH, V31Fixture.BASE_SHA)
        val journal = InMemoryOperationJournal()
        val expectedOperationId = "issue-response-${V31Fixture.TASK_ID}-$responseId-branch"
        var intentSeenBeforeCreateBranch: OperationIntent? = null
        var failCreateBranch = true
        val port = object : BBranchGitHubPort by backing {
            override suspend fun createBranch(
                repository: RepositoryRef,
                branch: String,
                baseSha: String,
            ): GitHubBranch {
                intentSeenBeforeCreateBranch = journal.intent(expectedOperationId)
                if (failCreateBranch) {
                    throw IllegalStateException("createBranch failed")
                }
                return backing.createBranch(repository, branch, baseSha)
            }
        }
        val provisioner = ResponseBranchProvisioner(port, journal)

        val failure = runCatching { provisioner.issue(repository, issuance(), "2026-12-08T14:00:00Z") }.exceptionOrNull()
        assertNotNull(failure)
        assertNotNull(intentSeenBeforeCreateBranch)
        assertEquals(OperationType.CREATE_BRANCH, intentSeenBeforeCreateBranch!!.operationType)
        assertEquals(repository.fullName, intentSeenBeforeCreateBranch!!.repository)
        assertEquals(V31.responseBranch(V31Fixture.TASK_ID, responseId), intentSeenBeforeCreateBranch!!.branch)
        assertEquals(V31Fixture.BASE_SHA, intentSeenBeforeCreateBranch!!.baseSha)
        assertFalse(journal.isDone(expectedOperationId))
        assertEquals(listOf(intentSeenBeforeCreateBranch), journal.pendingIntents())

        failCreateBranch = false
        val result = provisioner.issue(repository, issuance(), "2026-12-08T14:00:00Z")
        assertEquals(emptyList<String>(), result.problems)
        assertTrue(journal.isDone(expectedOperationId))
        assertTrue(journal.pendingIntents().isEmpty())
    }
}
