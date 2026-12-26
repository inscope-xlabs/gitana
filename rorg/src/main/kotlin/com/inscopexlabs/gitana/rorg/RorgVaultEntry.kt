package com.inscopexlabs.gitana.rorg

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewmodel.compose.viewModel
import com.inscopexlabs.gitana.rorg.repo.CredentialRepository
import com.inscopexlabs.gitana.rorg.store.CredentialStore
import com.inscopexlabs.gitana.rorg.ui.CredentialVaultScreen
import com.inscopexlabs.gitana.rorg.ui.CredentialVaultViewModel

/**
 * Public entry point for embedding the RORG Credential Vault inside a host
 * application. The host is expected to already hold the INTERNET permission.
 *
 * Example usage from a host Activity:
 *
 *     setContent { RorgVaultEntry() }
 *
 * The host can also supply its own [CredentialRepository] (e.g. for tests or
 * DI), in which case a ViewModel factory is created around it.
 */
@Composable
fun RorgVaultEntry(
    repository: CredentialRepository? = null,
) {
    val vm: CredentialVaultViewModel = if (repository != null) {
        viewModel(factory = VaultVmFactory(repository))
    } else {
        // Default path: build the encrypted store against the application context.
        val appContext = LocalContext.current.applicationContext
        val defaultRepo = remember(appContext) {
            CredentialRepository(CredentialStore(appContext))
        }
        viewModel(factory = VaultVmFactory(defaultRepo))
    }
    CredentialVaultScreen(viewModel = vm)
}

private class VaultVmFactory(
    private val repo: CredentialRepository,
) : ViewModelProvider.Factory {
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
        @Suppress("UNCHECKED_CAST")
        return CredentialVaultViewModel(repo) as T
    }
}
