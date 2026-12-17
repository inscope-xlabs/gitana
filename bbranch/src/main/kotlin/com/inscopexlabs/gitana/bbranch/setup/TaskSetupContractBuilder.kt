package com.inscopexlabs.gitana.bbranch.setup

import com.inscopexlabs.gitana.bbranch.contract.BuildTaskContract
import com.inscopexlabs.gitana.bbranch.contract.ContractBlock
import com.inscopexlabs.gitana.bbranch.contract.Deliverable
import com.inscopexlabs.gitana.bbranch.contract.DeliveryBlock
import com.inscopexlabs.gitana.bbranch.contract.ExecutionBlock
import com.inscopexlabs.gitana.bbranch.contract.InputBlock
import com.inscopexlabs.gitana.bbranch.contract.LimitsBlock
import com.inscopexlabs.gitana.bbranch.contract.PolicyBlock
import com.inscopexlabs.gitana.bbranch.contract.RepositoryBlock
import com.inscopexlabs.gitana.bbranch.contract.TaskBlock
import com.inscopexlabs.gitana.bbranch.contract.Transport
import com.inscopexlabs.gitana.bbranch.contract.TransportBlock
import com.inscopexlabs.gitana.bbranch.contract.sha256Hex

/**
 * The builder that turns the draft of the operator into the contract of the task.
 *
 * The builder is the only place where the plain language of the wizard becomes the
 * machine readable contract, so that the two can never drift apart (addendum, stage 2).
 *
 * Standard 1, Stage 3: every value that the operator did not fill in gets a default that
 * the specification names, and nothing is ever defaulted silently into a result file.
 */
object TaskSetupContractBuilder {

    /** The cap of the whole delivery, when the operator did not set one. */
    const val DEFAULT_TOTAL_BYTES: Long = 10L * 1024L * 1024L

    /**
     * Builds the contract of the draft.
     *
     * @param draft the draft of the operator.
     * @param executionId the identity of this execution attempt.
     * @param branch the branch that the task will use.
     * @param baseRevision the commit the branch will be cut from.
     */
    fun build(
        draft: TaskSetupDraft,
        executionId: String,
        branch: String,
        baseRevision: String,
    ): BuildTaskContract {
        val repository = draft.repositoryRef
        return BuildTaskContract(
            contract = ContractBlock(),
            task = TaskBlock(
                taskId = draft.id,
                executionId = executionId,
                attempt = 1,
                title = draft.title.trim(),
                objective = draft.objective.trim(),
                description = draft.description.trim(),
                successCriteria = draft.successCriteria.map { it.trim() }.filter { it.isNotEmpty() },
            ),
            repository = RepositoryBlock(
                provider = "github",
                repository = draft.repository.trim(),
                branch = branch,
                baseRevision = baseRevision,
                templateRevision = TEMPLATE_REVISION,
            ),
            inputs = draft.inputs.map { input ->
                InputBlock(
                    id = input.id,
                    path = input.path.trim(),
                    mediaType = "text/plain",
                    trust = input.trust,
                    digest = input.digest ?: digestOf(input.content),
                )
            },
            policy = PolicyBlock(
                approvedWritePaths = approvedWritePaths(draft),
                deniedPaths = draft.deniedPaths.ifEmpty { PolicyBlock.DEFAULT_DENIED_PATHS },
            ),
            execution = ExecutionBlock(
                maxDurationSeconds = draft.executionMaxDurationSeconds,
                maxAttempts = draft.executionMaxAttempts,
            ),
            delivery = DeliveryBlock(
                mode = "outputs_only",
                transport = transport(draft),
                requiredArtifacts = draft.deliverables.map { deliverable ->
                    Deliverable(
                        path = deliverable.path.trim(),
                        mediaType = deliverable.mediaType,
                        required = deliverable.required,
                        encoding = deliverable.encoding,
                        validation = listOfNotNull(deliverable.validator),
                        maxBytes = deliverable.maxBytes,
                        description = deliverable.description.trim(),
                    )
                },
                limits = limits(draft, transport(draft)),
                archiveBeforeCleanup = true,
            ),
        )
    }

