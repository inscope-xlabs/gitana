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

    @Test
    fun `detailsWithPrefix returns matching done entries only and survives restart`() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val fileJournal = FileOperationJournal(temporaryFolder.root, dispatcher)
        fileJournal.recordIntent(
            OperationIntent(
                operationId = "provision-task-1-write-pending",
                taskId = "task-1",
                operationType = OperationType.CREATE_BRANCH,
                repository = "acme/widgets",
                branch = "bbranch/task-1",
                baseSha = "base",
            ),
        )
        fileJournal.record("provision-task-1-write-a", "the file was written at commit c1")
        fileJournal.record("provision-task-1-write-b", "the file was written at commit c2")
        fileJournal.record("provision-task-2-write-a", "the file was written at commit c9")

        val reopened = FileOperationJournal(temporaryFolder.root, dispatcher)
        assertEquals(
            mapOf(
                "provision-task-1-write-a" to "the file was written at commit c1",
                "provision-task-1-write-b" to "the file was written at commit c2",
            ),
            reopened.detailsWithPrefix("provision-task-1-write-"),
        )

        val memoryJournal = InMemoryOperationJournal()
        memoryJournal.recordIntent(
            OperationIntent(
                operationId = "provision-task-1-write-pending",
                taskId = "task-1",
                operationType = OperationType.CREATE_BRANCH,
                repository = "acme/widgets",
                branch = "bbranch/task-1",
                baseSha = "base",
            ),
        )
        memoryJournal.record("provision-task-1-write-a", "detail-a")
        memoryJournal.record("provision-task-2-write-a", "detail-other")
        assertEquals(
            mapOf("provision-task-1-write-a" to "detail-a"),
            memoryJournal.detailsWithPrefix("provision-task-1-write-"),
        )
    }

    @Test
    fun `restart marks pending intents as outcome unknown`() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val journal = FileOperationJournal(temporaryFolder.root, dispatcher)
        val intent = OperationIntent(
            operationId = "create-task-task-restart",
            taskId = "task-restart",
            operationType = OperationType.CREATE_BRANCH,
            repository = "acme/widgets",
            branch = "bbranch/task-restart",
            baseSha = "3333333333333333333333333333333333333333",
            recordedAtMillis = 999L,
        )
        journal.recordIntent(intent)
        val completed = OperationIntent(
            operationId = "create-task-task-done",
            taskId = "task-done",
            operationType = OperationType.CREATE_BRANCH,
            repository = "acme/widgets",
            branch = "bbranch/task-done",
            baseSha = "4444444444444444444444444444444444444444",
            recordedAtMillis = 1000L,
        )
        journal.recordIntent(completed)
        journal.record(completed.operationId, "COMMITTED: ok")

        val marked = journal.markUncertainOnRestart()
        assertEquals(1, marked)

        val reopened = FileOperationJournal(temporaryFolder.root, dispatcher)
        assertEquals(OperationOutcomeState.OUTCOME_UNKNOWN, reopened.state(intent.operationId))
        assertEquals(OperationOutcomeState.SUCCEEDED, reopened.state(completed.operationId))
        assertTrue(reopened.pendingIntents().isEmpty())
        assertFalse(reopened.isDone(intent.operationId))
    }

    @Test
    fun `a retry after a failed or unknown outcome is started again`() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val journals = listOf(
            FileOperationJournal(temporaryFolder.root, dispatcher),
            InMemoryOperationJournal(),
        )
        val intent = OperationIntent(
            operationId = "op-retry",
            taskId = "task-1",
            operationType = OperationType.WRITE_FILE,
            repository = "acme/widgets",
            branch = "bbranch/task-1",
            baseSha = "",
            recordedAtMillis = 1L,
        )
        journals.forEach { journal ->
            journal.recordIntent(intent)
            journal.recordFailure(intent.operationId, "network")

            journal.recordIntent(intent)
            assertEquals(OperationOutcomeState.STARTED, journal.state(intent.operationId))
            assertEquals(listOf(intent), journal.pendingIntents())

            assertEquals(1, journal.markUncertainOnRestart())
            assertEquals(OperationOutcomeState.OUTCOME_UNKNOWN, journal.state(intent.operationId))

            journal.recordIntent(intent)
            assertEquals(OperationOutcomeState.STARTED, journal.state(intent.operationId))
        }
    }

    @Test
    fun `in memory restart marks started as outcome unknown`() = runTest {
        val journal = InMemoryOperationJournal()
        journal.recordIntent(
            OperationIntent(
                operationId = "op-restart",
                taskId = "task-1",
                operationType = OperationType.CREATE_BRANCH,
                repository = "acme/widgets",
                branch = "bbranch/task-1",
                baseSha = "aaaa",
                recordedAtMillis = 1L,
            ),
        )
        assertEquals(1, journal.markUncertainOnRestart())
        assertEquals(OperationOutcomeState.OUTCOME_UNKNOWN, journal.state("op-restart"))
        assertTrue(journal.pendingIntents().isEmpty())
    }
}
