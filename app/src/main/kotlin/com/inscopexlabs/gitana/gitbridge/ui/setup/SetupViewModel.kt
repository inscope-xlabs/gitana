package com.inscopexlabs.gitana.gitbridge.ui.setup

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.inscopexlabs.gitana.gitbridge.core.policy.PolicyConfig
import com.inscopexlabs.gitana.gitbridge.core.policy.PolicyConfigLoadResult
import com.inscopexlabs.gitana.gitbridge.core.policy.RepoCanonicalizationResult
import com.inscopexlabs.gitana.gitbridge.core.policy.RepositoryAllowList
import com.inscopexlabs.gitana.gitbridge.core.policy.RepositoryAllowListEntry
import com.inscopexlabs.gitana.gitbridge.core.session.ChannelQualificationRecord
import com.inscopexlabs.gitana.gitbridge.core.session.ProbeObservation
import com.inscopexlabs.gitana.gitbridge.relay.RelayConfig
import com.inscopexlabs.gitana.gitbridge.relay.RelayConfigValidation
import com.inscopexlabs.gitana.gitbridge.selftest.SelfTestReport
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
 * Port abstracting vault, policy DataStore, relay settings, and self-test diagnostics for Setup UI.
 */
interface SetupPort {
    fun isGitHubPatProvisioned(): Boolean
    fun storeGitHubPat(pat: CharArray)
    fun revokeGitHubPat()

    suspend fun loadPolicyConfig(): PolicyConfigLoadResult
    suspend fun savePolicyConfig(config: PolicyConfig): PolicyConfigLoadResult

    fun loadRelayConfig(): RelayConfig
    fun saveRelayConfig(config: RelayConfig): RelayConfigValidation

    fun isRelaySecretProvisioned(): Boolean
    fun provisionRelaySecret(secret: CharArray)
    fun generateRelaySecret(): String
    fun rotateRelaySecret(): String
    fun revokeRelaySecret()
    fun relayVerifier(): String?

    suspend fun runSelfTest(probeRelayHealth: Boolean = true): SelfTestReport

    fun listChannelQualifications(): List<ChannelQualificationRecord> = emptyList()

    fun recordChannelQualification(
        applicationId: String,
        plan: String,
        mode: String,
        observations: List<ProbeObservation>,
    ): ChannelQualificationRecord? = null
}

data class SetupUiState(
    val patProvisioned: Boolean = false,
    val policyConfig: PolicyConfig = PolicyConfig.default(),
    val relayConfig: RelayConfig = RelayConfig(),
    val relaySecretProvisioned: Boolean = false,
    val generatedRelaySecret: String? = null,
    val relayVerifier: String? = null,
    val selfTestReport: SelfTestReport? = null,
    val channelQualifications: List<ChannelQualificationRecord> = emptyList(),
    val isBusy: Boolean = false,
    val statusMessage: String? = null,
    val errorMessage: String? = null,
)

