package com.inscopexlabs.gitana.bbranch.setup

import com.inscopexlabs.gitana.bbranch.github.BBranchGitHubPort
import com.inscopexlabs.gitana.bbranch.github.CredentialPersistence
import com.inscopexlabs.gitana.bbranch.github.CredentialStatus
import com.inscopexlabs.gitana.bbranch.github.GitHubTokenSource
import com.inscopexlabs.gitana.bbranch.github.RepositoryAccess
import com.inscopexlabs.gitana.bbranch.model.RepositoryRef

internal data class ConnectionCheckOutcome(
    val uploadedBy: String = "",
    val access: RepositoryAccess? = null,
    val notice: SetupNotice? = null,
    val failure: SetupFailure? = null,
)

/**
 * Handles repository access checks and repository history persistence for the setup wizard.
 */
internal class TaskSetupRepositoryService(
    private val repositoryHistory: RepositoryHistoryStore?,
    private val gitHub: BBranchGitHubPort,
    private val tokenSource: GitHubTokenSource,
    private val credentialPersistence: CredentialPersistence,
) {

    suspend fun loadHistorySnapshot(): RepositoryHistorySnapshot {
        val store = repositoryHistory
            ?: return RepositoryHistorySnapshot(emptyList(), RepositoryHistoryStatus.EMPTY, null)
        return when (val result = store.load()) {
            is RepositoryHistoryLoad.Success -> RepositoryHistorySnapshot(
                entries = result.entries,
                status = if (result.entries.isEmpty()) RepositoryHistoryStatus.EMPTY else RepositoryHistoryStatus.OK,
                errorMessage = null,
            )
            is RepositoryHistoryLoad.NotFound -> RepositoryHistorySnapshot(
                emptyList(),
                RepositoryHistoryStatus.EMPTY,
                null,
            )
            is RepositoryHistoryLoad.Corrupt -> RepositoryHistorySnapshot(
                emptyList(),
                RepositoryHistoryStatus.CORRUPT,
                result.message,
            )
            is RepositoryHistoryLoad.UnsupportedVersion -> RepositoryHistorySnapshot(
                emptyList(),
                RepositoryHistoryStatus.UNSUPPORTED,
                result.message,
            )
            is RepositoryHistoryLoad.IoError -> RepositoryHistorySnapshot(
                emptyList(),
                RepositoryHistoryStatus.IO_ERROR,
                result.message,
            )
        }
    }

    suspend fun recordRepository(draft: TaskSetupDraft): SetupFailure? {
        val store = repositoryHistory ?: return null
        val reference = draft.repositoryRef ?: return null
        return runCatching { store.record(reference.first + "/" + reference.second) }
            .exceptionOrNull()
            ?.let { failure ->
                SetupFailure(
                    "HISTORY_NOT_SAVED",
                    "The repository could not be remembered: " + failure.message,
                )
            }
    }

    suspend fun deleteHistoryEntry(repository: String): SetupFailure? {
        val store = repositoryHistory ?: return null
        return runCatching { store.delete(repository) }
            .exceptionOrNull()
            ?.let { failure ->
                SetupFailure(
                    "HISTORY_NOT_DELETED",
                    "The repository could not be removed from the history: " + failure.message,
                )
            }
    }

    suspend fun testConnection(reference: Pair<String, String>): ConnectionCheckOutcome {
        credentialPersistence.awaitLoaded()
        if (credentialPersistence.status.value == CredentialStatus.LOADING &&
            tokenSource.currentToken().isNullOrBlank()
        ) {
            return ConnectionCheckOutcome(
                failure = SetupFailure(
                    code = "CREDENTIAL_LOADING",
                    message = "Saved GitHub credential is still loading. Try again in a moment.",
                    retryable = true,
                ),
            )
        }
        val access = runCatching { gitHub.checkAccess(RepositoryRef(reference.first, reference.second)) }
        val exception = access.exceptionOrNull()
        val authFailure = exception?.let(TaskSetupContractFreezer::findAuthenticationFailure)
        if (authFailure != null) {
            credentialPersistence.markRejectedByGitHub(authFailure.message)
        }
        val identityName = if (access.isSuccess) {
            credentialPersistence.clearRejectedState()
            runCatching { gitHub.readAuthenticatedUser() }.getOrDefault("")
        } else {
            ""
        }
        return ConnectionCheckOutcome(
            uploadedBy = identityName,
            access = access.getOrNull(),
            notice = if (access.isSuccess) SetupNotice.CONNECTION_CHECKED else null,
            failure = when {
                authFailure != null -> SetupFailure(
                    code = "GITHUB_AUTH_FAILED",
                    message = authFailure.message,
                    retryable = false,
                )
                exception != null -> SetupFailure(
                    code = "CONNECTION_FAILED",
                    message = "The repository could not be reached: " + exception.message,
                )
                else -> null
            },
        )
    }
}
