package com.inscopexlabs.gitana.bbranch.setup

import com.inscopexlabs.gitana.bbranch.contract.Json
import com.inscopexlabs.gitana.bbranch.contract.JsonValue
import com.inscopexlabs.gitana.bbranch.contract.array
import com.inscopexlabs.gitana.bbranch.contract.asObject
import com.inscopexlabs.gitana.bbranch.contract.asString
import com.inscopexlabs.gitana.bbranch.contract.bool
import com.inscopexlabs.gitana.bbranch.contract.long
import com.inscopexlabs.gitana.bbranch.contract.obj
import com.inscopexlabs.gitana.bbranch.contract.string
import com.inscopexlabs.gitana.bbranch.contract.jsonArray
import com.inscopexlabs.gitana.bbranch.contract.jsonObject
import com.inscopexlabs.gitana.bbranch.contract.toJson
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

/**
 * The templates of the setup wizard.
 *
 * A template pre-fills the objective, the deliverables, the validators and the success
 * criteria, so that a common task needs only a handful of taps (addendum, stage 2).
 */
object TaskTemplates {

    /** The template of a single document, the simplest task of all. */
    val SINGLE_DOCUMENT: TaskTemplate = TaskTemplate(
        id = "single-document",
        name = "Single document",
        title = "Write a document",
        objective = "Write one document that answers the objective of the task.",
        deliverables = listOf(
            DraftDeliverable(
                path = "docs/result.md",
                required = true,
                description = "The document the task asks for.",
                mediaType = "text/markdown",
                validator = "markdown-basic",
                encoding = "utf-8",
            ),
        ),
        successCriteria = listOf("The document answers the objective of the task."),
    )

    /** The template of a source file and its configuration. */
    val SOURCE_FILE_AND_CONFIG: TaskTemplate = TaskTemplate(
        id = "source-file-and-config",
        name = "Source file + config",
        title = "Add a source file",
        objective = "Add one source file and the configuration that belongs to it.",
        deliverables = listOf(
            DraftDeliverable(
                path = "src/main/kotlin/NewService.kt",
                required = true,
                description = "The new source file.",
                mediaType = "text/x-kotlin",
                validator = "brackets-balanced",
                encoding = "utf-8",
            ),
            DraftDeliverable(
                path = "config/new-service.yaml",
                required = false,
                description = "The configuration of the new source file.",
                mediaType = "application/yaml",
                validator = "yaml-parse",
                encoding = "utf-8",
            ),
        ),
        successCriteria = listOf(
            "The source file is complete and compiles.",
            "The configuration names the source file.",
        ),
    )

    /** The template of a feature that spans several files. */
    val MULTI_FILE_FEATURE: TaskTemplate = TaskTemplate(
        id = "multi-file-feature",
        name = "Multi-file feature",
        title = "Implement a feature",
        objective = "Implement the feature that the task describes, across the files it touches.",
        deliverables = listOf(
            DraftDeliverable(
                path = "src/main/kotlin/Feature.kt",
                required = true,
                description = "The implementation of the feature.",
                mediaType = "text/x-kotlin",
                validator = "brackets-balanced",
                encoding = "utf-8",
            ),
            DraftDeliverable(
                path = "src/test/kotlin/FeatureTest.kt",
                required = false,
                description = "The test of the feature.",
                mediaType = "text/x-kotlin",
                validator = "brackets-balanced",
                encoding = "utf-8",
            ),
            DraftDeliverable(
                path = "docs/feature.md",
                required = true,
                description = "The short description of the feature.",
                mediaType = "text/markdown",
                validator = "markdown-basic",
                encoding = "utf-8",
            ),
        ),
        successCriteria = listOf(
            "The feature is implemented.",
            "The test of the feature is written.",
            "The description of the feature is written.",
        ),
    )

    /** The template of a data or configuration file. */
    val DATA_OR_CONFIG: TaskTemplate = TaskTemplate(
        id = "data-or-config",
        name = "Data/config file",
        title = "Write a data file",
        objective = "Write the data or the configuration that the task asks for.",
        deliverables = listOf(
            DraftDeliverable(
                path = "config/data.json",
                required = true,
                description = "The data of the task.",
                mediaType = "application/json",
                validator = "json-parse",
                encoding = "utf-8",
            ),
        ),
        successCriteria = listOf("The data file is complete and readable."),
    )

    /** The template of a task that starts without anything. */
    val BLANK: TaskTemplate = TaskTemplate(
        id = "blank",
        name = "Blank",
        title = "",
        objective = "",
        deliverables = emptyList(),
        successCriteria = emptyList(),
    )

    /** The templates that ship with Gitana. */
    val builtIn: List<TaskTemplate> = listOf(
        SINGLE_DOCUMENT,
        SOURCE_FILE_AND_CONFIG,
        MULTI_FILE_FEATURE,
        DATA_OR_CONFIG,
        BLANK,
    )

