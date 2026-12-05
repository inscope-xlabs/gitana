package com.inscopexlabs.gitana.bbranch.workflow

import com.inscopexlabs.gitana.bbranch.github.FakeGitHubPort
import com.inscopexlabs.gitana.bbranch.model.BuildBranchErrorCode
import com.inscopexlabs.gitana.bbranch.model.BuildBranchLifecycle
import com.inscopexlabs.gitana.bbranch.model.BuildBranchTask
import com.inscopexlabs.gitana.bbranch.model.DeliveryState
import com.inscopexlabs.gitana.bbranch.model.RepositoryRef
import com.inscopexlabs.gitana.bbranch.model.RepositoryState
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

/**
 * Standard 1, Stage 3: the restart reconciliation is covered, because the screen must never
 * show a state that the provider contradicts (spec v3, section 12.3).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class BuildBranchRecoveryTest {

    private val provider = FakeGitHubPort()

    private fun recovery() = BuildBranchRecovery(provider, UnconfinedTestDispatcher())

    private fun task(delivery: DeliveryState = DeliveryState.PENDING) = BuildBranchTask(
        taskId = "task-abc123",
        executionId = "exec-def456",
        repository = RepositoryRef("acme", "widgets"),
        branch = "bbranch/task-abc123",
        title = "Describe the project",
        objective = "Write result.md.",
        outputFileName = "result.md",
        baseCommitSha = "1111111111111111111111111111111111111111",
        lifecycle = BuildBranchLifecycle.WAITING_FOR_AGENT,
        repositoryState = RepositoryState.BRANCH_CREATED,
        deliveryState = delivery,
        contractDigest = "abc",
        createdAtMillis = 0L,
    )

    @Test
    fun `a branch that still exists leaves the task as it is`() = runTest {
        provider.branches["bbranch/task-abc123"] = "sha"

        val reconciled = recovery().reconcile(task()).getOrThrow()

        assertEquals(BuildBranchLifecycle.WAITING_FOR_AGENT, reconciled.lifecycle)
        assertEquals(RepositoryState.BRANCH_CREATED, reconciled.repositoryState)
    }

    @Test
    fun `a branch that is gone after the collection completes the task`() = runTest {
        val reconciled = recovery().reconcile(task(DeliveryState.DELIVERED)).getOrThrow()

        assertEquals(BuildBranchLifecycle.COMPLETE, reconciled.lifecycle)
        assertEquals(RepositoryState.BRANCH_DELETED, reconciled.repositoryState)
    }

    @Test
    fun `a branch that is gone before the collection is reported as missing`() = runTest {
        val result = recovery().reconcile(task())

        val failure = (result.exceptionOrNull() as BuildBranchException).failure
        assertEquals(BuildBranchErrorCode.BRANCH_MISSING, failure.code)
    }

    @Test
    fun `a provider that cannot be reached is reported as a network failure`() = runTest {
        provider.failure = IOException("the network is down")

        val result = recovery().reconcile(task())

        val failure = (result.exceptionOrNull() as BuildBranchException).failure
        assertEquals(BuildBranchErrorCode.NETWORK_ERROR, failure.code)
        assertTrue(failure.retryable)
    }
}
