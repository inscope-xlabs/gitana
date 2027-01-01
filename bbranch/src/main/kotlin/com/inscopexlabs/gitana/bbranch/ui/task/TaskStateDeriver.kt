package com.inscopexlabs.gitana.bbranch.ui.task

import com.inscopexlabs.gitana.bbranch.application.PilotTaskPhase
import com.inscopexlabs.gitana.bbranch.application.ProvisionedTaskRecord
import com.inscopexlabs.gitana.bbranch.application.derivePilotPhase
import com.inscopexlabs.gitana.bbranch.application.deriveStatusLabel
import com.inscopexlabs.gitana.bbranch.contract.BuildTaskContract
import com.inscopexlabs.gitana.bbranch.contract.Deliverable
import com.inscopexlabs.gitana.bbranch.contract.DeliveryBlock
import com.inscopexlabs.gitana.bbranch.contract.Json
import com.inscopexlabs.gitana.bbranch.contract.PolicyBlock
import com.inscopexlabs.gitana.bbranch.contract.RepositoryBlock
import com.inscopexlabs.gitana.bbranch.contract.TaskBlock
import com.inscopexlabs.gitana.bbranch.contract.Transport
import com.inscopexlabs.gitana.bbranch.contract.TransportBlock
import com.inscopexlabs.gitana.bbranch.contract.asObject
import com.inscopexlabs.gitana.bbranch.contract.obj
import com.inscopexlabs.gitana.bbranch.contract.sha256Hex
import com.inscopexlabs.gitana.bbranch.contract.string
import com.inscopexlabs.gitana.bbranch.delivery.Attestation
import com.inscopexlabs.gitana.bbranch.github.GitHubProviderException
import com.inscopexlabs.gitana.bbranch.state.DeliveryState
import com.inscopexlabs.gitana.bbranch.state.ExecutionState
import com.inscopexlabs.gitana.bbranch.state.PatchDeliveryStatus

/**
 * Pure contract reconstruction, derived state computation, attestation building,
 * and authentication failure inspection helpers for [TaskViewModel].
 */
internal object TaskStateDeriver {

    fun withDerived(candidate: TaskUiState): TaskUiState {
        val archiveVerified = candidate.archiveVerification?.verified
            ?: if (candidate.archive == null) false else null
        val nextPhase = derivePilotPhase(
            provisioned = candidate.provisioned,
            taskState = candidate.taskState,
            commitSha = candidate.commitSha,
            deliveryText = candidate.deliveryText,
            patchText = candidate.patchText,
            archiveVerified = archiveVerified,
            aborted = candidate.taskPhase == PilotTaskPhase.ABORTED,
        )
        val nextLabel = deriveStatusLabel(
            phase = nextPhase,
            provisioned = candidate.provisioned,
            taskState = candidate.taskState,
            commitSha = candidate.commitSha,
            deliveryText = candidate.deliveryText,
            patchText = candidate.patchText,
        )
        return candidate.copy(
            taskPhase = nextPhase,
            taskStatusLabel = nextLabel,
            primaryAction = derivePrimaryAction(candidate),
        )
    }

    fun derivePrimaryAction(state: TaskUiState): TaskPrimaryAction? {
        if (state.provisioned == null || state.notFound) return null
        val archiveVerified = state.archiveVerification?.verified == true ||
            state.taskState.execution == ExecutionState.COMPLETED ||
            state.taskState.patchStatus == PatchDeliveryStatus.ARTIFACTS_VERIFIED
        if (archiveVerified) return null

        val isCommitted = state.commitSha.isNotBlank() ||
            state.taskState.delivery == DeliveryState.DELIVERED ||
            state.taskState.patchStatus == PatchDeliveryStatus.PATCH_COMMITTED
        if (isCommitted) return TaskPrimaryAction.COLLECT_FILES

        val transport = activeTransportFor(state)
        val checkPassed = if (transport == Transport.UNIFIED_DIFF_V1) {
            state.admittedPatch != null
        } else {
            state.deliveryOutcome?.accepted == true
        }
        if (checkPassed) return TaskPrimaryAction.COMMIT

        val deliveryEntered = if (transport == Transport.UNIFIED_DIFF_V1) {
            state.patchText.isNotBlank()
        } else {
            state.deliveryText.isNotBlank()
        }
        if (deliveryEntered) return TaskPrimaryAction.CHECK_DELIVERY

        return TaskPrimaryAction.COPY_HANDOFF
    }