    /** The template with the given identity, or null when it is not known. */
    fun find(id: String?): TaskTemplate? = builtIn.firstOrNull { it.id == id }
}

/**
 * The store of the templates that the operator saved.
 *
 * The templates that ship with Gitana are not in the store; only the ones that the operator
 * saved themselves are.
 */
interface TemplateStore {

    /** Writes or replaces the template. */
    suspend fun save(template: TaskTemplate)

    /** The saved templates, the most recently saved first. */
    suspend fun list(): List<TaskTemplate>

    /** Removes the saved template with the given identity. */
    suspend fun delete(id: String)
}

/** The store of the templates that keeps them in memory. */
class InMemoryTemplateStore : TemplateStore {

    private val templates = linkedMapOf<String, TaskTemplate>()

    override suspend fun save(template: TaskTemplate) {
        templates[template.id] = template
    }

    override suspend fun list(): List<TaskTemplate> = templates.values.toList()

    override suspend fun delete(id: String) {
        templates.remove(id)
    }
}

/**
 * The store of the templates that writes them into the private storage of the app.
 *
 * Standard 1, Stage 3: a failure of the file system is reported as a failure of the store
 * instead of being swallowed.
 */
class FileTemplateStore(
    private val rootDirectory: File,
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
) : TemplateStore {

    override suspend fun save(template: TaskTemplate) = withContext(dispatcher) {
        val file = templateFile(template.id)
        if (!file.parentFile.exists() && !file.parentFile.mkdirs()) {
            throw IOException("The folder of the templates could not be created.")
        }
        file.writeText(Json.write(toJson(template)))
    }

    override suspend fun list(): List<TaskTemplate> = withContext(dispatcher) {
        val directory = templateDirectory()
        if (!directory.exists()) {
            emptyList()
        } else {
            directory.listFiles()
                ?.filter { it.isFile && it.name.endsWith(".json") }
                ?.mapNotNull { file -> read(file) }
                ?: emptyList()
        }
    }

    override suspend fun delete(id: String) = withContext(dispatcher) {
        val file = templateFile(id)
        if (file.exists() && !file.delete()) {
            throw IOException("The template could not be removed.")
        }
    }

    private fun read(file: File): TaskTemplate? = runCatching {
        val root = Json.parse(file.readText()).asObject() ?: return null
        TaskTemplate(
            id = root.string("id").orEmpty(),
            name = root.string("name").orEmpty(),
            title = root.string("title").orEmpty(),
            objective = root.string("objective").orEmpty(),
            description = root.string("description").orEmpty(),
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
            successCriteria = root.array("success_criteria")?.mapNotNull { it.asString() }.orEmpty(),
            inputs = root.array("inputs")?.mapNotNull { item ->
                val input = item.asObject() ?: return@mapNotNull null
                val path = input.string("path").orEmpty()
                if (path.isBlank()) return@mapNotNull null
                DraftInput(
                    id = input.string("id")?.takeIf { it.isNotEmpty() } ?: path,
                    path = path,
                    content = input.string("content").orEmpty(),
                    digest = input.string("digest")?.takeIf { it.isNotEmpty() },
                )
            }.orEmpty(),
            approvedWritePaths = root.array("approved_write_paths")
                ?.mapNotNull { it.asString()?.takeIf { s -> s.isNotBlank() } }
                .orEmpty(),
            deniedPaths = root.array("denied_paths")
                ?.mapNotNull { it.asString()?.takeIf { s -> s.isNotBlank() } }
                .orEmpty(),
            deliveryTransport = root.string("delivery_transport")
                ?.takeIf { it.isNotBlank() }
                ?: "unified_diff_v1",
            builtIn = false,
            serviceType = root.bool("service_type") ?: false,
        )
    }.getOrNull()

    private fun toJson(template: TaskTemplate): JsonValue.Obj = jsonObject(
        "id" to template.id.toJson(),
        "name" to template.name.toJson(),
        "title" to template.title.toJson(),
        "objective" to template.objective.toJson(),
        "description" to template.description.toJson(),
        "deliverables" to jsonArray(
            template.deliverables.map { deliverable ->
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
        "success_criteria" to template.successCriteria.toJson(),
        "inputs" to jsonArray(
            template.inputs.map { input ->
                jsonObject(
                    "id" to input.id.toJson(),
                    "path" to input.path.toJson(),
                    "content" to input.content.toJson(),
                    "digest" to (input.digest ?: "").toJson(),
                )
            },
        ),
        "approved_write_paths" to template.approvedWritePaths.toJson(),
        "denied_paths" to template.deniedPaths.toJson(),
        "delivery_transport" to template.deliveryTransport.toJson(),
        "service_type" to template.serviceType.toJson(),
    )

    private fun templateDirectory(): File = File(rootDirectory, "templates")

    private fun templateFile(id: String): File = File(templateDirectory(), id + ".json")
}
