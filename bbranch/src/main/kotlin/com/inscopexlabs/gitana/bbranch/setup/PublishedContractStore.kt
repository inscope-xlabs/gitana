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
import com.inscopexlabs.gitana.bbranch.contract.jsonObject
import com.inscopexlabs.gitana.bbranch.contract.toJson
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

/**
 * The contract that the operator published, as it was frozen.
 *
 * The contract is immutable once it is published. A later change is a new revision of the
 * task, and the relationship between the two is recorded (addendum, stage 1).
 *
 * @property taskId the identity of the task.
 * @property repository the repository in the owner/name form.
 * @property branch the branch that the task will use.
 * @property title the title of the task.
 * @property contractJson the canonical document of the contract.
 * @property digest the digest of the canonical document.
 * @property publishedAtMillis epoch milliseconds of the publication.
 */
data class PublishedContract(
    val taskId: String,
    val repository: String,
    val branch: String,
    val title: String,
    val contractJson: String,
    val digest: String,
    val publishedAtMillis: Long,
)

/**
 * The store of the published contracts.
 *
 * The store keeps the contract and its digest, so that the delivery can be checked against
 * the very document that the operator approved.
 */
interface PublishedContractStore {

    /** Writes or replaces the published contract. */
    suspend fun save(contract: PublishedContract)

    /** The published contract of the task, or null when the task was not published. */
    suspend fun load(taskId: String): PublishedContract?

    /** The published contracts, the most recently published first. */
    suspend fun list(): List<PublishedContract>
}

/** The store of the published contracts that keeps them in memory. */
class InMemoryPublishedContractStore : PublishedContractStore {

    private val contracts = linkedMapOf<String, PublishedContract>()

    override suspend fun save(contract: PublishedContract) {
        contracts[contract.taskId] = contract
    }

    override suspend fun load(taskId: String): PublishedContract? = contracts[taskId]

    override suspend fun list(): List<PublishedContract> =
        contracts.values.sortedByDescending { it.publishedAtMillis }
}

/**
 * The store of the published contracts that writes them into the private storage of the app.
 *
 * Standard 1, Stage 3: a failure of the file system is reported as a failure of the store
 * instead of being swallowed.
 */
class FilePublishedContractStore(
    private val rootDirectory: File,
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
) : PublishedContractStore {

    override suspend fun save(contract: PublishedContract) = withContext(dispatcher) {
        val file = contractFile(contract.taskId)
        if (!file.parentFile.exists() && !file.parentFile.mkdirs()) {
            throw IOException("The folder of the published contracts could not be created.")
        }
        file.writeText(Json.write(toJson(contract)))
    }

    override suspend fun load(taskId: String): PublishedContract? = withContext(dispatcher) {
        val file = contractFile(taskId)
        if (file.exists()) read(file) else null
    }

    override suspend fun list(): List<PublishedContract> = withContext(dispatcher) {
        val directory = contractDirectory()
        if (!directory.exists()) {
            emptyList()
        } else {
            directory.listFiles()
                ?.filter { it.isFile && it.name.endsWith(".json") }
                ?.mapNotNull { file -> read(file) }
                ?.sortedByDescending { it.publishedAtMillis }
                ?: emptyList()
        }
    }

    private fun read(file: File): PublishedContract? = runCatching {
        val root = Json.parse(file.readText()).asObject() ?: return null
        PublishedContract(
            taskId = root.string("task_id").orEmpty(),
            repository = root.string("repository").orEmpty(),
            branch = root.string("branch").orEmpty(),
            title = root.string("title").orEmpty(),
            contractJson = root.string("contract_json").orEmpty(),
            digest = root.string("digest").orEmpty(),
            publishedAtMillis = root.long("published_at_millis") ?: 0L,
        )
    }.getOrNull()

    private fun toJson(contract: PublishedContract): JsonValue.Obj = jsonObject(
        "task_id" to contract.taskId.toJson(),
        "repository" to contract.repository.toJson(),
        "branch" to contract.branch.toJson(),
        "title" to contract.title.toJson(),
        "contract_json" to contract.contractJson.toJson(),
        "digest" to contract.digest.toJson(),
        "published_at_millis" to contract.publishedAtMillis.toJson(),
    )

    private fun contractDirectory(): File = File(rootDirectory, "contracts")

    private fun contractFile(taskId: String): File = File(contractDirectory(), taskId + ".json")
}
