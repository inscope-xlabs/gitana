package com.inscopexlabs.gitana.rorg.install.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.inscopexlabs.gitana.rorg.install.InstallationOrchestrator
import com.inscopexlabs.gitana.rorg.install.model.CloudflareAccountInfo
import com.inscopexlabs.gitana.rorg.install.model.GatewayRegistration
import com.inscopexlabs.gitana.rorg.install.model.InstallationAttempt
import com.inscopexlabs.gitana.rorg.install.model.InstallationConfig
import com.inscopexlabs.gitana.rorg.install.model.InstallationError
import com.inscopexlabs.gitana.rorg.install.model.InstallationOutcome
import com.inscopexlabs.gitana.rorg.install.model.InstallationStep
import com.inscopexlabs.gitana.rorg.install.store.GatewayRegistrationStore
import com.inscopexlabs.gitana.rorg.model.CredentialKind
import com.inscopexlabs.gitana.rorg.model.CredentialMetadata
import com.inscopexlabs.gitana.rorg.provision.CredentialProvisioningService
import com.inscopexlabs.gitana.rorg.provision.model.GatewayCredentialAssociation
import com.inscopexlabs.gitana.rorg.provision.model.OwnershipVerificationOutcome
import com.inscopexlabs.gitana.rorg.provision.model.ProvisioningOutcome
import com.inscopexlabs.gitana.rorg.repo.CredentialRepository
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
 * State container for the Phase 4 RORG Gateway Installation Wizard (`P4.5`).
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
)

