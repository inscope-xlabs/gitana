package com.inscopexlabs.gitana.bbranch.setup

import com.inscopexlabs.gitana.bbranch.contract.Json
import com.inscopexlabs.gitana.bbranch.contract.JsonParseException
import com.inscopexlabs.gitana.bbranch.contract.JsonValue
import com.inscopexlabs.gitana.bbranch.contract.MediaTypeInference
import com.inscopexlabs.gitana.bbranch.contract.PathPolicy
import com.inscopexlabs.gitana.bbranch.contract.PolicyBlock
import com.inscopexlabs.gitana.bbranch.contract.asObject
import com.inscopexlabs.gitana.bbranch.contract.jsonArray
import com.inscopexlabs.gitana.bbranch.contract.jsonObject
import com.inscopexlabs.gitana.bbranch.contract.toJson
import com.inscopexlabs.gitana.bbranch.task.DefaultTaskIdentityGenerator
import com.inscopexlabs.gitana.bbranch.task.TaskIdentityGenerator

/**
 * One deliverable declared in an imported or exported task package (`bbranch-task-package` v1).
 *
 * @property path repository-relative path of the deliverable file.
 * @property required true when the task cannot succeed without this deliverable.
 * @property description plain-language description of what the file should contain.
 * @property mediaType optional MIME media type override.
 * @property maxBytes optional per-file byte limit.
 */
data class TaskPackageDeliverable(
    val path: String,
    val required: Boolean = true,
    val description: String = "",
    val mediaType: String? = null,
    val maxBytes: Long? = null,
)

/**
 * One untrusted text input attached to a task in a task package (`bbranch-task-package` v1).
 *
 * @property path repository-relative or logical name of the input file.
 * @property content plain-text content of the input.
 */
data class TaskPackageInput(
    val path: String,
    val content: String,
)

/**
 * One task definition inside a `bbranch-task-package` v1 document.
 *
 * @property repository optional target repository in `owner/name` form.
 * @property title short task title.
 * @property objective concise statement of what the working agent must achieve.
 * @property description optional requirements, constraints, and context for the agent.
 * @property successCriteria non-empty list of human-verifiable acceptance checks.
 * @property deliverables non-empty list of files the agent must produce.
 * @property inputs optional untrusted text inputs attached for the agent.
 * @property agentCapability capability level (`RUNS_GIT`, `PATCH_ONLY`, `TEXT_ONLY`, or `UNSURE`).
 */
