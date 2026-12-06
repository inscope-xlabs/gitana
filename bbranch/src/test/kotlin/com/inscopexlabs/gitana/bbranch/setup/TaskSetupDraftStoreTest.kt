package com.inscopexlabs.gitana.bbranch.setup

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Standard 2, Stage 5: the store of the drafts is covered, so that a draft that was saved
 * is the draft that comes back.
 */
class TaskSetupDraftStoreTest {

    @get:Rule
    val folder = TemporaryFolder()

    private fun draft(
        id: String = "task-0000000001",
        title: String = "Add the greeting",
        updatedAtMillis: Long = 1_000L,
    ) = TaskSetupDraft(
        id = id,
        executionId = "exec-0000000002",
        repository = "acme/widgets",
        title = title,
        objective = "Write the greeting service.",
        successCriteria = listOf("The service greets the name."),
        deliverables = listOf(
            DraftDeliverable(
                path = "src/main/kotlin/Hello.kt",
                required = true,
                description = "The service.",
                mediaType = "text/x-kotlin",
                validator = "brackets-balanced",
                encoding = "utf-8",
                maxBytes = 65536L,
            ),
        ),
        inputs = listOf(DraftInput(id = "input-1", path = "notes.txt", content = "hello", digest = "abc")),
        capability = AgentCapability.TEXT_ONLY,
        executionMaxDurationSeconds = 600,
        executionMaxAttempts = 2,
        transportAllowed = listOf("structured_text_v1"),
        transportPreferred = "structured_text_v1",
        transportFallbackOrder = listOf("structured_text_v1"),
        approvedWritePaths = listOf("src/main/kotlin/Hello.kt"),
        deniedPaths = listOf(".git/"),
        advancedOpen = true,
        step = SetupStep.CAPABILITIES,
        publishedDigest = "deadbeef",
        updatedAtMillis = updatedAtMillis,
    )

    @Test
    fun `a draft survives the round trip through the file system`() = runTest {
        val store = FileTaskSetupDraftStore(folder.root)

        store.save(draft())
        val loaded = store.load("task-0000000001")

        assertNotNull(loaded)
        assertEquals("acme/widgets", loaded!!.repository)
        assertEquals("Add the greeting", loaded.title)
        assertEquals(listOf("The service greets the name."), loaded.successCriteria)
        assertEquals(1, loaded.deliverables.size)
        assertEquals("text/x-kotlin", loaded.deliverables[0].mediaType)
        assertEquals(65536L, loaded.deliverables[0].maxBytes)
        assertEquals(1, loaded.inputs.size)
        assertEquals("abc", loaded.inputs[0].digest)
        assertEquals(AgentCapability.TEXT_ONLY, loaded.capability)
        assertEquals(600, loaded.executionMaxDurationSeconds)
        assertEquals(2, loaded.executionMaxAttempts)
        assertEquals(listOf("structured_text_v1"), loaded.transportAllowed)
        assertEquals(listOf("src/main/kotlin/Hello.kt"), loaded.approvedWritePaths)
        assertEquals(listOf(".git/"), loaded.deniedPaths)
        assertEquals(SetupStep.CAPABILITIES, loaded.step)
        assertEquals("deadbeef", loaded.publishedDigest)
        assertEquals(1_000L, loaded.updatedAtMillis)
    }

    @Test
    fun `the drafts are listed with the most recent change first`() = runTest {
        val store = FileTaskSetupDraftStore(folder.root)

        store.save(draft(id = "task-1", title = "First", updatedAtMillis = 1_000L))
        store.save(draft(id = "task-2", title = "Second", updatedAtMillis = 2_000L))

        val list = store.list()

        assertEquals(2, list.size)
        assertEquals("Second", list[0].title)
        assertEquals("First", list[1].title)
    }

    @Test
    fun `a draft that was removed is gone`() = runTest {
        val store = FileTaskSetupDraftStore(folder.root)

        store.save(draft())
        store.delete("task-0000000001")

        assertNull(store.load("task-0000000001"))
        assertTrue(store.list().isEmpty())
    }

    @Test
    fun `a draft that was never saved is null`() = runTest {
        val store = FileTaskSetupDraftStore(folder.root)

        assertNull(store.load("task-unknown"))
        assertTrue(store.list().isEmpty())
    }

    @Test
    fun `the in memory store keeps the draft as long as the app runs`() = runTest {
        val store = InMemoryTaskSetupDraftStore()

        store.save(draft())

        assertNotNull(store.load("task-0000000001"))
        assertEquals(1, store.list().size)
    }

    @Test
    fun `a published contract survives the round trip`() = runTest {
        val store = FilePublishedContractStore(folder.root)
        val published = PublishedContract(
            taskId = "task-0000000001",
            repository = "acme/widgets",
            branch = "bbranch/task-0000000001",
            title = "Add the greeting",
            contractJson = "{\"contract\":{\"name\":\"build-task\"}}",
            digest = "abc123",
            publishedAtMillis = 5_000L,
        )

        store.save(published)
        val loaded = store.load("task-0000000001")

        assertNotNull(loaded)
        assertEquals("abc123", loaded!!.digest)
        assertEquals(published.contractJson, loaded.contractJson)
        assertEquals(1, store.list().size)
    }
}