class SetupViewModel(
    private val port: SetupPort,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : ViewModel() {

    private val _uiState = MutableStateFlow(SetupUiState(isBusy = true))
    val uiState: StateFlow<SetupUiState> = _uiState.asStateFlow()

    init {
        refresh()
    }

    fun refresh() {
        viewModelScope.launch {
            _uiState.update { it.copy(isBusy = true, errorMessage = null) }
            val loaded = withContext(ioDispatcher) {
                val pat = safeCall { port.isGitHubPatProvisioned() }.getOrDefault(false)
                val policyResult = port.loadPolicyConfig()
                val relayCfg = safeCall { port.loadRelayConfig() }.getOrDefault(RelayConfig())
                val relaySec = safeCall { port.isRelaySecretProvisioned() }.getOrDefault(false)
                val channels = safeCall { port.listChannelQualifications() }.getOrDefault(emptyList())
                LoadedSetup(pat, policyResult, relayCfg, relaySec, channels)
            }
            val policy = when (val r = loaded.policyResult) {
                is PolicyConfigLoadResult.Ok -> r.config
                is PolicyConfigLoadResult.Failed -> PolicyConfig.default()
            }
            val loadError = (loaded.policyResult as? PolicyConfigLoadResult.Failed)?.reason
            _uiState.update {
                it.copy(
                    patProvisioned = loaded.patProvisioned,
                    policyConfig = policy,
                    relayConfig = loaded.relayConfig,
                    relaySecretProvisioned = loaded.relaySecretProvisioned,
                    channelQualifications = loaded.channelQualifications,
                    isBusy = false,
                    errorMessage = loadError,
                )
            }
        }
    }

    fun saveGitHubPat(rawPat: String) {
        val trimmed = rawPat.trim()
        if (trimmed.isEmpty()) {
            _uiState.update { it.copy(errorMessage = "GitHub PAT must not be blank.", statusMessage = null) }
            return
        }
        viewModelScope.launch {
            _uiState.update { it.copy(isBusy = true, errorMessage = null, statusMessage = null) }
            val result = withContext(ioDispatcher) {
                val chars = trimmed.toCharArray()
                try {
                    safeCall {
                        port.storeGitHubPat(chars)
                        port.isGitHubPatProvisioned()
                    }
                } finally {
                    chars.fill('\u0000')
                }
            }
            result.onSuccess { provisioned ->
                _uiState.update {
                    it.copy(
                        patProvisioned = provisioned,
                        isBusy = false,
                        statusMessage = "GitHub PAT encrypted and stored in Android Keystore vault.",
                        errorMessage = null,
                    )
                }
            }.onFailure { err ->
                _uiState.update {
                    it.copy(
                        isBusy = false,
                        errorMessage = "Failed to store GitHub PAT: ${err.message ?: err.javaClass.simpleName}",
                    )
                }
            }
        }
    }

    fun revokeGitHubPat() {
        viewModelScope.launch {
            _uiState.update { it.copy(isBusy = true, errorMessage = null, statusMessage = null) }
            val result = withContext(ioDispatcher) {
                safeCall {
                    port.revokeGitHubPat()
                    port.isGitHubPatProvisioned()
                }
            }
            result.onSuccess { provisioned ->
                _uiState.update {
                    it.copy(
                        patProvisioned = provisioned,
                        isBusy = false,
                        statusMessage = "GitHub PAT revoked.",
                        errorMessage = null,
                    )
                }
            }.onFailure { err ->
                _uiState.update {
                    it.copy(
                        isBusy = false,
                        errorMessage = "Failed to revoke GitHub PAT: ${err.message ?: err.javaClass.simpleName}",
                    )
                }
            }
        }
    }

    fun addAllowListRepository(rawPattern: String, note: String = "") {
        val canonical = when (val check = RepositoryAllowList.canonicalize(rawPattern.trim())) {
            is RepoCanonicalizationResult.Canonical -> check.canonicalName
            is RepoCanonicalizationResult.Rejected -> {
                _uiState.update { it.copy(errorMessage = check.reason, statusMessage = null) }
                return
            }
        }
        viewModelScope.launch {
            _uiState.update { it.copy(isBusy = true, errorMessage = null, statusMessage = null) }
            val saveOutcome = withContext(ioDispatcher) {
                val current = when (val loaded = port.loadPolicyConfig()) {
                    is PolicyConfigLoadResult.Ok -> loaded.config
                    is PolicyConfigLoadResult.Failed -> return@withContext loaded
                }
                val newEntries = (current.repositoryAllowList.entries + RepositoryAllowListEntry(canonical, note.trim()))
                    .distinctBy { it.canonicalName }
                val updated = current.withChanges(
                    repositoryAllowList = RepositoryAllowList(newEntries),
                )
                port.savePolicyConfig(updated)
            }
            when (saveOutcome) {
                is PolicyConfigLoadResult.Ok -> _uiState.update {
                    it.copy(
                        policyConfig = saveOutcome.config,
                        isBusy = false,
                        statusMessage = "Allow-listed repository '$canonical'.",
                        errorMessage = null,
                    )
                }
                is PolicyConfigLoadResult.Failed -> _uiState.update {
                    it.copy(isBusy = false, errorMessage = saveOutcome.reason)
                }
            }
        }
    }

    fun removeAllowListRepository(canonicalName: String) {
        viewModelScope.launch {
            _uiState.update { it.copy(isBusy = true, errorMessage = null, statusMessage = null) }
            val saveOutcome = withContext(ioDispatcher) {
                val current = when (val loaded = port.loadPolicyConfig()) {
                    is PolicyConfigLoadResult.Ok -> loaded.config
                    is PolicyConfigLoadResult.Failed -> return@withContext loaded
                }
                val remaining = current.repositoryAllowList.entries
                    .filterNot { it.canonicalName == canonicalName }
                val updated = current.withChanges(
                    repositoryAllowList = RepositoryAllowList(remaining),
                )
                port.savePolicyConfig(updated)
            }
            when (saveOutcome) {
                is PolicyConfigLoadResult.Ok -> _uiState.update {
                    it.copy(
                        policyConfig = saveOutcome.config,
                        isBusy = false,
                        statusMessage = "Removed '$canonicalName' from allow-list.",
                        errorMessage = null,
                    )
                }
                is PolicyConfigLoadResult.Failed -> _uiState.update {
                    it.copy(isBusy = false, errorMessage = saveOutcome.reason)
                }
            }
        }
    }

    fun saveRelayConfig(enabled: Boolean, connectUrl: String, deviceId: String) {
        val candidate = _uiState.value.relayConfig.copy(
            enabled = enabled,
            connectUrl = connectUrl.trim(),
            deviceId = deviceId.trim(),
        )
        viewModelScope.launch {
            _uiState.update { it.copy(isBusy = true, errorMessage = null, statusMessage = null) }
            val validation = withContext(ioDispatcher) {
                port.saveRelayConfig(candidate)
            }
            when (validation) {
                RelayConfigValidation.Disabled -> _uiState.update {
                    it.copy(
                        relayConfig = candidate,
                        isBusy = false,
                        statusMessage = "Relay transport disabled.",
                        errorMessage = null,
                    )
                }
                is RelayConfigValidation.Valid -> _uiState.update {
                    it.copy(
                        relayConfig = validation.config,
                        isBusy = false,
                        statusMessage = "Relay configuration saved for ${validation.config.deviceId}.",
                        errorMessage = null,
                    )
                }
                is RelayConfigValidation.Invalid -> _uiState.update {
                    it.copy(
                        isBusy = false,
                        errorMessage = validation.reason,
                    )
                }
            }
        }
    }

    fun saveManualRelaySecret(rawSecret: String) {
        val trimmed = rawSecret.trim()
        if (trimmed.isEmpty()) {
            _uiState.update { it.copy(errorMessage = "Relay device secret must not be blank.", statusMessage = null) }
            return
        }
        viewModelScope.launch {
            _uiState.update { it.copy(isBusy = true, errorMessage = null, statusMessage = null) }
            val result = withContext(ioDispatcher) {
                val chars = trimmed.toCharArray()
                try {
                    safeCall {
                        port.provisionRelaySecret(chars)
                        port.isRelaySecretProvisioned()
                    }
                } finally {
                    chars.fill('\u0000')
                }
            }
            result.onSuccess { provisioned ->
                _uiState.update {
                    it.copy(
                        relaySecretProvisioned = provisioned,
                        generatedRelaySecret = null,
                        relayVerifier = null,
                        isBusy = false,
                        statusMessage = "Relay device credential saved to vault.",
                        errorMessage = null,
                    )
                }
            }.onFailure { err ->
                _uiState.update {
                    it.copy(
                        isBusy = false,
                        errorMessage = "Failed to save relay secret: ${err.message ?: err.javaClass.simpleName}",
                    )
                }
            }
        }
    }

    fun generateRelaySecret() {
        viewModelScope.launch {
            _uiState.update { it.copy(isBusy = true, errorMessage = null, statusMessage = null) }
            val result = withContext(ioDispatcher) {
                safeCall {
                    val once = port.generateRelaySecret()
                    val provisioned = port.isRelaySecretProvisioned()
                    once to provisioned
                }
            }
            result.onSuccess { (secret, provisioned) ->
                _uiState.update {
                    it.copy(
                        relaySecretProvisioned = provisioned,
                        generatedRelaySecret = secret,
                        relayVerifier = null,
                        isBusy = false,
                        statusMessage = "Generated relay device secret (shown once below).",
                        errorMessage = null,
                    )
                }
            }.onFailure { err ->
                _uiState.update {
                    it.copy(
                        isBusy = false,
                        errorMessage = "Failed to generate relay secret: ${err.message ?: err.javaClass.simpleName}",
                    )
                }
            }
        }
    }

    fun rotateRelaySecret() {
        viewModelScope.launch {
            _uiState.update { it.copy(isBusy = true, errorMessage = null, statusMessage = null) }
            val result = withContext(ioDispatcher) {
                safeCall {
                    val once = port.rotateRelaySecret()
                    val provisioned = port.isRelaySecretProvisioned()
                    once to provisioned
                }
            }
            result.onSuccess { (secret, provisioned) ->
                _uiState.update {
                    it.copy(
                        relaySecretProvisioned = provisioned,
                        generatedRelaySecret = secret,
                        relayVerifier = null,
                        isBusy = false,
                        statusMessage = "Rotated relay device secret (shown once below).",
                        errorMessage = null,
                    )
                }
            }.onFailure { err ->
                _uiState.update {
                    it.copy(
                        isBusy = false,
                        errorMessage = "Failed to rotate relay secret: ${err.message ?: err.javaClass.simpleName}",
                    )
                }
            }
        }
    }

    fun revokeRelaySecret() {
        viewModelScope.launch {
            _uiState.update { it.copy(isBusy = true, errorMessage = null, statusMessage = null) }
            val result = withContext(ioDispatcher) {
                safeCall {
                    port.revokeRelaySecret()
                    port.isRelaySecretProvisioned()
                }
            }
            result.onSuccess { provisioned ->
                _uiState.update {
                    it.copy(
                        relaySecretProvisioned = provisioned,
                        generatedRelaySecret = null,
                        relayVerifier = null,
                        isBusy = false,
                        statusMessage = "Relay device secret revoked.",
                        errorMessage = null,
                    )
                }
            }.onFailure { err ->
                _uiState.update {
                    it.copy(
                        isBusy = false,
                        errorMessage = "Failed to revoke relay secret: ${err.message ?: err.javaClass.simpleName}",
                    )
                }
            }
        }
    }

    fun showRelayVerifier() {
        viewModelScope.launch {
            _uiState.update { it.copy(isBusy = true, errorMessage = null, statusMessage = null) }
            val result = withContext(ioDispatcher) {
                safeCall { port.relayVerifier() }
            }
            result.onSuccess { verifier ->
                _uiState.update {
                    it.copy(
                        relayVerifier = verifier,
                        isBusy = false,
                        statusMessage = if (verifier != null) "Relay verifier ready to copy." else "No relay credential is provisioned.",
                        errorMessage = null,
                    )
                }
            }.onFailure { err ->
                _uiState.update {
                    it.copy(
                        isBusy = false,
                        errorMessage = "Failed to compute relay verifier: ${err.message ?: err.javaClass.simpleName}",
                    )
                }
            }
        }
    }

    fun dismissRelayVerifier() {
        _uiState.update { it.copy(relayVerifier = null) }
    }

    fun dismissGeneratedRelaySecret() {
        _uiState.update { it.copy(generatedRelaySecret = null) }
    }

    fun runSelfTest(probeRelayHealth: Boolean = true) {
        viewModelScope.launch {
            _uiState.update { it.copy(isBusy = true, errorMessage = null, statusMessage = null) }
            val report = withContext(ioDispatcher) {
                safeCall { port.runSelfTest(probeRelayHealth) }
            }
            report.onSuccess { r ->
                _uiState.update {
                    it.copy(
                        selfTestReport = r,
                        isBusy = false,
                        statusMessage = "Self-test completed (${r.checks.size} checks).",
                    )
                }
            }.onFailure { err ->
                _uiState.update {
                    it.copy(
                        isBusy = false,
                        errorMessage = "Self-test failed: ${err.message ?: err.javaClass.simpleName}",
                    )
                }
            }
        }
    }

    fun recordChannelQualification(
        applicationId: String,
        plan: String,
        mode: String,
        observations: List<ProbeObservation>,
    ) {
        val trimmedApp = applicationId.trim()
        if (trimmedApp.isEmpty()) {
            _uiState.update { it.copy(errorMessage = "Chat application id must not be blank.", statusMessage = null) }
            return
        }
        viewModelScope.launch {
            _uiState.update { it.copy(isBusy = true, errorMessage = null, statusMessage = null) }
            val result = withContext(ioDispatcher) {
                safeCall {
                    val recorded = port.recordChannelQualification(
                        applicationId = trimmedApp,
                        plan = plan.trim(),
                        mode = mode.trim(),
                        observations = observations,
                    )
                    val all = port.listChannelQualifications()
                    recorded to all
                }
            }
            result.onSuccess { (recorded, all) ->
                if (recorded == null) {
                    _uiState.update {
                        it.copy(
                            channelQualifications = all,
                            isBusy = false,
                            errorMessage = "Channel qualification recording is unavailable.",
                        )
                    }
                } else {
                    _uiState.update {
                        it.copy(
                            channelQualifications = all,
                            isBusy = false,
                            statusMessage = "Recorded ${recorded.applicationId}: Tier ${recorded.applicationTier.name} " +
                                "(agent writes ${if (recorded.agentContentEnabled) "enabled" else "disabled"}).",
                            errorMessage = null,
                        )
                    }
                }
            }.onFailure { err ->
                _uiState.update {
                    it.copy(
                        isBusy = false,
                        errorMessage = "Failed to record channel qualification: ${err.message ?: err.javaClass.simpleName}",
                    )
                }
            }
        }
    }

    override fun onCleared() {
        _uiState.update { it.copy(generatedRelaySecret = null) }
        super.onCleared()
    }

    private suspend inline fun <T> safeCall(crossinline block: suspend () -> T): Result<T> =
        try {
            Result.success(block())
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }

    private data class LoadedSetup(
        val patProvisioned: Boolean,
        val policyResult: PolicyConfigLoadResult,
        val relayConfig: RelayConfig,
        val relaySecretProvisioned: Boolean,
        val channelQualifications: List<ChannelQualificationRecord>,
    )
}