    fun activeTransportFor(
        contract: BuildTaskContract?,
        selectedTransport: String?,
    ): String {
        val allowed = contract?.delivery?.transport?.allowed.orEmpty()
        val preferred = contract?.delivery?.transport?.preferred.orEmpty()
        return when {
            selectedTransport != null && (allowed.isEmpty() || allowed.contains(selectedTransport)) -> selectedTransport
            preferred == Transport.UNIFIED_DIFF_V1 && allowed.contains(Transport.UNIFIED_DIFF_V1) ->
                Transport.UNIFIED_DIFF_V1
            allowed.contains(Transport.STRUCTURED_TEXT_V1) -> Transport.STRUCTURED_TEXT_V1
            allowed.contains(Transport.UNIFIED_DIFF_V1) -> Transport.UNIFIED_DIFF_V1
            preferred.isNotBlank() -> preferred
            else -> Transport.STRUCTURED_TEXT_V1
        }
    }

    fun activeTransportFor(state: TaskUiState): String =
        activeTransportFor(state.contract, state.selectedTransport)

    fun buildContractFromRecord(record: ProvisionedTaskRecord): BuildTaskContract {
        val frozenJson = record.frozenContractJson?.takeIf { it.isNotBlank() }
        if (frozenJson != null) {
            val parsed = BuildTaskContract.parse(frozenJson).contract
            if (parsed != null) {
                val baseSha = runCatching {
                    Json.parse(frozenJson).asObject()?.obj("repository")?.string("base_sha")
                }.getOrNull()?.takeIf { it.isNotBlank() }
                    ?: parsed.repository.baseRevision.ifBlank { record.provisioned.baseCommitSha }
                return parsed.copy(
                    repository = parsed.repository.copy(
                        baseRevision = baseSha,
                        branch = parsed.repository.branch.ifBlank { record.provisioned.branch },
                        repository = parsed.repository.repository.ifBlank { record.provisioned.repository },
                    ),
                    frozenJson = frozenJson,
                )
            }
        }
        val provisioned = record.provisioned
        return BuildTaskContract(
            task = TaskBlock(
                taskId = provisioned.taskId,
                executionId = provisioned.executionId,
                attempt = 1,
                title = provisioned.title,
                objective = provisioned.title,
                successCriteria = emptyList(),
            ),
            repository = RepositoryBlock(
                provider = "github",
                repository = provisioned.repository,
                branch = provisioned.branch,
                baseRevision = provisioned.baseCommitSha,
                templateRevision = provisioned.templateRevision,
            ),
            policy = PolicyBlock(
                approvedWritePaths = emptyList(),
                deniedPaths = PolicyBlock.DEFAULT_DENIED_PATHS,
            ),
            delivery = DeliveryBlock(
                transport = TransportBlock(
                    allowed = listOf(Transport.STRUCTURED_TEXT_V1),
                    preferred = Transport.STRUCTURED_TEXT_V1,
                ),
                requiredArtifacts = provisioned.deliverables.map { item ->
                    Deliverable(
                        path = item.path,
                        required = item.required,
                        mediaType = item.mediaType.takeIf { it.isNotBlank() },
                    )
                },
            ),
        )
    }

    fun buildAttestation(
        contract: BuildTaskContract,
        deliveryText: String,
        uploadedBy: String,
    ): Attestation {
        val transport = contract.delivery.transport.preferred.ifEmpty { Transport.STRUCTURED_TEXT_V1 }
        val reason = if (contract.delivery.transport.allowed.size == 1) {
            "The operator answered that the agent can only reply with text."
        } else {
            "The operator answered that the agent can run git and push to GitHub."
        }
        val agentLine = deliveryText.lines().firstOrNull { it.trim().startsWith("agent_id:") }
        val agentId = agentLine?.substringAfter(":")?.trim()?.takeIf { it.isNotEmpty() } ?: "unknown"
        return Attestation(
            transport = transport,
            agentId = agentId,
            envelopeDigest = deliveryDigest(deliveryText),
            contractDigest = contract.digest(),
            uploadedBy = uploadedBy,
            capabilityReason = reason,
        )
    }

    fun deliveryDigest(deliveryText: String): String =
        sha256Hex(deliveryText.toByteArray(Charsets.UTF_8))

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
