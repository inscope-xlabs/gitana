package com.inscopexlabs.gitana.bbranch.contract

import java.security.MessageDigest

/** The name of the contract of the framework. */
const val CONTRACT_NAME: String = "build-task"

/** The version of the contract that this module writes. */
const val CONTRACT_VERSION: String = "1.1"

/** The major version of the contract that this module understands. */
const val SUPPORTED_CONTRACT_MAJOR: Int = 1

/** The minor version of the contract that this module understands. */
const val SUPPORTED_CONTRACT_MINOR: Int = 1

/** The transports that the POC knows. */
object Transport {
    /** The agent pushes the files to the task branch itself. */
    const val GIT_PUSH: String = "git_push"

    /** The agent replies with a structured text envelope that Gitana commits itself. */
    const val STRUCTURED_TEXT_V1: String = "structured_text_v1"

    /** The agent replies with a multi-file unified diff patch that Gitana validates and commits. */
    const val UNIFIED_DIFF_V1: String = "unified_diff_v1"

    /** Every transport that the POC knows. */
    val KNOWN: List<String> = listOf(GIT_PUSH, STRUCTURED_TEXT_V1, UNIFIED_DIFF_V1)
}

/**
 * The header of the contract.
 *
 * @property name the name of the contract.
 * @property version the version of the contract.
 */
data class ContractBlock(
    val name: String = CONTRACT_NAME,
    val version: String = CONTRACT_VERSION,
)

/**
 * The task that the contract describes.
 *
 * @property taskId the identity of the requested work.
 * @property executionId the identity of this execution attempt.
 * @property attempt the number of the attempt, one for the first run.
 * @property title the short title of the task.
 * @property objective what the agent has to do.
 * @property description the guided description of the task: requirements, constraints and context.
 * @property successCriteria the statements that the operator confirms at the collection.
 */
data class TaskBlock(
    val taskId: String,
    val executionId: String,
    val attempt: Int,
    val title: String,
    val objective: String,
    val description: String = "",
    val successCriteria: List<String>,
)

/**
 * The repository that the task runs in.
 *
 * @property provider the provider of the repository.
 * @property repository the repository in the owner/name form.
 * @property branch the disposable branch of the task.
 * @property baseRevision the commit the branch is cut from.
 * @property templateRevision the revision of the task file layout of the app.
 */
data class RepositoryBlock(
    val provider: String,
    val repository: String,
    val branch: String,
    val baseRevision: String,
    val templateRevision: String,
)

/**
 * One input file that the operator attached to the task.
 *
 * @property id the identity of the input.
 * @property path the path of the input in the repository.
 * @property mediaType the media type of the input.
 * @property trust the trust of the input; an input is always untrusted.
 * @property digest the digest of the content of the input.
 */
data class InputBlock(
    val id: String,
    val path: String,
    val mediaType: String,
    val trust: String = "untrusted",
    val digest: String? = null,
)

/**
 * The policy of the task.
 *
 * @property approvedWritePaths the roots that the agent may write to.
 * @property deniedPaths the paths that nobody may write to.
 * @property protectedActions the actions that the agent may not perform.
 */
data class PolicyBlock(
    val approvedWritePaths: List<String>,
    val deniedPaths: List<String>,
    val protectedActions: List<String> = DEFAULT_PROTECTED_ACTIONS,
) {
    companion object {
        /** The actions that are protected in every task. */
        val DEFAULT_PROTECTED_ACTIONS: List<String> = listOf("merge", "bypass_checks", "change_policy")

        /** The paths that are denied in every task. */
        val DEFAULT_DENIED_PATHS: List<String> = listOf(
            ".git/",
            ".github/workflows/",
            ".bbranch/",
        )
    }
}

/**
 * The limits of the execution of the task.
 *
 * @property maxDurationSeconds the deadline of the task.
 * @property maxAttempts the number of attempts that the task allows.
 */
data class ExecutionBlock(
    val maxDurationSeconds: Int = 7200,
    val maxAttempts: Int = 1,
)

