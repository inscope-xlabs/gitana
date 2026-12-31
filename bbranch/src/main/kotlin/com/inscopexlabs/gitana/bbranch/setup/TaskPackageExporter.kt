package com.inscopexlabs.gitana.bbranch.setup

import com.inscopexlabs.gitana.bbranch.application.ProvisionedTaskRecord
import com.inscopexlabs.gitana.bbranch.contract.BuildTaskContract
import com.inscopexlabs.gitana.bbranch.contract.LimitsBlock
import com.inscopexlabs.gitana.bbranch.contract.MediaTypeInference
import com.inscopexlabs.gitana.bbranch.contract.PathPolicy
import com.inscopexlabs.gitana.bbranch.contract.PolicyBlock
import com.inscopexlabs.gitana.bbranch.contract.Transport
import com.inscopexlabs.gitana.bbranch.contract.TransportBlock
import com.inscopexlabs.gitana.bbranch.contract.sha256Hex
import com.inscopexlabs.gitana.bbranch.model.RepositoryRef
import com.inscopexlabs.gitana.bbranch.task.DefaultTaskIdentityGenerator
import com.inscopexlabs.gitana.bbranch.task.TaskIdentityGenerator

/**
 * Prepared export payload before the user chooses Copy or Share (and sees any omitted overrides).
 *
 * @property title display title of the exported task.
 * @property renderedJson canonical `bbranch-task-package` v1 JSON document.
 * @property omittedOverrides human-readable list of advanced overrides not carried by a package.
 */
data class TaskPackageExportPreparation(
    val title: String,
    val renderedJson: String,
    val omittedOverrides: List<String> = emptyList(),
)

/**
 * Outcome of preparing a `bbranch-task-package` v1 export from a draft or provisioned task.
 */
sealed interface TaskPackageExportPrepareResult {
    /** Export payload built and validated against [TaskPackage.parse]. */
    data class Ready(val preparation: TaskPackageExportPreparation) : TaskPackageExportPrepareResult

    /** Export was refused with a specific plain-language reason. */
    data class Refused(val reason: String) : TaskPackageExportPrepareResult
}

/**
 * Converts a local [TaskSetupDraft] or provisioned [ProvisionedTaskRecord] into a valid
 * `bbranch-task-package` v1 document without mutating any task, draft, or repository state.
 *
 * Stage 6.3 guarantees:
 * - Provisioned tasks export strictly from their stored frozen contract JSON.
 * - Provisioned task inputs are read the same way Copy as new task reads them, refusing the
 *   export and naming the unreadable input if any input cannot be read or verified.
 * - Advanced overrides that cannot be represented in `bbranch-task-package` v1 are reported
 *   explicitly in [TaskPackageExportPreparation.omittedOverrides] before exporting.
 */
object TaskPackageExporter {

    /** Prepares a package export from a local [TaskSetupDraft]. */
    fun fromDraft(draft: TaskSetupDraft): TaskPackageExportPrepareResult {
        val missing = mutableListOf<String>()
        if (draft.title.isBlank()) missing += "title"
        if (draft.objective.isBlank()) missing += "objective"
        if (draft.successCriteria.none { it.isNotBlank() }) missing += "at least one success criterion"
        if (draft.deliverables.none { it.path.isNotBlank() }) missing += "at least one deliverable"
        if (missing.isNotEmpty()) {
            return TaskPackageExportPrepareResult.Refused(
                "Cannot export draft until it has ${missing.joinToString(", ")}.",
            )
        }

        val overrides = collectDraftOverrides(draft)
        val taskPackage = TaskPackage.fromDrafts(listOf(draft))
        val rendered = taskPackage.render()
        return when (val checked = TaskPackage.parse(rendered)) {
            is TaskPackageParseResult.Failure -> TaskPackageExportPrepareResult.Refused(
                "Cannot export draft: ${checked.error.message}",
            )
            is TaskPackageParseResult.Success -> TaskPackageExportPrepareResult.Ready(
                TaskPackageExportPreparation(
                    title = draft.title.trim(),
                    renderedJson = rendered,
                    omittedOverrides = overrides,
                ),
            )
        }
    }

