package com.inscopexlabs.gitana.bbranch.ui.workspace

import com.inscopexlabs.gitana.bbranch.application.ProvisionedTaskRecord
import com.inscopexlabs.gitana.bbranch.contract.JsonValue
import com.inscopexlabs.gitana.bbranch.contract.Transport
import com.inscopexlabs.gitana.bbranch.contract.array
import com.inscopexlabs.gitana.bbranch.contract.asString
import com.inscopexlabs.gitana.bbranch.contract.long
import com.inscopexlabs.gitana.bbranch.contract.obj
import com.inscopexlabs.gitana.bbranch.contract.string
import com.inscopexlabs.gitana.bbranch.model.BuildBranchTask
import com.inscopexlabs.gitana.bbranch.setup.AgentCapability
import com.inscopexlabs.gitana.bbranch.setup.DraftDeliverable
import com.inscopexlabs.gitana.bbranch.setup.SetupStep
import com.inscopexlabs.gitana.bbranch.setup.TaskSetupContractBuilder
import com.inscopexlabs.gitana.bbranch.setup.TaskSetupDraft
import com.inscopexlabs.gitana.bbranch.v31.contract.Btc12Contract

/**
 * Single pure authority for duplicating any existing task into a new local draft (UI-9, ADD-009, PIR-017, Q18 A).
 *
 * Every copy receives a fresh [newTaskId] and [newExecutionId], resets setup state (`step = REPOSITORY`,
 * `publishedDigest = null`), and copies contract fields, execution limits, delivery transport overrides,
 * and approved/denied path rules — never attempts, branches, commit SHAs, results, authorisations, or history.
 */
object TaskDuplicator {

    /**
     * Duplicates an existing guided-setup draft, preserving advanced limits, transport overrides,
     * and approved/denied path rules (closes PIR-017 gap in `copyFromDraft`).
     */
    fun fromDraft(
        source: TaskSetupDraft,
        newTaskId: String,
        newExecutionId: String,
        nowMillis: Long,
        targetStep: SetupStep = SetupStep.TASK,
    ): TaskSetupDraft = TaskSetupDraft(
        id = newTaskId,
        executionId = newExecutionId,
        templateId = source.templateId,
        repository = source.repository,
        title = source.title,
        objective = source.objective,
        description = source.description,
        successCriteria = source.successCriteria.toList(),
        deliverables = source.deliverables.map { it.copy() },
        inputs = source.inputs.map { it.copy() },
        capability = source.capability,
        executionMaxDurationSeconds = source.executionMaxDurationSeconds,
        executionMaxAttempts = source.executionMaxAttempts,
        transportAllowed = source.transportAllowed.toList(),
        transportPreferred = source.transportPreferred,
        transportFallbackOrder = source.transportFallbackOrder.toList(),
        approvedWritePaths = source.approvedWritePaths.toList(),
        deniedPaths = source.deniedPaths.toList(),
        advancedOpen = false,
        step = targetStep,
        publishedDigest = null,
        updatedAtMillis = nowMillis,
    )

    /**
     * Duplicates a provisioned `single_branch` task record from its frozen contract.
     */
    fun fromProvisionedRecord(
        record: ProvisionedTaskRecord,
        loadedInputContents: Map<String, String> = emptyMap(),
        newTaskId: String,
        newExecutionId: String,
        nowMillis: Long,
    ): TaskSetupDraft {
        val base = TaskSetupContractBuilder.fromFrozenRecord(record, loadedInputContents)
        return base.copy(
            id = newTaskId,
            executionId = newExecutionId,
            step = SetupStep.REPOSITORY,
            publishedDigest = null,
            updatedAtMillis = nowMillis,
        )
    }