    private fun limits(draft: TaskSetupDraft, transport: TransportBlock): LimitsBlock {
        val allowsPatch = Transport.UNIFIED_DIFF_V1 in transport.allowed
        return if (allowsPatch) {
            LimitsBlock(
                maxTotalBytes = DEFAULT_TOTAL_BYTES,
                maxPatchBytes = LimitsBlock.DEFAULT_MAX_PATCH_BYTES,
                maxPatchFiles = LimitsBlock.DEFAULT_MAX_PATCH_FILES,
            )
        } else {
            LimitsBlock(maxTotalBytes = DEFAULT_TOTAL_BYTES)
        }
    }

    /**
     * The approved write paths of the task.
     *
     * The paths are derived from the declared deliverables and from nothing else, so that
     * the agent may write the files of the task and nothing more. An approved path that
     * ends with a separator is a directory, and every other approved path is the one
     * exact file.
     */
    fun approvedWritePaths(draft: TaskSetupDraft): List<String> =
        if (draft.approvedWritePaths.isNotEmpty()) {
            draft.approvedWritePaths.map { it.trim() }.filter { it.isNotEmpty() }
        } else {
            draft.deliverables
                .map { it.path.trim() }
                .filter { it.isNotEmpty() }
                .distinct()
        }

    /**
     * The transport that the answer of the operator allows.
     *
     * An agent that runs git may push the files itself, and it may also answer with a
     * structured text envelope. An agent that can only reply with text may only answer
     * with an envelope. An operator who does not know gets both, and the prompt is written
     * for the text path, because that is the path that always works (addendum, stage 2).
     */
    fun transport(draft: TaskSetupDraft): TransportBlock {
        if (draft.transportAllowed.isNotEmpty()) {
            return TransportBlock(
                allowed = draft.transportAllowed,
                preferred = draft.transportPreferred.ifEmpty { draft.transportAllowed.first() },
                fallbackOrder = draft.transportFallbackOrder.ifEmpty { draft.transportAllowed },
            )
        }
        return when (draft.capability) {
            AgentCapability.RUNS_GIT -> TransportBlock(
                allowed = listOf(Transport.GIT_PUSH, Transport.STRUCTURED_TEXT_V1),
                preferred = Transport.GIT_PUSH,
                fallbackOrder = listOf(Transport.GIT_PUSH, Transport.STRUCTURED_TEXT_V1),
            )

            AgentCapability.TEXT_ONLY -> TransportBlock(
                allowed = listOf(Transport.STRUCTURED_TEXT_V1),
                preferred = Transport.STRUCTURED_TEXT_V1,
                fallbackOrder = listOf(Transport.STRUCTURED_TEXT_V1),
            )

            AgentCapability.PATCH_ONLY -> TransportBlock(
                allowed = listOf(Transport.UNIFIED_DIFF_V1),
                preferred = Transport.UNIFIED_DIFF_V1,
                fallbackOrder = listOf(Transport.UNIFIED_DIFF_V1),
            )

            AgentCapability.UNSURE -> TransportBlock(
                allowed = listOf(Transport.GIT_PUSH, Transport.STRUCTURED_TEXT_V1),
                preferred = Transport.STRUCTURED_TEXT_V1,
                fallbackOrder = listOf(Transport.STRUCTURED_TEXT_V1, Transport.GIT_PUSH),
            )

            AgentCapability.WRITES_FILES -> TransportBlock(
                allowed = listOf(Transport.STRUCTURED_TEXT_V1),
                preferred = Transport.STRUCTURED_TEXT_V1,
                fallbackOrder = listOf(Transport.STRUCTURED_TEXT_V1),
            )
        }
    }

    /** The digest of the content of an input. */
    fun digestOf(content: String): String = sha256Hex(content.toByteArray(Charsets.UTF_8))

