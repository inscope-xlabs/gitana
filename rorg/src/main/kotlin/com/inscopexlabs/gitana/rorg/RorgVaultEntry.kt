package com.inscopexlabs.gitana.rorg

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewmodel.compose.viewModel
import com.inscopexlabs.gitana.rorg.install.store.GatewayRegistrationStore
import com.inscopexlabs.gitana.rorg.provision.CredentialProvisioningService
import com.inscopexlabs.gitana.rorg.repo.CredentialRepository
import com.inscopexlabs.gitana.rorg.store.CredentialStore
import com.inscopexlabs.gitana.rorg.ui.CredentialVaultScreen
import com.inscopexlabs.gitana.rorg.ui.CredentialVaultViewModel

/**
 * Public entry point for embedding the RORG Credential Vault inside a host
 * application. The host is expected to already hold the INTERNET permission.
 */
@Composable
fun RorgVaultEntry(
    repository: CredentialRepository? = null,
    provisioningService: CredentialProvisioningService? = null,
) {
    val vm: CredentialVaultViewModel = if (repository != null) {
        viewModel(factory = VaultVmFactory(repository, provisioningService))
    } else {
        // Default path: build encrypted stores against the application context.
        val appContext = LocalContext.current.applicationContext
        val deps = remember(appContext) {
            val credStore = CredentialStore(appContext)
            val regStore = GatewayRegistrationStore(appContext)
            val repo = CredentialRepository(credStore)
            val prov = provisioningService ?: CredentialProvisioningService(credStore, regStore)
            repo to prov
        }
        viewModel(factory = VaultVmFactory(deps.first, deps.second))
    }
    CredentialVaultScreen(viewModel = vm)
}

private class VaultVmFactory(
    private val repo: CredentialRepository,
    private val provisioningService: CredentialProvisioningService?,
) : ViewModelProvider.Factory {
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
        @Suppress("UNCHECKED_CAST")
        return CredentialVaultViewModel(repo, provisioningService) as T
    }
}
