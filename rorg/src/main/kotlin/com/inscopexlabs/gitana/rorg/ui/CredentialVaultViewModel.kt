package com.inscopexlabs.gitana.rorg.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.inscopexlabs.gitana.rorg.model.CredentialKind
import com.inscopexlabs.gitana.rorg.model.CredentialMetadata
import com.inscopexlabs.gitana.rorg.model.FormatErrorReason
import com.inscopexlabs.gitana.rorg.model.RemoteErrorKind
import com.inscopexlabs.gitana.rorg.model.ValidationResult
import com.inscopexlabs.gitana.rorg.provision.CredentialProvisioningService
import com.inscopexlabs.gitana.rorg.repo.CredentialRepository
import com.inscopexlabs.gitana.rorg.validator.PatVerificationResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

enum class CredentialFilter {
    ALL,
    GITHUB,
    CLOUDFLARE,
}

/** Immutable UI state for the Phase 2 Credential Vault screen. */
data class VaultUiState(
    val loading: Boolean = true,
    val credentials: List<CredentialMetadata> = emptyList(),
    val filter: CredentialFilter = CredentialFilter.ALL,
    val activeError: UiError? = null,
    val banner: UiBanner? = null,
    val submitting: Boolean = false,
) {
    val visibleCredentials: List<CredentialMetadata>
        get() = when (filter) {
            CredentialFilter.ALL -> credentials
            CredentialFilter.GITHUB -> credentials.filter {
                it.kind == CredentialKind.GITHUB_FINE_GRAINED_PAT
            }
            CredentialFilter.CLOUDFLARE -> credentials.filter {
                it.kind == CredentialKind.CLOUDFLARE_API_TOKEN
            }
        }
}

sealed class UiError {
    data class Format(val reason: FormatErrorReason) : UiError()
    data class Remote(val kind: RemoteErrorKind, val httpCode: Int?) : UiError()
}

sealed class UiBanner {
    data object Saved : UiBanner()
    data object Replaced : UiBanner()
    data object Revalidated : UiBanner()
    data object Deleted : UiBanner()
    data class DeletedWithGateways(val revokedCount: Int, val pendingCount: Int) : UiBanner()
    data object RevokedLocal : UiBanner()
    data class RevokedLocalWithGateways(val revokedCount: Int, val pendingCount: Int) : UiBanner()
    data class ReadOnlyChecked(val message: String) : UiBanner()
    data class ValidationPassed(val rir006Gap: Boolean) : UiBanner()
    data object ValidationFailed : UiBanner()
}

