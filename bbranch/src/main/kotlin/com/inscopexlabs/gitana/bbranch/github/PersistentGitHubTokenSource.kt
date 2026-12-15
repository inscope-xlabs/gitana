package com.inscopexlabs.gitana.bbranch.github

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Production [GitHubTokenSource] backed by [SecureTokenStore] and implementing [CredentialPersistence].
 *
 * Architectural invariants (ADD-004 / CR-01..CR-09):
 * - [setToken] updates only the unsaved in-memory override ([overrideTokenInMemory]); it never
 *   touches disk or Keystore and never deletes a persisted credential when the input field is blank.
 * - [currentToken] is synchronous and lock-free (`overrideTokenInMemory ?: savedTokenInMemory`),
 *   performing zero blocking disk or Keystore I/O.
 * - [load] decrypts the persisted token on the store's dispatcher into [savedTokenInMemory] without
 *   overwriting any [overrideTokenInMemory] typed while startup loading was in progress.
 * - [saveCurrent] atomically persists the active token through [SecureTokenStore]; a failed write
 *   preserves any previously valid saved credential untouched.
 * - [forget] deletes the encrypted record and Keystore key and clears both in-memory holders.
 *
 * Memory boundary (CR-08): the decrypted token [String] is retained for the process lifetime while
 * unlocked (just as [InMemoryGitHubTokenSource] does); JVM [String] buffers cannot be zeroed
 * deterministically, so copies are kept strictly inside this class and [toString] is redacted.
 */
class PersistentGitHubTokenSource(
    private val store: SecureTokenStore,
) : GitHubTokenSource, CredentialPersistence {

    private val lifecycleMutex = Mutex()
    private val loadCompletedSignal = CompletableDeferred<Unit>()

    @Volatile
    private var savedTokenInMemory: String? = null

    @Volatile
    private var overrideTokenInMemory: String? = null

    @Volatile
    private var initialLoadCompleted: Boolean = false

    private val _status = MutableStateFlow(CredentialStatus.LOADING)
    override val status: StateFlow<CredentialStatus> = _status.asStateFlow()

    private val _statusMessage = MutableStateFlow<String?>(null)
    override val statusMessage: StateFlow<String?> = _statusMessage.asStateFlow()

    private val _hasSavedToken = MutableStateFlow(false)
    override val hasSavedToken: StateFlow<Boolean> = _hasSavedToken.asStateFlow()

    override fun currentToken(): String? = overrideTokenInMemory ?: savedTokenInMemory

    override fun setToken(token: String?) {
        overrideTokenInMemory = token?.trim()?.takeIf { it.isNotEmpty() }
    }

    override suspend fun load() {
        if (initialLoadCompleted) {
            return
        }
        lifecycleMutex.withLock {
            if (initialLoadCompleted) {
                return@withLock
            }
            _status.value = CredentialStatus.LOADING
            try {
                when (val result = store.read()) {
                    is TokenReadResult.Absent -> {
                        savedTokenInMemory = null
                        _hasSavedToken.value = false
                        _status.value = CredentialStatus.NO_SAVED_TOKEN
                        _statusMessage.value = null
                    }

                    is TokenReadResult.Present -> {
                        savedTokenInMemory = result.token
                        _hasSavedToken.value = true
                        _status.value = CredentialStatus.SAVED_AVAILABLE
                        _statusMessage.value = null
                    }

                    is TokenReadResult.Unreadable -> {
                        savedTokenInMemory = null
                        _hasSavedToken.value = false
                        _status.value = CredentialStatus.UNREADABLE
                        _statusMessage.value = result.message
                    }
                }
            } finally {
                initialLoadCompleted = true
                loadCompletedSignal.complete(Unit)
            }
        }
    }

    override suspend fun awaitLoaded() {
        if (!initialLoadCompleted) {
            load()
            loadCompletedSignal.await()
        }
    }

    override suspend fun saveCurrent(): TokenWriteResult = lifecycleMutex.withLock {
        val candidate = (overrideTokenInMemory ?: savedTokenInMemory)
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?: return@withLock TokenWriteResult.Failed("Enter a GitHub token before saving.")

        val previousStatus = _status.value
        val previousMessage = _statusMessage.value
        _status.value = CredentialStatus.SAVING
        _statusMessage.value = null

        val result = store.write(candidate)
        when (result) {
            is TokenWriteResult.Saved -> {
                savedTokenInMemory = candidate
                overrideTokenInMemory = null
                _hasSavedToken.value = true
                _status.value = CredentialStatus.SAVED_AVAILABLE
                _statusMessage.value = null
                initialLoadCompleted = true
                loadCompletedSignal.complete(Unit)
            }

            is TokenWriteResult.Failed -> {
                val restored = if (previousStatus == CredentialStatus.LOADING) {
                    if (savedTokenInMemory != null) CredentialStatus.SAVED_AVAILABLE else CredentialStatus.NO_SAVED_TOKEN
                } else {
                    previousStatus
                }
                _status.value = restored
                _statusMessage.value = previousMessage
            }
        }
        result
    }

    override suspend fun forget(): TokenDeleteResult = lifecycleMutex.withLock {
        val previousStatus = _status.value
        val previousMessage = _statusMessage.value
        _status.value = CredentialStatus.DELETING
        _statusMessage.value = null

        val result = store.delete()
        when (result) {
            is TokenDeleteResult.Deleted -> {
                savedTokenInMemory = null
                overrideTokenInMemory = null
                _hasSavedToken.value = false
                _status.value = CredentialStatus.NO_SAVED_TOKEN
                _statusMessage.value = null
                initialLoadCompleted = true
                loadCompletedSignal.complete(Unit)
            }

            is TokenDeleteResult.Failed -> {
                _status.value = if (savedTokenInMemory != null) {
                    CredentialStatus.SAVED_AVAILABLE
                } else {
                    previousStatus
                }
                _statusMessage.value = previousMessage
            }
        }
        result
    }

    override fun markRejectedByGitHub(message: String?) {
        if (_status.value != CredentialStatus.SAVING && _status.value != CredentialStatus.DELETING) {
            _status.value = CredentialStatus.REJECTED_BY_GITHUB
            _statusMessage.value = message
                ?: "GitHub rejected the token. Replace it with a valid token or remove it."
        }
    }

    override fun clearRejectedState() {
        if (_status.value == CredentialStatus.REJECTED_BY_GITHUB) {
            _status.value = if (_hasSavedToken.value) {
                CredentialStatus.SAVED_AVAILABLE
            } else {
                CredentialStatus.NO_SAVED_TOKEN
            }
            _statusMessage.value = null
        }
    }

    override fun toString(): String =
        "PersistentGitHubTokenSource(status=${_status.value}, hasSavedToken=${_hasSavedToken.value}, token=<redacted>)"
}
