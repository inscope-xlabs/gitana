package com.inscopexlabs.gitana.bbranch.v31

import com.inscopexlabs.gitana.bbranch.contract.JsonValue
import com.inscopexlabs.gitana.bbranch.v31.records.FileTrustedRecordStore
import com.inscopexlabs.gitana.bbranch.v31.records.InMemoryTrustedRecordStore
import com.inscopexlabs.gitana.bbranch.v31.records.TrustedRecordChain
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The tests of the trusted record store.
 */
class TrustedRecordStoreTest {

    @Test
    fun `a chain of records verifies`() {
        val store = InMemoryTrustedRecordStore()
        store.append("freeze", JsonValue.Text("first"), "2026-12-08T12:00:00Z")
        store.append("transfer", JsonValue.Text("second"), "2026-12-08T12:01:00Z")
        assertEquals(emptyList<String>(), store.verifyChain())
        assertEquals(2, store.all().size)
    }

    @Test
    fun `a changed payload breaks the chain`() {
        val store = InMemoryTrustedRecordStore()
        store.append("freeze", JsonValue.Text("first"), "2026-12-08T12:00:00Z")
        store.append("transfer", JsonValue.Text("second"), "2026-12-08T12:01:00Z")
        val tampered = store.all().map { record ->
            if (record.kind == "freeze") record.copy(payload = JsonValue.Text("changed")) else record
        }
        assertTrue(TrustedRecordChain.verify(tampered).isNotEmpty())
    }

    @Test
    fun `a removed record breaks the chain`() {
        val store = InMemoryTrustedRecordStore()
        store.append("freeze", JsonValue.Text("first"), "2026-12-08T12:00:00Z")
        store.append("transfer", JsonValue.Text("second"), "2026-12-08T12:01:00Z")
        val removed = store.all().drop(1)
        assertTrue(TrustedRecordChain.verify(removed).isNotEmpty())
    }

    @Test
    fun `the file store keeps the records of the chain`() {
        val file = File.createTempFile("gitana-records", ".jsonl")
        file.delete()
        val store = FileTrustedRecordStore(file)
        store.append("freeze", JsonValue.Text("first"), "2026-12-08T12:00:00Z")
        store.append("transfer", JsonValue.Text("second"), "2026-12-08T12:01:00Z")
        val reopened = FileTrustedRecordStore(file)
        assertEquals(2, reopened.all().size)
        assertEquals(emptyList<String>(), reopened.verifyChain())
        file.delete()
    }

    @Test
    fun `a truncated trailing line is detected and preserved without discarding the file`() {
        val file = File.createTempFile("gitana-records-trunc", ".jsonl")
        file.delete()
        try {
            val store = FileTrustedRecordStore(file)
            store.append(
                "task-baseline",
                JsonValue.Obj(mapOf("task_id" to JsonValue.Text("task-1"))),
                "2026-12-14T10:00:00Z",
            )
            val truncatedFragment = "{\"id\":\"rec-crash\",\"kind\":\"validation\",\"payload\":{\"task_id\":\"task-1\",\"acc"
            file.appendText(truncatedFragment, Charsets.UTF_8)

            val reopened = FileTrustedRecordStore(file)
            val inspection = reopened.inspectChain()
            assertEquals(1, inspection.records.size)
            assertTrue(inspection.truncatedFinalLine != null)
            assertEquals(2, inspection.truncatedFinalLine?.lineNumber)
            assertEquals(truncatedFragment, inspection.truncatedFinalLine?.rawText)
            assertEquals("task-1", inspection.truncatedFinalLine?.suspectedTaskId)
            assertTrue(reopened.verifyChain().isNotEmpty())
            assertTrue("Truncated trailing line must remain on disk", file.readText().endsWith(truncatedFragment))

            val appendFailure = runCatching {
                reopened.append("validation", JsonValue.Text("x"), "2026-12-14T10:05:00Z")
            }
            assertTrue(appendFailure.isFailure)
        } finally {
            file.delete()
        }
    }

    @Test
    fun `a corrupt middle line is flagged with broken index`() {
        val file = File.createTempFile("gitana-records-corrupt", ".jsonl")
        file.delete()
        try {
            val store = FileTrustedRecordStore(file)
            store.append("freeze", JsonValue.Text("first"), "2026-12-14T10:00:00Z")
            val validLines = file.readLines(Charsets.UTF_8)
            val second = File.createTempFile("gitana-records-second", ".jsonl")
            second.delete()
            val secondStore = FileTrustedRecordStore(second)
            secondStore.append("transfer", JsonValue.Text("second"), "2026-12-14T10:01:00Z")
            val extraLine = second.readLines(Charsets.UTF_8).single()
            second.delete()

            file.writeText(validLines.single() + "\n{broken json\n" + extraLine + "\n", Charsets.UTF_8)
            val inspection = FileTrustedRecordStore(file).inspectChain()
            assertEquals(1, inspection.corruptLines.size)
            assertEquals(2, inspection.corruptLines.single().lineNumber)
            assertEquals(1, inspection.brokenFromIndex)
            assertTrue(FileTrustedRecordStore(file).verifyChain().isNotEmpty())
        } finally {
            file.delete()
        }
    }
}