class CredentialVaultViewModel(
    private val repo: CredentialRepository,
    private val provisioningService: CredentialProvisioningService? = null,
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

    fun setFilter(filter: CredentialFilter) {
        _state.update { it.copy(filter = filter) }
    }

    fun saveGitHubPat(
        rawToken: String,
        repoId: String,
        label: String = repoId,
    ) {
        viewModelScope.launch {
            _state.update { it.copy(submitting = true, activeError = null, banner = null) }
            when (val outcome = repo.saveGitHubPat(rawToken, repoId, label)) {
                is CredentialRepository.SaveOutcome.Rejected -> {
                    _state.update {
                        it.copy(submitting = false, activeError = outcome.validation.toUiError())
                    }
                }
                is CredentialRepository.SaveOutcome.Stored -> {
                    val banner = when (outcome.validation) {
                        is ValidationResult.Valid ->
                            UiBanner.ValidationPassed(rir006Gap = true) // RIR-006
                        else -> UiBanner.ValidationFailed
                    }
                    val err = if (outcome.validation is ValidationResult.Valid) {
                        null
                    } else {
                        outcome.validation.toUiError()
                    }
                    _state.update {
                        it.copy(
                            submitting = false,
                            banner = banner,
                            activeError = err,
                            credentials = repo.list(),
                        )
                    }
                }
            }
        }
    }

    fun saveCloudflareToken(
        rawToken: String,
        label: String = "Cloudflare API token",
    ) {
        viewModelScope.launch {
            _state.update { it.copy(submitting = true, activeError = null, banner = null) }
            when (val outcome = repo.saveCloudflareToken(rawToken, label)) {
                is CredentialRepository.SaveOutcome.Rejected -> {
                    _state.update {
                        it.copy(submitting = false, activeError = outcome.validation.toUiError())
                    }
                }
                is CredentialRepository.SaveOutcome.Stored -> {
                    val valid = outcome.validation is ValidationResult.Valid
                    _state.update {
                        it.copy(
                            submitting = false,
                            banner = if (valid) UiBanner.Saved else UiBanner.ValidationFailed,
                            activeError = if (valid) null else outcome.validation.toUiError(),
                            credentials = repo.list(),
                        )
                    }
                }
            }
        }
    }

    fun replaceCredential(
        meta: CredentialMetadata,
        newRawToken: String,
        label: String? = null,
    ) {
        viewModelScope.launch {
            _state.update { it.copy(submitting = true, activeError = null, banner = null) }
            val outcome = when (meta.kind) {
                CredentialKind.GITHUB_FINE_GRAINED_PAT ->
                    repo.replaceGitHubPat(meta.id, newRawToken, label)
                CredentialKind.CLOUDFLARE_API_TOKEN ->
                    repo.replaceCloudflareToken(meta.id, newRawToken, label)
            }
            when (outcome) {
                is CredentialRepository.ReplaceOutcome.Replaced -> {
                    _state.update {
                        it.copy(
                            submitting = false,
                            banner = UiBanner.Replaced,
                            activeError = null,
                            credentials = repo.list(),
                        )
                    }
                }
                is CredentialRepository.ReplaceOutcome.ValidationFailed -> {
                    _state.update {
                        it.copy(
                            submitting = false,
                            activeError = outcome.validation.toUiError(),
                            credentials = repo.list(),
                        )
                    }
                }
                CredentialRepository.ReplaceOutcome.NotFound -> {
                    _state.update {
                        it.copy(
                            submitting = false,
                            activeError = UiError.Remote(RemoteErrorKind.NOT_FOUND, null),
                            credentials = repo.list(),
                        )
                    }
                }
            }
        }
    }

    fun revalidate(id: String) {
        viewModelScope.launch {
            _state.update { it.copy(submitting = true, activeError = null, banner = null) }
            val result = repo.revalidate(id)
            val err = if (result != null && result !is ValidationResult.Valid) {
                result.toUiError()
            } else {
                null
            }
            val banner = when (result) {
                is ValidationResult.Valid -> UiBanner.Revalidated
                null -> null
                else -> UiBanner.ValidationFailed
            }
            _state.update {
                it.copy(
                    submitting = false,
                    banner = banner,
                    activeError = err,
                    credentials = repo.list(),
                )
            }
        }
    }

    fun checkReadOnly(id: String) {
        viewModelScope.launch {
            _state.update { it.copy(submitting = true, activeError = null, banner = null) }
            val message = when (val result = repo.verifyReadOnlyScope(id)) {
                is PatVerificationResult.Verified -> "Token passed the read-only check."
                is PatVerificationResult.FailedWriteCapable -> result.reason
                is PatVerificationResult.AmbiguousRefused -> result.reason
                null -> "This token cannot be checked."
            }
            _state.update {
                it.copy(submitting = false, banner = UiBanner.ReadOnlyChecked(message), credentials = repo.list())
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
            try {
                val summary = provisioningService?.revokeCredentialAcrossGateways(id)
                repo.revokeLocal(id)
                val banner = if (summary != null && summary.attemptedGateways > 0) {
                    UiBanner.RevokedLocalWithGateways(
                        revokedCount = summary.revokedCount,
                        pendingCount = summary.pendingSyncCount + summary.failedCount,
                    )
                } else {
                    UiBanner.RevokedLocal
                }
                _state.update { it.copy(banner = banner, credentials = repo.list()) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                _state.update { it.copy(activeError = UiError.Remote(RemoteErrorKind.UNEXPECTED, null)) }
            }
        }
    }

    fun delete(id: String) {
        viewModelScope.launch {
            try {
                val summary = provisioningService?.revokeCredentialAcrossGateways(id)
                repo.delete(id)
                val banner = if (summary != null && summary.attemptedGateways > 0) {
                    UiBanner.DeletedWithGateways(
                        revokedCount = summary.revokedCount,
                        pendingCount = summary.pendingSyncCount + summary.failedCount,
                    )
                } else {
                    UiBanner.Deleted
                }
                _state.update { it.copy(banner = banner, credentials = repo.list()) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                _state.update { it.copy(activeError = UiError.Remote(RemoteErrorKind.UNEXPECTED, null)) }
            }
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
