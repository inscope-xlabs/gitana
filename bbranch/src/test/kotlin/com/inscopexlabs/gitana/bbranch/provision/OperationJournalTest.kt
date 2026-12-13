package com.inscopexlabs.gitana.bbranch.provision

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

@OptIn(ExperimentalCoroutinesApi::class)
class OperationJournalTest {

    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun `file journal persists intent separately from done entries across restarts`() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val journal = FileOperationJournal(temporaryFolder.root, dispatcher)
        val intent = OperationIntent(
            operationId = "create-task-task-01",
            taskId = "task-01",
            operationType = OperationType.CREATE_BRANCH,
            repository = "acme/widgets",
            branch = "bbranch/task-01",
            baseSha = "1111111111111111111111111111111111111111",
            recordedAtMillis = 123_456L,
        )

        journal.recordIntent(intent)

        assertFalse(journal.isDone(intent.operationId))
        assertNull(journal.detail(intent.operationId))
        assertTrue(journal.doneOperations().isEmpty())
        val intentFile = File(File(temporaryFolder.root, "operations"), "${intent.operationId}.intent")
        assertTrue(intentFile.exists())

        val reopened = FileOperationJournal(temporaryFolder.root, dispatcher)
        assertEquals(intent, reopened.intent(intent.operationId))
        assertEquals(listOf(intent), reopened.pendingIntents())
        assertTrue(reopened.doneOperations().isEmpty())
    }

    @Test
    fun `recording completion marks operation done and clears pending intent`() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val journal = FileOperationJournal(temporaryFolder.root, dispatcher)
        val intent = OperationIntent(
            operationId = "create-task-task-02",
            taskId = "task-02",
            operationType = OperationType.CREATE_BRANCH,
            repository = "acme/widgets",
            branch = "bbranch/task-02",
            baseSha = "2222222222222222222222222222222222222222",
            recordedAtMillis = 456_789L,
        )

        journal.recordIntent(intent)
        journal.record(intent.operationId, "COMMITTED: created branch bbranch/task-02")

        assertTrue(journal.isDone(intent.operationId))
        assertEquals("COMMITTED: created branch bbranch/task-02", journal.detail(intent.operationId))
        assertEquals(listOf("${intent.operationId}.done"), journal.doneOperations())
        assertNull(journal.intent(intent.operationId))
        assertTrue(journal.pendingIntents().isEmpty())
        val intentFile = File(File(temporaryFolder.root, "operations"), "${intent.operationId}.intent")
        assertFalse(intentFile.exists())
    }

    @Test
    fun `existing done entries created before intents remain readable`() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val operationsDir = File(temporaryFolder.root, "operations").apply { mkdirs() }
        File(operationsDir, "provision-task-legacy-branch.done").writeText("the branch was created from abc")

        val journal = FileOperationJournal(temporaryFolder.root, dispatcher)

        assertTrue(journal.isDone("provision-task-legacy-branch"))
        assertEquals("the branch was created from abc", journal.detail("provision-task-legacy-branch"))
        assertEquals(listOf("provision-task-legacy-branch.done"), journal.doneOperations())
        assertNull(journal.intent("provision-task-legacy-branch"))
        assertTrue(journal.pendingIntents().isEmpty())
    }

    @Test
    fun `in memory journal keeps intents distinct from done entries`() = runTest {
        val journal = InMemoryOperationJournal()
        val intent = OperationIntent(
            operationId = "op-1",
            taskId = "task-1",
            operationType = OperationType.CREATE_BRANCH,
            repository = "acme/widgets",
            branch = "bbranch/task-1",
            baseSha = "aaaa",
            recordedAtMillis = 99L,
        )

        journal.recordIntent(intent)

        assertFalse(journal.isDone("op-1"))
        assertTrue(journal.doneOperations().isEmpty())
        assertNotNull(journal.intent("op-1"))
        assertEquals(listOf(intent), journal.pendingIntents())

        journal.record("op-1", "done")

        assertTrue(journal.isDone("op-1"))
        assertEquals(listOf("op-1"), journal.doneOperations())
        assertNull(journal.intent("op-1"))
        assertTrue(journal.pendingIntents().isEmpty())
    }
}