class RorgInstallViewModel(
    private val credentialRepository: CredentialRepository,
    private val registrationStore: GatewayRegistrationStore,
    private val orchestrator: InstallationOrchestrator,
    private val provisioningService: CredentialProvisioningService? = null,
    private val clock: () -> Long = System::currentTimeMillis,
) : ViewModel() {

    private val _uiState = MutableStateFlow(RorgInstallUiState())
    val uiState: StateFlow<RorgInstallUiState> = _uiState.asStateFlow()

    init {
        refresh()
    }

    override fun onCleared() {
        orchestrator.clearSessionSecrets()
        super.onCleared()
    }

    fun refresh() {
        viewModelScope.launch {
            _uiState.update { it.copy(loading = true) }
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
                val selectedCred = state.selectedCredentialId
                    ?.takeIf { id -> cfTokens.any { it.id == id } }
                    ?: pendingAttempt?.config?.cloudflareCredentialId?.takeIf { id -> cfTokens.any { it.id == id } }
                    ?: cfTokens.firstOrNull()?.id

                state.copy(
                    loading = false,
                    cloudflareCredentials = cfTokens,
                    githubCredentials = ghTokens,
                    selectedCredentialId = selectedCred,
                    displayName = pendingAttempt?.config?.displayName ?: state.displayName,
                    workerName = pendingAttempt?.config?.workerName ?: state.workerName,
                    d1DatabaseName = pendingAttempt?.config?.d1DatabaseName ?: state.d1DatabaseName,
                    selectedAccountId = pendingAttempt?.accountId ?: state.selectedAccountId,
                    failedAttempt = pendingAttempt,
                    canRetryDirectly = pendingAttempt?.let {
                        !it.secretsUploaded || orchestrator.canRetryRegistrationDirectly(it.installationAttemptId)
                    } == true,
                    completedSteps = completedStepsFromAttempt(pendingAttempt),
                    lastError = pendingAttempt?.error,
                    registeredGateways = gateways,
                    associationsByGateway = associationsByGw,
                )
            }
        }
    }

    fun selectCredential(credentialId: String) {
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
        _uiState.update { it.copy(selectedAccountId = accountId) }
    }

    fun updateDisplayName(value: String) {
        _uiState.update { it.copy(displayName = value) }
    }

    fun updateWorkerName(value: String) {
        _uiState.update { it.copy(workerName = value.trim().lowercase()) }
    }

    fun updateD1DatabaseName(value: String) {
        _uiState.update { it.copy(d1DatabaseName = value.trim().lowercase()) }
    }

    fun setAllowUpdateExistingWorker(allow: Boolean) {
        _uiState.update { it.copy(allowUpdateExistingWorker = allow) }
    }

    fun dismissBanner() {
        _uiState.update { it.copy(infoBanner = null, lastError = null) }
    }

    fun requestRemoveGateway(gateway: GatewayRegistration) {
        _uiState.update { it.copy(removeConfirmGateway = gateway) }
    }

    fun dismissRemoveDialog() {
        _uiState.update { it.copy(removeConfirmGateway = null) }
    }

    fun loadAccounts() {
        val credId = _uiState.value.selectedCredentialId ?: return
        if (_uiState.value.isLoadingAccounts) return
        viewModelScope.launch {
            _uiState.update { it.copy(isLoadingAccounts = true, lastError = null) }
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
        }
    }

    fun startDeploy() {
        val state = _uiState.value
        val credId = state.selectedCredentialId ?: return
        if (state.isDeploying) return
        val config = InstallationConfig(
            cloudflareCredentialId = credId,
            displayName = state.displayName.trim().ifEmpty { state.workerName },
            workerName = state.workerName.trim(),
            d1DatabaseName = state.d1DatabaseName.trim(),
            selectedAccountId = state.selectedAccountId,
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
            orchestrator.clearSessionSecrets(attempt.installationAttemptId)
            registrationStore.deleteAttempt(attempt.installationAttemptId)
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
        }
    }

    fun verifyGateway(gatewayId: String) {
        if (_uiState.value.isVerifyingGatewayId != null) return
        viewModelScope.launch {
            _uiState.update { it.copy(isVerifyingGatewayId = gatewayId, infoBanner = null) }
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
        }
    }

    fun syncGatewayCredentials(gatewayId: String) {
        val svc = provisioningService ?: return
        if (_uiState.value.provisioningBusyGatewayId != null) return
        viewModelScope.launch {
            _uiState.update { it.copy(provisioningBusyGatewayId = gatewayId, infoBanner = null) }
            val result = svc.syncCredentialsFromGateway(gatewayId)
            val banner = result.error?.message ?: "Synced credentials from gateway."
            reloadGatewayAssociations(gatewayId, banner)
        }
    }

    fun validateGatewayCredential(association: GatewayCredentialAssociation) {
        val svc = provisioningService ?: return
        if (_uiState.value.provisioningBusyGatewayId != null) return
        viewModelScope.launch {
            _uiState.update {
                it.copy(provisioningBusyGatewayId = association.gatewayId, infoBanner = null)
            }
            val outcome = svc.validateRemoteCredential(association.gatewayId, association.credentialId)
            val banner = when (outcome) {
                is ProvisioningOutcome.Succeeded -> "Remote credential validation passed."
                is ProvisioningOutcome.Blocked -> outcome.error.message
                is ProvisioningOutcome.PendingOfflineSync -> outcome.error.message
                is ProvisioningOutcome.Failed -> outcome.error.message
            }
            reloadGatewayAssociations(association.gatewayId, banner)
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
        }
    }

    fun retryPendingRevocations(gatewayId: String) {
        val svc = provisioningService ?: return
        if (_uiState.value.provisioningBusyGatewayId != null) return
        viewModelScope.launch {
            _uiState.update { it.copy(provisioningBusyGatewayId = gatewayId, infoBanner = null) }
            val outcomes = svc.retryPendingRevocations(gatewayId)
            val done = outcomes.count { it is ProvisioningOutcome.Succeeded }
            reloadGatewayAssociations(gatewayId, "Synced $done of ${outcomes.size} pending revocation(s).")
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

    fun confirmRemoveGateway() {
        val target = _uiState.value.removeConfirmGateway ?: return
        viewModelScope.launch {
            registrationStore.deleteRegistration(target.gatewayId)
            val gateways = registrationStore.listRegistrations()
            _uiState.update { state ->
                state.copy(
                    removeConfirmGateway = null,
                    registeredGateways = gateways,
                    associationsByGateway = state.associationsByGateway - target.gatewayId,
                    infoBanner = "Gateway removed locally.",
                )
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
            when (outcome) {
                is InstallationOutcome.Succeeded -> {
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
                            canRetryDirectly = !outcome.attempt.secretsUploaded ||
                                orchestrator.canRetryRegistrationDirectly(outcome.attempt.installationAttemptId),
                            lastError = outcome.error,
                            registeredGateways = gateways,
                        )
                    }
                }
            }
        }
    }

    private fun completedStepsFromAttempt(attempt: InstallationAttempt?): Set<InstallationStep> {
        val last = attempt?.lastCompletedStep ?: return emptySet()
        return InstallationStep.entries.filter { it.order <= last.order }.toSet()
    }
}