    /**
     * Duplicates a dossier (BTC 1.2 / 1.3) task contract document into a clean editable draft.
     */
    fun fromDossierContract(
        contract: Btc12Contract,
        newTaskId: String,
        newExecutionId: String,
        nowMillis: Long,
        repositoryFallback: String = "",
    ): TaskSetupDraft {
        val doc = contract.document
        val taskBlock = doc.obj("task")
        val executionBlock = doc.obj("execution")
        val transportBlock = doc.obj("delivery")?.obj("transport")

        val allowed = transportBlock?.array("allowed")?.mapNotNull { it.asString() }.orEmpty()
        val preferred = transportBlock?.string("preferred").orEmpty()
        val fallbackOrder = transportBlock?.array("fallback_order")?.mapNotNull { it.asString() }.orEmpty()

        val inferredCapability = when {
            preferred == Transport.UNIFIED_DIFF_V1 || allowed == listOf(Transport.UNIFIED_DIFF_V1) ->
                AgentCapability.PATCH_ONLY
            preferred == Transport.GIT_PUSH && Transport.GIT_PUSH in allowed ->
                AgentCapability.RUNS_GIT
            allowed == listOf(Transport.STRUCTURED_TEXT_V1) ->
                AgentCapability.TEXT_ONLY
            Transport.GIT_PUSH in allowed && Transport.STRUCTURED_TEXT_V1 in allowed ->
                AgentCapability.UNSURE
            else -> AgentCapability.UNSURE
        }

        val deliverables = contract.requiredArtifacts.mapNotNull { obj ->
            val path = obj.string("path")?.trim().orEmpty()
            if (path.isEmpty()) return@mapNotNull null
            val required = (obj.fields["required"] as? JsonValue.Bool)?.value ?: true
            val maxBytes = obj.long("max_bytes")
            val validator = obj.array("validation")?.firstOrNull()?.asString()
            DraftDeliverable(
                path = path,
                required = required,
                description = obj.string("description").orEmpty(),
                mediaType = obj.string("media_type"),
                validator = validator,
                encoding = obj.string("encoding"),
                maxBytes = maxBytes,
            )
        }

        val maxDuration = executionBlock?.long("max_duration_seconds")?.toInt()
            ?.takeIf { it > 0 } ?: 7200
        val maxAttempts = executionBlock?.long("max_attempts")?.toInt()
            ?.takeIf { it > 0 } ?: 1

        return TaskSetupDraft(
            id = newTaskId,
            executionId = newExecutionId,
            repository = contract.repositorySlug?.takeIf { it.isNotBlank() } ?: repositoryFallback,
            title = taskBlock?.string("title").orEmpty(),
            objective = taskBlock?.string("objective").orEmpty(),
            description = taskBlock?.string("description").orEmpty(),
            successCriteria = contract.successCriteria.ifEmpty { contract.acceptanceCriteria },
            deliverables = deliverables,
            inputs = emptyList(),
            capability = inferredCapability,
            executionMaxDurationSeconds = maxDuration,
            executionMaxAttempts = maxAttempts,
            transportAllowed = allowed,
            transportPreferred = preferred,
            transportFallbackOrder = fallbackOrder,
            approvedWritePaths = contract.approvedWritePaths.toList(),
            deniedPaths = contract.deniedPaths.toList(),
            step = SetupStep.REPOSITORY,
            publishedDigest = null,
            updatedAtMillis = nowMillis,
        )
    }

    /**
     * Duplicates a legacy original-flow [BuildBranchTask] into a clean editable draft.
     */
    fun fromLegacyTask(
        task: BuildBranchTask,
        newTaskId: String,
        newExecutionId: String,
        nowMillis: Long,
    ): TaskSetupDraft {
        val outputPath = task.outputPath.ifBlank { task.outputFileName }
        return TaskSetupDraft(
            id = newTaskId,
            executionId = newExecutionId,
            repository = task.repository.fullName,
            title = task.title,
            objective = task.objective,
            description = "",
            successCriteria = emptyList(),
            deliverables = if (outputPath.isNotBlank()) {
                listOf(DraftDeliverable(path = outputPath, required = true))
            } else {
                emptyList()
            },
            inputs = emptyList(),
            capability = AgentCapability.UNSURE,
            executionMaxDurationSeconds = 7200,
            executionMaxAttempts = 1,
            transportAllowed = emptyList(),
            transportPreferred = "",
            transportFallbackOrder = emptyList(),
            approvedWritePaths = if (outputPath.isNotBlank()) listOf(outputPath) else emptyList(),
            deniedPaths = emptyList(),
            step = SetupStep.REPOSITORY,
            publishedDigest = null,
            updatedAtMillis = nowMillis,
        )
    }
}
