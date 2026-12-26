package com.inscopexlabs.gitana.rorg

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewmodel.compose.viewModel
import com.inscopexlabs.gitana.rorg.install.InstallationOrchestrator
import com.inscopexlabs.gitana.rorg.install.cloudflare.WorkerBundleLoader
import com.inscopexlabs.gitana.rorg.install.store.GatewayRegistrationStore
import com.inscopexlabs.gitana.rorg.install.ui.RorgInstallScreen
import com.inscopexlabs.gitana.rorg.install.ui.RorgInstallViewModel
import com.inscopexlabs.gitana.rorg.provision.CredentialProvisioningService
import com.inscopexlabs.gitana.rorg.repo.CredentialRepository
import com.inscopexlabs.gitana.rorg.store.CredentialStore

/**
 * Public entry point for embedding the Phase 4–5 RORG Gateway Installer and
 * Credential Provisioning screen inside a host application, mirroring [RorgVaultEntry].
 */
@Composable
fun RorgInstallEntry(
    onOpenVault: (() -> Unit)? = null,
    credentialRepository: CredentialRepository? = null,
    registrationStore: GatewayRegistrationStore? = null,
    orchestrator: InstallationOrchestrator? = null,
    provisioningService: CredentialProvisioningService? = null,
) {
    val appContext = LocalContext.current.applicationContext
    val resolvedCredStore = remember(appContext) { CredentialStore(appContext) }
    val resolvedCredRepo = remember(appContext, credentialRepository) {
        credentialRepository ?: CredentialRepository(resolvedCredStore)
    }
    val resolvedRegStore = remember(appContext, registrationStore) {
        registrationStore ?: GatewayRegistrationStore(appContext)
    }
    val resolvedOrchestrator = remember(appContext, orchestrator, resolvedCredStore, resolvedRegStore) {
        orchestrator ?: InstallationOrchestrator(
            credentialStore = resolvedCredStore,
            registrationStore = resolvedRegStore,
            bundleLoader = WorkerBundleLoader(appContext),
        )
    }
    val resolvedProvisioningService = remember(
        appContext,
        provisioningService,
        resolvedCredStore,
        resolvedRegStore,
    ) {
        provisioningService ?: CredentialProvisioningService(
            credentialStore = resolvedCredStore,
            registrationStore = resolvedRegStore,
        )
    }
    val vm: RorgInstallViewModel = viewModel(
        factory = InstallVmFactory(
            credentialRepository = resolvedCredRepo,
            registrationStore = resolvedRegStore,
            orchestrator = resolvedOrchestrator,
            provisioningService = resolvedProvisioningService,
        ),
    )
    RorgInstallScreen(
        viewModel = vm,
        onOpenVault = onOpenVault,
    )
}

private class InstallVmFactory(
    private val credentialRepository: CredentialRepository,
    private val registrationStore: GatewayRegistrationStore,
    private val orchestrator: InstallationOrchestrator,
    private val provisioningService: CredentialProvisioningService,
) : ViewModelProvider.Factory {
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
        @Suppress("UNCHECKED_CAST")
        return RorgInstallViewModel(
            credentialRepository = credentialRepository,
            registrationStore = registrationStore,
            orchestrator = orchestrator,
            provisioningService = provisioningService,
        ) as T
    }
}
