package com.inscopexlabs.gitana.gitbridge.ui.audit

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.inscopexlabs.gitana.gitbridge.contracts.audit.AuditEvent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Port separating the Audit UI/ViewModel from Room/AuditEmitter internals (Standard 2, Stage 5).
 */
interface AuditHistoryPort {
    suspend fun listRecent(limit: Int = DEFAULT_LIMIT): List<AuditEvent>
    suspend fun clearAll(): Int
    fun failureCount(): Int

    companion object {
        const val DEFAULT_LIMIT: Int = 200
    }
}

data class AuditUiState(
    val events: List<AuditEvent> = emptyList(),
    val failureCount: Int = 0,
    val isLoading: Boolean = false,
    val errorMessage: String? = null,
    val statusMessage: String? = null,
)

class AuditViewModel(
    private val auditPort: AuditHistoryPort,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : ViewModel() {

    private val _uiState = MutableStateFlow(AuditUiState(isLoading = true))
    val uiState: StateFlow<AuditUiState> = _uiState.asStateFlow()

    init {
        refresh()
    }

    fun refresh() {
        viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true, errorMessage = null) }
            try {
                val (items, failures) = withContext(ioDispatcher) {
                    val items = auditPort.listRecent()
                    val failures = auditPort.failureCount()
                    items to failures
                }
                _uiState.update {
                    it.copy(
                        events = items,
                        failureCount = failures,
                        isLoading = false,
                        errorMessage = null,
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (err: Exception) {
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        errorMessage = err.message ?: "Unable to read audit history.",
                    )
                }
            }
        }
    }

    fun clearAll() {
        viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true, errorMessage = null, statusMessage = null) }
            try {
                val (removed, items, failures) = withContext(ioDispatcher) {
                    val removed = auditPort.clearAll()
                    val items = auditPort.listRecent()
                    val failures = auditPort.failureCount()
                    Triple(removed, items, failures)
                }
                _uiState.update {
                    it.copy(
                        events = items,
                        failureCount = failures,
                        isLoading = false,
                        errorMessage = null,
                        statusMessage = "Cleared $removed audit event(s).",
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (err: Exception) {
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        errorMessage = err.message ?: "Unable to clear audit history.",
                    )
                }
            }
        }
    }
}