    /**
     * Prepares a package export strictly from [record]'s frozen contract JSON and reads any
     * declared input files via [readInputFile].
     */
    suspend fun fromProvisionedRecord(
        record: ProvisionedTaskRecord,
        readInputFile: suspend (RepositoryRef, branch: String, path: String) -> ByteArray,
        identity: TaskIdentityGenerator = DefaultTaskIdentityGenerator(),
        storedInputs: Map<String, String> = emptyMap(),
    ): TaskPackageExportPrepareResult {
        val frozenJson = record.frozenContractJson?.takeIf { it.isNotBlank() }
            ?: return TaskPackageExportPrepareResult.Refused(
                "Cannot export task: frozen contract is not available for '${record.taskId}'.",
            )

        val contract = BuildTaskContract.parse(frozenJson).contract
            ?: return TaskPackageExportPrepareResult.Refused(
                "Cannot export task: the stored frozen contract could not be read.",
            )

        val repoName = contract.repository.repository.ifBlank { record.provisioned.repository }.trim()
        val branch = contract.repository.branch.ifBlank { record.provisioned.branch }.trim()
        val loadedInputs = mutableListOf<TaskPackageInput>()
        val kept = contract.inputs.mapNotNull { input ->
            val digest = input.digest?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val content = storedInputs[input.path] ?: return@mapNotNull null
            if (sha256Hex(content.toByteArray(Charsets.UTF_8)) == digest) input.path to content else null
        }.toMap()
        if (contract.inputs.isNotEmpty() && contract.inputs.all { it.path in kept }) {
            contract.inputs.forEach { input ->
                loadedInputs += TaskPackageInput(
                    path = PathPolicy.canonical(input.path.trim()),
                    content = kept.getValue(input.path),
                )
            }
        } else if (contract.inputs.isNotEmpty()) {
            val parts = repoName.split("/")
            if (parts.size != 2 || parts[0].isBlank() || parts[1].isBlank() || branch.isBlank()) {
                val firstPath = contract.inputs.first().path.ifBlank { "unknown" }
                return TaskPackageExportPrepareResult.Refused(
                    "Cannot export task: input file '$firstPath' cannot be read without a repository and branch.",
                )
            }
            val repository = RepositoryRef(parts[0], parts[1])
            val taskDir = identity.taskDirectory(record.taskId)
            for (input in contract.inputs) {
                val inputPath = input.path.trim()
                val branchPath = "$taskDir/inputs/$inputPath"
                val bytes = try {
                    readInputFile(repository, branch, branchPath)
                } catch (failure: Throwable) {
                    val detail = failure.message?.takeIf { it.isNotBlank() } ?: "read failed"
                    return TaskPackageExportPrepareResult.Refused(
                        "Cannot export task: could not read input file '$inputPath' from branch '$branch' ($detail).",
                    )
                }
                val expectedDigest = input.digest?.takeIf { it.isNotBlank() }
                if (expectedDigest != null && sha256Hex(bytes) != expectedDigest) {
                    return TaskPackageExportPrepareResult.Refused(
                        "Cannot export task: input file '$inputPath' could not be verified against the frozen contract.",
                    )
                }
                loadedInputs += TaskPackageInput(
                    path = PathPolicy.canonical(inputPath),
                    content = bytes.toString(Charsets.UTF_8),
                )
            }
        }

        val overrides = collectContractOverrides(contract)
        val capability = inferCapability(contract.delivery.transport)
        val task = TaskPackageTask(
            repository = repoName.takeIf { it.isNotEmpty() },
            title = contract.task.title.trim(),
            objective = contract.task.objective.trim(),
            description = contract.task.description.trim(),
            successCriteria = contract.task.successCriteria.map { it.trim() }.filter { it.isNotEmpty() },
            deliverables = contract.delivery.requiredArtifacts.map { deliverable ->
                TaskPackageDeliverable(
                    path = PathPolicy.canonical(deliverable.path.trim()),
                    required = deliverable.required,
                    description = deliverable.description.trim(),
                    mediaType = deliverable.mediaType?.trim()?.takeIf { it.isNotEmpty() },
                    maxBytes = deliverable.maxBytes?.takeIf { it > 0L },
                )
            },
            inputs = loadedInputs,
            agentCapability = capability,
        )

        val pkg = TaskPackage(tasks = listOf(task))
        val rendered = pkg.render()
        return when (val checked = TaskPackage.parse(rendered)) {
            is TaskPackageParseResult.Failure -> TaskPackageExportPrepareResult.Refused(
                "Cannot export task: ${checked.error.message}",
            )
            is TaskPackageParseResult.Success -> TaskPackageExportPrepareResult.Ready(
                TaskPackageExportPreparation(
                    title = task.title,
                    renderedJson = rendered,
                    omittedOverrides = overrides,
                ),
            )
        }
    }

