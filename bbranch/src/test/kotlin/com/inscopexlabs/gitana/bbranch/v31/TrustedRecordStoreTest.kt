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
}
