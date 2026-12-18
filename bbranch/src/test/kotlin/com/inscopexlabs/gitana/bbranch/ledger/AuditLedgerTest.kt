package com.inscopexlabs.gitana.bbranch.ledger

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The hash chain, the check of the chain, and the plain-text forms of the audit ledger. */
class AuditLedgerTest {

    private var now = 1_000L
    private val ledger = InMemoryAuditLedger(clock = { now++ })

    @Test
    fun firstEntryHasNoPreviousHashAndLaterOnesLinkToTheEntryBefore() = runBlocking {
        ledger.record("t1", LedgerCategory.LIFECYCLE, "task_opened", "Task opened")
        ledger.record("t1", LedgerCategory.USER_ACTION, "primary_action", "Pressed", actor = AuditEntry.ACTOR_USER)
        val entries = ledger.entries("t1")

        assertEquals(2, entries.size)
        assertNull(entries[0].prevHash)
        assertEquals(entries[0].hash, entries[1].prevHash)
        assertNotEquals(entries[0].hash, entries[1].hash)
        assertTrue(ledger.verify("t1").intact)
        assertEquals(2, ledger.verify("t1").checked)
    }

    @Test
    fun eachTaskHasItsOwnChain() = runBlocking {
        ledger.record("t1", LedgerCategory.SYSTEM, "a", "one")
        ledger.record("t2", LedgerCategory.SYSTEM, "a", "one")

        assertNull(ledger.entries("t2").single().prevHash)
        assertEquals(1, ledger.entries("t1").size)
    }

    @Test
    fun aChangedEntryBreaksTheChainAtThatEntry() = runBlocking {
        ledger.record("t1", LedgerCategory.SYSTEM, "a", "first")
        ledger.record("t1", LedgerCategory.SYSTEM, "b", "second")
        ledger.record("t1", LedgerCategory.SYSTEM, "c", "third")
        val entries = ledger.entries("t1").toMutableList()
        entries[1] = entries[1].copy(summary = "second, edited")

        val result = verifyChain(entries)

        assertFalse(result.intact)
        assertEquals(entries[1].sequence, result.brokenAtSequence)
    }

    @Test
    fun aRemovedMiddleEntryBreaksTheChain() = runBlocking {
        ledger.record("t1", LedgerCategory.SYSTEM, "a", "first")
        ledger.record("t1", LedgerCategory.SYSTEM, "b", "second")
        ledger.record("t1", LedgerCategory.SYSTEM, "c", "third")
        val entries = ledger.entries("t1")

        val result = verifyChain(listOf(entries[0], entries[2]))

        assertFalse(result.intact)
        assertEquals(entries[2].sequence, result.brokenAtSequence)
    }

    @Test
    fun entriesWithoutAHashAreCountedAndSkipped() {
        val legacy = AuditEntry(1, "t1", 5L, LedgerCategory.PROCESS, "operation_intent", "system", "operation intent")

        val result = verifyChain(listOf(legacy))

        assertTrue(result.intact)
        assertEquals(0, result.checked)
        assertEquals(1, result.unchained)
    }

    @Test
    fun noOpLedgerRecordsNothingAndReportsIt() = runBlocking {
        assertFalse(NoOpAuditLedger.record("t1", LedgerCategory.SYSTEM, "a", "x"))
        assertTrue(NoOpAuditLedger.entries("t1").isEmpty())
    }

    @Test
    fun entryTextHasHeaderSummaryDetailAndHash() = runBlocking {
        ledger.record("t1", LedgerCategory.NOTIFICATION, "failure", "Failure shown", detail = "code=X")
        val entry = ledger.entries("t1").single()

        val text = LedgerFormat.entry(entry)

        assertTrue(text.startsWith("#${entry.sequence} 1970-01-01 00:00:01Z [notification] failure (system)"))
        assertTrue(text.contains("\nFailure shown\ncode=X\nhash: ${entry.hash}"))
    }

    @Test
    fun exportNamesTheTaskAndTheChainResult() = runBlocking {
        ledger.record("t1", LedgerCategory.SYSTEM, "a", "one")
        val entries = ledger.entries("t1")

        val text = LedgerFormat.export("t1", entries, ledger.verify("t1"))

        assertTrue(text.startsWith("Build Branch audit ledger\ntask: t1\nentries: 1\nchain: intact"))
        assertTrue(text.contains(LedgerFormat.entry(entries.single())))
    }
}
