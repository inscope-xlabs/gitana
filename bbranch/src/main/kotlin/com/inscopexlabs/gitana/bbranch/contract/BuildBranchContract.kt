package com.inscopexlabs.gitana.bbranch.contract

import com.inscopexlabs.gitana.bbranch.v31.schema.CompiledSchema
import com.inscopexlabs.gitana.task.contract.AcceptanceCriterion
import com.inscopexlabs.gitana.task.contract.TaskAuthority
import com.inscopexlabs.gitana.task.contract.TaskBoundary
import com.inscopexlabs.gitana.task.contract.TaskConstraints
import com.inscopexlabs.gitana.task.contract.TaskContract
import com.inscopexlabs.gitana.task.contract.TaskContractFactory
import com.inscopexlabs.gitana.task.contract.TaskContractVersion
import com.inscopexlabs.gitana.task.contract.TaskCore
import com.inscopexlabs.gitana.task.contract.TaskDeliverable
import com.inscopexlabs.gitana.task.contract.TaskInput
import com.inscopexlabs.gitana.task.contract.TaskIssue
import com.inscopexlabs.gitana.task.contract.TaskIssueCode
import com.inscopexlabs.gitana.task.contract.TaskValue
import com.inscopexlabs.gitana.task.contract.Verification
import java.security.MessageDigest
import java.time.Instant
import java.time.format.DateTimeParseException

/**
 * Build Branch [TaskContract] subtype (`typeId = gitana.buildbranch`).
 *
 * The BTC document is authoritative. [TaskCore] is a read-only projection; the whole document
 * is kept in extension fields so the mapping drops nothing (design P0.4 / ADD-005).
 *
 * Wire form for new work is BTC 1.3. Legacy 1.1 and 1.2 documents are wrapped with their
 * original bytes unchanged (CON-2, CON-3).
 */
