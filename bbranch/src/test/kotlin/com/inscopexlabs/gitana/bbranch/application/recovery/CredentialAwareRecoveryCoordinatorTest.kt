package com.inscopexlabs.gitana.bbranch.application.recovery

import com.inscopexlabs.gitana.bbranch.application.CreateTaskCommand
import com.inscopexlabs.gitana.bbranch.application.InMemoryTaskTransitionBoundary
import com.inscopexlabs.gitana.bbranch.application.RecordOperationCommand
import com.inscopexlabs.gitana.bbranch.application.TransitionOutcome
import com.inscopexlabs.gitana.bbranch.domain.OperationState
import com.inscopexlabs.gitana.bbranch.domain.TaskProfile
import com.inscopexlabs.gitana.bbranch.domain.TransitionResult
import com.inscopexlabs.gitana.bbranch.github.BBranchGitHubPort
import com.inscopexlabs.gitana.bbranch.github.CredentialStatus
import com.inscopexlabs.gitana.bbranch.github.FakeGitHubPort
import com.inscopexlabs.gitana.bbranch.github.GitHubProviderException
import com.inscopexlabs.gitana.bbranch.github.InMemoryGitHubTokenSource
import com.inscopexlabs.gitana.bbranch.github.NoOpCredentialPersistence
import com.inscopexlabs.gitana.bbranch.github.RepositoryAccess
import com.inscopexlabs.gitana.bbranch.model.RepositoryRef
import com.inscopexlabs.gitana.bbranch.provision.OperationDisposition
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

/**
 * Tests for credential-aware parking and resume (P4.2, CRD-1..3, PIR-010):
 * no token, unreadable token, wrong-repository token, HTTP 401 rejection, offline, and resume.
 */
class CredentialAwareRecoveryCoordinatorTest {

    private val repoA = RepositoryRef("acme", "alpha")
    private val repoB = RepositoryRef("acme", "beta")
    private val baseSha = "a".repeat(40)
    private val secretToken = "ghp_super_secret_token_value_12345"

    private fun appliedVersion(result: TransitionResult<TransitionOutcome<*>>): Long = when (result) {
        is TransitionResult.Applied -> result.value.recordVersion
        is TransitionResult.Rejected -> throw AssertionError("Expected Applied but got Rejected: ${result.error}")
    }

    private fun coordinator(
        boundary: InMemoryTaskTransitionBoundary,
        gitHub: BBranchGitHubPort,
        tokenSource: InMemoryGitHubTokenSource,
        persistence: NoOpCredentialPersistence,
    ): CredentialAwareRecoveryCoordinator {
        val recovery = TaskRecoveryCoordinator(boundary, OperationReconciler(gitHub))
        return CredentialAwareRecoveryCoordinator(
            boundary = boundary,
            gitHub = gitHub,
            tokenSource = tokenSource,
            credentialPersistence = persistence,
            recoveryCoordinator = recovery,
        )
    }

    @Test
    fun `the stored target resolver accepts the upper-case operation name of the original flow`() = runTest {
        val fake = FakeGitHubPort(isolateRepositories = true)
        val boundary = InMemoryTaskTransitionBoundary()
        val v = appliedVersion(
            boundary.createTask(CreateTaskCommand("task-c", TaskProfile.SINGLE_BRANCH, "TC", repoA.fullName, baseSha = baseSha, creatorSubject = "github:1:op")),
        )
        appliedVersion(
            boundary.recordOperation(RecordOperationCommand("task-c", v, "op-c", "CREATE_BRANCH", OperationState.STARTED, intentRecorded = true)),
        )
        val tokenSource = InMemoryGitHubTokenSource().apply { setToken(secretToken) }

        val report = coordinator(boundary, fake, tokenSource, NoOpCredentialPersistence(CredentialStatus.SAVED_AVAILABLE))
            .resumePendingWork()

        assertEquals(listOf("task-c"), report.resumedTaskIds)
    }

