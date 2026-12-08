package com.inscopexlabs.gitana.bbranch.setup

import com.inscopexlabs.gitana.bbranch.contract.Json
import com.inscopexlabs.gitana.bbranch.contract.array
import com.inscopexlabs.gitana.bbranch.contract.bool
import com.inscopexlabs.gitana.bbranch.contract.long
import com.inscopexlabs.gitana.bbranch.contract.obj
import com.inscopexlabs.gitana.bbranch.contract.string
import com.inscopexlabs.gitana.bbranch.contract.JsonValue
import com.inscopexlabs.gitana.bbranch.contract.asObject
import com.inscopexlabs.gitana.bbranch.contract.asString
import com.inscopexlabs.gitana.bbranch.contract.jsonArray
import com.inscopexlabs.gitana.bbranch.contract.jsonObject
import com.inscopexlabs.gitana.bbranch.contract.toJson
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

/**
 * The store of the drafts of the setup wizard.
 *
 * A draft is written on every change and it is read again when the operator comes back,
 * so that leaving the screen or closing the app loses nothing (addendum, stage 2).
 *
 * A draft never holds the GitHub token. A credential is not written to the storage of the
 * app, not even in a draft (spec v3, section 8.7).
 */
interface TaskSetupDraftStore {

    /** Writes or replaces the draft. */
    suspend fun save(draft: TaskSetupDraft)

    /** The drafts that are stored, the most recently changed first. */
    suspend fun list(): List<DraftSummary>

    /** The draft with the given identity, or null when it is not stored. */
    suspend fun load(id: String): TaskSetupDraft?

    /** Removes the draft with the given identity. */
    suspend fun delete(id: String)
}

/**
 * The store of the drafts that keeps them in memory.
 *
 * It is the store of the happy path: the draft is found again as long as the app runs.
 */
class InMemoryTaskSetupDraftStore : TaskSetupDraftStore {

    private val drafts = linkedMapOf<String, TaskSetupDraft>()

    override suspend fun save(draft: TaskSetupDraft) {
        drafts[draft.id] = draft
    }

    override suspend fun list(): List<DraftSummary> =
        drafts.values.map { it.toSummary() }.sortedByDescending { it.updatedAtMillis }

    override suspend fun load(id: String): TaskSetupDraft? = drafts[id]

    override suspend fun delete(id: String) {
        drafts.remove(id)
    }
}

/**
 * The store of the drafts that writes them into the private storage of the app.
 *
 * Standard 1, Stage 3: a failure of the file system is reported as a failure of the store
 * instead of being swallowed, so that the operator learns that the draft was not saved.
 */
class FileTaskSetupDraftStore(
    private val rootDirectory: File,
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
) : TaskSetupDraftStore {

    override suspend fun save(draft: TaskSetupDraft) = withContext(dispatcher) {
        val file = draftFile(draft.id)
        if (!file.parentFile.exists() && !file.parentFile.mkdirs()) {
            throw IOException("The folder of the drafts could not be created.")
        }
        file.writeText(Json.write(TaskSetupDraftCodec.toJson(draft)))
    }

    override suspend fun list(): List<DraftSummary> = withContext(dispatcher) {
        val directory = draftDirectory()
        if (!directory.exists()) {
            emptyList()
        } else {
            directory.listFiles()
                ?.filter { it.isFile && it.name.endsWith(".json") }
                ?.mapNotNull { file -> readDraft(file) }
                ?.map { it.toSummary() }
                ?.sortedByDescending { it.updatedAtMillis }
                ?: emptyList()
        }
    }

    override suspend fun load(id: String): TaskSetupDraft? = withContext(dispatcher) {
        val file = draftFile(id)
        if (file.exists()) readDraft(file) else null
    }

    override suspend fun delete(id: String) = withContext(dispatcher) {
        val file = draftFile(id)
        if (file.exists() && !file.delete()) {
            throw IOException("The draft could not be removed.")
        }
    }

    private fun readDraft(file: File): TaskSetupDraft? = runCatching {
        TaskSetupDraftCodec.fromJson(Json.parse(file.readText()))
    }.getOrNull()

    private fun draftDirectory(): File = File(rootDirectory, "drafts")

    private fun draftFile(id: String): File = File(draftDirectory(), id + ".json")
}

/**
 * The translation of a draft between the model and the stored document.
 *
 * The document is JSON, so that a draft can be read by the operator and by the next stage
 * of the addendum, and the keys are the same names that the contract uses.
 */
object TaskSetupDraftCodec {