class BuildBranchContract private constructor(
    core: TaskCore,
    private val document: JsonValue.Obj,
    private val storedCanonicalBytes: ByteArray?,
    private val storedDigest: String?,
    private val wireVersion: String,
    private val readOnlyLegacy: Boolean,
) : TaskContract(core) {

    override val typeId: String get() = TYPE_ID
    override val typeVersion: Int get() = TYPE_VERSION

    /** Parsed BTC document (1.1, 1.2 or 1.3). */
    val btcDocument: JsonValue.Obj get() = document

    /** Wire version string (`1.1`, `1.2` or `1.3`). */
    val btcWireVersion: String get() = wireVersion

    /** True when this is a legacy 1.1/1.2 wrap that must not be treated as a freezable 1.3 draft. */
    val isLegacyReadOnly: Boolean get() = readOnlyLegacy

    /**
     * Canonical bytes of the stored document. For a frozen revision these are the verbatim
     * published bytes; otherwise they are the canonical serialisation of [document].
     */
    val canonicalBytes: ByteArray
        get() = storedCanonicalBytes ?: Json.write(document).toByteArray(Charsets.UTF_8)

    /** Lowercase hex SHA-256 of [canonicalBytes]. */
    val contractSha: String
        get() = storedDigest ?: sha256Hex(canonicalBytes)

    override fun extensionFields(): Map<String, TaskValue> {
        val fields = linkedMapOf<String, TaskValue>(
            EXT_DOCUMENT to jsonToTaskValue(document),
        )
        val digest = storedDigest
        if (digest != null) {
            fields[EXT_CANONICAL_DIGEST] = TaskValue.Text(digest)
        }
        return fields
    }

    override fun onValidate(): List<TaskIssue> {
        val issues = mutableListOf<TaskIssue>()
        when (wireVersion) {
            "1.3" -> {
                issues += validateBtc13(document)
                val projected = projectTaskCore(document, core.revision, core.updatedAtMillis)
                if (projected != core) {
                    issues += TaskIssue(
                        TaskIssueCode.CONFLICT,
                        "core",
                        "TaskCore does not match the projection of the BTC document.",
                    )
                }
            }
            "1.1", "1.2" -> {
                // Legacy: do not invent created_by / created_at. Flag when base validation fails.
                if (readOnlyLegacy) {
                    issues += TaskIssue(
                        TaskIssueCode.UNSUPPORTED_VERSION,
                        "btc.version",
                        "Legacy BTC $wireVersion is read-only; continue only with a new 1.3 revision.",
                    )
                }
            }
            else -> {
                issues += TaskIssue(
                    TaskIssueCode.UNSUPPORTED_VERSION,
                    "btc.version",
                    "Unsupported BTC wire version.",
                )
            }
        }
        return issues
    }

    companion object {
        const val TYPE_ID: String = "gitana.buildbranch"
        const val TYPE_VERSION: Int = 1
        const val EXT_DOCUMENT: String = "document"
        const val EXT_CANONICAL_DIGEST: String = "canonical_digest"
        const val BTC_NAME: String = "build-task"
        const val BTC_VERSION_13: String = "1.3"

        val FACTORY = TaskContractFactory { typeVersion, core, fields ->
            require(typeVersion == TYPE_VERSION) { "Unsupported typeVersion: $typeVersion" }
            val documentValue = fields[EXT_DOCUMENT]
                ?: throw IllegalArgumentException("extension field document is required")
            val document = taskValueToJson(documentValue).asObject()
                ?: throw IllegalArgumentException("document must be an object")
            val digest = (fields[EXT_CANONICAL_DIGEST] as? TaskValue.Text)?.value
            val bytes = digest?.let {
                // Restore uses the document as source of truth; digest is recorded when frozen.
                Json.write(document).toByteArray(Charsets.UTF_8)
            }
            val version = document.obj("contract")?.string("version") ?: "1.3"
            val legacy = version == "1.1" || version == "1.2"
            BuildBranchContract(
                core = core,
                document = document,
                storedCanonicalBytes = if (digest != null) bytes else null,
                storedDigest = digest,
                wireVersion = version,
                readOnlyLegacy = legacy,
            )
        }

        /** Builds a draft or frozen BTC 1.3 contract from a document object. */
        fun fromBtc13(
            document: JsonValue.Obj,
            revision: Int = 1,
            updatedAtMillis: Long? = null,
            frozenBytes: ByteArray? = null,
            frozenDigest: String? = null,
        ): BuildBranchContract {
            val version = document.obj("contract")?.string("version")
            require(version == BTC_VERSION_13) { "Expected BTC 1.3, found $version" }
            val createdAt = parseCreatedAtMillis(document.obj("contract")?.string("created_at"))
            val core = projectTaskCore(document, revision, updatedAtMillis ?: createdAt)
            val bytes = frozenBytes ?: Json.write(document).toByteArray(Charsets.UTF_8)
            val digest = frozenDigest ?: sha256Hex(bytes)
            val useFrozen = frozenBytes != null || frozenDigest != null
            return BuildBranchContract(
                core = core,
                document = document,
                storedCanonicalBytes = if (useFrozen) bytes else null,
                storedDigest = if (useFrozen) digest else null,
                wireVersion = BTC_VERSION_13,
                readOnlyLegacy = false,
            )
        }

        /**
         * Wraps a legacy BTC 1.1 or 1.2 document without changing its bytes.
         * Missing framework fields are not invented (CON-5).
         */
        fun wrapLegacy(
            wireVersion: String,
            canonicalBytes: ByteArray,
            revision: Int = 1,
        ): BuildBranchContract {
            require(wireVersion == "1.1" || wireVersion == "1.2") {
                "wrapLegacy expects 1.1 or 1.2, found $wireVersion"
            }
            val document = Json.parse(canonicalBytes.toString(Charsets.UTF_8)).asObject()
                ?: throw IllegalArgumentException("Legacy contract must be a JSON object")
            val digest = sha256Hex(canonicalBytes)
            val core = projectLegacyCore(document, wireVersion, revision)
            return BuildBranchContract(
                core = core,
                document = document,
                storedCanonicalBytes = canonicalBytes.copyOf(),
                storedDigest = digest,
                wireVersion = wireVersion,
                readOnlyLegacy = true,
            )
        }

        private fun projectLegacyCore(
            document: JsonValue.Obj,
            wireVersion: String,
            revision: Int,
        ): TaskCore {
            val task = document.obj("task")
            val repository = document.obj("repository")
            val contract = document.obj("contract")
            val taskId = task?.string("task_id").orEmpty().ifBlank { "legacy-unknown" }
            val boundaryId = repository?.string("repository_id")
                ?: repository?.string("repository")
                ?: "legacy-repo"
            val createdBy = contract?.string("created_by").orEmpty() // may be blank → validation flags
            val createdAt = parseCreatedAtMillis(contract?.string("created_at"))
            val title = task?.string("title").orEmpty()
            val objective = task?.string("objective").orEmpty()
            val description = task?.string("description").orEmpty()
            val deliverables = projectDeliverables(document)
            val acceptance = projectAcceptance(document)
            val authority = projectAuthority(document)
            val inputs = projectInputs(document)
            val constraints = projectConstraints(document)
            return TaskCore(
                taskId = taskId,
                boundary = TaskBoundary.Repository(boundaryId),
                createdBy = createdBy,
                createdAtMillis = createdAt,
                title = title,
                objective = objective,
                deliverables = deliverables.ifEmpty {
                    listOf(
                        TaskDeliverable(
                            id = "legacy-placeholder",
                            description = "legacy",
                            artifactType = "file",
                        ),
                    )
                },
                acceptance = acceptance.ifEmpty {
                    listOf(
                        AcceptanceCriterion(
                            id = "criterion-1",
                            description = "legacy",
                            verification = Verification.HumanReview("operator"),
                        ),
                    )
                },
                authority = if (authority.effectiveOperations.isEmpty()) {
                    TaskAuthority(allowedOperations = setOf("repository.read"))
                } else {
                    authority
                },
                contractVersion = TaskContractVersion.CURRENT,
                revision = revision,
                updatedAtMillis = createdAt,
                description = description,
                inputs = inputs,
                constraints = constraints,
                originReference = contract?.string("supersedes_task_id"),
            )
        }

        internal fun projectTaskCore(
            document: JsonValue.Obj,
            revision: Int,
            updatedAtMillis: Long,
        ): TaskCore {
            val task = document.obj("task") ?: JsonValue.Obj(emptyMap())
            val repository = document.obj("repository") ?: JsonValue.Obj(emptyMap())
            val contract = document.obj("contract") ?: JsonValue.Obj(emptyMap())
            val taskId = task.string("task_id").orEmpty()
            val boundaryId = repository.string("repository_id")
                ?: repository.string("repository").orEmpty()
            val createdBy = contract.string("created_by").orEmpty()
            val createdAt = parseCreatedAtMillis(contract.string("created_at"))
            return TaskCore(
                taskId = taskId,
                boundary = TaskBoundary.Repository(boundaryId),
                createdBy = createdBy,
                createdAtMillis = createdAt,
                title = task.string("title").orEmpty(),
                objective = task.string("objective").orEmpty(),
                deliverables = projectDeliverables(document),
                acceptance = projectAcceptance(document),
                authority = projectAuthority(document),
                contractVersion = TaskContractVersion.CURRENT,
                revision = revision,
                updatedAtMillis = updatedAtMillis,
                description = task.string("description").orEmpty(),
                inputs = projectInputs(document),
                constraints = projectConstraints(document),
                originReference = contract.string("supersedes_task_id"),
            )
        }

        private fun projectDeliverables(document: JsonValue.Obj): List<TaskDeliverable> {
            val artifacts = document.obj("delivery")?.array("required_artifacts").orEmpty()
            return artifacts.mapNotNull { entry ->
                val obj = entry.asObject() ?: return@mapNotNull null
                val required = obj.fields["required"]?.let { (it as? JsonValue.Bool)?.value } ?: true
                if (!required) return@mapNotNull null
                val path = obj.string("path") ?: return@mapNotNull null
                val id = if (IDENTIFIER.matches(path)) path else "artifact-" + sha256Hex(path.toByteArray()).take(16)
                val description = obj.string("description")?.takeIf { it.isNotBlank() } ?: path
                val artifactType = obj.string("media_type")?.takeIf { it.isNotBlank() } ?: "file"
                TaskDeliverable(
                    id = id,
                    description = description,
                    artifactType = artifactType,
                    destination = path,
                )
            }
        }

        private fun projectAcceptance(document: JsonValue.Obj): List<AcceptanceCriterion> {
            val criteria = mutableListOf<AcceptanceCriterion>()
            val success = document.obj("task")?.array("success_criteria").orEmpty()
            success.forEachIndexed { index, value ->
                val text = (value as? JsonValue.Text)?.value ?: return@forEachIndexed
                criteria += AcceptanceCriterion(
                    id = "criterion-${index + 1}",
                    description = text,
                    verification = Verification.HumanReview("operator"),
                    mandatory = true,
                )
            }
            val invariants = document.obj("acceptance")?.array("checkable_invariants").orEmpty()
            invariants.forEach { entry ->
                val obj = entry.asObject() ?: return@forEach
                val path = obj.string("path") ?: return@forEach
                val version = obj.string("version") ?: "1"
                val id = obj.string("id") ?: path
                criteria += AcceptanceCriterion(
                    id = "invariant:$id",
                    description = path,
                    verification = Verification.Automated("$id@$version"),
                    mandatory = true,
                )
            }
            return criteria
        }

        private fun projectAuthority(document: JsonValue.Obj): TaskAuthority {
            val profile = document.obj("contract")?.string("profile") ?: "single_branch"
            val policy = document.obj("policy")
            val allowed = linkedSetOf("repository.read")
            when (profile) {
                "dossier" -> allowed += "repository.write_response_branch"
                else -> allowed += "repository.write_approved_paths"
            }
            val allowDelete = policy?.fields?.get("allow_delete")?.let { (it as? JsonValue.Bool)?.value } == true
            if (allowDelete) {
                allowed += "repository.delete_approved_paths"
            }
            val forbidden = policy?.array("protected_actions")
                ?.mapNotNull { (it as? JsonValue.Text)?.value }
                ?.toSet()
                .orEmpty()
            return TaskAuthority(
                allowedOperations = allowed,
                forbiddenOperations = forbidden,
                approvalRequired = emptySet(),
                networkAllowed = false,
            )
        }

        private fun projectInputs(document: JsonValue.Obj): List<TaskInput> {
            return document.array("inputs").orEmpty().mapNotNull { entry ->
                val obj = entry.asObject() ?: return@mapNotNull null
                val id = obj.string("id") ?: return@mapNotNull null
                val path = obj.string("path") ?: return@mapNotNull null
                TaskInput(id = id, reference = path, description = "")
            }
        }

        private fun projectConstraints(document: JsonValue.Obj): TaskConstraints {
            val limits = linkedMapOf<String, Long>()
            document.obj("execution")?.long("max_duration_seconds")?.let {
                limits["max_duration_seconds"] = it
            }
            document.obj("execution")?.long("max_attempts")?.let {
                limits["max_attempts"] = it
            }
            val deliveryLimits = document.obj("delivery")?.obj("limits")
            deliveryLimits?.long("max_total_bytes")?.let { limits["max_total_bytes"] = it }
            deliveryLimits?.long("max_patch_bytes")?.let { limits["max_patch_bytes"] = it }
            deliveryLimits?.long("max_patch_files")?.let { limits["max_patch_files"] = it }
            return TaskConstraints(resourceLimits = limits)
        }

        private fun validateBtc13(document: JsonValue.Obj): List<TaskIssue> {
            val issues = mutableListOf<TaskIssue>()
            val schema = btc13Schema()
            val violations = schema.validate(document)
            violations.forEach { v ->
                issues += TaskIssue(TaskIssueCode.MALFORMED, v.path, v.message)
            }
            issues += crossFieldRules(document)
            return issues
        }

        private fun crossFieldRules(document: JsonValue.Obj): List<TaskIssue> {
            val issues = mutableListOf<TaskIssue>()
            val taskId = document.obj("task")?.string("task_id")
            val branch = document.obj("repository")?.string("branch")
            if (taskId != null && branch != null && !branch.endsWith(taskId)) {
                issues += TaskIssue(
                    TaskIssueCode.CONFLICT,
                    "repository.branch",
                    "Branch must end with task_id.",
                )
            }
            val approved = document.obj("policy")?.array("approved_write_paths")
                ?.mapNotNull { (it as? JsonValue.Text)?.value }
                .orEmpty()
            val denied = document.obj("policy")?.array("denied_paths")
                ?.mapNotNull { (it as? JsonValue.Text)?.value }
                .orEmpty()
            val paths = document.obj("delivery")?.array("required_artifacts")
                ?.mapNotNull { it.asObject()?.string("path") }
                .orEmpty()
            if (paths.size != paths.toSet().size) {
                issues += TaskIssue(TaskIssueCode.DUPLICATE, "delivery.required_artifacts", "Paths must be unique.")
            }
            paths.forEach { path ->
                if (path.contains("..") || path.startsWith("/")) {
                    issues += TaskIssue(TaskIssueCode.MALFORMED, "delivery.required_artifacts", "Unsafe artefact path.")
                }
                val inApproved = approved.any { path == it || path.startsWith(it.trimEnd('/') + "/") || it.endsWith("/") && path.startsWith(it) }
                val inDenied = denied.any { path == it || path.startsWith(it) }
                if (approved.isNotEmpty() && !inApproved) {
                    issues += TaskIssue(
                        TaskIssueCode.CONFLICT,
                        "delivery.required_artifacts",
                        "Artefact path is outside approved write paths.",
                    )
                }
                if (inDenied) {
                    issues += TaskIssue(
                        TaskIssueCode.CONFLICT,
                        "delivery.required_artifacts",
                        "Artefact path is denied.",
                    )
                }
            }
            return issues
        }

        private var cachedSchema: CompiledSchema? = null

        private fun btc13Schema(): CompiledSchema {
            cachedSchema?.let { return it }
            val stream = BuildBranchContract::class.java.classLoader?.getResourceAsStream("btc-1.3.schema.json")
                ?: throw IllegalStateException("btc-1.3.schema.json is not packaged with the module.")
            val text = stream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            return CompiledSchema.compile(text).also { cachedSchema = it }
        }

        private val IDENTIFIER = Regex("[A-Za-z0-9._:/-]{1,256}")
    }
}

