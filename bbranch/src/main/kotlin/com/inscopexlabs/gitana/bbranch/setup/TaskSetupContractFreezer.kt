package com.inscopexlabs.gitana.bbranch.setup

import com.inscopexlabs.gitana.bbranch.contract.Btc13Mapper
import com.inscopexlabs.gitana.bbranch.contract.BuildBranchContract
import com.inscopexlabs.gitana.bbranch.contract.BuildTaskContract
import com.inscopexlabs.gitana.bbranch.contract.ContractBlock
import com.inscopexlabs.gitana.bbranch.contract.Json
import com.inscopexlabs.gitana.bbranch.contract.asObject
import com.inscopexlabs.gitana.bbranch.contract.obj
import com.inscopexlabs.gitana.bbranch.contract.string
import com.inscopexlabs.gitana.bbranch.github.BBranchGitHubPort
import com.inscopexlabs.gitana.bbranch.github.GitHubProviderException
import com.inscopexlabs.gitana.bbranch.github.GitHubTokenSource
import com.inscopexlabs.gitana.bbranch.model.RepositoryRef
import com.inscopexlabs.gitana.bbranch.v31.github.GitHubOperatorIdentityVerifier
import java.time.Instant

internal sealed interface FreezeResult {
    data class Frozen(val json: String) : FreezeResult
    data class Failed(val failure: SetupFailure) : FreezeResult
}

/**
 * Builds task contracts from wizard state and freezes them into BTC 1.3 JSON.
 */
internal class TaskSetupContractFreezer(
    private val gitHub: BBranchGitHubPort,
    private val tokenSource: GitHubTokenSource,
    private val clock: () -> Long,
) {

    fun currentContract(state: TaskSetupUiState): BuildTaskContract {
        val headSha = if (state.isEditingProvisioned && state.editingBaseSha.isNotBlank()) {
            state.editingBaseSha
        } else {
            state.access?.headSha?.takeIf { it.isNotBlank() }
                ?: state.provisioned?.baseCommitSha.orEmpty()
        }
        val branchOverride = state.editingBranch.takeIf { state.isEditingProvisioned && it.isNotBlank() }
        return buildContractFor(
            draft = state.draft,
            published = state.published,
            headSha = headSha,
            branchOverride = branchOverride,
        )
    }

    fun buildContractFor(
        draft: TaskSetupDraft,
        published: PublishedContract?,
        headSha: String,
        frozenJsonOverride: String? = null,
        branchOverride: String? = null,
    ): BuildTaskContract {
        val built = TaskSetupContractBuilder.build(
            draft = draft,
            executionId = draft.executionId,
            branch = branchOverride ?: ("bbranch/" + draft.id),
            baseRevision = headSha,
        )
        val frozen = published
            ?.takeIf {
                draft.publishedDigest != null &&
                    it.taskId == draft.id &&
                    it.digest == draft.publishedDigest
            }
            ?.contractJson
            ?.takeIf(::isBtc13)
            ?: frozenJsonOverride?.takeIf(::isBtc13)
            ?: return built
        val base = extractBaseSha(frozen)
        return built.copy(
            contract = ContractBlock(version = "1.3"),
            repository = if (base.isNotBlank()) built.repository.copy(baseRevision = base) else built.repository,
            frozenJson = frozen,
        )
    }

    fun isBtc13(text: String): Boolean =
        runCatching { Json.parse(text).asObject()?.obj("contract")?.string("version") == "1.3" }
            .getOrDefault(false)

    fun extractBaseSha(frozenJson: String): String =
        runCatching { Json.parse(frozenJson).asObject()?.obj("repository")?.string("base_sha") }
            .getOrNull()
            .orEmpty()

    fun extractCreatedBy(frozenJson: String): String =
        runCatching { Json.parse(frozenJson).asObject()?.obj("contract")?.string("created_by") }
            .getOrNull()
            .orEmpty()

    suspend fun freezeAsBtc13(contract: BuildTaskContract): FreezeResult {
        val token = tokenSource.currentToken().orEmpty()
        val operator = GitHubOperatorIdentityVerifier(gitHub).verify(token).getOrNull()
            ?: return FreezeResult.Failed(
                SetupFailure(
                    "OPERATOR_NOT_VERIFIED",
                    "The operator could not be verified with GitHub, so the contract is not frozen. Check the connection and try again.",
                ),
            )
        val base = if (GIT_SHA.matches(contract.repository.baseRevision)) {
            contract.repository.baseRevision
        } else {
            val parts = contract.repository.repository.split("/")
            val head = if (parts.size == 2) {
                runCatching { gitHub.readRepository(RepositoryRef(parts[0], parts[1])).headSha }.getOrNull()
            } else {
                null
            }
            if (head == null || !GIT_SHA.matches(head)) {
                return FreezeResult.Failed(
                    SetupFailure(
                        "BASE_NOT_RESOLVED",
                        "The base commit of the repository could not be read, so the contract is not frozen. Check the connection and try again.",
                    ),
                )
            }
            head
        }
        val frozenInput = contract.copy(repository = contract.repository.copy(baseRevision = base))
        val draft = Btc13Mapper.toBtc13(frozenInput, operator.subject, Instant.ofEpochMilli(clock()))
        val document = draft.document
            ?: return FreezeResult.Failed(
                SetupFailure("CONTRACT_NOT_PUBLISHED", draft.refusals.joinToString(" ")),
            )
        val problems = BuildBranchContract.fromBtc13(document).validate()
        if (problems.isNotEmpty()) {
            return FreezeResult.Failed(
                SetupFailure(
                    "CONTRACT_INVALID",
                    "The contract is not valid as BTC 1.3: " +
                        problems.joinToString("; ") { it.field + " " + it.message },
                ),
            )
        }
        return FreezeResult.Frozen(Json.write(document))
    }

    companion object {
        private val GIT_SHA = Regex("^[0-9a-f]{40}([0-9a-f]{24})?$")

        fun findAuthenticationFailure(throwable: Throwable): GitHubProviderException? {
            var current: Throwable? = throwable
            while (current != null) {
                if (current is GitHubProviderException && current.isAuthenticationFailure) {
                    return current
                }
                current = current.cause
            }
            return null
        }
    }
}