    @Test
    fun `no token parks tasks awaiting credential without calling provider`() = runTest {
        var checkAccessCalls = 0
        var branchHeadCalls = 0
        val fake = FakeGitHubPort(isolateRepositories = true)
        val trackedPort = object : BBranchGitHubPort by fake {
            override suspend fun checkAccess(repository: RepositoryRef): RepositoryAccess {
                checkAccessCalls++
                return fake.checkAccess(repository)
            }

            override suspend fun readBranchHead(repository: RepositoryRef, branch: String): String? {
                branchHeadCalls++
                return fake.readBranchHead(repository, branch)
            }
        }
        val boundary = InMemoryTaskTransitionBoundary(extraSecretsProvider = { listOf(secretToken) })
        var v = appliedVersion(
            boundary.createTask(CreateTaskCommand("task-1", TaskProfile.SINGLE_BRANCH, "T1", repoA.fullName, baseSha = baseSha, creatorSubject = "github:1:op")),
        )
        v = appliedVersion(
            boundary.recordOperation(RecordOperationCommand("task-1", v, "op-plan", "write_file", OperationState.PLANNED, intentRecorded = false)),
        )
        appliedVersion(
            boundary.recordOperation(RecordOperationCommand("task-1", v, "op-run", "create_branch", OperationState.STARTED, intentRecorded = true)),
        )

        val report = coordinator(
            boundary = boundary,
            gitHub = trackedPort,
            tokenSource = InMemoryGitHubTokenSource(),
            persistence = NoOpCredentialPersistence(CredentialStatus.NO_SAVED_TOKEN),
        ).resumePendingWork(
            targetResolver = { snap, opId ->
                ReconciliationTarget.CreateBranch(opId, snap.taskId, repoA, "bbranch/task-1", baseSha)
            },
        )

        assertEquals(CredentialRecoveryState.NO_TOKEN, report.credentialState)
        assertNull(report.resumedRun)
        assertEquals(0, checkAccessCalls)
        assertEquals(0, branchHeadCalls)
        assertEquals(1, report.parkedTasks.size)
        assertEquals(CredentialAwareRecoveryCoordinator.ATTENTION_AWAITING_CREDENTIAL, report.parkedTasks.single().attentionCode)

        val snap = boundary.getSnapshot("task-1")!!
        assertEquals(OperationState.PLANNED, snap.operations.single { it.operationId == "op-plan" }.state)
        assertEquals(OperationState.OUTCOME_UNKNOWN, snap.operations.single { it.operationId == "op-run" }.state)
        assertEquals(OperationDisposition.RESTART, snap.operations.single { it.operationId == "op-run" }.disposition)
        assertTrue(boundary.eventsFor("task-1").any { it.summary.contains(CredentialAwareRecoveryCoordinator.ATTENTION_AWAITING_CREDENTIAL) })
    }

    @Test
    fun `unreadable saved token fails closed as token unreadable`() = runTest {
        val fake = FakeGitHubPort(isolateRepositories = true)
        val boundary = InMemoryTaskTransitionBoundary()
        val v = appliedVersion(
            boundary.createTask(CreateTaskCommand("task-u", TaskProfile.SINGLE_BRANCH, "TU", repoA.fullName, baseSha = baseSha, creatorSubject = "github:1:op")),
        )
        appliedVersion(
            boundary.recordOperation(RecordOperationCommand("task-u", v, "op-1", "create_branch", OperationState.PLANNED, intentRecorded = false)),
        )

        val report = coordinator(
            boundary = boundary,
            gitHub = fake,
            tokenSource = InMemoryGitHubTokenSource(),
            persistence = NoOpCredentialPersistence(CredentialStatus.UNREADABLE),
        ).resumePendingWork(targetResolver = { _, _ -> null })

        assertEquals(CredentialRecoveryState.TOKEN_UNREADABLE, report.credentialState)
        assertEquals(listOf("task-u"), report.parkedTasks.map { it.taskId })
        assertEquals(CredentialAwareRecoveryCoordinator.ATTENTION_AWAITING_CREDENTIAL, report.parkedTasks.single().attentionCode)
    }

