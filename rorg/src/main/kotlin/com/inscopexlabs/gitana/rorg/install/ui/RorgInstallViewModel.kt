package com.inscopexlabs.gitana.rorg.install.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.inscopexlabs.gitana.rorg.install.InstallationOrchestrator
import com.inscopexlabs.gitana.rorg.install.model.CloudflareAccountInfo
import com.inscopexlabs.gitana.rorg.install.model.GatewayRegistration
import com.inscopexlabs.gitana.rorg.install.model.InstallationAttempt
import com.inscopexlabs.gitana.rorg.install.model.InstallationConfig
import com.inscopexlabs.gitana.rorg.install.model.InstallationError
import com.inscopexlabs.gitana.rorg.install.model.InstallationErrorKind
import com.inscopexlabs.gitana.rorg.install.model.InstallationOutcome
import com.inscopexlabs.gitana.rorg.install.model.InstallationStep
import com.inscopexlabs.gitana.rorg.install.network.NetworkConnectivityMonitor
import com.inscopexlabs.gitana.rorg.install.network.NoOpNetworkConnectivityMonitor
import com.inscopexlabs.gitana.rorg.install.store.GatewayRegistrationStore
import com.inscopexlabs.gitana.rorg.model.CredentialKind
import com.inscopexlabs.gitana.rorg.model.CredentialMetadata
import com.inscopexlabs.gitana.rorg.provision.CredentialProvisioningService
import com.inscopexlabs.gitana.rorg.provision.model.DecommissionOutcome
import com.inscopexlabs.gitana.rorg.provision.model.GatewayCredentialAssociation
import com.inscopexlabs.gitana.rorg.provision.model.OwnershipVerificationOutcome
import com.inscopexlabs.gitana.rorg.provision.model.ProvisioningOutcome
import com.inscopexlabs.gitana.rorg.repo.CredentialRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class ProvisionDialogState(
    val gatewayId: String,
    val replaceTarget: GatewayCredentialAssociation? = null,
    val selectedCredentialId: String? = null,
    val repoConfirmed: Boolean = false,
)

/**
 * State container for the Phase 4–5 RORG Gateway Installation Wizard (`P4.5`).
 */
data class RorgInstallUiState(
    val loading: Boolean = true,
    val isDeploying: Boolean = false,
    val isLoadingAccounts: Boolean = false,
    val isVerifyingGatewayId: String? = null,
    val cloudflareCredentials: List<CredentialMetadata> = emptyList(),
    val selectedCredentialId: String? = null,
    val accounts: List<CloudflareAccountInfo> = emptyList(),
    val selectedAccountId: String? = null,
    val displayName: String = "Personal CF Gateway",
    val workerName: String = InstallationConfig.DEFAULT_WORKER_NAME,
    val d1DatabaseName: String = InstallationConfig.DEFAULT_D1_DATABASE_NAME,
    val allowUpdateExistingWorker: Boolean = false,
    val selectedInstallPatIds: Set<String> = emptySet(),
    val confirmedInstallPatRepos: Set<String> = emptySet(),
    val activeStep: InstallationStep? = null,
    val activeStepMessage: String? = null,
    val completedSteps: Set<InstallationStep> = emptySet(),
    val failedAttempt: InstallationAttempt? = null,
    val canRetryDirectly: Boolean = false,
    val lastError: InstallationError? = null,
    val lastSucceeded: InstallationOutcome.Succeeded? = null,
    val registeredGateways: List<GatewayRegistration> = emptyList(),
    val githubCredentials: List<CredentialMetadata> = emptyList(),
    val associationsByGateway: Map<String, List<GatewayCredentialAssociation>> = emptyMap(),
    val provisioningBusyGatewayId: String? = null,
    val provisionDialog: ProvisionDialogState? = null,
    val revokeConfirmAssociation: GatewayCredentialAssociation? = null,
    val infoBanner: String? = null,
    val removeConfirmGateway: GatewayRegistration? = null,
    val removePendingWarning: DecommissionOutcome.PendingRevocations? = null,
)