/**
 * The transport that carries the bytes of the deliverables.
 *
 * @property allowed the transports that the task allows.
 * @property preferred the transport that the task prefers.
 * @property fallbackOrder the order in which the transports are tried.
 */
data class TransportBlock(
    val allowed: List<String>,
    val preferred: String,
    val fallbackOrder: List<String> = allowed,
)

/**
 * The limits of the delivery.
 *
 * @property maxTotalBytes the number of bytes that the whole delivery may hold.
 * @property maxPatchBytes optional maximum encoded unified diff patch payload size in bytes.
 * @property maxPatchFiles optional maximum number of distinct changed paths in one patch set.
 */
data class LimitsBlock(
    val maxTotalBytes: Long = DEFAULT_MAX_TOTAL_BYTES,
    val maxPatchBytes: Long? = null,
    val maxPatchFiles: Int? = null,
) {
    /** Effective patch payload byte limit. */
    fun effectiveMaxPatchBytes(): Long = maxPatchBytes ?: DEFAULT_MAX_PATCH_BYTES

    /** Effective maximum distinct changed files allowed per patch set. */
    fun effectiveMaxPatchFiles(): Int = maxPatchFiles ?: DEFAULT_MAX_PATCH_FILES

    companion object {
        /** Default total delivery size cap (10 MiB). */
        const val DEFAULT_MAX_TOTAL_BYTES: Long = 10L * 1024L * 1024L

        /** Default patch payload byte limit (2 MiB). */
        const val DEFAULT_MAX_PATCH_BYTES: Long = 2L * 1024L * 1024L

        /** Default maximum changed file count per patch set. */
        const val DEFAULT_MAX_PATCH_FILES: Int = 40
    }
}

/**
 * One deliverable of the task.
 *
 * @property path the path of the file in the repository.
 * @property mediaType the media type of the file.
 * @property required true when the file has to be delivered.
 * @property encoding the encoding of the content; base64 for binary content.
 * @property validation the validators that the content has to pass.
 * @property maxBytes the number of bytes that the file may hold.
 * @property description what the file is for.
 */
data class Deliverable(
    val path: String,
    val mediaType: String? = null,
    val required: Boolean = true,
    val encoding: String? = null,
    val validation: List<String> = emptyList(),
    val maxBytes: Long? = null,
    val description: String = "",
)

/**
 * The delivery part of the contract.
 *
 * @property mode the delivery mode; the POC only supports outputs_only.
 * @property transport how the bytes arrive.
 * @property requiredArtifacts the files that the task has to deliver.
 * @property limits the limits of the delivery.
 * @property archiveBeforeCleanup true when the branch may only be deleted after a verified archive.
 */
data class DeliveryBlock(
    val transport: TransportBlock,
    val requiredArtifacts: List<Deliverable>,
    val mode: String = "outputs_only",
    val limits: LimitsBlock = LimitsBlock(),
    val archiveBeforeCleanup: Boolean = true,
)

/**
 * The Build Task Contract of one task.
 *
 * The contract is the agreement between the operator, Gitana and the agent. It is frozen
 * when the operator publishes it, and the digest of its canonical form is the reference
 * that the delivery has to quote (spec v3, sections 4.3 and 4.4).
 *
 * Standard 2, Stage 5: the contract is a plain data class without a dependency, so that it
 * can be built, serialized, digested and read again inside a unit test.
 */