    @Test
    fun `wrong repository token parks inaccessible repo while resuming accessible repo`() = runTest {
        val fake = FakeGitHubPort(isolateRepositories = true).apply {
            seedBranch(repoA, "bbranch/task-a", baseSha)
            seedBranch(repoB, "bbranch/task-b", baseSha)
        }
        val scopedPort = object : BBranchGitHubPort by fake {
            override suspend fun checkAccess(repository: RepositoryRef): RepositoryAccess =
                if (repository == repoA) {
                    RepositoryAccess(repoA, exists = true, isPrivate = true, canRead = true, canWrite = true, defaultBranch = "main", headSha = baseSha, message = "ok")
                } else {
                    RepositoryAccess(repoB, exists = false, isPrivate = false, canRead = false, canWrite = false, defaultBranch = "", headSha = "", message = "Not found", missingPermission = "Contents: write")
                }
        }
        val boundary = InMemoryTaskTransitionBoundary(extraSecretsProvider = { listOf(secretToken) })
        val va = appliedVersion(
            boundary.createTask(CreateTaskCommand("task-a", TaskProfile.SINGLE_BRANCH, "TA", repoA.fullName, baseSha = baseSha, creatorSubject = "github:1:op")),
        )
        appliedVersion(
            boundary.recordOperation(RecordOperationCommand("task-a", va, "op-a", "create_branch", OperationState.STARTED, intentRecorded = true)),
        )
        val vb = appliedVersion(
            boundary.createTask(CreateTaskCommand("task-b", TaskProfile.SINGLE_BRANCH, "TB", repoB.fullName, baseSha = baseSha, creatorSubject = "github:1:op")),
        )
        appliedVersion(
            boundary.recordOperation(RecordOperationCommand("task-b", vb, "op-b", "create_branch", OperationState.STARTED, intentRecorded = true)),
        )

        val tokenSource = InMemoryGitHubTokenSource().apply { setToken(secretToken) }
        val persistence = NoOpCredentialPersistence(CredentialStatus.SAVED_AVAILABLE)
        val report = coordinator(boundary, scopedPort, tokenSource, persistence).resumePendingWork(
            targetResolver = { snap, opId ->
                val repo = if (snap.taskId == "task-a") repoA else repoB
                ReconciliationTarget.CreateBranch(opId, snap.taskId, repo, "bbranch/${snap.taskId}", baseSha)
            },
        )

        assertEquals(CredentialRecoveryState.READY, report.credentialState)
        assertEquals(listOf("task-a"), report.resumedTaskIds)
        assertEquals(listOf("task-b"), report.parkedTasks.map { it.taskId })
        assertEquals(CredentialRecoveryState.MISSING_REPOSITORY_ACCESS, report.parkedTasks.single().state)
        assertEquals(OperationState.SUCCEEDED, boundary.getSnapshot("task-a")!!.operations.single().state)
        assertEquals(OperationState.OUTCOME_UNKNOWN, boundary.getSnapshot("task-b")!!.operations.single().state)
        assertEquals(CredentialStatus.SAVED_AVAILABLE, persistence.status.value)
    }

    @Test
    fun `http 401 marks credential rejected parks all tasks and never leaks token`() = runTest {
        val fake = FakeGitHubPort(isolateRepositories = true)
        val rejectedPort = object : BBranchGitHubPort by fake {
            override suspend fun checkAccess(repository: RepositoryRef): RepositoryAccess {
                throw GitHubProviderException(statusCode = 401, message = "Bad credentials for $secretToken")
            }
        }
        val boundary = InMemoryTaskTransitionBoundary(extraSecretsProvider = { listOf(secretToken) })
        val v = appliedVersion(
            boundary.createTask(CreateTaskCommand("task-401", TaskProfile.SINGLE_BRANCH, "T401", repoA.fullName, baseSha = baseSha, creatorSubject = "github:1:op")),
        )
        appliedVersion(
            boundary.recordOperation(RecordOperationCommand("task-401", v, "op-401", "create_branch", OperationState.STARTED, intentRecorded = true)),
        )

        val tokenSource = InMemoryGitHubTokenSource().apply { setToken(secretToken) }
        val persistence = NoOpCredentialPersistence(CredentialStatus.SAVED_AVAILABLE)
        val report = coordinator(boundary, rejectedPort, tokenSource, persistence).resumePendingWork(
            targetResolver = { snap, opId ->
                ReconciliationTarget.CreateBranch(opId, snap.taskId, repoA, "bbranch/task-401", baseSha)
            },
        )

        assertEquals(CredentialRecoveryState.TOKEN_REJECTED, report.credentialState)
        assertEquals(CredentialStatus.REJECTED_BY_GITHUB, persistence.status.value)
        assertNull(report.resumedRun)
        assertEquals(OperationState.OUTCOME_UNKNOWN, boundary.getSnapshot("task-401")!!.operations.single().state)
        val eventText = boundary.eventsFor("task-401").joinToString("\n") { "${it.summary} ${it.detail}" }
        assertFalse("Token must never appear in events", eventText.contains(secretToken))
        assertFalse("Token must never appear in report", report.parkedTasks.single().detail.contains(secretToken))
    }

