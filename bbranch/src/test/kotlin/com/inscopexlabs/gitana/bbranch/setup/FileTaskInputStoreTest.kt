package com.inscopexlabs.gitana.bbranch.setup

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class FileTaskInputStoreTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `inputs survive a new store and later saves add to them`() = runTest {
        val root = tempFolder.newFolder()
        FileTaskInputStore(root).save("task-1", mapOf("a.md" to "line one\nline \"two\""))
        FileTaskInputStore(root).save("task-1", mapOf("b.md" to ""))

        val loaded = FileTaskInputStore(root).load("task-1")

        assertEquals(mapOf("a.md" to "line one\nline \"two\"", "b.md" to ""), loaded)
        assertEquals(emptyMap<String, String>(), FileTaskInputStore(root).load("task-2"))
    }
}
