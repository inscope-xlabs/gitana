package com.inscopexlabs.gitana.bbranch.setup

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.inscopexlabs.gitana.bbranch.task.TaskIdentityGenerator
import com.inscopexlabs.gitana.bbranch.ui.BuildBranchClipboard
import com.inscopexlabs.gitana.bbranch.ui.BuildBranchClipboardReader
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Loads the bundled task-package authoring prompt resource (`bbranch-package-prompt.md`).
 */
object TaskPackagePrompt {

    private const val PROMPT_RESOURCE = "bbranch-package-prompt.md"

    /** Returns the full authoring prompt and JSON example from module resources. */
    fun load(): String {
        val stream = TaskPackagePrompt::class.java.classLoader?.getResourceAsStream(PROMPT_RESOURCE)
        checkNotNull(stream) { "The task package prompt resource is missing." }
        return stream.bufferedReader(Charsets.UTF_8).use { it.readText() }
    }
}

/** Transient positive notice shown on the Import screen. */
enum class ImportNotice {
    PROMPT_COPIED,
    PASTED,
    FILE_LOADED,
}

/** Non-parser UI error shown on the Import screen. */
enum class ImportLocalError {
    CLIPBOARD_EMPTY,
    CLIPBOARD_COPY_FAILED,
    FILE_READ_FAILED,
}

/** Navigation outcome emitted when an import succeeds and all drafts are persisted. */
sealed interface ImportOutcome {
    /** Exactly one task was imported; open that draft in the setup wizard. */
    data class Single(val draftId: String) : ImportOutcome

    /** Multiple tasks were imported; return to the home task list. */
    data class Multiple(val count: Int) : ImportOutcome
}

/** UI state for [TaskPackageImportViewModel]. */
data class TaskPackageImportUiState(
    val inputText: String = "",
    val busy: Boolean = false,
    val notice: ImportNotice? = null,
    val localError: ImportLocalError? = null,
    val errorMessage: String? = null,
    val importedOutcome: ImportOutcome? = null,
)

/**
 * ViewModel for importing a `bbranch-task-package` v1 document into local setup drafts.
 *
 * Imports create drafts only in [TaskSetupDraftStore] and never call GitHub, freeze contracts,
 * or provision branches. Saves are all-or-none: if validation fails or saving any draft throws,
 * previously written drafts from the same import batch are rolled back.
 *
 * Standard 2, Stage 5: constructor-injected ports and test-friendly state transitions.
 */