    /**
     * Reconstructs a [TaskSetupDraft] copy from a provisioned task's frozen contract (Stage 4).
     *
     * Derived fields (approvedWritePaths, deniedPaths, transport overrides) are kept empty when
     * they match the computed defaults so subsequent edits in the wizard update cleanly.
     */
    fun fromFrozenRecord(
        record: com.inscopexlabs.gitana.bbranch.application.ProvisionedTaskRecord,
        loadedInputContents: Map<String, String> = emptyMap(),
    ): TaskSetupDraft {
        val frozenJson = record.frozenContractJson?.takeIf { it.isNotBlank() }
        val contract = frozenJson?.let { BuildTaskContract.parse(it).contract }
        if (contract == null) {
            return TaskSetupDraft(
                id = record.taskId,
                executionId = record.provisioned.executionId,
                repository = record.provisioned.repository,
                title = record.provisioned.title,
                deliverables = record.provisioned.deliverables.map { item ->
                    DraftDeliverable(
                        path = item.path,
                        required = item.required,
                        mediaType = item.mediaType.takeIf { it.isNotBlank() },
                    )
                },
                step = SetupStep.REPOSITORY,
                publishedDigest = null,
            )
        }

        val capability = inferCapability(contract.delivery.transport)
        val defaultTransport = transport(TaskSetupDraft(id = contract.task.taskId, capability = capability))
        val transportMatchesDefault =
            contract.delivery.transport.allowed == defaultTransport.allowed &&
                contract.delivery.transport.preferred == defaultTransport.preferred &&
                contract.delivery.transport.fallbackOrder == defaultTransport.fallbackOrder

        val deliverablePaths = contract.delivery.requiredArtifacts.map { it.path.trim() }.filter { it.isNotEmpty() }.distinct()
        val approvedMatchesDefault = contract.policy.approvedWritePaths == deliverablePaths
        val deniedMatchesDefault = contract.policy.deniedPaths == PolicyBlock.DEFAULT_DENIED_PATHS

        return TaskSetupDraft(
            id = contract.task.taskId,
            executionId = contract.task.executionId,
            repository = contract.repository.repository.ifBlank { record.provisioned.repository },
            title = contract.task.title,
            objective = contract.task.objective,
            description = contract.task.description,
            successCriteria = contract.task.successCriteria,
            deliverables = contract.delivery.requiredArtifacts.map { deliverable ->
                DraftDeliverable(
                    path = deliverable.path,
                    required = deliverable.required,
                    description = deliverable.description,
                    mediaType = deliverable.mediaType,
                    validator = deliverable.validation.firstOrNull(),
                    encoding = deliverable.encoding,
                    maxBytes = deliverable.maxBytes,
                )
            },
            inputs = contract.inputs.map { input ->
                val text = loadedInputContents[input.path].orEmpty()
                DraftInput(
                    id = input.id,
                    path = input.path,
                    content = text,
                    digest = input.digest,
                )
            },
            capability = capability,
            executionMaxDurationSeconds = contract.execution.maxDurationSeconds,
            executionMaxAttempts = contract.execution.maxAttempts,
            transportAllowed = if (transportMatchesDefault) emptyList() else contract.delivery.transport.allowed,
            transportPreferred = if (transportMatchesDefault) "" else contract.delivery.transport.preferred,
            transportFallbackOrder = if (transportMatchesDefault) emptyList() else contract.delivery.transport.fallbackOrder,
            approvedWritePaths = if (approvedMatchesDefault) emptyList() else contract.policy.approvedWritePaths,
            deniedPaths = if (deniedMatchesDefault) emptyList() else contract.policy.deniedPaths,
            step = SetupStep.REPOSITORY,
            publishedDigest = null,
        )
    }

    private fun inferCapability(transport: TransportBlock): AgentCapability {
        val allowed = transport.allowed
        val preferred = transport.preferred
        return when {
            preferred == Transport.UNIFIED_DIFF_V1 || allowed == listOf(Transport.UNIFIED_DIFF_V1) ->
                AgentCapability.PATCH_ONLY
            preferred == Transport.GIT_PUSH && Transport.GIT_PUSH in allowed ->
                AgentCapability.RUNS_GIT
            allowed == listOf(Transport.STRUCTURED_TEXT_V1) ->
                AgentCapability.TEXT_ONLY
            Transport.GIT_PUSH in allowed && Transport.STRUCTURED_TEXT_V1 in allowed ->
                AgentCapability.UNSURE
            else -> AgentCapability.TEXT_ONLY
        }
    }

    /** The revision of the layout of the task files that this Gitana writes. */
    const val TEMPLATE_REVISION: String = "bbranch-task-layout/1.1"
}