class RorgInstallViewModel(
    private val credentialRepository: CredentialRepository,
    private val registrationStore: GatewayRegistrationStore,
    private val orchestrator: InstallationOrchestrator,
    private val provisioningService: CredentialProvisioningService? = null,
    private val connectivityMonitor: NetworkConnectivityMonitor = NoOpNetworkConnectivityMonitor,
    private val clock: () -> Long = System::currentTimeMillis,
) : ViewModel() {

    private val _uiState = MutableStateFlow(RorgInstallUiState())
    val uiState: StateFlow<RorgInstallUiState> = _uiState.asStateFlow()

    private var hasSeededForm = false
    private var hasUserEditedConfig = false
    private var isAutoRetryingRevocations = false

    init {
        refresh()
        observeConnectivityForPendingRevocations()
    }

    override fun onCleared() {
        orchestrator.clearSessionSecrets()
        super.onCleared()
    }

    private fun observeConnectivityForPendingRevocations() {
        val svc = provisioningService ?: return
        viewModelScope.launch {
            try {
                connectivityMonitor.networkAvailableEvents().collect {
                    if (isAutoRetryingRevocations) return@collect
                    isAutoRetryingRevocations = true
                    try {
                        val outcomes = svc.retryAllPendingRevocations()
                        if (outcomes.isNotEmpty()) {
                            val gateways = registrationStore.listRegistrations()
                            val assocs = gateways.associate { gw ->
                                gw.gatewayId to registrationStore.listAssociations(gw.gatewayId)
                            }
                            val synced = outcomes.count { it is ProvisioningOutcome.Succeeded }
                            _uiState.update { state ->
                                state.copy(
                                    registeredGateways = gateways,
                                    associationsByGateway = assocs,
                                    infoBanner = "Back online — synced $synced of ${outcomes.size} pending revocation(s).",
                                )
                            }
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        // Keep pending revocations intact; next reconnect or manual retry handles them.
                    } finally {
                        isAutoRetryingRevocations = false
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Ignore connectivity observer errors; manual retry stays available.
            }
        }
    }

    fun refresh() {
        viewModelScope.launch {
            _uiState.update { it.copy(loading = true) }
            try {
                val now = clock()
                val cfTokens = credentialRepository
                    .listByKind(CredentialKind.CLOUDFLARE_API_TOKEN)
                    .filter { it.isUsable(now) }
                val ghTokens = credentialRepository
                    .listByKind(CredentialKind.GITHUB_FINE_GRAINED_PAT)
                    .filter { it.isUsable(now) }
                val gateways = registrationStore.listRegistrations()
                val associationsByGw = gateways.associate { gw ->
                    gw.gatewayId to registrationStore.listAssociations(gw.gatewayId)
                }
                val pendingAttempt = registrationStore.listAttempts().firstOrNull()

                _uiState.update { state ->
                    val shouldSeedFromAttempt = (!hasSeededForm || !hasUserEditedConfig) && pendingAttempt != null
                    hasSeededForm = true
                    val selectedCred = state.selectedCredentialId
                        ?.takeIf { id -> cfTokens.any { it.id == id } }
                        ?: pendingAttempt?.config?.cloudflareCredentialId?.takeIf { id -> cfTokens.any { it.id == id } }
                        ?: cfTokens.firstOrNull()?.id

                    val validPatIds = ghTokens.map { it.id }.toSet()
                    val selectedPats = if (shouldSeedFromAttempt) {
                        pendingAttempt.config.selectedPatCredentialIds.filter { it in validPatIds }.toSet()
                    } else {
                        state.selectedInstallPatIds.filter { it in validPatIds }.toSet()
                    }
                    val confirmedPats = if (shouldSeedFromAttempt) {
                        pendingAttempt.config.confirmedPatRepos.keys.filter { it in validPatIds }.toSet()
                    } else {
                        state.confirmedInstallPatRepos.filter { it in validPatIds }.toSet()
                    }

                    state.copy(
                        loading = false,
                        cloudflareCredentials = cfTokens,
                        githubCredentials = ghTokens,
                        selectedCredentialId = selectedCred,
                        displayName = if (shouldSeedFromAttempt) pendingAttempt.config.displayName else state.displayName,
                        workerName = if (shouldSeedFromAttempt) pendingAttempt.config.workerName else state.workerName,
                        d1DatabaseName = if (shouldSeedFromAttempt) pendingAttempt.config.d1DatabaseName else state.d1DatabaseName,
                        selectedAccountId = if (shouldSeedFromAttempt) {
                            pendingAttempt.config.selectedAccountId ?: pendingAttempt.accountId
                        } else {
                            state.selectedAccountId
                        },
                        selectedInstallPatIds = selectedPats,
                        confirmedInstallPatRepos = confirmedPats,
                        failedAttempt = pendingAttempt,
                        canRetryDirectly = computeCanRetryDirectly(pendingAttempt),
                        completedSteps = completedStepsFromAttempt(pendingAttempt),
                        lastError = pendingAttempt?.error ?: state.lastError,
                        registeredGateways = gateways,
                        associationsByGateway = associationsByGw,
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(
                        loading = false,
                        lastError = unexpectedError(InstallationStep.CONNECT_ACCOUNT, e),
                    )
                }
            }
        }
    }

    fun selectCredential(credentialId: String) {
        hasUserEditedConfig = true
        _uiState.update {
            it.copy(
                selectedCredentialId = credentialId,
                accounts = emptyList(),
                selectedAccountId = null,
                lastError = null,
            )
        }
    }

    fun selectAccount(accountId: String) {
        hasUserEditedConfig = true
        _uiState.update { it.copy(selectedAccountId = accountId) }
    }

    fun updateDisplayName(value: String) {
        hasUserEditedConfig = true
        _uiState.update { it.copy(displayName = value) }
    }

    fun updateWorkerName(value: String) {
        hasUserEditedConfig = true
        _uiState.update { it.copy(workerName = value.trim().lowercase()) }
    }

    fun updateD1DatabaseName(value: String) {
        hasUserEditedConfig = true
        _uiState.update { it.copy(d1DatabaseName = value.trim().lowercase()) }
    }

    fun setAllowUpdateExistingWorker(allow: Boolean) {
        _uiState.update { it.copy(allowUpdateExistingWorker = allow) }
    }

    fun toggleInstallPatSelection(credentialId: String) {
        hasUserEditedConfig = true
        _uiState.update { state ->
            val next = if (credentialId in state.selectedInstallPatIds) {
                state.selectedInstallPatIds - credentialId
            } else {
                state.selectedInstallPatIds + credentialId
            }
            val nextConfirmed = if (credentialId in next) {
                state.confirmedInstallPatRepos
            } else {
                state.confirmedInstallPatRepos - credentialId
            }
            state.copy(
                selectedInstallPatIds = next,
                confirmedInstallPatRepos = nextConfirmed,
            )
        }
    }

    fun toggleInstallPatRepoConfirmed(credentialId: String) {
        hasUserEditedConfig = true
        _uiState.update { state ->
            val next = if (credentialId in state.confirmedInstallPatRepos) {
                state.confirmedInstallPatRepos - credentialId
            } else {
                state.confirmedInstallPatRepos + credentialId
            }
            state.copy(confirmedInstallPatRepos = next)
        }
    }

    fun dismissBanner() {
        _uiState.update { it.copy(infoBanner = null, lastError = null) }
    }

    fun requestRemoveGateway(gateway: GatewayRegistration) {
        _uiState.update { it.copy(removeConfirmGateway = gateway, removePendingWarning = null) }
    }

    fun dismissRemoveDialog() {
        _uiState.update { it.copy(removeConfirmGateway = null, removePendingWarning = null) }
    }

    fun loadAccounts() {
        val credId = _uiState.value.selectedCredentialId ?: return
        if (_uiState.value.isLoadingAccounts) return
        viewModelScope.launch {
            _uiState.update { it.copy(isLoadingAccounts = true, lastError = null) }
            try {
                when (val res = orchestrator.fetchAccounts(credId)) {
                    is InstallationOrchestrator.AccountsFetchOutcome.Success -> {
                        _uiState.update { state ->
                            val picked = state.selectedAccountId
                                ?.takeIf { id -> res.accounts.any { it.accountId == id } }
                                ?: res.accounts.firstOrNull()?.accountId
                            state.copy(
                                isLoadingAccounts = false,
                                accounts = res.accounts,
                                selectedAccountId = picked,
                            )
                        }
                    }
                    is InstallationOrchestrator.AccountsFetchOutcome.Error -> {
                        _uiState.update {
                            it.copy(isLoadingAccounts = false, lastError = res.error)
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(
                        isLoadingAccounts = false,
                        lastError = unexpectedError(InstallationStep.CONNECT_ACCOUNT, e),
                    )
                }
            }
        }
    }

    fun startDeploy() {
        val state = _uiState.value
        val credId = state.selectedCredentialId ?: return
        if (state.isDeploying) return
        val confirmedRepos = buildConfirmedPatReposMap(state)
        val config = InstallationConfig(
            cloudflareCredentialId = credId,
            displayName = state.displayName.trim().ifEmpty { state.workerName },
            workerName = state.workerName.trim(),
            d1DatabaseName = state.d1DatabaseName.trim(),
            selectedAccountId = state.selectedAccountId,
            selectedPatCredentialIds = state.selectedInstallPatIds.toList(),
            confirmedPatRepos = confirmedRepos,
        )
        runInstall(
            config = config,
            resumeAttempt = null,
            rotateBootstrap = false,
            allowUpdate = state.allowUpdateExistingWorker,
        )
    }

    fun retryAttempt(rotateBootstrap: Boolean = false) {
        val state = _uiState.value
        val attempt = state.failedAttempt ?: return
        if (state.isDeploying) return
        val updatedConfig = attempt.config.copy(
            cloudflareCredentialId = state.selectedCredentialId ?: attempt.config.cloudflareCredentialId,
            displayName = state.displayName.trim().ifEmpty { attempt.config.displayName },
            workerName = state.workerName.trim().ifEmpty { attempt.config.workerName },
            d1DatabaseName = state.d1DatabaseName.trim().ifEmpty { attempt.config.d1DatabaseName },
            selectedAccountId = state.selectedAccountId ?: attempt.config.selectedAccountId,
            selectedPatCredentialIds = state.selectedInstallPatIds.toList(),
            confirmedPatRepos = buildConfirmedPatReposMap(state),
        )
        runInstall(
            config = updatedConfig,
            resumeAttempt = attempt,
            rotateBootstrap = rotateBootstrap,
            allowUpdate = state.allowUpdateExistingWorker || attempt.workerUploaded,
        )
    }

    fun discardFailedAttempt() {
        val attempt = _uiState.value.failedAttempt ?: return
        viewModelScope.launch {
            try {
                orchestrator.clearSessionSecrets(attempt.installationAttemptId)
                registrationStore.deleteAttempt(attempt.installationAttemptId)
                hasUserEditedConfig = false
                _uiState.update {
                    it.copy(
                        failedAttempt = null,
                        canRetryDirectly = false,
                        completedSteps = emptySet(),
                        activeStep = null,
                        activeStepMessage = null,
                        lastError = null,
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(lastError = unexpectedError(InstallationStep.CONNECT_ACCOUNT, e))
                }
            }
        }
    }

    fun verifyGateway(gatewayId: String) {
        if (_uiState.value.isVerifyingGatewayId != null) return
        viewModelScope.launch {
            _uiState.update { it.copy(isVerifyingGatewayId = gatewayId, infoBanner = null) }
            try {
                val svc = provisioningService
                val banner = if (svc != null) {
                    when (val outcome = svc.verifyGatewayOwnership(gatewayId)) {
                        is OwnershipVerificationOutcome.Verified -> "Gateway ownership and signed identity verified."
                        is OwnershipVerificationOutcome.Failed -> outcome.error.message
                    }
                } else {
                    orchestrator.verifyRegisteredGateway(gatewayId)
                    "Gateway health and signed identity checked."
                }
                val gateways = registrationStore.listRegistrations()
                _uiState.update {
                    it.copy(
                        isVerifyingGatewayId = null,
                        registeredGateways = gateways,
                        infoBanner = banner,
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(
                        isVerifyingGatewayId = null,
                        lastError = unexpectedError(InstallationStep.VERIFY_INSTALLATION, e),
                    )
                }
            }
        }
    }

    fun openProvisionDialog(gatewayId: String, replaceTarget: GatewayCredentialAssociation? = null) {
        val candidates = _uiState.value.githubCredentials.let { all ->
            if (replaceTarget != null) {
                all.filter { it.canonicalRepoId == replaceTarget.canonicalRepoId }
            } else {
                all
            }
        }
        _uiState.update {
            it.copy(
                provisionDialog = ProvisionDialogState(
                    gatewayId = gatewayId,
                    replaceTarget = replaceTarget,
                    selectedCredentialId = candidates.firstOrNull()?.id,
                    repoConfirmed = false,
                ),
            )
        }
    }

    fun selectProvisionCredential(credentialId: String) {
        _uiState.update { state ->
            state.copy(
                provisionDialog = state.provisionDialog?.copy(
                    selectedCredentialId = credentialId,
                    repoConfirmed = false,
                ),
            )
        }
    }

    fun setProvisionRepoConfirmed(confirmed: Boolean) {
        _uiState.update { state ->
            state.copy(
                provisionDialog = state.provisionDialog?.copy(repoConfirmed = confirmed),
            )
        }
    }

    fun dismissProvisionDialog() {
        _uiState.update { it.copy(provisionDialog = null) }
    }

    fun submitProvisionDialog() {
        val svc = provisioningService ?: return
        val dialog = _uiState.value.provisionDialog ?: return
        val selectedId = dialog.selectedCredentialId ?: return
        val meta = _uiState.value.githubCredentials.firstOrNull { it.id == selectedId } ?: return
        val confirmedRepo = dialog.replaceTarget?.canonicalRepoId
            ?: meta.canonicalRepoId
            ?: return
        if (!dialog.repoConfirmed) return

        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    provisionDialog = null,
                    provisioningBusyGatewayId = dialog.gatewayId,
                    infoBanner = null,
                )
            }
            try {
                val outcome = if (dialog.replaceTarget != null) {
                    svc.replaceCredential(
                        gatewayId = dialog.gatewayId,
                        targetCredentialId = dialog.replaceTarget.credentialId,
                        replacementCredentialId = selectedId,
                        confirmedCanonicalRepoId = confirmedRepo,
                    )
                } else {
                    svc.provisionCredential(
                        gatewayId = dialog.gatewayId,
                        credentialId = selectedId,
                        confirmedCanonicalRepoId = confirmedRepo,
                    )
                }
                val message = when (outcome) {
                    is ProvisioningOutcome.Succeeded -> if (dialog.replaceTarget != null) {
                        "Credential replaced (v${outcome.association.credentialVersion}); ${outcome.revokedGrants} prior grant(s) revoked."
                    } else {
                        "Credential provisioned to gateway."
                    }
                    is ProvisioningOutcome.Blocked -> outcome.error.message
                    is ProvisioningOutcome.PendingOfflineSync -> outcome.error.message
                    is ProvisioningOutcome.Failed -> outcome.error.message
                }
                reloadGatewayAssociations(dialog.gatewayId, message)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(
                        provisioningBusyGatewayId = null,
                        lastError = unexpectedError(InstallationStep.OPTIONAL_PAT_PROVISION, e),
                    )
                }
            }
        }
    }

    fun syncGatewayCredentials(gatewayId: String) {
        val svc = provisioningService ?: return
        if (_uiState.value.provisioningBusyGatewayId != null) return
        viewModelScope.launch {
            _uiState.update { it.copy(provisioningBusyGatewayId = gatewayId, infoBanner = null) }
            try {
                val result = svc.syncCredentialsFromGateway(gatewayId)
                val banner = result.error?.message ?: "Synced credentials from gateway."
                reloadGatewayAssociations(gatewayId, banner)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(
                        provisioningBusyGatewayId = null,
                        lastError = unexpectedError(InstallationStep.OPTIONAL_PAT_PROVISION, e),
                    )
                }
            }
        }
    }

    fun validateGatewayCredential(association: GatewayCredentialAssociation) {
        val svc = provisioningService ?: return
        if (_uiState.value.provisioningBusyGatewayId != null) return
        viewModelScope.launch {
            _uiState.update {
                it.copy(provisioningBusyGatewayId = association.gatewayId, infoBanner = null)
            }
            try {
                val outcome = svc.validateRemoteCredential(association.gatewayId, association.credentialId)
                val banner = when (outcome) {
                    is ProvisioningOutcome.Succeeded -> "Remote credential validation passed."
                    is ProvisioningOutcome.Blocked -> outcome.error.message
                    is ProvisioningOutcome.PendingOfflineSync -> outcome.error.message
                    is ProvisioningOutcome.Failed -> outcome.error.message
                }
                reloadGatewayAssociations(association.gatewayId, banner)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(
                        provisioningBusyGatewayId = null,
                        lastError = unexpectedError(InstallationStep.OPTIONAL_PAT_PROVISION, e),
                    )
                }
            }
        }
    }

    fun requestRevokeAssociation(association: GatewayCredentialAssociation) {
        _uiState.update { it.copy(revokeConfirmAssociation = association) }
    }

    fun dismissRevokeAssociationDialog() {
        _uiState.update { it.copy(revokeConfirmAssociation = null) }
    }

    fun confirmRevokeAssociation() {
        val svc = provisioningService ?: return
        val assoc = _uiState.value.revokeConfirmAssociation ?: return
        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    revokeConfirmAssociation = null,
                    provisioningBusyGatewayId = assoc.gatewayId,
                    infoBanner = null,
                )
            }
            try {
                val outcome = svc.revokeCredential(assoc.gatewayId, assoc.credentialId)
                val banner = when (outcome) {
                    is ProvisioningOutcome.Succeeded ->
                        "Credential revoked on gateway; ${outcome.revokedGrants} grant(s) revoked."
                    is ProvisioningOutcome.PendingOfflineSync ->
                        "Gateway unreachable — marked REVOCATION_PENDING_SYNC locally."
                    is ProvisioningOutcome.Blocked -> outcome.error.message
                    is ProvisioningOutcome.Failed -> outcome.error.message
                }
                reloadGatewayAssociations(assoc.gatewayId, banner)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(
                        provisioningBusyGatewayId = null,
                        lastError = unexpectedError(InstallationStep.OPTIONAL_PAT_PROVISION, e),
                    )
                }
            }
        }
    }

    fun retryPendingRevocations(gatewayId: String) {
        val svc = provisioningService ?: return
        if (_uiState.value.provisioningBusyGatewayId != null) return
        viewModelScope.launch {
            _uiState.update { it.copy(provisioningBusyGatewayId = gatewayId, infoBanner = null) }
            try {
                val outcomes = svc.retryPendingRevocations(gatewayId)
                val done = outcomes.count { it is ProvisioningOutcome.Succeeded }
                reloadGatewayAssociations(gatewayId, "Synced $done of ${outcomes.size} pending revocation(s).")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(
                        provisioningBusyGatewayId = null,
                        lastError = unexpectedError(InstallationStep.OPTIONAL_PAT_PROVISION, e),
                    )
                }
            }
        }
    }

    private suspend fun reloadGatewayAssociations(gatewayId: String, banner: String) {
        val updatedAssocs = registrationStore.listAssociations(gatewayId)
        val gateways = registrationStore.listRegistrations()
        _uiState.update { state ->
            state.copy(
                provisioningBusyGatewayId = null,
                registeredGateways = gateways,
                associationsByGateway = state.associationsByGateway + (gatewayId to updatedAssocs),
                infoBanner = banner,
            )
        }
    }

    fun confirmRemoveGateway(forceLocalRemoval: Boolean = false) {
        val target = _uiState.value.removeConfirmGateway ?: return
        viewModelScope.launch {
            try {
                val svc = provisioningService
                if (svc != null) {
                    when (val outcome = svc.decommissionGateway(target.gatewayId, forceLocalRemoval)) {
                        is DecommissionOutcome.PendingRevocations -> {
                            val assocs = registrationStore.listAssociations(target.gatewayId)
                            _uiState.update { state ->
                                state.copy(
                                    removePendingWarning = outcome,
                                    associationsByGateway = state.associationsByGateway + (target.gatewayId to assocs),
                                )
                            }
                        }
                        is DecommissionOutcome.Removed -> {
                            val gateways = registrationStore.listRegistrations()
                            _uiState.update { state ->
                                state.copy(
                                    removeConfirmGateway = null,
                                    removePendingWarning = null,
                                    registeredGateways = gateways,
                                    associationsByGateway = state.associationsByGateway - target.gatewayId,
                                    infoBanner = "Gateway removed locally (revoked: ${outcome.revokedCount}, pending: ${outcome.pendingCount}). Delete Worker '${outcome.workerName}' and D1 '${outcome.d1DatabaseName}' in Cloudflare Dashboard.",
                                )
                            }
                        }
                        DecommissionOutcome.NotFound -> {
                            _uiState.update {
                                it.copy(removeConfirmGateway = null, removePendingWarning = null)
                            }
                        }
                    }
                } else {
                    registrationStore.deleteRegistration(target.gatewayId)
                    val gateways = registrationStore.listRegistrations()
                    _uiState.update { state ->
                        state.copy(
                            removeConfirmGateway = null,
                            removePendingWarning = null,
                            registeredGateways = gateways,
                            associationsByGateway = state.associationsByGateway - target.gatewayId,
                            infoBanner = "Gateway removed locally. Delete Worker '${target.workerName}' and D1 '${target.d1DatabaseName}' in Cloudflare Dashboard.",
                        )
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(
                        removeConfirmGateway = null,
                        removePendingWarning = null,
                        lastError = unexpectedError(InstallationStep.COMPLETE, e),
                    )
                }
            }
        }
    }

    private fun runInstall(
        config: InstallationConfig,
        resumeAttempt: InstallationAttempt?,
        rotateBootstrap: Boolean,
        allowUpdate: Boolean,
    ) {
        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isDeploying = true,
                    lastError = null,
                    lastSucceeded = null,
                    infoBanner = null,
                    completedSteps = completedStepsFromAttempt(resumeAttempt),
                )
            }
            try {
                val outcome = orchestrator.install(
                    config = config,
                    resumeAttempt = resumeAttempt,
                    rotateBootstrapToken = rotateBootstrap,
                    allowUpdateExistingWorker = allowUpdate,
                    onProgress = { step, message ->
                        _uiState.update { state ->
                            val priorDone = InstallationStep.entries
                                .filter { it.order < step.order }
                                .toSet()
                            state.copy(
                                activeStep = step,
                                activeStepMessage = message,
                                completedSteps = state.completedSteps + priorDone,
                            )
                        }
                    },
                )
                val gateways = registrationStore.listRegistrations()
                val assocs = gateways.associate { gw ->
                    gw.gatewayId to registrationStore.listAssociations(gw.gatewayId)
                }
                when (outcome) {
                    is InstallationOutcome.Succeeded -> {
                        hasUserEditedConfig = false
                        _uiState.update {
                            it.copy(
                                isDeploying = false,
                                activeStep = null,
                                activeStepMessage = null,
                                completedSteps = InstallationStep.entries.toSet(),
                                failedAttempt = null,
                                canRetryDirectly = false,
                                lastError = null,
                                lastSucceeded = outcome,
                                registeredGateways = gateways,
                                associationsByGateway = assocs,
                            )
                        }
                    }
                    is InstallationOutcome.Failed -> {
                        _uiState.update {
                            it.copy(
                                isDeploying = false,
                                activeStep = null,
                                activeStepMessage = null,
                                completedSteps = completedStepsFromAttempt(outcome.attempt),
                                failedAttempt = outcome.attempt,
                                canRetryDirectly = computeCanRetryDirectly(outcome.attempt),
                                lastError = outcome.error,
                                registeredGateways = gateways,
                                associationsByGateway = assocs,
                            )
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(
                        isDeploying = false,
                        activeStep = null,
                        activeStepMessage = null,
                        lastError = unexpectedError(it.activeStep ?: InstallationStep.DEPLOY_RESOURCES, e),
                    )
                }
            }
        }
    }

    private fun computeCanRetryDirectly(attempt: InstallationAttempt?): Boolean =
        attempt?.let {
            !it.secretsUploaded ||
                it.registered ||
                orchestrator.canRetryRegistrationDirectly(it.installationAttemptId)
        } == true

    private fun buildConfirmedPatReposMap(state: RorgInstallUiState): Map<String, String> =
        buildMap {
            for (patId in state.selectedInstallPatIds) {
                if (patId in state.confirmedInstallPatRepos) {
                    val repo = state.githubCredentials.firstOrNull { it.id == patId }?.canonicalRepoId
                    if (!repo.isNullOrBlank()) {
                        put(patId, repo)
                    }
                }
            }
        }

    private fun unexpectedError(step: InstallationStep, e: Exception): InstallationError =
        InstallationError(
            kind = InstallationErrorKind.UNEXPECTED,
            step = step,
            message = e.message?.takeIf { it.isNotBlank() } ?: "Unexpected local storage or Keystore error.",
            retryable = true,
        )

    private fun completedStepsFromAttempt(attempt: InstallationAttempt?): Set<InstallationStep> {
        val last = attempt?.lastCompletedStep ?: return emptySet()
        return InstallationStep.entries.filter { it.order <= last.order }.toSet()
    }
}
