package com.inscopexlabs.gitana.bbranch.contract

import java.time.Instant

/**
 * The outcome of writing a task as a BTC 1.3 document (P2.7).
 *
 * @property document the BTC 1.3 document, or null when [refusals] is not empty.
 * @property refusals why no document was written. A refusal is final for the call.
 */
data class Btc13Draft(
    val document: JsonValue.Obj?,
    val refusals: List<String>,
)

/**
 * Writes the task model of the original flow and of guided setup as a `single_branch`
 * BTC 1.3 document (design P0.4 section 2; specification CON-4, CON-5).
 *
 * Absent optional fields are omitted: no `""`, `0` or `null` placeholders (design section 3).
 * `created_by` is the verified operator subject and is never invented; without one the
 * freeze is refused (design section 7, step 3; PIR-025).
 *
 * Classification: Standard 1, Stage 3 (Error and Edge-Case Handling).
 */
object Btc13Mapper {

    /** The pattern of `contract.created_by` (`$defs/subjectId` of the 1.3 schema). */
    private val SUBJECT_ID = Regex("^[a-z][a-z0-9-]{1,31}:[A-Za-z0-9._:@-]{1,128}$")

    /** The paths that every 1.3 `single_branch` contract must deny. */
    val REQUIRED_DENIED_PATHS: List<String> = listOf(".git/", ".github/workflows/", ".bbranch/")

    /**
     * Writes [contract] as a BTC 1.3 document.
     *
     * @param createdBy the verified operator subject, `github:<id>:<login>`; null or blank refuses.
     * @param createdAt the instant of the freeze.
     */
    fun toBtc13(contract: BuildTaskContract, createdBy: String?, createdAt: Instant): Btc13Draft {
        val subject = createdBy?.trim().orEmpty()
        if (subject.isEmpty()) {
            return Btc13Draft(null, listOf("No verified operator subject is available, so the contract is not frozen."))
        }
        if (!SUBJECT_ID.matches(subject)) {
            return Btc13Draft(null, listOf("The operator subject '$subject' is not a valid created_by value."))
        }

        val task = linkedMapOf<String, JsonValue>(
            "task_id" to contract.task.taskId.toJson(),
            "title" to contract.task.title.toJson(),
            "objective" to contract.task.objective.toJson(),
            "success_criteria" to contract.task.successCriteria.toJson(),
        )
        if (contract.task.executionId.isNotBlank()) {
            task["execution_id"] = contract.task.executionId.toJson()
            task["attempt"] = contract.task.attempt.toJson()
        }
        if (contract.task.description.isNotBlank()) {
            task["description"] = contract.task.description.toJson()
        }

        val fields = linkedMapOf<String, JsonValue>(
            "contract" to jsonObject(
                "name" to BTC_NAME.toJson(),
                "version" to BTC_VERSION.toJson(),
                "created_by" to subject.toJson(),
                "created_at" to createdAt.toString().toJson(),
                "profile" to "single_branch".toJson(),
            ),
            "task" to JsonValue.Obj(task),
            "repository" to jsonObject(
                "provider" to contract.repository.provider.toJson(),
                "repository" to contract.repository.repository.toJson(),
                "branch" to contract.repository.branch.toJson(),
                "base_sha" to contract.repository.baseRevision.toJson(),
                "template_revision" to contract.repository.templateRevision.toJson(),
            ),
            "policy" to jsonObject(
                "approved_write_paths" to contract.policy.approvedWritePaths.toJson(),
                "denied_paths" to deniedPaths(contract.policy.deniedPaths).toJson(),
                "protected_actions" to contract.policy.protectedActions.toJson(),
            ),
            "execution" to jsonObject(
                "max_duration_seconds" to contract.execution.maxDurationSeconds.toJson(),
                "max_attempts" to contract.execution.maxAttempts.toJson(),
            ),
            "delivery" to deliveryJson(contract.delivery),
        )
        if (contract.inputs.isNotEmpty()) {
            fields["inputs"] = jsonArray(contract.inputs.map { inputJson(it) })
        }
        return Btc13Draft(JsonValue.Obj(fields), emptyList())
    }

    /** The denied paths of the contract plus the ones that 1.3 requires, in a stable order. */
    private fun deniedPaths(declared: List<String>): List<String> =
        (declared + REQUIRED_DENIED_PATHS).distinct()

    private fun inputJson(input: InputBlock): JsonValue {
        val fields = linkedMapOf<String, JsonValue>(
            "id" to input.id.toJson(),
            "path" to input.path.toJson(),
            "media_type" to input.mediaType.toJson(),
            "trust" to input.trust.toJson(),
        )
        input.digest?.takeIf { it.isNotBlank() }?.let { fields["digest"] = it.toJson() }
        return JsonValue.Obj(fields)
    }

    private fun deliveryJson(delivery: DeliveryBlock): JsonValue.Obj = jsonObject(
        "mode" to delivery.mode.toJson(),
        "transport" to jsonObject(
            "allowed" to delivery.transport.allowed.toJson(),
            "preferred" to delivery.transport.preferred.toJson(),
            "fallback_order" to delivery.transport.fallbackOrder.toJson(),
        ),
        "required_artifacts" to jsonArray(delivery.requiredArtifacts.map { artifactJson(it) }),
        "limits" to limitsJson(delivery.limits),
        "archive_before_cleanup" to delivery.archiveBeforeCleanup.toJson(),
    )

    private fun artifactJson(deliverable: Deliverable): JsonValue {
        val mediaType = deliverable.mediaType?.takeIf { it.isNotBlank() }
            ?: MediaTypeInference.suggest(deliverable.path).mediaType
        val fields = linkedMapOf<String, JsonValue>(
            "path" to deliverable.path.toJson(),
            "media_type" to mediaType.toJson(),
            "required" to deliverable.required.toJson(),
        )
        deliverable.encoding?.takeIf { it.isNotBlank() }?.let { fields["encoding"] = it.toJson() }
        if (deliverable.validation.isNotEmpty()) {
            fields["validation"] = deliverable.validation.toJson()
        }
        deliverable.maxBytes?.takeIf { it > 0L }?.let { fields["max_bytes"] = it.toJson() }
        if (deliverable.description.isNotBlank()) {
            fields["description"] = deliverable.description.toJson()
        }
        return JsonValue.Obj(fields)
    }

    private fun limitsJson(limits: LimitsBlock): JsonValue.Obj {
        val fields = linkedMapOf<String, JsonValue>("max_total_bytes" to limits.maxTotalBytes.toJson())
        limits.maxPatchBytes?.let { fields["max_patch_bytes"] = it.toJson() }
        limits.maxPatchFiles?.let { fields["max_patch_files"] = it.toLong().toJson() }
        return JsonValue.Obj(fields)
    }

    private const val BTC_NAME = "build-task"
    private const val BTC_VERSION = "1.3"
}
