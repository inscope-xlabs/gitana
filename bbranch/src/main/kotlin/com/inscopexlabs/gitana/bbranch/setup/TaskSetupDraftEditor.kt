package com.inscopexlabs.gitana.bbranch.setup

import com.inscopexlabs.gitana.bbranch.contract.BuildTaskContract
import com.inscopexlabs.gitana.bbranch.contract.MediaTypeInference

/**
 * Pure draft editing transformations and review summary formatting for the setup wizard.
 */
internal object TaskSetupDraftEditor {

    fun withExecutionDuration(draft: TaskSetupDraft, value: String): TaskSetupDraft {
        val seconds = value.trim().toIntOrNull() ?: draft.executionMaxDurationSeconds
        return draft.copy(executionMaxDurationSeconds = seconds.coerceAtLeast(1))
    }

    fun withMaxAttempts(draft: TaskSetupDraft, value: String): TaskSetupDraft {
        val attempts = value.trim().toIntOrNull() ?: draft.executionMaxAttempts
        return draft.copy(executionMaxAttempts = attempts.coerceAtLeast(1))
    }

    fun withTemplate(draft: TaskSetupDraft, template: TaskTemplate): TaskSetupDraft =
        draft.copy(
            templateId = template.id,
            title = draft.title.ifBlank { template.title },
            objective = template.objective,
            description = template.description,
            inputs = template.inputs,
            successCriteria = template.successCriteria,
            deliverables = template.deliverables.map { deliverable ->
                deliverable.copy(
                    mediaType = deliverable.mediaType ?: MediaTypeInference.suggest(deliverable.path).mediaType,
                )
            },
            approvedWritePaths = template.approvedWritePaths,
            deniedPaths = template.deniedPaths,
        )

    fun withCriterionAdded(draft: TaskSetupDraft, value: String): TaskSetupDraft =
        draft.copy(successCriteria = draft.successCriteria + value)

    fun withCriterionChanged(draft: TaskSetupDraft, index: Int, text: String): TaskSetupDraft =
        draft.copy(
            successCriteria = draft.successCriteria.mapIndexed { position, item ->
                if (position == index) text else item
            },
        )

    fun withCriterionRemoved(draft: TaskSetupDraft, index: Int): TaskSetupDraft =
        draft.copy(
            successCriteria = draft.successCriteria.filterIndexed { position, _ -> position != index },
        )

    fun withDeliverableAdded(draft: TaskSetupDraft, value: String): TaskSetupDraft {
        val suggestion = MediaTypeInference.suggest(value)
        return draft.copy(
            deliverables = draft.deliverables + DraftDeliverable(
                path = value,
                required = true,
                mediaType = suggestion.mediaType,
                validator = suggestion.validator,
                encoding = suggestion.encoding,
                maxBytes = suggestion.defaultMaxBytes,
            ),
        )
    }

    fun withDeliverablePathChanged(draft: TaskSetupDraft, index: Int, path: String): TaskSetupDraft {
        val trimmed = path.trim()
        val suggestion = MediaTypeInference.suggest(trimmed)
        return updateDeliverable(draft, index) { item ->
            item.copy(
                path = trimmed,
                mediaType = suggestion.mediaType,
                validator = suggestion.validator,
                encoding = suggestion.encoding,
                maxBytes = suggestion.defaultMaxBytes,
            )
        }
    }

    fun withDeliverableMaxBytesChanged(draft: TaskSetupDraft, index: Int, maxBytes: String): TaskSetupDraft {
        val bytes = maxBytes.trim().toLongOrNull()?.takeIf { it > 0L }
        return updateDeliverable(draft, index) { it.copy(maxBytes = bytes) }
    }

    fun withDeliverableDuplicated(draft: TaskSetupDraft, index: Int): TaskSetupDraft {
        val deliverables = draft.deliverables.toMutableList()
        if (index in deliverables.indices) {
            deliverables.add(index + 1, deliverables[index].copy(path = deliverables[index].path + ".copy"))
        }
        return draft.copy(deliverables = deliverables)
    }

    fun withDeliverableMoved(draft: TaskSetupDraft, index: Int, offset: Int): TaskSetupDraft {
        val deliverables = draft.deliverables.toMutableList()
        val target = index + offset
        if (index in deliverables.indices && target in deliverables.indices) {
            val item = deliverables.removeAt(index)
            deliverables.add(target, item)
        }
        return draft.copy(deliverables = deliverables)
    }

    fun withDeliverablesBulkAdded(draft: TaskSetupDraft, text: String): TaskSetupDraft? {
        val paths = splitLines(text)
        if (paths.isEmpty()) return null
        val existing = draft.deliverables.map { it.path }.toSet()
        val added = paths.filter { path -> path !in existing }.map { path ->
            val suggestion = MediaTypeInference.suggest(path)
            DraftDeliverable(
                path = path,
                required = true,
                mediaType = suggestion.mediaType,
                validator = suggestion.validator,
                encoding = suggestion.encoding,
                maxBytes = suggestion.defaultMaxBytes,
            )
        }
        return draft.copy(deliverables = draft.deliverables + added)
    }

    fun updateDeliverable(
        draft: TaskSetupDraft,
        index: Int,
        transform: (DraftDeliverable) -> DraftDeliverable,
    ): TaskSetupDraft = draft.copy(
        deliverables = draft.deliverables.mapIndexed { position, item ->
            if (position == index) transform(item) else item
        },
    )

    fun withInputAdded(draft: TaskSetupDraft, path: String, content: String): TaskSetupDraft =
        draft.copy(
            inputs = draft.inputs + DraftInput(
                id = "input-" + (draft.inputs.size + 1),
                path = path,
                content = content,
                digest = TaskSetupContractBuilder.digestOf(content),
            ),
        )

    fun splitLines(value: String): List<String> =
        value.split("\n", "\r")
            .map { it.trim() }
            .filter { it.isNotEmpty() }

    fun formatReviewSummary(draft: TaskSetupDraft, contract: BuildTaskContract): String {
        val title = draft.title.ifBlank { contract.task.title }.ifBlank { "—" }
        val lines = mutableListOf<String>()
        lines += "Title: $title"
        lines += "Repository: ${draft.repository}"
        if (draft.description.isNotBlank()) {
            lines += "Description: ${draft.description}"
        }
        lines += "Branch: ${contract.repository.branch}"
        lines += "Files:"
        contract.delivery.requiredArtifacts.forEach { lines += "  ${it.path}" }
        lines += "Transport: ${contract.delivery.transport.preferred} (${contract.delivery.transport.allowed.joinToString(", ")})"
        lines += "Success criteria:"
        contract.task.successCriteria.forEach { lines += "  $it" }
        lines += "Inputs:"
        if (contract.inputs.isEmpty()) {
            lines += "  (none)"
        } else {
            contract.inputs.forEach { lines += "  ${it.path}" }
        }
        if (contract.policy.protectedActions.isEmpty()) {
            lines += "Protected actions: none"
        } else {
            lines += "Protected actions: ${contract.policy.protectedActions.joinToString(", ")}"
        }
        return lines.joinToString("\n")
    }
}
