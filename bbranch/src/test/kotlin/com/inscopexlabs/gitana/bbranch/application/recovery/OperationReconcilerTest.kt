package com.inscopexlabs.gitana.bbranch.application.recovery

import com.inscopexlabs.gitana.bbranch.github.BBranchGitHubPort
import com.inscopexlabs.gitana.bbranch.github.FakeGitHubPort
import com.inscopexlabs.gitana.bbranch.github.GitHubCommitInfo
import com.inscopexlabs.gitana.bbranch.github.GitHubPullRequest
import com.inscopexlabs.gitana.bbranch.github.GitHubPullRequestRequest
import com.inscopexlabs.gitana.bbranch.github.GitHubTreeEntry
import com.inscopexlabs.gitana.bbranch.model.BuildBranchLifecycle
import com.inscopexlabs.gitana.bbranch.model.BuildBranchTask
import com.inscopexlabs.gitana.bbranch.model.DeliveryState
import com.inscopexlabs.gitana.bbranch.model.RepositoryRef
import com.inscopexlabs.gitana.bbranch.model.RepositoryState
import com.inscopexlabs.gitana.bbranch.provision.OperationDisposition
import com.inscopexlabs.gitana.bbranch.v31.github.GitHubPullRequestClient
import com.inscopexlabs.gitana.bbranch.workflow.BuildBranchRecovery
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