    private fun collectDraftOverrides(draft: TaskSetupDraft): List<String> {
        val overrides = mutableListOf<String>()
        if (draft.executionMaxDurationSeconds != DEFAULT_MAX_DURATION_SECONDS) {
            overrides += "Execution max duration (${draft.executionMaxDurationSeconds}s)"
        }
        if (draft.executionMaxAttempts != DEFAULT_MAX_ATTEMPTS) {
            overrides += "Max execution attempts (${draft.executionMaxAttempts})"
        }
        val baseTransport = TaskSetupContractBuilder.transport(
            draft.copy(
                transportAllowed = emptyList(),
                transportPreferred = "",
                transportFallbackOrder = emptyList(),
            ),
        )
        if (draft.transportAllowed.isNotEmpty() ||
            draft.transportPreferred.isNotBlank() ||
            draft.transportFallbackOrder.isNotEmpty()
        ) {
            val effective = TaskSetupContractBuilder.transport(draft)
            if (effective != baseTransport) {
                overrides += "Delivery transport overrides (${effective.preferred}; allowed: ${effective.allowed.joinToString(", ")})"
            }
        }
        val deliverablePaths = draft.deliverables.map { it.path.trim() }.filter { it.isNotEmpty() }.distinct()
        val customApproved = draft.approvedWritePaths.map { it.trim() }.filter { it.isNotEmpty() }
        if (customApproved.isNotEmpty() && customApproved != deliverablePaths) {
            overrides += "Approved write path overrides (${customApproved.joinToString(", ")})"
        }
        val customDenied = draft.deniedPaths.map { it.trim() }.filter { it.isNotEmpty() }
        if (customDenied.isNotEmpty() && customDenied != PolicyBlock.DEFAULT_DENIED_PATHS) {
            overrides += "Denied path overrides (${customDenied.joinToString(", ")})"
        }
        if (draft.capability == AgentCapability.WRITES_FILES) {
            overrides += "Agent capability WRITES_FILES (exported as unsure)"
        }
        draft.deliverables.forEach { deliverable ->
            val path = deliverable.path.trim()
            if (path.isNotEmpty()) {
                val canonical = PathPolicy.canonical(path)
                val suggestion = MediaTypeInference.suggest(canonical)
                val mt = deliverable.mediaType?.trim()?.takeIf { it.isNotEmpty() }
                val expectedValidator = if (mt == null || mt == suggestion.mediaType) suggestion.validator else null
                val expectedEncoding = if (mt == null || mt == suggestion.mediaType) suggestion.encoding else null
                if (deliverable.validator != null && deliverable.validator != expectedValidator) {
                    overrides += "Deliverable validator override on $canonical (${deliverable.validator})"
                }
                if (deliverable.encoding != null && deliverable.encoding != expectedEncoding) {
                    overrides += "Deliverable encoding override on $canonical (${deliverable.encoding})"
                }
            }
        }
        return overrides
    }