    @Test
    fun `offline access check preserves credential status and parks as unresolved`() = runTest {
        val fake = FakeGitHubPort(isolateRepositories = true)
        val offlinePort = object : BBranchGitHubPort by fake {
            override suspend fun checkAccess(repository: RepositoryRef): RepositoryAccess {
                throw IOException("network unreachable")
            }
        }
        val boundary = InMemoryTaskTransitionBoundary()
        val v = appliedVersion(
            boundary.createTask(CreateTaskCommand("task-off", TaskProfile.SINGLE_BRANCH, "TOff", repoA.fullName, baseSha = baseSha, creatorSubject = "github:1:op")),
        )
        appliedVersion(
            boundary.recordOperation(RecordOperationCommand("task-off", v, "op-off", "create_branch", OperationState.PLANNED, intentRecorded = false)),
        )

        val tokenSource = InMemoryGitHubTokenSource().apply { setToken(secretToken) }
        val persistence = NoOpCredentialPersistence(CredentialStatus.SAVED_AVAILABLE)
        val report = coordinator(boundary, offlinePort, tokenSource, persistence).resumePendingWork(
            targetResolver = { _, _ -> null },
        )

        assertEquals(CredentialRecoveryState.OFFLINE, report.credentialState)
        assertNotEquals(CredentialStatus.REJECTED_BY_GITHUB, persistence.status.value)
        assertEquals(TaskRecoveryCoordinator.ATTENTION_UNRESOLVED, report.parkedTasks.single().attentionCode)
        assertEquals(OperationState.PLANNED, boundary.getSnapshot("task-off")!!.operations.single().state)
    }

    @Test
    fun `supplying valid token resumes parked task and clears rejected state`() = runTest {
        val fake = FakeGitHubPort(isolateRepositories = true).apply {
            seedBranch(repoA, "bbranch/task-res", baseSha)
        }
        val boundary = InMemoryTaskTransitionBoundary(extraSecretsProvider = { listOf(secretToken) })
        val v = appliedVersion(
            boundary.createTask(CreateTaskCommand("task-res", TaskProfile.SINGLE_BRANCH, "TRes", repoA.fullName, baseSha = baseSha, creatorSubject = "github:1:op")),
        )
        appliedVersion(
            boundary.recordOperation(RecordOperationCommand("task-res", v, "op-res", "create_branch", OperationState.STARTED, intentRecorded = true)),
        )

        val tokenSource = InMemoryGitHubTokenSource()
        val persistence = NoOpCredentialPersistence(CredentialStatus.SAVED_AVAILABLE).apply {
            markRejectedByGitHub("expired")
        }
        val coord = coordinator(boundary, fake, tokenSource, persistence)

        // Pass 1: parked with no token
        val parked = coord.resumePendingWork(
            targetResolver = { snap, opId ->
                ReconciliationTarget.CreateBranch(opId, snap.taskId, repoA, "bbranch/task-res", baseSha)
            },
        )
        assertEquals(CredentialRecoveryState.TOKEN_REJECTED, parked.credentialState)
        assertEquals(OperationState.OUTCOME_UNKNOWN, boundary.getSnapshot("task-res")!!.operations.single().state)

        // Pass 2: operator supplies valid token -> resumes and adopts matching branch
        tokenSource.setToken(secretToken)
        val resumed = coord.resumePendingWork(
            targetResolver = { snap, opId ->
                ReconciliationTarget.CreateBranch(opId, snap.taskId, repoA, "bbranch/task-res", baseSha)
            },
        )
        assertEquals(CredentialRecoveryState.READY, resumed.credentialState)
        assertNotNull(resumed.resumedRun)
        assertEquals(listOf("task-res"), resumed.resumedTaskIds)
        assertEquals(CredentialStatus.SAVED_AVAILABLE, persistence.status.value)
        val op = boundary.getSnapshot("task-res")!!.operations.single()
        assertEquals(OperationState.SUCCEEDED, op.state)
        assertEquals(OperationDisposition.ADOPTED, op.disposition)
    }
}