internal fun sha256Hex(bytes: ByteArray): String =
    MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

internal fun parseCreatedAtMillis(raw: String?): Long {
    if (raw.isNullOrBlank()) return 0L
    return try {
        Instant.parse(raw).toEpochMilli()
    } catch (_: DateTimeParseException) {
        raw.toLongOrNull() ?: 0L
    }
}

internal fun jsonToTaskValue(value: JsonValue): TaskValue = when (value) {
    is JsonValue.Text -> TaskValue.Text(value.value)
    is JsonValue.Num -> TaskValue.Whole(value.literal.toLongOrNull() ?: 0L)
    is JsonValue.Bool -> TaskValue.Flag(value.value)
    is JsonValue.Null -> TaskValue.Text("")
    is JsonValue.Arr -> TaskValue.Items(value.items.map { jsonToTaskValue(it) })
    is JsonValue.Obj -> TaskValue.Fields(value.fields.mapValues { jsonToTaskValue(it.value) })
}

internal fun taskValueToJson(value: TaskValue): JsonValue = when (value) {
    is TaskValue.Text -> JsonValue.Text(value.value)
    is TaskValue.Whole -> JsonValue.Num(value.value.toString())
    is TaskValue.Flag -> JsonValue.Bool(value.value)
    is TaskValue.Items -> JsonValue.Arr(value.values.map { taskValueToJson(it) })
    is TaskValue.Fields -> JsonValue.Obj(value.values.mapValues { taskValueToJson(it.value) })
}
