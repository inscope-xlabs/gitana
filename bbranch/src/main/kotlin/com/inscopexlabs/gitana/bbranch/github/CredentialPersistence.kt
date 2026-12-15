package com.inscopexlabs.gitana.bbranch.github

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Lifecycle state of the persisted GitHub token, separate from any unsaved token typed into a field.
 */
enum class CredentialStatus {
    /** The encrypted store is still loading on an I/O dispatcher. */
    LOADING,

    /** No saved GitHub token exists on the device. */
    NO_SAVED_TOKEN,

    /** An encrypted GitHub token was loaded and is available for provider requests. */
    SAVED_AVAILABLE,

    /** A saved record exists (or existed with a Keystore entry), but could not be decrypted or verified. */
    UNREADABLE,

    /** GitHub rejected the active/saved credential (HTTP 401); preserved until replaced or removed. */
    REJECTED_BY_GITHUB,

    /** Encrypting and persisting the token is in progress. */
    SAVING,

    /** Deleting the stored credential and Keystore key is in progress. */
    DELETING,
}

/**
 * Typed reason why a persisted credential record could not be read or decrypted.
 */
enum class TokenUnreadableReason {
    KEY_UNAVAILABLE,
    KEY_INVALIDATED,
    AUTHENTICATION_FAILED,
    CORRUPT_FORMAT,
    IO_ERROR,
}

/**
 * Outcome of reading the encrypted credential store. Never falls back to plaintext.
 */
sealed interface TokenReadResult {
    /** No encrypted credential record exists on disk. */
    data object Absent : TokenReadResult

    /** Encrypted credential decrypted and authenticated successfully. */
    data class Present(val token: String) : TokenReadResult {
        override fun toString(): String = "Present(token=<redacted>)"
    }

    /** Record exists or Keystore entry is unusable; callers must fail closed without silent deletion. */
    data class Unreadable(
        val reason: TokenUnreadableReason,
        val message: String,
    ) : TokenReadResult
}

/**
 * Outcome of encrypting and saving a token to [SecureTokenStore].
 */
sealed interface TokenWriteResult {
    data object Saved : TokenWriteResult
    data class Failed(
        val message: String,
        val keyUnavailable: Boolean = false,
    ) : TokenWriteResult
}

/**
 * Outcome of removing the stored token and its Keystore key.
 */
sealed interface TokenDeleteResult {
    data object Deleted : TokenDeleteResult
    data class Failed(val message: String) : TokenDeleteResult
}

/**
 * Persistence of the encrypted GitHub credential. No plaintext fallback.
 */
interface SecureTokenStore {
    suspend fun read(): TokenReadResult
    suspend fun write(token: String): TokenWriteResult
    suspend fun delete(): TokenDeleteResult
}

/**
 * Explicit lifecycle of the saved credential, separate from the in-memory token edited in UI fields.
 */
interface CredentialPersistence {
    /** Current lifecycle status of the saved credential. */
    val status: StateFlow<CredentialStatus>

    /** Non-sensitive diagnostic/user-facing reason for [CredentialStatus.UNREADABLE] or [CredentialStatus.REJECTED_BY_GITHUB]. */
    val statusMessage: StateFlow<String?>

    /** True when a valid encrypted token is persisted on the device. */
    val hasSavedToken: StateFlow<Boolean>

    /** Reads and decrypts the saved token into memory on an I/O dispatcher. */
    suspend fun load()

    /** Suspends until the initial credential load completes (or triggers load if still unstarted). */
    suspend fun awaitLoaded()

    /** Encrypts and persists the token currently held in memory from explicit user action. */
    suspend fun saveCurrent(): TokenWriteResult

    /** Deletes the local encrypted record and Keystore key and clears the in-memory token. */
    suspend fun forget(): TokenDeleteResult

    /** Marks the credential as rejected by GitHub without deleting the stored record. */
    fun markRejectedByGitHub(message: String? = null)

    /** Clears [CredentialStatus.REJECTED_BY_GITHUB] after a successful request or replacement. */
    fun clearRejectedState()
}

/**
 * Default no-op credential lifecycle used when tests or previews supply [InMemoryGitHubTokenSource].
 */
class NoOpCredentialPersistence(
    initialStatus: CredentialStatus = CredentialStatus.NO_SAVED_TOKEN,
) : CredentialPersistence {

    private val _status = MutableStateFlow(initialStatus)
    override val status: StateFlow<CredentialStatus> = _status.asStateFlow()

    private val _statusMessage = MutableStateFlow<String?>(null)
    override val statusMessage: StateFlow<String?> = _statusMessage.asStateFlow()

    private val _hasSavedToken = MutableStateFlow(false)
    override val hasSavedToken: StateFlow<Boolean> = _hasSavedToken.asStateFlow()

    private var statusBeforeReject: CredentialStatus = initialStatus

    override suspend fun load() {
        // Memory-only test sources have nothing to load from disk.
    }

    override suspend fun awaitLoaded() {
        // Memory-only test sources are immediately ready.
    }

    override suspend fun saveCurrent(): TokenWriteResult =
        TokenWriteResult.Failed("Credential persistence is not configured.")

    override suspend fun forget(): TokenDeleteResult {
        _status.value = CredentialStatus.NO_SAVED_TOKEN
        _statusMessage.value = null
        _hasSavedToken.value = false
        return TokenDeleteResult.Deleted
    }

    override fun markRejectedByGitHub(message: String?) {
        if (_status.value != CredentialStatus.REJECTED_BY_GITHUB) {
            statusBeforeReject = _status.value
        }
        _status.value = CredentialStatus.REJECTED_BY_GITHUB
        _statusMessage.value = message
    }

    override fun clearRejectedState() {
        if (_status.value == CredentialStatus.REJECTED_BY_GITHUB) {
            _status.value = statusBeforeReject
            _statusMessage.value = null
        }
    }

    override fun toString(): String = "NoOpCredentialPersistence(status=${_status.value})"
}
