package com.inscopexlabs.gitana.rorg.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.inscopexlabs.gitana.rorg.model.CredentialMetadata
import com.inscopexlabs.gitana.rorg.model.FormatErrorReason
import com.inscopexlabs.gitana.rorg.model.RemoteErrorKind
import com.inscopexlabs.gitana.rorg.model.ValidationResult
import com.inscopexlabs.gitana.rorg.repo.CredentialRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Immutable UI state for the vault screen. */
data class VaultUiState(
    val loading: Boolean = true,
    val credentials: List<CredentialMetadata> = emptyList(),
    val activeError: UiError? = null,
    val banner: UiBanner? = null,
    val submitting: Boolean = false
)

sealed class UiError {
    data class Format(val reason: FormatErrorReason) : UiError()
    data class Remote(val kind: RemoteErrorKind, val httpCode: Int?) : UiError()
}

sealed class UiBanner {
    data object Saved : UiBanner()
    data object Deleted : UiBanner()
    data object RevokedLocal : UiBanner()
    data class ValidationPassed(val rir006Gap: Boolean) : UiBanner()
}

class CredentialVaultViewModel(
    private val repo: CredentialRepository
) : ViewModel() {

    private val _state = MutableStateFlow(VaultUiState())
    val state: StateFlow<VaultUiState> = _state.asStateFlow()

    init { refresh() }

    fun refresh() {
        viewModelScope.launch {
            _state.update { it.copy(loading = true) }
            val list = repo.list()
            _state.update { it.copy(loading = false, credentials = list) }
        }
    }

    fun saveGitHubPat(rawToken: String, repoId: String) {
        viewModelScope.launch {
            _state.update { it.copy(submitting = true, activeError = null, banner = null) }
            when (val outcome = repo.saveGitHubPat(rawToken, repoId)) {
                is CredentialRepository.SaveOutcome.Rejected -> {
                    _state.update {
                        it.copy(submitting = false, activeError = outcome.validation.toUiError())
                    }
                }
                is CredentialRepository.SaveOutcome.Stored -> {
                    val banner = when (outcome.validation) {
                        is ValidationResult.Valid ->
                            UiBanner.ValidationPassed(rir006Gap = true) // RIR-006
                        else -> UiBanner.Saved
                    }
                    _state.update {
                        it.copy(
                            submitting = false,
                            banner = banner,
                            activeError = null,
                            credentials = repo.list()
                        )
                    }
                }
            }
        }
    }

    fun saveCloudflareToken(rawToken: String) {
        viewModelScope.launch {
            _state.update { it.copy(submitting = true, activeError = null, banner = null) }
            when (val outcome = repo.saveCloudflareToken(rawToken)) {
                is CredentialRepository.SaveOutcome.Rejected -> {
                    _state.update {
                        it.copy(submitting = false, activeError = outcome.validation.toUiError())
                    }
                }
                is CredentialRepository.SaveOutcome.Stored -> {
                    _state.update {
                        it.copy(
                            submitting = false,
                            banner = UiBanner.Saved,
                            activeError = null,
                            credentials = repo.list()
                        )
                    }
                }
            }
        }
    }

    fun acceptRir006(id: String) {
        viewModelScope.launch {
            repo.acceptRir006(id)
            refresh()
        }
    }

    fun revokeLocal(id: String) {
        viewModelScope.launch {
            repo.revokeLocal(id)
            _state.update { it.copy(banner = UiBanner.RevokedLocal, credentials = repo.list()) }
        }
    }

    fun delete(id: String) {
        viewModelScope.launch {
            repo.delete(id)
            _state.update { it.copy(banner = UiBanner.Deleted, credentials = repo.list()) }
        }
    }

    fun clearError() = _state.update { it.copy(activeError = null) }
    fun clearBanner() = _state.update { it.copy(banner = null) }

    private fun ValidationResult.toUiError(): UiError = when (this) {
        is ValidationResult.FormatError -> UiError.Format(reason)
        is ValidationResult.RemoteError -> UiError.Remote(kind, httpCode)
        is ValidationResult.Valid -> UiError.Remote(RemoteErrorKind.UNEXPECTED, null)
    }
}