    /** The document of the draft. */
    fun toJson(draft: TaskSetupDraft): JsonValue.Obj = jsonObject(
        "id" to draft.id.toJson(),
        "execution_id" to draft.executionId.toJson(),
        "template_id" to (draft.templateId ?: "").toJson(),
        "repository" to draft.repository.toJson(),
        "title" to draft.title.toJson(),
        "objective" to draft.objective.toJson(),
        "description" to draft.description.toJson(),
        "success_criteria" to draft.successCriteria.toJson(),
        "deliverables" to jsonArray(
            draft.deliverables.map { deliverable ->
                jsonObject(
                    "path" to deliverable.path.toJson(),
                    "required" to deliverable.required.toJson(),
                    "description" to deliverable.description.toJson(),
                    "media_type" to (deliverable.mediaType ?: "").toJson(),
                    "validator" to (deliverable.validator ?: "").toJson(),
                    "encoding" to (deliverable.encoding ?: "").toJson(),
                    "max_bytes" to (deliverable.maxBytes ?: 0L).toJson(),
                )
            },
        ),
        "inputs" to jsonArray(
            draft.inputs.map { input ->
                jsonObject(
                    "id" to input.id.toJson(),
                    "path" to input.path.toJson(),
                    "content" to input.content.toJson(),
                    "digest" to (input.digest ?: "").toJson(),
                )
            },
        ),
        "capability" to draft.capability.name.lowercase().toJson(),
        "execution" to jsonObject(
            "max_duration_seconds" to draft.executionMaxDurationSeconds.toJson(),
            "max_attempts" to draft.executionMaxAttempts.toJson(),
        ),
        "transport" to jsonObject(
            "allowed" to draft.transportAllowed.toJson(),
            "preferred" to draft.transportPreferred.toJson(),
            "fallback_order" to draft.transportFallbackOrder.toJson(),
        ),
        "policy" to jsonObject(
            "approved_write_paths" to draft.approvedWritePaths.toJson(),
            "denied_paths" to draft.deniedPaths.toJson(),
        ),
        "advanced_open" to draft.advancedOpen.toJson(),
        "step" to draft.step.wireName.toJson(),
        "published_digest" to (draft.publishedDigest ?: "").toJson(),
        "updated_at_millis" to draft.updatedAtMillis.toJson(),
    )

    /** The draft of the document, or null when the document is not readable. */
    fun fromJson(value: JsonValue): TaskSetupDraft? {
        val root = value.asObject() ?: return null
        val id = root.string("id")?.takeIf { it.isNotBlank() } ?: return null
        val execution = root.obj("execution")
        val transport = root.obj("transport")
        val policy = root.obj("policy")
        return TaskSetupDraft(
            id = id,
            executionId = root.string("execution_id").orEmpty(),
            templateId = root.string("template_id")?.takeIf { it.isNotEmpty() },
            repository = root.string("repository").orEmpty(),
            title = root.string("title").orEmpty(),
            objective = root.string("objective").orEmpty(),
            description = root.string("description").orEmpty(),
            successCriteria = root.array("success_criteria")?.mapNotNull { it.asString() }.orEmpty(),
            deliverables = root.array("deliverables")?.mapNotNull { item ->
                val deliverable = item.asObject() ?: return@mapNotNull null
                DraftDeliverable(
                    path = deliverable.string("path").orEmpty(),
                    required = deliverable.bool("required") ?: true,
                    description = deliverable.string("description").orEmpty(),
                    mediaType = deliverable.string("media_type")?.takeIf { it.isNotEmpty() },
                    validator = deliverable.string("validator")?.takeIf { it.isNotEmpty() },
                    encoding = deliverable.string("encoding")?.takeIf { it.isNotEmpty() },
                    maxBytes = deliverable.long("max_bytes")?.takeIf { it > 0L },
                )
            }.orEmpty(),
            inputs = root.array("inputs")?.mapNotNull { item ->
                val input = item.asObject() ?: return@mapNotNull null
                DraftInput(
                    id = input.string("id").orEmpty(),
                    path = input.string("path").orEmpty(),
                    content = input.string("content").orEmpty(),
                    digest = input.string("digest")?.takeIf { it.isNotEmpty() },
                )
            }.orEmpty(),
            capability = capabilityOf(root.string("capability")),
            executionMaxDurationSeconds = execution?.long("max_duration_seconds")?.toInt() ?: 7200,
            executionMaxAttempts = execution?.long("max_attempts")?.toInt() ?: 1,
            transportAllowed = transport?.array("allowed")?.mapNotNull { it.asString() }.orEmpty(),
            transportPreferred = transport?.string("preferred").orEmpty(),
            transportFallbackOrder = transport?.array("fallback_order")?.mapNotNull { it.asString() }.orEmpty(),
            approvedWritePaths = policy?.array("approved_write_paths")?.mapNotNull { it.asString() }.orEmpty(),
            deniedPaths = policy?.array("denied_paths")?.mapNotNull { it.asString() }.orEmpty(),
            advancedOpen = root.bool("advanced_open") ?: false,
            step = stepOf(root.string("step")),
            publishedDigest = root.string("published_digest")?.takeIf { it.isNotEmpty() },
            updatedAtMillis = root.long("updated_at_millis") ?: 0L,
        )
    }

    private fun capabilityOf(value: String?): AgentCapability =
        AgentCapability.entries.firstOrNull { it.name.lowercase() == value } ?: AgentCapability.UNSURE

    private fun stepOf(value: String?): SetupStep =
        SetupStep.entries.firstOrNull { it.wireName == value } ?: SetupStep.REPOSITORY
}

/** The short description of the draft, for the list on the home screen. */
fun TaskSetupDraft.toSummary(): DraftSummary = DraftSummary(
    id = id,
    title = title.trim().ifEmpty { "Untitled task" },
    repository = repository.trim(),
    step = step,
    updatedAtMillis = updatedAtMillis,
    published = publishedDigest != null,
)
