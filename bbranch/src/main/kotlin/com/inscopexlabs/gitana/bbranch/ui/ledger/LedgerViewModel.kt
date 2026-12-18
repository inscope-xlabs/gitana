package com.inscopexlabs.gitana.bbranch.ui.ledger

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.inscopexlabs.gitana.bbranch.ledger.AuditEntry
import com.inscopexlabs.gitana.bbranch.ledger.AuditLedger
import com.inscopexlabs.gitana.bbranch.ledger.LedgerFormat
import com.inscopexlabs.gitana.bbranch.ledger.LedgerVerification
import com.inscopexlabs.gitana.bbranch.ui.BuildBranchClipboard
import com.inscopexlabs.gitana.bbranch.ui.BuildBranchShare
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** The result of the last copy or export, shown once to the operator. */
sealed interface LedgerNotice {
    /** [count] entries were copied. */
    data class Copied(val count: Int) : LedgerNotice

    /** The clipboard refused the text. */
    data object CopyFailed : LedgerNotice

    /** The share sheet was opened with the whole ledger. */
    data object Exported : LedgerNotice

    /** The share sheet could not be opened. */
    data object ExportFailed : LedgerNotice
}

/**
 * What the ledger screen shows.
 *
 * @property entries the entries of the task, newest first.
 * @property selected the sequences of the selected entries.
 */
data class LedgerUiState(
    val taskId: String,
    val loaded: Boolean = false,
    val entries: List<AuditEntry> = emptyList(),
    val selected: Set<Long> = emptySet(),
    val verification: LedgerVerification? = null,
    val notice: LedgerNotice? = null,
)

/**
 * The state and the actions of the audit ledger screen of one task: view, select one or
 * more entries, copy them, and export the whole ledger.
 */
class LedgerViewModel(
    private val taskId: String,
    private val ledger: AuditLedger,
    private val clipboard: BuildBranchClipboard? = null,
    private val share: BuildBranchShare? = null,
) : ViewModel() {

    private val _state = MutableStateFlow(LedgerUiState(taskId = taskId))

    /** The state of the screen. */
    val uiState: StateFlow<LedgerUiState> = _state.asStateFlow()

    init {
        reload()
    }

    /** Reads the ledger again. A selection survives for the entries that are still there. */
    fun reload() {
        viewModelScope.launch {
            val oldestFirst = ledger.entries(taskId)
            val verification = ledger.verify(taskId)
            _state.update { current ->
                val present = oldestFirst.mapTo(HashSet()) { it.sequence }
                current.copy(
                    loaded = true,
                    entries = oldestFirst.asReversed(),
                    selected = current.selected.filterTo(HashSet()) { it in present },
                    verification = verification,
                )
            }
        }
    }

    /** Selects the entry when it is not selected, and clears it when it is. */
    fun toggle(sequence: Long) {
        _state.update { current ->
            val next = if (sequence in current.selected) current.selected - sequence else current.selected + sequence
            current.copy(selected = next, notice = null)
        }
    }

    /** Selects every entry. */
    fun selectAll() {
        _state.update { current -> current.copy(selected = current.entries.mapTo(HashSet()) { it.sequence }, notice = null) }
    }

    /** Clears the selection. */
    fun clearSelection() {
        _state.update { it.copy(selected = emptySet(), notice = null) }
    }

    /** Copies the selected entries, oldest first, to the clipboard. */
    fun copySelected() {
        val current = _state.value
        val chosen = current.entries.filter { it.sequence in current.selected }.sortedBy { it.sequence }
        if (chosen.isEmpty()) return
        val copied = clipboard?.copy(LedgerFormat.entries(chosen)) == true
        _state.update { it.copy(notice = if (copied) LedgerNotice.Copied(chosen.size) else LedgerNotice.CopyFailed) }
    }

    /** Opens the share sheet with the whole ledger of the task. */
    fun export() {
        viewModelScope.launch {
            val oldestFirst = ledger.entries(taskId)
            val text = LedgerFormat.export(taskId, oldestFirst, ledger.verify(taskId))
            val opened = share?.share("Audit ledger $taskId", text) == true
            _state.update { it.copy(notice = if (opened) LedgerNotice.Exported else LedgerNotice.ExportFailed) }
        }
    }

    /** Hides the notice once the operator has seen it. */
    fun dismissNotice() {
        _state.update { it.copy(notice = null) }
    }
}