data class TaskPackageTask(
    val repository: String? = null,
    val title: String,
    val objective: String,
    val description: String = "",
    val successCriteria: List<String>,
    val deliverables: List<TaskPackageDeliverable>,
    val inputs: List<TaskPackageInput> = emptyList(),
    val agentCapability: AgentCapability = AgentCapability.UNSURE,
) {

    /**
     * Converts this package task into a new [TaskSetupDraft] with a fresh task ID and execution ID.
     */
    fun toDraft(
        identity: TaskIdentityGenerator = DefaultTaskIdentityGenerator(),
        updatedAtMillis: Long = 0L,
    ): TaskSetupDraft {
        val taskId = identity.newTaskId()
        val executionId = identity.newExecutionId(taskId)
        return TaskSetupDraft(
            id = taskId,
            executionId = executionId,
            repository = repository.orEmpty(),
            title = title,
            objective = objective,
            description = description,
            successCriteria = successCriteria,
            deliverables = deliverables.map { deliverable ->
                val suggestion = MediaTypeInference.suggest(deliverable.path)
                val resolvedMediaType = deliverable.mediaType ?: suggestion.mediaType
                val matchesSuggestion = deliverable.mediaType == null || deliverable.mediaType == suggestion.mediaType
                DraftDeliverable(
                    path = deliverable.path,
                    required = deliverable.required,
                    description = deliverable.description,
                    mediaType = resolvedMediaType,
                    validator = if (matchesSuggestion) suggestion.validator else null,
                    encoding = if (matchesSuggestion) suggestion.encoding else null,
                    maxBytes = deliverable.maxBytes,
                )
            },
            inputs = inputs.mapIndexed { index, input ->
                DraftInput(
                    id = "input-" + (index + 1),
                    path = input.path,
                    content = input.content,
                    digest = TaskSetupContractBuilder.digestOf(input.content),
                )
            },
            capability = agentCapability,
            step = SetupStep.REPOSITORY,
            publishedDigest = null,
            updatedAtMillis = updatedAtMillis,
        )
    }

    /** Serialises this task to its `bbranch-task-package` JSON representation. */
    fun toJson(): JsonValue.Obj {
        val fields = linkedMapOf<String, JsonValue>()
        repository?.trim()?.takeIf { it.isNotEmpty() }?.let { fields["repository"] = it.toJson() }
        fields["title"] = title.toJson()
        fields["objective"] = objective.toJson()
        description.trim().takeIf { it.isNotEmpty() }?.let { fields["description"] = it.toJson() }
        fields["success_criteria"] = successCriteria.toJson()
        fields["deliverables"] = jsonArray(
            deliverables.map { deliverable ->
                val item = linkedMapOf<String, JsonValue>(
                    "path" to deliverable.path.toJson(),
                    "required" to deliverable.required.toJson(),
                )
                deliverable.description.trim().takeIf { it.isNotEmpty() }?.let {
                    item["description"] = it.toJson()
                }
                deliverable.mediaType?.trim()?.takeIf { it.isNotEmpty() }?.let {
                    item["media_type"] = it.toJson()
                }
                deliverable.maxBytes?.takeIf { it > 0L }?.let {
                    item["max_bytes"] = it.toJson()
                }
                JsonValue.Obj(item)
            },
        )
        if (inputs.isNotEmpty()) {
            fields["inputs"] = jsonArray(
                inputs.map { input ->
                    jsonObject(
                        "path" to input.path.toJson(),
                        "content" to input.content.toJson(),
                    )
                },
            )
        }
        fields["agent_capability"] = capabilityToWire(agentCapability).toJson()
        return JsonValue.Obj(fields)
    }
}

/**
 * A parsed `bbranch-task-package` v1 document.
 *
 * Standard 2, Stage 5: pure domain parser/renderer with deterministic validation,
 * constructor-injectable identity generation, and no Android framework or I/O state.
 *
 * @property tasks the 1 to 20 validated tasks in the package.
 * @property packageName the package format identifier (`bbranch-task-package`).
 * @property version the package format version (`1`).
 */