data class BuildTaskContract(
    val task: TaskBlock,
    val repository: RepositoryBlock,
    val policy: PolicyBlock,
    val delivery: DeliveryBlock,
    val contract: ContractBlock = ContractBlock(),
    val inputs: List<InputBlock> = emptyList(),
    val execution: ExecutionBlock = ExecutionBlock(),
    val frozenJson: String? = null,
) {

    /**
     * The canonical serialization of the contract.
     *
     * A frozen task returns the BTC 1.3 bytes that were stored at the freeze, verbatim, so
     * that the digest never depends on a rebuild (design P0.4 section 3, step 5).
     */
    fun canonicalJson(): String = frozenJson ?: Json.write(toJson())

    /** The digest of the canonical serialization of the contract. */
    fun digest(): String = digestOf(canonicalJson())

    /** The declared deliverable at [path], or null when it is not declared. */
    fun deliverableAt(path: String): Deliverable? =
        delivery.requiredArtifacts.firstOrNull { it.path == path }

    /** The paths that the task has to deliver. */
    fun requiredPaths(): List<String> =
        delivery.requiredArtifacts.filter { it.required }.map { it.path }

    /** The serialization of the contract. */
    fun toJson(): JsonValue.Obj = jsonObject(
        "contract" to jsonObject(
            "name" to contract.name.toJson(),
            "version" to contract.version.toJson(),
        ),
        "task" to jsonObject(
            "task_id" to task.taskId.toJson(),
            "execution_id" to task.executionId.toJson(),
            "attempt" to task.attempt.toJson(),
            "title" to task.title.toJson(),
            "objective" to task.objective.toJson(),
            "description" to task.description.toJson(),
            "success_criteria" to task.successCriteria.toJson(),
        ),
        "repository" to jsonObject(
            "provider" to repository.provider.toJson(),
            "repository" to repository.repository.toJson(),
            "branch" to repository.branch.toJson(),
            "base_revision" to repository.baseRevision.toJson(),
            "template_revision" to repository.templateRevision.toJson(),
        ),
        "inputs" to jsonArray(
            inputs.map { input ->
                jsonObject(
                    "id" to input.id.toJson(),
                    "path" to input.path.toJson(),
                    "media_type" to input.mediaType.toJson(),
                    "trust" to input.trust.toJson(),
                    "digest" to (input.digest ?: "").toJson(),
                ) as JsonValue
            },
        ),
        "policy" to jsonObject(
            "approved_write_paths" to policy.approvedWritePaths.toJson(),
            "denied_paths" to policy.deniedPaths.toJson(),
            "protected_actions" to policy.protectedActions.toJson(),
        ),
        "execution" to jsonObject(
            "max_duration_seconds" to execution.maxDurationSeconds.toJson(),
            "max_attempts" to execution.maxAttempts.toJson(),
        ),
        "delivery" to jsonObject(
            "mode" to delivery.mode.toJson(),
            "transport" to jsonObject(
                "allowed" to delivery.transport.allowed.toJson(),
                "preferred" to delivery.transport.preferred.toJson(),
                "fallback_order" to delivery.transport.fallbackOrder.toJson(),
            ),
            "required_artifacts" to jsonArray(
                delivery.requiredArtifacts.map { deliverable ->
                    jsonObject(
                        "path" to deliverable.path.toJson(),
                        "media_type" to (deliverable.mediaType ?: "").toJson(),
                        "required" to deliverable.required.toJson(),
                        "encoding" to (deliverable.encoding ?: "").toJson(),
                        "validation" to deliverable.validation.toJson(),
                        "max_bytes" to (deliverable.maxBytes ?: 0L).toJson(),
                        "description" to deliverable.description.toJson(),
                    ) as JsonValue
                },
            ),
            "limits" to limitsToJson(),
            "archive_before_cleanup" to delivery.archiveBeforeCleanup.toJson(),
        ),
    )

    private fun limitsToJson(): JsonValue.Obj {
        val fields = linkedMapOf<String, JsonValue>(
            "max_total_bytes" to delivery.limits.maxTotalBytes.toJson(),
        )
        delivery.limits.maxPatchBytes?.let { fields["max_patch_bytes"] = it.toJson() }
        delivery.limits.maxPatchFiles?.let { fields["max_patch_files"] = it.toLong().toJson() }
        return JsonValue.Obj(fields)
    }

    companion object {

        /**
         * Reads a contract.
         *
         * A key that this version of the module does not know is reported as an issue when
         * it sits in a block that carries the policy, because an unknown security critical
         * field has to fail closed (spec v3, section 4.6).
         */
        fun parse(text: String): ContractParseOutcome {
            val root = try {
                Json.parse(text)
            } catch (failure: JsonParseException) {
                return ContractParseOutcome(
                    null,
                    listOf(
                        ContractIssue(
                            ContractIssueCode.MALFORMED_CONTRACT,
                            "contract",
                            "The contract is not a valid JSON document: " + failure.message,
                        ),
                    ),
                )
            }
            val obj = root as? JsonValue.Obj
                ?: return ContractParseOutcome(
                    null,
                    listOf(
                        ContractIssue(
                            ContractIssueCode.MALFORMED_CONTRACT,
                            "contract",
                            "The contract is not a JSON object.",
                        ),
                    ),
                )
            val issues = mutableListOf<ContractIssue>()
            obj.obj("policy")?.let { policy ->
                issues += unknownFields(policy, setOf("approved_write_paths", "denied_paths", "protected_actions"), "policy")
            }
            obj.obj("delivery")?.let { delivery ->
                issues += unknownFields(
                    delivery,
                    setOf("mode", "transport", "required_artifacts", "limits", "archive_before_cleanup"),
                    "delivery",
                )
            }
            obj.obj("delivery")?.obj("transport")?.let { transport ->
                issues += unknownFields(
                    transport,
                    setOf("allowed", "preferred", "fallback_order"),
                    "delivery.transport",
                )
            }
            obj.obj("delivery")?.obj("limits")?.let { limits ->
                issues += unknownFields(
                    limits,
                    setOf("max_total_bytes", "max_patch_bytes", "max_patch_files"),
                    "delivery.limits",
                )
            }
            val contract = readContract(obj, issues)
            return ContractParseOutcome(contract, issues)
        }

        /** The digest of a canonical serialization. */
        fun digestOf(canonicalJson: String): String =
            sha256Hex(canonicalJson.toByteArray(Charsets.UTF_8))

        private fun unknownFields(
            obj: JsonValue.Obj,
            known: Set<String>,
            field: String,
        ): List<ContractIssue> = obj.fields.keys
            .filter { key -> key !in known }
            .sorted()
            .map { key ->
                ContractIssue(
                    ContractIssueCode.UNKNOWN_SECURITY_FIELD,
                    field + "." + key,
                    "The field " + key + " of " + field + " is not known to this version of Gitana.",
                    fix = "Remove the field, or publish the task with a Gitana that knows it.",
                )
            }

        private fun readContract(obj: JsonValue.Obj, issues: MutableList<ContractIssue>): BuildTaskContract? {
            val headerBlock = obj.obj("contract")
            val taskBlock = obj.obj("task")
            val repositoryBlock = obj.obj("repository")
            val policyBlock = obj.obj("policy")
            val deliveryBlock = obj.obj("delivery")
            if (headerBlock == null || taskBlock == null || repositoryBlock == null || policyBlock == null || deliveryBlock == null) {
                issues += ContractIssue(
                    ContractIssueCode.MALFORMED_CONTRACT,
                    "contract",
                    "The contract misses one of the blocks contract, task, repository, policy or delivery.",
                )
                return null
            }
            val artifacts = deliveryBlock.array("required_artifacts")?.map { item ->
                when (item) {
                    is JsonValue.Text -> Deliverable(path = item.value)
                    is JsonValue.Obj -> Deliverable(
                        path = item.string("path").orEmpty(),
                        mediaType = item.string("media_type")?.takeIf { it.isNotEmpty() },
                        required = item.bool("required") ?: true,
                        encoding = item.string("encoding")?.takeIf { it.isNotEmpty() },
                        validation = item.array("validation")?.mapNotNull { it.asString() }.orEmpty(),
                        maxBytes = item.long("max_bytes")?.takeIf { it > 0L },
                        description = item.string("description").orEmpty(),
                    )
                    else -> Deliverable(path = "")
                }
            }.orEmpty()
            val transportBlock = deliveryBlock.obj("transport")
            return BuildTaskContract(
                contract = ContractBlock(
                    name = headerBlock.string("name") ?: CONTRACT_NAME,
                    version = headerBlock.string("version") ?: CONTRACT_VERSION,
                ),
                task = TaskBlock(
                    taskId = taskBlock.string("task_id").orEmpty(),
                    executionId = taskBlock.string("execution_id").orEmpty(),
                    attempt = taskBlock.long("attempt")?.toInt() ?: 1,
                    title = taskBlock.string("title").orEmpty(),
                    objective = taskBlock.string("objective").orEmpty(),
                    description = taskBlock.string("description").orEmpty(),
                    successCriteria = taskBlock.array("success_criteria")?.mapNotNull { it.asString() }.orEmpty(),
                ),
                repository = RepositoryBlock(
                    provider = repositoryBlock.string("provider") ?: "github",
                    repository = repositoryBlock.string("repository").orEmpty(),
                    branch = repositoryBlock.string("branch").orEmpty(),
                    baseRevision = repositoryBlock.string("base_revision").orEmpty(),
                    templateRevision = repositoryBlock.string("template_revision").orEmpty(),
                ),
                inputs = obj.array("inputs")?.mapNotNull { item ->
                    val input = item.asObject() ?: return@mapNotNull null
                    InputBlock(
                        id = input.string("id").orEmpty(),
                        path = input.string("path").orEmpty(),
                        mediaType = input.string("media_type") ?: "text/plain",
                        trust = input.string("trust") ?: "untrusted",
                        digest = input.string("digest")?.takeIf { it.isNotEmpty() },
                    )
                }.orEmpty(),
                policy = PolicyBlock(
                    approvedWritePaths = policyBlock.array("approved_write_paths")?.mapNotNull { it.asString() }.orEmpty(),
                    deniedPaths = policyBlock.array("denied_paths")?.mapNotNull { it.asString() }.orEmpty(),
                    protectedActions = policyBlock.array("protected_actions")?.mapNotNull { it.asString() }
                        ?: PolicyBlock.DEFAULT_PROTECTED_ACTIONS,
                ),
                execution = obj.obj("execution")?.let { executionBlock ->
                    ExecutionBlock(
                        maxDurationSeconds = executionBlock.long("max_duration_seconds")?.toInt() ?: 7200,
                        maxAttempts = executionBlock.long("max_attempts")?.toInt() ?: 1,
                    )
                } ?: ExecutionBlock(),
                delivery = DeliveryBlock(
                    mode = deliveryBlock.string("mode") ?: "outputs_only",
                    transport = TransportBlock(
                        allowed = transportBlock?.array("allowed")?.mapNotNull { it.asString() }.orEmpty(),
                        preferred = transportBlock?.string("preferred").orEmpty(),
                        fallbackOrder = transportBlock?.array("fallback_order")?.mapNotNull { it.asString() }.orEmpty(),
                    ),
                    requiredArtifacts = artifacts,
                    limits = deliveryBlock.obj("limits")?.let { limits ->
                        LimitsBlock(
                            maxTotalBytes = limits.long("max_total_bytes") ?: LimitsBlock.DEFAULT_MAX_TOTAL_BYTES,
                            maxPatchBytes = limits.long("max_patch_bytes"),
                            maxPatchFiles = limits.long("max_patch_files")?.toInt(),
                        )
                    } ?: LimitsBlock(),
                    archiveBeforeCleanup = deliveryBlock.bool("archive_before_cleanup") ?: true,
                ),
            )
        }
    }
}

/**
 * The result of reading a contract.
 *
 * @property contract the contract that was read, or null when it could not be read.
 * @property issues the problems that were found while reading it.
 */
data class ContractParseOutcome(
    val contract: BuildTaskContract?,
    val issues: List<ContractIssue>,
)

/**
 * The digest of [bytes] as a lower case hexadecimal string.
 */
fun sha256Hex(bytes: ByteArray): String =
    MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { byte -> "%02x".format(byte) }
