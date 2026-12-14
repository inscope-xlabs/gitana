package com.inscopexlabs.gitana.bbranch.storage

import com.inscopexlabs.gitana.bbranch.model.BuildBranchLifecycle
import com.inscopexlabs.gitana.bbranch.model.BuildBranchTask
import com.inscopexlabs.gitana.bbranch.model.DeliveryState
import com.inscopexlabs.gitana.bbranch.model.RepositoryRef
import com.inscopexlabs.gitana.bbranch.model.RepositoryState
import com.inscopexlabs.gitana.bbranch.model.StoredArtifact
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Standard 1, Stage 3: the durable record of the task is covered, because the operator has
 * to find the task again after the app was closed.
 */
class TaskRecordStoreTest {

    @get:Rule
    val temporaryFolder = TemporaryFolder()

    private val task = BuildBranchTask(
        taskId = "task-abc123",
        executionId = "exec-def456",
        repository = RepositoryRef("acme", "widgets"),
        branch = "bbranch/task-abc123",
        title = "Describe the project",
        objective = "Write a report\nwith two lines.",
        outputFileName = "result.md",
        baseCommitSha = "1111111111111111111111111111111111111111",
        lifecycle = BuildBranchLifecycle.COLLECTED,
        repositoryState = RepositoryState.BRANCH_CREATED,
        deliveryState = DeliveryState.DELIVERED,
        contractDigest = "abc",
        createdAtMillis = 1_700_000_000_000L,
    )

    @Test
    fun `the task is written and read back`() = runTest {
        val store = FileTaskRecordStore(temporaryFolder.root)

        store.saveTask(task)

        val restored = store.loadTask()
        assertNotNull(restored)
        assertEquals(task.taskId, restored!!.taskId)
        assertEquals(task.repository, restored.repository)
        assertEquals(task.branch, restored.branch)
        assertEquals(task.objective, restored.objective)
        assertEquals(task.lifecycle, restored.lifecycle)
        assertEquals(task.deliveryState, restored.deliveryState)
        assertEquals(task.repositoryState, restored.repositoryState)
        assertEquals(task.contractDigest, restored.contractDigest)
        assertEquals(task.createdAtMillis, restored.createdAtMillis)
    }

    @Test
    fun `no task is reported when nothing was stored`() = runTest {
        val store = FileTaskRecordStore(temporaryFolder.root)

        assertNull(store.loadTask())
    }

    @Test
    fun `the stored task can be removed`() = runTest {
        val store = FileTaskRecordStore(temporaryFolder.root)
        store.saveTask(task)

        store.clearTask()

        assertNull(store.loadTask())
    }

    @Test
    fun `a collected artifact is recorded and listed`() = runTest {
        val store = FileTaskRecordStore(temporaryFolder.root)
        val artifact = StoredArtifact(
            taskId = "task-abc123",
            attemptId = "exec-1",
            fileName = "result.md",
            localPath = "/data/bbranch/task-abc123/exec-1/result.md",
            sizeBytes = 5L,
            sha256 = "a".repeat(64),
            collectedAtMillis = 1_700_000_000_000L,
        )

        store.saveArtifact(artifact)

        val artifacts = store.listArtifacts("task-abc123")
        assertEquals(1, artifacts.size)
        assertEquals("result.md", artifacts.first().fileName)
        assertEquals(64, artifacts.first().sha256.length)
    }

    @Test
    fun `the in memory store keeps the task`() = runTest {
        val store = InMemoryTaskRecordStore()

        store.saveTask(task)

        assertEquals(task.taskId, store.loadTask()?.taskId)
        store.clearTask()
        assertNull(store.loadTask())
    }

    @Test
    fun `a value with a line break survives the record`() = runTest {
        val store = FileTaskRecordStore(temporaryFolder.root)

        store.saveTask(task.copy(objective = "first line\nsecond line"))

        val restored = store.loadTask()
        assertTrue(restored!!.objective.contains("first line"))
        assertTrue(restored.objective.contains("second line"))
    }
}