data class TaskPackage(
    val tasks: List<TaskPackageTask>,
    val packageName: String = PACKAGE_NAME,
    val version: Int = PACKAGE_VERSION,
) {

    /**
     * Maps every task in this package to a [TaskSetupDraft] with fresh task and execution IDs.
     */
    fun toDrafts(
        identity: TaskIdentityGenerator = DefaultTaskIdentityGenerator(),
        updatedAtMillis: Long = 0L,
    ): List<TaskSetupDraft> = tasks.map { task ->
        task.toDraft(identity = identity, updatedAtMillis = updatedAtMillis)
    }

    /** Serialises this package to a [JsonValue.Obj]. */
    fun toJson(): JsonValue.Obj = jsonObject(
        "package" to packageName.toJson(),
        "version" to version.toJson(),
        "tasks" to jsonArray(tasks.map { it.toJson() }),
    )

    /** Renders this package to canonical JSON using [Json.write]. */
    fun render(): String = Companion.render(this)

    companion object {
        /** Expected `package` header value. */
        const val PACKAGE_NAME: String = "bbranch-task-package"

        /** Expected `version` integer value. */
        const val PACKAGE_VERSION: Int = 1

        /** Maximum raw input byte size allowed (1 MiB). */
        const val MAX_PACKAGE_BYTES: Int = 1024 * 1024

        /** Minimum number of tasks in a package. */
        const val MIN_TASKS: Int = 1

        /** Maximum number of tasks in a package. */
        const val MAX_TASKS: Int = 20

        private val ROOT_FIELDS: Set<String> = setOf("package", "version", "tasks")
        private val TASK_FIELDS: Set<String> = setOf(
            "repository",
            "title",
            "objective",
            "description",
            "success_criteria",
            "deliverables",
            "inputs",
            "agent_capability",
        )
        private val DELIVERABLE_FIELDS: Set<String> = setOf(
            "path",
            "required",
            "description",
            "media_type",
            "max_bytes",
        )
        private val INPUT_FIELDS: Set<String> = setOf("path", "content")

        private val FORBIDDEN_FIELDS: Set<String> = setOf(
            "task_id",
            "taskId",
            "execution_id",
            "executionId",
            "id",
            "attempt",
            "branch",
            "commit_sha",
            "commitSha",
            "base_sha",
            "baseSha",
            "base_revision",
            "digest",
            "published_digest",
            "created_by",
            "creator",
            "created_at",
            "token",
            "approved_write_paths",
            "denied_paths",
            "protected_actions",
            "policy",
            "transport",
            "transport_allowed",
            "transport_preferred",
            "transport_fallback_order",
            "execution",
            "execution_max_duration_seconds",
            "execution_max_attempts",
            "limits",
            "progress",
            "history",
            "step",
            "updated_at_millis",
            "trust",
            "validator",
            "validation",
            "encoding",
        )

        private val FENCE_OPEN_REGEX = Regex("^```[A-Za-z0-9_-]*$")

        /**
         * Parses and validates [rawText] as a `bbranch-task-package` v1 document.
         *
         * Accepts raw JSON or JSON wrapped in a single Markdown code fence. Refuses the entire
         * package on the first error, naming the 1-based task number (when applicable), field,
         * and reason.
         */
        fun parse(rawText: String): TaskPackageParseResult {
            val byteSize = rawText.toByteArray(Charsets.UTF_8).size
            if (byteSize > MAX_PACKAGE_BYTES) {
                return failure(
                    taskNumber = null,
                    field = "package",
                    reason = "Package exceeds the 1 MB ($MAX_PACKAGE_BYTES bytes) limit ($byteSize bytes).",
                )
            }

            val stripped = stripCodeFence(rawText)
                ?: return failure(
                    taskNumber = null,
                    field = "package",
                    reason = rawFenceErrorReason(rawText),
                )

            val rootValue = try {
                Json.parse(stripped)
            } catch (failure: JsonParseException) {
                return failure(
                    taskNumber = null,
                    field = "package",
                    reason = "Invalid JSON: " + (failure.message ?: "could not parse document."),
                )
            }

            val root = rootValue.asObject()
                ?: return failure(
                    taskNumber = null,
                    field = "package",
                    reason = "Root JSON value must be an object.",
                )

            findDisallowedField(root, ROOT_FIELDS)?.let { badKey ->
                return failure(
                    taskNumber = null,
                    field = badKey,
                    reason = disallowedFieldReason(badKey),
                )
            }

            val packageHeader = root.fields["package"]
                ?: return failure(null, "package", "Missing required field 'package'.")
            val packageText = (packageHeader as? JsonValue.Text)?.value
                ?: return failure(null, "package", "Field 'package' must be a string.")
            if (packageText != PACKAGE_NAME) {
                return failure(null, "package", "Expected '$PACKAGE_NAME', found '$packageText'.")
            }

            val versionValue = root.fields["version"]
                ?: return failure(null, "version", "Missing required field 'version'.")
            val versionNum = (versionValue as? JsonValue.Num)?.literal?.toLongOrNull()
                ?: return failure(null, "version", "Field 'version' must be integer $PACKAGE_VERSION.")
            if (versionNum != PACKAGE_VERSION.toLong()) {
                return failure(
                    null,
                    "version",
                    "Unsupported package version $versionNum; expected $PACKAGE_VERSION.",
                )
            }

            val tasksValue = root.fields["tasks"]
                ?: return failure(null, "tasks", "Missing required field 'tasks'.")
            val tasksArray = (tasksValue as? JsonValue.Arr)?.items
                ?: return failure(null, "tasks", "Field 'tasks' must be an array.")
            if (tasksArray.size < MIN_TASKS) {
                return failure(null, "tasks", "Package must contain at least $MIN_TASKS task.")
            }
            if (tasksArray.size > MAX_TASKS) {
                return failure(
                    null,
                    "tasks",
                    "Package must contain at most $MAX_TASKS tasks (found ${tasksArray.size}).",
                )
            }

            val parsedTasks = ArrayList<TaskPackageTask>(tasksArray.size)
            for (index in tasksArray.indices) {
                val taskNumber = index + 1
                when (val taskResult = parseTask(tasksArray[index], taskNumber)) {
                    is TaskParseOutcome.Valid -> parsedTasks += taskResult.task
                    is TaskParseOutcome.Invalid -> return TaskPackageParseResult.Failure(taskResult.error)
                }
            }

            return TaskPackageParseResult.Success(
                TaskPackage(
                    packageName = PACKAGE_NAME,
                    version = PACKAGE_VERSION,
                    tasks = parsedTasks,
                ),
            )
        }

        /** Renders [taskPackage] as canonical JSON using [Json.write]. */
        fun render(taskPackage: TaskPackage): String = Json.write(taskPackage.toJson())

        /** Converts a list of [TaskSetupDraft] values into a [TaskPackage]. */
        fun fromDrafts(drafts: List<TaskSetupDraft>): TaskPackage =
            TaskPackage(tasks = drafts.map { fromDraft(it) })

        /** Converts a single [TaskSetupDraft] into a [TaskPackageTask]. */
        fun fromDraft(draft: TaskSetupDraft): TaskPackageTask = TaskPackageTask(
            repository = draft.repository.trim().takeIf { it.isNotEmpty() },
            title = draft.title.trim(),
            objective = draft.objective.trim(),
            description = draft.description.trim(),
            successCriteria = draft.successCriteria.map { it.trim() }.filter { it.isNotEmpty() },
            deliverables = draft.deliverables.map { deliverable ->
                TaskPackageDeliverable(
                    path = PathPolicy.canonical(deliverable.path.trim()),
                    required = deliverable.required,
                    description = deliverable.description.trim(),
                    mediaType = deliverable.mediaType?.trim()?.takeIf { it.isNotEmpty() },
                    maxBytes = deliverable.maxBytes?.takeIf { it > 0L },
                )
            },
            inputs = draft.inputs.map { input ->
                TaskPackageInput(
                    path = PathPolicy.canonical(input.path.trim()),
                    content = input.content,
                )
            },
            agentCapability = when (draft.capability) {
                AgentCapability.WRITES_FILES -> AgentCapability.UNSURE
                else -> draft.capability
            },
        )

        private fun parseTask(value: JsonValue, taskNumber: Int): TaskParseOutcome {
            val obj = value.asObject()
                ?: return TaskParseOutcome.Invalid(
                    TaskPackageError(taskNumber, "tasks[${taskNumber - 1}]", "Task must be a JSON object."),
                )

            findDisallowedField(obj, TASK_FIELDS)?.let { badKey ->
                return TaskParseOutcome.Invalid(
                    TaskPackageError(taskNumber, badKey, disallowedFieldReason(badKey)),
                )
            }

            val repository = when (val repoVal = obj.fields["repository"]) {
                null, JsonValue.Null -> null
                is JsonValue.Text -> repoVal.value.trim().takeIf { it.isNotEmpty() }
                else -> return TaskParseOutcome.Invalid(
                    TaskPackageError(taskNumber, "repository", "Field 'repository' must be a string."),
                )
            }

            val title = when (val titleVal = obj.fields["title"]) {
                null, JsonValue.Null -> return TaskParseOutcome.Invalid(
                    TaskPackageError(taskNumber, "title", "Missing required field 'title'."),
                )
                is JsonValue.Text -> titleVal.value.trim().ifEmpty {
                    return TaskParseOutcome.Invalid(
                        TaskPackageError(taskNumber, "title", "Field 'title' must not be blank."),
                    )
                }
                else -> return TaskParseOutcome.Invalid(
                    TaskPackageError(taskNumber, "title", "Field 'title' must be a string."),
                )
            }

            val objective = when (val objVal = obj.fields["objective"]) {
                null, JsonValue.Null -> return TaskParseOutcome.Invalid(
                    TaskPackageError(taskNumber, "objective", "Missing required field 'objective'."),
                )
                is JsonValue.Text -> objVal.value.trim().ifEmpty {
                    return TaskParseOutcome.Invalid(
                        TaskPackageError(taskNumber, "objective", "Field 'objective' must not be blank."),
                    )
                }
                else -> return TaskParseOutcome.Invalid(
                    TaskPackageError(taskNumber, "objective", "Field 'objective' must be a string."),
                )
            }

            val description = when (val descVal = obj.fields["description"]) {
                null, JsonValue.Null -> ""
                is JsonValue.Text -> descVal.value.trim()
                else -> return TaskParseOutcome.Invalid(
                    TaskPackageError(taskNumber, "description", "Field 'description' must be a string."),
                )
            }

            val criteriaVal = obj.fields["success_criteria"]
                ?: return TaskParseOutcome.Invalid(
                    TaskPackageError(taskNumber, "success_criteria", "Missing required field 'success_criteria'."),
                )
            val criteriaItems = (criteriaVal as? JsonValue.Arr)?.items
                ?: return TaskParseOutcome.Invalid(
                    TaskPackageError(taskNumber, "success_criteria", "Field 'success_criteria' must be an array."),
                )
            if (criteriaItems.isEmpty()) {
                return TaskParseOutcome.Invalid(
                    TaskPackageError(taskNumber, "success_criteria", "At least one success criterion is required."),
                )
            }
            val successCriteria = ArrayList<String>(criteriaItems.size)
            for (k in criteriaItems.indices) {
                val itemText = (criteriaItems[k] as? JsonValue.Text)?.value
                    ?: return TaskParseOutcome.Invalid(
                        TaskPackageError(taskNumber, "success_criteria[$k]", "Success criterion must be a string."),
                    )
                val trimmed = itemText.trim()
                if (trimmed.isEmpty()) {
                    return TaskParseOutcome.Invalid(
                        TaskPackageError(taskNumber, "success_criteria[$k]", "Success criterion must not be blank."),
                    )
                }
                successCriteria += trimmed
            }

            val deliverablesVal = obj.fields["deliverables"]
                ?: return TaskParseOutcome.Invalid(
                    TaskPackageError(taskNumber, "deliverables", "Missing required field 'deliverables'."),
                )
            val deliverableItems = (deliverablesVal as? JsonValue.Arr)?.items
                ?: return TaskParseOutcome.Invalid(
                    TaskPackageError(taskNumber, "deliverables", "Field 'deliverables' must be an array."),
                )
            if (deliverableItems.isEmpty()) {
                return TaskParseOutcome.Invalid(
                    TaskPackageError(taskNumber, "deliverables", "At least one deliverable is required."),
                )
            }
            val deliverables = ArrayList<TaskPackageDeliverable>(deliverableItems.size)
            val seenDeliverablePaths = HashSet<String>()
            for (k in deliverableItems.indices) {
                val fieldPrefix = "deliverables[$k]"
                val itemObj = deliverableItems[k].asObject()
                    ?: return TaskParseOutcome.Invalid(
                        TaskPackageError(taskNumber, fieldPrefix, "Deliverable must be a JSON object."),
                    )
                findDisallowedField(itemObj, DELIVERABLE_FIELDS)?.let { badKey ->
                    return TaskParseOutcome.Invalid(
                        TaskPackageError(taskNumber, "$fieldPrefix.$badKey", disallowedFieldReason(badKey)),
                    )
                }
                val rawPath = when (val pathVal = itemObj.fields["path"]) {
                    null, JsonValue.Null -> return TaskParseOutcome.Invalid(
                        TaskPackageError(taskNumber, "$fieldPrefix.path", "Missing required field 'path'."),
                    )
                    is JsonValue.Text -> pathVal.value.trim()
                    else -> return TaskParseOutcome.Invalid(
                        TaskPackageError(taskNumber, "$fieldPrefix.path", "Field 'path' must be a string."),
                    )
                }
                validatePolicyPath(rawPath)?.let { reason ->
                    return TaskParseOutcome.Invalid(
                        TaskPackageError(taskNumber, "$fieldPrefix.path", reason),
                    )
                }
                val canonicalPath = PathPolicy.canonical(rawPath)
                if (!seenDeliverablePaths.add(PathPolicy.duplicateKey(canonicalPath))) {
                    return TaskParseOutcome.Invalid(
                        TaskPackageError(
                            taskNumber,
                            "$fieldPrefix.path",
                            "Duplicate deliverable path '$canonicalPath'.",
                        ),
                    )
                }

                val required = when (val reqVal = itemObj.fields["required"]) {
                    null, JsonValue.Null -> true
                    is JsonValue.Bool -> reqVal.value
                    else -> return TaskParseOutcome.Invalid(
                        TaskPackageError(taskNumber, "$fieldPrefix.required", "Field 'required' must be a boolean."),
                    )
                }
                val itemDescription = when (val dVal = itemObj.fields["description"]) {
                    null, JsonValue.Null -> ""
                    is JsonValue.Text -> dVal.value.trim()
                    else -> return TaskParseOutcome.Invalid(
                        TaskPackageError(
                            taskNumber,
                            "$fieldPrefix.description",
                            "Field 'description' must be a string.",
                        ),
                    )
                }
                val mediaType = when (val mtVal = itemObj.fields["media_type"]) {
                    null, JsonValue.Null -> null
                    is JsonValue.Text -> mtVal.value.trim().ifEmpty {
                        return TaskParseOutcome.Invalid(
                            TaskPackageError(
                                taskNumber,
                                "$fieldPrefix.media_type",
                                "Field 'media_type' must not be blank.",
                            ),
                        )
                    }
                    else -> return TaskParseOutcome.Invalid(
                        TaskPackageError(taskNumber, "$fieldPrefix.media_type", "Field 'media_type' must be a string."),
                    )
                }
                val maxBytes = when (val mbVal = itemObj.fields["max_bytes"]) {
                    null, JsonValue.Null -> null
                    is JsonValue.Num -> {
                        val parsed = mbVal.literal.toLongOrNull()
                        if (parsed == null || parsed <= 0L) {
                            return TaskParseOutcome.Invalid(
                                TaskPackageError(
                                    taskNumber,
                                    "$fieldPrefix.max_bytes",
                                    "Field 'max_bytes' must be a positive integer.",
                                ),
                            )
                        }
                        parsed
                    }
                    else -> return TaskParseOutcome.Invalid(
                        TaskPackageError(
                            taskNumber,
                            "$fieldPrefix.max_bytes",
                            "Field 'max_bytes' must be a positive integer.",
                        ),
                    )
                }

                deliverables += TaskPackageDeliverable(
                    path = canonicalPath,
                    required = required,
                    description = itemDescription,
                    mediaType = mediaType,
                    maxBytes = maxBytes,
                )
            }

            val inputs = when (val inputsVal = obj.fields["inputs"]) {
                null, JsonValue.Null -> emptyList()
                is JsonValue.Arr -> {
                    val list = ArrayList<TaskPackageInput>(inputsVal.items.size)
                    val seenInputPaths = HashSet<String>()
                    for (k in inputsVal.items.indices) {
                        val fieldPrefix = "inputs[$k]"
                        val itemObj = inputsVal.items[k].asObject()
                            ?: return TaskParseOutcome.Invalid(
                                TaskPackageError(taskNumber, fieldPrefix, "Input must be a JSON object."),
                            )
                        findDisallowedField(itemObj, INPUT_FIELDS)?.let { badKey ->
                            return TaskParseOutcome.Invalid(
                                TaskPackageError(taskNumber, "$fieldPrefix.$badKey", disallowedFieldReason(badKey)),
                            )
                        }
                        val rawPath = when (val pathVal = itemObj.fields["path"]) {
                            null, JsonValue.Null -> return TaskParseOutcome.Invalid(
                                TaskPackageError(taskNumber, "$fieldPrefix.path", "Missing required field 'path'."),
                            )
                            is JsonValue.Text -> pathVal.value.trim()
                            else -> return TaskParseOutcome.Invalid(
                                TaskPackageError(taskNumber, "$fieldPrefix.path", "Field 'path' must be a string."),
                            )
                        }
                        validatePolicyPath(rawPath)?.let { reason ->
                            return TaskParseOutcome.Invalid(
                                TaskPackageError(taskNumber, "$fieldPrefix.path", reason),
                            )
                        }
                        val canonicalPath = PathPolicy.canonical(rawPath)
                        if (!seenInputPaths.add(PathPolicy.duplicateKey(canonicalPath))) {
                            return TaskParseOutcome.Invalid(
                                TaskPackageError(
                                    taskNumber,
                                    "$fieldPrefix.path",
                                    "Duplicate input path '$canonicalPath'.",
                                ),
                            )
                        }
                        val content = when (val contentVal = itemObj.fields["content"]) {
                            null, JsonValue.Null -> return TaskParseOutcome.Invalid(
                                TaskPackageError(
                                    taskNumber,
                                    "$fieldPrefix.content",
                                    "Missing required field 'content'.",
                                ),
                            )
                            is JsonValue.Text -> contentVal.value
                            else -> return TaskParseOutcome.Invalid(
                                TaskPackageError(
                                    taskNumber,
                                    "$fieldPrefix.content",
                                    "Field 'content' must be a string.",
                                ),
                            )
                        }
                        list += TaskPackageInput(path = canonicalPath, content = content)
                    }
                    list
                }
                else -> return TaskParseOutcome.Invalid(
                    TaskPackageError(taskNumber, "inputs", "Field 'inputs' must be an array."),
                )
            }

            val capability = when (val capVal = obj.fields["agent_capability"]) {
                null, JsonValue.Null -> AgentCapability.UNSURE
                is JsonValue.Text -> capabilityFromWire(capVal.value)
                    ?: return TaskParseOutcome.Invalid(
                        TaskPackageError(
                            taskNumber,
                            "agent_capability",
                            "Unsupported agent_capability '${capVal.value}'; expected git, patch, text, or unsure.",
                        ),
                    )
                else -> return TaskParseOutcome.Invalid(
                    TaskPackageError(
                        taskNumber,
                        "agent_capability",
                        "Field 'agent_capability' must be a string.",
                    ),
                )
            }

            return TaskParseOutcome.Valid(
                TaskPackageTask(
                    repository = repository,
                    title = title,
                    objective = objective,
                    description = description,
                    successCriteria = successCriteria,
                    deliverables = deliverables,
                    inputs = inputs,
                    agentCapability = capability,
                ),
            )
        }

        private fun validatePolicyPath(path: String): String? {
            PathPolicy.rejectionReason(path)?.let { return it }
            if (PathPolicy.isDenied(path, PolicyBlock.DEFAULT_DENIED_PATHS)) {
                return "The path '$path' lies inside a denied location."
            }
            return null
        }

        private fun findDisallowedField(obj: JsonValue.Obj, allowed: Set<String>): String? =
            obj.fields.keys.filter { it !in allowed }.sorted().firstOrNull()

        private fun disallowedFieldReason(field: String): String = if (field in FORBIDDEN_FIELDS) {
            "Forbidden field '$field' is not allowed in a task package."
        } else {
            "Unknown field '$field' is not allowed in a task package."
        }

        private fun capabilityFromWire(wire: String): AgentCapability? = when (wire) {
            "git" -> AgentCapability.RUNS_GIT
            "patch" -> AgentCapability.PATCH_ONLY
            "text" -> AgentCapability.TEXT_ONLY
            "unsure" -> AgentCapability.UNSURE
            else -> null
        }

        private fun stripCodeFence(rawText: String): String? {
            val trimmed = rawText.trim()
            if (trimmed.isEmpty()) {
                return null
            }
            if (!trimmed.startsWith("```")) {
                return trimmed
            }
            val firstNewline = trimmed.indexOf('\n')
            if (firstNewline == -1) {
                return null
            }
            val openLine = trimmed.substring(0, firstNewline).trim()
            if (!FENCE_OPEN_REGEX.matches(openLine)) {
                return null
            }
            val rest = trimmed.substring(firstNewline + 1)
            if (!rest.endsWith("```")) {
                return null
            }
            val body = rest.removeSuffix("```").trim()
            return body.takeIf { it.isNotEmpty() }
        }

        private fun rawFenceErrorReason(rawText: String): String {
            val trimmed = rawText.trim()
            if (trimmed.isEmpty()) {
                return "Task package is empty."
            }
            if (!trimmed.startsWith("```")) {
                return "Task package is empty."
            }
            val firstNewline = trimmed.indexOf('\n')
            if (firstNewline == -1) {
                return "The Markdown code fence is not closed."
            }
            val openLine = trimmed.substring(0, firstNewline).trim()
            if (!FENCE_OPEN_REGEX.matches(openLine)) {
                return "The Markdown code fence header is not valid."
            }
            val rest = trimmed.substring(firstNewline + 1)
            if (!rest.endsWith("```")) {
                return "The Markdown code fence is not closed."
            }
            return "Task package inside the code fence is empty."
        }

        private fun failure(taskNumber: Int?, field: String, reason: String): TaskPackageParseResult.Failure =
            TaskPackageParseResult.Failure(TaskPackageError(taskNumber, field, reason))
    }
}