    private fun collectContractOverrides(contract: BuildTaskContract): List<String> {
        val overrides = mutableListOf<String>()
        if (contract.execution.maxDurationSeconds != DEFAULT_MAX_DURATION_SECONDS) {
            overrides += "Execution max duration (${contract.execution.maxDurationSeconds}s)"
        }
        if (contract.execution.maxAttempts != DEFAULT_MAX_ATTEMPTS) {
            overrides += "Max execution attempts (${contract.execution.maxAttempts})"
        }
        val inferred = inferCapability(contract.delivery.transport)
        val defaultTransport = TaskSetupContractBuilder.transport(
            TaskSetupDraft(id = contract.task.taskId, capability = inferred),
        )
        if (contract.delivery.transport != defaultTransport) {
            overrides += "Delivery transport overrides (${contract.delivery.transport.preferred}; allowed: ${contract.delivery.transport.allowed.joinToString(", ")})"
        }
        val canonicalDeliverablePaths = contract.delivery.requiredArtifacts
            .map { PathPolicy.canonical(it.path.trim()) }
            .filter { it.isNotEmpty() }
            .distinct()
        val approvedPaths = contract.policy.approvedWritePaths
            .map { PathPolicy.canonical(it.trim()) }
            .filter { it.isNotEmpty() }
        if (approvedPaths != canonicalDeliverablePaths) {
            overrides += "Approved write path overrides (${contract.policy.approvedWritePaths.joinToString(", ")})"
        }
        if (contract.policy.deniedPaths != PolicyBlock.DEFAULT_DENIED_PATHS) {
            overrides += "Denied path overrides (${contract.policy.deniedPaths.joinToString(", ")})"
        }
        val limits = contract.delivery.limits
        val allowsPatch = Transport.UNIFIED_DIFF_V1 in contract.delivery.transport.allowed
        val customTotal = limits.maxTotalBytes != TaskSetupContractBuilder.DEFAULT_TOTAL_BYTES
        val customPatchBytes = limits.maxPatchBytes != null &&
            (!allowsPatch || limits.maxPatchBytes != LimitsBlock.DEFAULT_MAX_PATCH_BYTES)
        val customPatchFiles = limits.maxPatchFiles != null &&
            (!allowsPatch || limits.maxPatchFiles != LimitsBlock.DEFAULT_MAX_PATCH_FILES)
        if (customTotal || customPatchBytes || customPatchFiles) {
            overrides += "Delivery size or patch limits"
        }
        contract.delivery.requiredArtifacts.forEach { deliverable ->
            val path = deliverable.path.trim()
            if (path.isNotEmpty()) {
                val canonical = PathPolicy.canonical(path)
                val suggestion = MediaTypeInference.suggest(canonical)
                val mt = deliverable.mediaType?.trim()?.takeIf { it.isNotEmpty() }
                val expectedValidator = if (mt == null || mt == suggestion.mediaType) suggestion.validator else null
                val expectedEncoding = if (mt == null || mt == suggestion.mediaType) suggestion.encoding else null
                val actualValidator = deliverable.validation.firstOrNull()
                if ((deliverable.validation.size > 1) || (actualValidator != null && actualValidator != expectedValidator)) {
                    overrides += "Deliverable validator override on $canonical (${deliverable.validation.joinToString(", ")})"
                }
                if (deliverable.encoding != null && deliverable.encoding != expectedEncoding) {
                    overrides += "Deliverable encoding override on $canonical (${deliverable.encoding})"
                }
            }
        }
        return overrides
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

    private const val DEFAULT_MAX_DURATION_SECONDS = 7200
    private const val DEFAULT_MAX_ATTEMPTS = 1
}