/**
 * Per-operation reconciliation tests covering matching, absent, mismatched, lost-work,
 * ambiguous, and offline provider observations (P4.1, spec §8.3, STA-2, OP-2, RCV-1..4, DEL-2).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class OperationReconcilerTest {

    private val repo = RepositoryRef("acme", "reconcile")
    private val baseSha = "1".repeat(40)
    private val c1 = "2".repeat(40)
    private val c2 = "3".repeat(40)
    private val foreign = "9".repeat(40)
    private val blobGood = "a".repeat(40)
    private val blobBad = "f".repeat(40)

    private fun portWithTree(
        branch: String,
        head: String,
        parents: List<String>,
        blobs: Map<String, String>,
    ): BBranchGitHubPort {
        val fake = FakeGitHubPort(isolateRepositories = true).apply {
            seedBranch(repo, branch, head)
        }
        return object : BBranchGitHubPort by fake {
            override suspend fun readCommitInfo(repository: RepositoryRef, sha: String): GitHubCommitInfo =
                when (sha) {
                    head -> GitHubCommitInfo(sha = head, treeSha = "tree-$head", parents = parents)
                    c2 -> GitHubCommitInfo(sha = c2, treeSha = "tree-$c2", parents = listOf(c1))
                    c1 -> GitHubCommitInfo(sha = c1, treeSha = "tree-$c1", parents = listOf(baseSha))
                    foreign -> GitHubCommitInfo(sha = foreign, treeSha = "tree-$foreign", parents = emptyList())
                    else -> GitHubCommitInfo(sha = sha, treeSha = "tree-$sha", parents = emptyList())
                }

            override suspend fun readTreeAtCommit(repository: RepositoryRef, commitSha: String): List<GitHubTreeEntry> =
                blobs.entries.map { (path, sha) ->
                    GitHubTreeEntry(path = path, mode = "100644", type = "blob", sha = sha, sizeBytes = 10L)
                }
        }
    }

    @Test
    fun `create branch absent is safe to retry and exact base is adopted`() = runTest {
        val fake = FakeGitHubPort(isolateRepositories = true)
        val reconciler = OperationReconciler(fake)
        val target = ReconciliationTarget.CreateBranch("op-1", "task-1", repo, "bbranch/task-1", baseSha)

        val absent = reconciler.reconcile(target)
        assertEquals(ReconciliationStatus.CONFIRMED_ABSENT, absent.status)
        assertEquals(ReconciliationNextStep.SAFE_TO_RETRY, absent.nextStep)
        assertEquals(OperationDisposition.OBSERVED, absent.disposition)

        fake.seedBranch(repo, "bbranch/task-1", baseSha)
        val adopted = reconciler.reconcile(target)
        assertEquals(ReconciliationStatus.ADOPTED, adopted.status)
        assertEquals(ReconciliationNextStep.NONE, adopted.nextStep)
        assertEquals(OperationDisposition.ADOPTED, adopted.disposition)
        assertEquals(baseSha, adopted.observedHeadSha)
    }

    @Test
    fun `create branch adopts recorded chain and rejects unrecorded or unrelated commits`() = runTest {
        val port = portWithTree("bbranch/task-1", c2, listOf(c1), emptyMap())
        val reconciler = OperationReconciler(port)

        val ok = reconciler.reconcile(
            ReconciliationTarget.CreateBranch("op-1", "task-1", repo, "bbranch/task-1", baseSha, setOf(c1, c2)),
        )
        assertEquals(ReconciliationStatus.ADOPTED, ok.status)

        val unrecorded = reconciler.reconcile(
            ReconciliationTarget.CreateBranch("op-2", "task-1", repo, "bbranch/task-1", baseSha, setOf(c1)),
        )
        assertEquals(ReconciliationStatus.MISMATCH, unrecorded.status)
        assertEquals(ReconciliationNextStep.OPERATOR_DECISION_REQUIRED, unrecorded.nextStep)
        assertNull(unrecorded.disposition)

        val unrelatedPort = portWithTree("bbranch/task-1", foreign, emptyList(), emptyMap())
        val unrelated = OperationReconciler(unrelatedPort).reconcile(
            ReconciliationTarget.CreateBranch("op-3", "task-1", repo, "bbranch/task-1", baseSha, setOf(c1, c2)),
        )
        assertEquals(ReconciliationStatus.MISMATCH, unrelated.status)
    }

    @Test
    fun `write commit verifies parent and blobs and detects partial or foreign heads`() = runTest {
        val goodPort = portWithTree("bbranch/task-1", c1, listOf(baseSha), mapOf("out.md" to blobGood))
        val target = ReconciliationTarget.WriteCommit(
            operationId = "op-w1",
            taskId = "task-1",
            repository = repo,
            branch = "bbranch/task-1",
            expectedParentSha = baseSha,
            expectedCommitSha = c1,
            expectedBlobShas = mapOf("out.md" to blobGood),
        )
        assertEquals(ReconciliationStatus.ADOPTED, OperationReconciler(goodPort).reconcile(target).status)

        val badBlobPort = portWithTree("bbranch/task-1", c1, listOf(baseSha), mapOf("out.md" to blobBad))
        assertEquals(ReconciliationStatus.MISMATCH, OperationReconciler(badBlobPort).reconcile(target).status)

        val wrongParentPort = portWithTree("bbranch/task-1", c1, listOf(foreign), mapOf("out.md" to blobGood))
        assertEquals(ReconciliationStatus.MISMATCH, OperationReconciler(wrongParentPort).reconcile(target).status)

        val stillAtParent = FakeGitHubPort(isolateRepositories = true).apply { seedBranch(repo, "bbranch/task-1", baseSha) }
        val absent = OperationReconciler(stillAtParent).reconcile(target)
        assertEquals(ReconciliationStatus.CONFIRMED_ABSENT, absent.status)
        assertEquals(ReconciliationNextStep.SAFE_TO_RETRY, absent.nextStep)
    }

    @Test
    fun `transfer reports missing branch as lost work and partial tree as mismatch`() = runTest {
        val emptyPort = FakeGitHubPort(isolateRepositories = true)
        val lost = OperationReconciler(emptyPort).reconcile(
            ReconciliationTarget.Transfer("op-t1", "task-1", repo, "task/task-1", c1),
        )
        assertEquals(ReconciliationStatus.LOST_WORK, lost.status)
        assertEquals(ReconciliationNextStep.INSPECT_LOSS, lost.nextStep)

        val matched = portWithTree("task/task-1", c1, listOf(baseSha), mapOf("a.kt" to blobGood))
        assertEquals(
            ReconciliationStatus.ADOPTED,
            OperationReconciler(matched).reconcile(
                ReconciliationTarget.Transfer("op-t2", "task-1", repo, "task/task-1", c1, mapOf("a.kt" to blobGood)),
            ).status,
        )

        val partial = portWithTree("task/task-1", c1, listOf(baseSha), mapOf("a.kt" to blobBad))
        assertEquals(
            ReconciliationStatus.MISMATCH,
            OperationReconciler(partial).reconcile(
                ReconciliationTarget.Transfer("op-t3", "task-1", repo, "task/task-1", c1, mapOf("a.kt" to blobGood)),
            ).status,
        )
    }

    @Test
    fun `open pull request searches open and closed PRs and refuses mismatch or ambiguity`() = runTest {
        val fake = FakeGitHubPort(isolateRepositories = true).apply {
            seedBranch(repo, "delivery/task-1", c1)
            seedBranch(repo, "main", baseSha)
        }
        val reconciler = OperationReconciler(fake)
        val prTarget = ReconciliationTarget.OpenPullRequest(
            operationId = "op-pr1",
            taskId = "task-1",
            repository = repo,
            deliveryId = "delivery-task-1-main",
            headBranch = "delivery/task-1",
            baseBranch = "main",
            expectedHeadSha = c1,
            expectedBaseSha = baseSha,
        )
        assertEquals(ReconciliationStatus.CONFIRMED_ABSENT, reconciler.reconcile(prTarget).status)

        // Seed a closed PR matching head/base SHAs (spec §8.3 searches open and closed).
        fake.openedPullRequests += repo to GitHubPullRequest(
            number = 42,
            url = "https://github.com/acme/reconcile/pull/42",
            headSha = c1,
            baseSha = baseSha,
            state = "closed",
            headRef = "delivery/task-1",
            baseRef = "main",
        )
        val adopted = reconciler.reconcile(prTarget)
        assertEquals(ReconciliationStatus.ADOPTED, adopted.status)
        assertEquals(42, adopted.observedPrNumber)
        assertEquals(OperationDisposition.ADOPTED, adopted.disposition)

        // Client helper returns the same PR without creating a duplicate.
        val client = GitHubPullRequestClient(fake)
        val found = client.findPullRequest(repo, "delivery/task-1", "main", c1, baseSha)
        assertNotNull(found)
        assertEquals(42, found!!.number)

        // Adding a second matching PR makes adoption ambiguous -> MISMATCH.
        fake.createPullRequest(repo, GitHubPullRequestRequest("Dup", "Body", "delivery/task-1", "main"))
        val ambiguous = reconciler.reconcile(prTarget)
        assertEquals(ReconciliationStatus.MISMATCH, ambiguous.status)
        assertEquals(ReconciliationNextStep.OPERATOR_DECISION_REQUIRED, ambiguous.nextStep)
    }

    @Test
    fun `delete branch adopts absence retries unchanged head and blocks moved head`() = runTest {
        val fake = FakeGitHubPort(isolateRepositories = true)
        val reconciler = OperationReconciler(fake)
        val target = ReconciliationTarget.DeleteBranch("op-d1", "task-1", repo, "bbranch/task-1", c1)

        assertEquals(ReconciliationStatus.ADOPTED, reconciler.reconcile(target).status)

        fake.seedBranch(repo, "bbranch/task-1", c1)
        val unchanged = reconciler.reconcile(target)
        assertEquals(ReconciliationStatus.CONFIRMED_ABSENT, unchanged.status)
        assertEquals(ReconciliationNextStep.SAFE_TO_RETRY, unchanged.nextStep)

        fake.seedBranch(repo, "bbranch/task-1", foreign)
        val moved = reconciler.reconcile(target)
        assertEquals(ReconciliationStatus.MISMATCH, moved.status)
        assertEquals(ReconciliationNextStep.OPERATOR_DECISION_REQUIRED, moved.nextStep)
    }

    @Test
    fun `offline provider reports cannot determine with retry when online`() = runTest {
        val fake = FakeGitHubPort(isolateRepositories = true).apply {
            failure = IOException("network unavailable")
        }
        val obs = OperationReconciler(fake).reconcile(
            ReconciliationTarget.CreateBranch("op-off", "task-1", repo, "bbranch/task-1", baseSha),
        )
        assertEquals(ReconciliationStatus.CANNOT_DETERMINE, obs.status)
        assertEquals(ReconciliationNextStep.RETRY_WHEN_ONLINE, obs.nextStep)
        assertNull(obs.disposition)
    }

    @Test
    fun `legacy BuildBranchRecovery observation distinguishes lost work from matching branch`() = runTest {
        val fake = FakeGitHubPort(isolateRepositories = true)
        val recovery = BuildBranchRecovery(fake, UnconfinedTestDispatcher())
        val task = BuildBranchTask(
            taskId = "task-leg",
            executionId = "exec-leg",
            repository = repo,
            branch = "bbranch/task-leg",
            title = "Legacy",
            objective = "Obj",
            outputFileName = "out.md",
            baseCommitSha = baseSha,
            lifecycle = BuildBranchLifecycle.WAITING_FOR_AGENT,
            repositoryState = RepositoryState.BRANCH_CREATED,
            deliveryState = DeliveryState.PENDING,
            contractDigest = "digest",
            createdAtMillis = 0L,
        )

        val lost = recovery.reconcileObservation(task)
        assertEquals(ReconciliationStatus.LOST_WORK, lost.status)
        assertTrue(lost.summary.contains("missing"))

        fake.seedBranch(repo, task.branch, baseSha)
        assertEquals(ReconciliationStatus.ADOPTED, recovery.reconcileObservation(task).status)
    }
}