private sealed interface TaskParseOutcome {
    data class Valid(val task: TaskPackageTask) : TaskParseOutcome
    data class Invalid(val error: TaskPackageError) : TaskParseOutcome
}

/**
 * Structured error returned when parsing or validating a [TaskPackage] fails.
 *
 * @property taskNumber 1-based task index within `tasks`, or null for package-level failures.
 * @property field field path that failed validation.
 * @property reason plain-language explanation of the refusal.
 */
data class TaskPackageError(
    val taskNumber: Int?,
    val field: String,
    val reason: String,
) {
    /** Formatted message naming the task number (when applicable), field, and reason. */
    val message: String = buildString {
        if (taskNumber != null) {
            append("Task ")
            append(taskNumber)
            append(", ")
        }
        append(field)
        append(": ")
        append(reason)
    }
}

private fun capabilityToWire(capability: AgentCapability): String = when (capability) {
    AgentCapability.RUNS_GIT -> "git"
    AgentCapability.PATCH_ONLY -> "patch"
    AgentCapability.TEXT_ONLY -> "text"
    AgentCapability.UNSURE, AgentCapability.WRITES_FILES -> "unsure"
}

/**
 * Result of parsing and validating a `bbranch-task-package` document.
 */
sealed interface TaskPackageParseResult {
    /** The package passed all validation checks. */
    data class Success(val taskPackage: TaskPackage) : TaskPackageParseResult

    /** The package was refused on the first invalid condition. */
    data class Failure(val error: TaskPackageError) : TaskPackageParseResult
}