class TaskPackageImportViewModel(
    private val draftStore: TaskSetupDraftStore,
    private val identity: TaskIdentityGenerator,
    private val clipboard: BuildBranchClipboard,
    private val clipboardReader: BuildBranchClipboardReader,
    private val promptLoader: () -> String = { TaskPackagePrompt.load() },
    private val clock: () -> Long = { System.currentTimeMillis() },
) : ViewModel() {

    private val _state = MutableStateFlow(TaskPackageImportUiState())
    val uiState: StateFlow<TaskPackageImportUiState> = _state.asStateFlow()

    fun onInputChanged(text: String) {
        _state.value = _state.value.copy(
            inputText = text,
            notice = null,
            localError = null,
            errorMessage = null,
        )
    }

    fun clearInput() {
        _state.value = _state.value.copy(
            inputText = "",
            notice = null,
            localError = null,
            errorMessage = null,
        )
    }

    fun pasteFromClipboard() {
        val text = clipboardReader.read()
        if (text.isNullOrBlank()) {
            _state.value = _state.value.copy(
                notice = null,
                localError = ImportLocalError.CLIPBOARD_EMPTY,
                errorMessage = null,
            )
            return
        }
        _state.value = _state.value.copy(
            inputText = text,
            notice = ImportNotice.PASTED,
            localError = null,
            errorMessage = null,
        )
    }

    fun onFileTextLoaded(text: String) {
        _state.value = _state.value.copy(
            inputText = text,
            notice = ImportNotice.FILE_LOADED,
            localError = null,
            errorMessage = null,
        )
    }

    fun onFileReadFailed() {
        _state.value = _state.value.copy(
            notice = null,
            localError = ImportLocalError.FILE_READ_FAILED,
            errorMessage = null,
        )
    }

    fun copyPackagePrompt() {
        val prompt = runCatching { promptLoader() }.getOrNull()
        if (prompt == null || !clipboard.copy(prompt)) {
            _state.value = _state.value.copy(
                notice = null,
                localError = ImportLocalError.CLIPBOARD_COPY_FAILED,
                errorMessage = null,
            )
            return
        }
        _state.value = _state.value.copy(
            notice = ImportNotice.PROMPT_COPIED,
            localError = null,
            errorMessage = null,
        )
    }

    /** Copies a prompt of the task builder. */
    fun copyPrompt(prompt: () -> String) {
        val text = runCatching(prompt).getOrNull()
        val copied = text != null && clipboard.copy(text)
        _state.value = _state.value.copy(
            notice = if (copied) ImportNotice.PROMPT_COPIED else null,
            localError = if (copied) null else ImportLocalError.CLIPBOARD_COPY_FAILED,
            errorMessage = null,
        )
    }

    /** The clipboard text, for a field of the task builder; reports an empty clipboard. */
    fun clipboardText(): String? {
        val text = clipboardReader.read()?.takeIf { it.isNotBlank() }
        _state.value = _state.value.copy(
            notice = null,
            localError = if (text == null) ImportLocalError.CLIPBOARD_EMPTY else null,
            errorMessage = null,
        )
        return text
    }

    /** Imports the package only when it holds exactly one task. */
    fun createSingleTask() {
        val parsed = TaskPackage.parse(_state.value.inputText)
        val count = (parsed as? TaskPackageParseResult.Success)?.taskPackage?.tasks?.size
        if (count != null && count != 1) {
            _state.value = _state.value.copy(
                notice = null,
                localError = null,
                errorMessage = "The package holds $count tasks. Create Single Task needs exactly one.",
            )
            return
        }
        importPackage()
    }

    /**
     * Parses, validates, and saves every task in the package as a new [TaskSetupDraft] (all or none).
     */
    fun importPackage() {
        val current = _state.value
        if (current.busy) return

        _state.value = current.copy(
            busy = true,
            notice = null,
            localError = null,
            errorMessage = null,
        )

        when (val result = TaskPackage.parse(current.inputText)) {
            is TaskPackageParseResult.Failure -> {
                _state.value = _state.value.copy(
                    busy = false,
                    errorMessage = result.error.message,
                )
            }

            is TaskPackageParseResult.Success -> {
                val baseTime = clock()
                val tasks = result.taskPackage.tasks
                val drafts = tasks.mapIndexed { index, task ->
                    task.toDraft(
                        identity = identity,
                        updatedAtMillis = baseTime + (tasks.size - 1 - index),
                    )
                }
                viewModelScope.launch {
                    val savedIds = mutableListOf<String>()
                    try {
                        for (draft in drafts) {
                            draftStore.save(draft)
                            savedIds += draft.id
                        }
                        val outcome = if (drafts.size == 1) {
                            ImportOutcome.Single(drafts.single().id)
                        } else {
                            ImportOutcome.Multiple(drafts.size)
                        }
                        _state.value = _state.value.copy(
                            busy = false,
                            notice = null,
                            localError = null,
                            errorMessage = null,
                            importedOutcome = outcome,
                        )
                    } catch (failure: Throwable) {
                        for (id in savedIds.asReversed()) {
                            runCatching { draftStore.delete(id) }
                        }
                        _state.value = _state.value.copy(
                            busy = false,
                            errorMessage = "Could not save imported drafts: " + (failure.message ?: "storage error."),
                        )
                    }
                }
            }
        }
    }

    fun consumeImportedOutcome() {
        _state.value = TaskPackageImportUiState()
    }

    fun reset() {
        _state.value = TaskPackageImportUiState()
    }
}
