package com.inscopexlabs.gitana.bbranch.ui.ledger

import com.inscopexlabs.gitana.bbranch.ledger.InMemoryAuditLedger
import com.inscopexlabs.gitana.bbranch.ledger.LedgerCategory
import com.inscopexlabs.gitana.bbranch.ui.BuildBranchClipboard
import com.inscopexlabs.gitana.bbranch.ui.BuildBranchShare
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** View, select, copy and export on the audit ledger screen. */
@OptIn(ExperimentalCoroutinesApi::class)
class LedgerViewModelTest {

    private var now = 1_000L
    private val ledger = InMemoryAuditLedger(clock = { now++ })
    private val copied = mutableListOf<String>()
    private val shared = mutableListOf<Pair<String, String>>()
    private var clipboardAccepts = true

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private suspend fun seed() {
        ledger.record("t1", LedgerCategory.LIFECYCLE, "task_opened", "first")
        ledger.record("t1", LedgerCategory.STATE_CHANGE, "status_changed", "second")
        ledger.record("t1", LedgerCategory.NOTIFICATION, "notice", "third")
        ledger.record("other", LedgerCategory.SYSTEM, "x", "not this task")
    }

    private fun viewModel() = LedgerViewModel(
        taskId = "t1",
        ledger = ledger,
        clipboard = BuildBranchClipboard { text -> copied += text; clipboardAccepts },
        share = BuildBranchShare { title, text -> shared += title to text; true },
    )

    @Test
    fun showsOnlyThisTasksEntriesNewestFirstWithTheChainResult() = runTest {
        seed()
        val vm = viewModel()

        val state = vm.uiState.value

        assertTrue(state.loaded)
        assertEquals(listOf("third", "second", "first"), state.entries.map { it.summary })
        assertTrue(state.verification!!.intact)
    }

    @Test
    fun tappingSelectsAndUnselectsOneEntryAtATime() = runTest {
        seed()
        val vm = viewModel()
        val newest = vm.uiState.value.entries.first().sequence

        vm.toggle(newest)
        assertEquals(setOf(newest), vm.uiState.value.selected)
        vm.toggle(newest)
        assertTrue(vm.uiState.value.selected.isEmpty())
    }

    @Test
    fun selectAllThenClearSelection() = runTest {
        seed()
        val vm = viewModel()

        vm.selectAll()
        assertEquals(3, vm.uiState.value.selected.size)
        vm.clearSelection()
        assertTrue(vm.uiState.value.selected.isEmpty())
    }

    @Test
    fun copyingSeveralEntriesPutsThemOnTheClipboardOldestFirst() = runTest {
        seed()
        val vm = viewModel()
        val entries = vm.uiState.value.entries // newest first
        vm.toggle(entries[0].sequence)
        vm.toggle(entries[2].sequence)

        vm.copySelected()

        val text = copied.single()
        assertTrue(text.indexOf("first") in 0 until text.indexOf("third"))
        assertTrue(!text.contains("second"))
        assertEquals(LedgerNotice.Copied(2), vm.uiState.value.notice)
    }

    @Test
    fun copyWithNothingSelectedDoesNothing() = runTest {
        seed()
        val vm = viewModel()

        vm.copySelected()

        assertTrue(copied.isEmpty())
        assertNull(vm.uiState.value.notice)
    }

    @Test
    fun aRefusedCopyIsReportedNotHidden() = runTest {
        seed()
        clipboardAccepts = false
        val vm = viewModel()
        vm.selectAll()

        vm.copySelected()

        assertEquals(LedgerNotice.CopyFailed, vm.uiState.value.notice)
    }

    @Test
    fun exportSharesTheWholeLedgerEvenWhenOnlySomeEntriesAreSelected() = runTest {
        seed()
        val vm = viewModel()
        vm.toggle(vm.uiState.value.entries.first().sequence)

        vm.export()

        val (title, text) = shared.single()
        assertTrue(title.contains("t1"))
        assertTrue(text.contains("entries: 3"))
        assertTrue(text.contains("first") && text.contains("second") && text.contains("third"))
        assertEquals(LedgerNotice.Exported, vm.uiState.value.notice)
    }

    @Test
    fun reloadKeepsTheSelectionOfEntriesThatAreStillThereAndShowsNewOnes() = runTest {
        seed()
        val vm = viewModel()
        val kept = vm.uiState.value.entries.last().sequence
        vm.toggle(kept)

        ledger.record("t1", LedgerCategory.SYSTEM, "later", "fourth")
        vm.reload()

        assertEquals(4, vm.uiState.value.entries.size)
        assertEquals(setOf(kept), vm.uiState.value.selected)
    }
}
