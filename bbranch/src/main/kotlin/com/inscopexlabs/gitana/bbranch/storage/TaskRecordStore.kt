package com.inscopexlabs.gitana.bbranch.storage

import com.inscopexlabs.gitana.bbranch.model.BuildBranchLifecycle
import com.inscopexlabs.gitana.bbranch.model.BuildBranchTask
import com.inscopexlabs.gitana.bbranch.model.DeliveryState
import com.inscopexlabs.gitana.bbranch.model.RepositoryRef
import com.inscopexlabs.gitana.bbranch.model.RepositoryState
import com.inscopexlabs.gitana.bbranch.model.StoredArtifact
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * The durable record of the task, so that the operator finds the task again after the app
 * was killed or the device was restarted.
 *
 * Only non secret metadata is stored. The GitHub token is never written (POC plan, section 7;
 * spec v3, section 11.2).
 */
interface TaskRecordStore {

    /** Stores or replaces the record of [task]. */
    suspend fun saveTask(task: BuildBranchTask)

    /** Reads the last stored task, or null when no task was stored. */
    suspend fun loadTask(): BuildBranchTask?

    /** Removes the stored task record. */
    suspend fun clearTask()

    /** Records that [artifact] was collected for its task. */
    suspend fun saveArtifact(artifact: StoredArtifact)

    /** Lists the recorded artifacts of [taskId]. */
    suspend fun listArtifacts(taskId: String): List<StoredArtifact>
}

/**
 * The record store that keeps the task in memory.
 *
 * It is the store of the happy path: the task is found again as long as the app runs.
 */
class InMemoryTaskRecordStore : TaskRecordStore {

    private var task: BuildBranchTask? = null
    private val artifacts = linkedMapOf<String, StoredArtifact>()

    override suspend fun saveTask(task: BuildBranchTask) {
        this.task = task
    }

    override suspend fun loadTask(): BuildBranchTask? = task

    override suspend fun clearTask() {
        task = null
    }

    override suspend fun saveArtifact(artifact: StoredArtifact) {
        artifacts[key(artifact.taskId, artifact.attemptId, artifact.fileName)] = artifact
    }

    override suspend fun listArtifacts(taskId: String): List<StoredArtifact> =
        artifacts.values.filter { it.taskId == taskId }

    private fun key(taskId: String, attemptId: String, fileName: String): String = "$taskId/$attemptId/$fileName"
}

/**
 * The record store that writes the task into the private storage of the app.
 *
 * The record holds the identifiers, the repository reference, the lifecycle positions, the
 * digest of the contract and the collected artifact metadata. It never holds the token of
 * the operator and it never holds the content of a collected file.
 *
 * Standard 1, Stage 3: a failure of the file system is reported as a failure of the store
 * instead of being swallowed.
 */
class FileTaskRecordStore(
    private val rootDirectory: File,
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
) : TaskRecordStore {

    override suspend fun saveTask(task: BuildBranchTask) = withContext(dispatcher) {
        val file = taskFile()
        if (!file.parentFile.exists() && !file.parentFile.mkdirs()) {
            throw java.io.IOException("The folder of the task record could not be created.")
        }
        file.writeText(
            listOf(
                "taskId" to task.taskId,
                "executionId" to task.executionId,
                "owner" to task.repository.owner,
                "name" to task.repository.name,
                "branch" to task.branch,
                "title" to task.title,
                "objective" to task.objective,
                "outputFileName" to task.outputFileName,
                "baseCommitSha" to task.baseCommitSha,
                "lifecycle" to task.lifecycle.name,
                "repositoryState" to task.repositoryState.name,
                "deliveryState" to task.deliveryState.name,
                "contractDigest" to task.contractDigest,
                "createdAtMillis" to task.createdAtMillis.toString(),
            ).joinToString("\n") { (key, value) -> key + "=" + escape(value) },
        )
    }

    override suspend fun loadTask(): BuildBranchTask? = withContext(dispatcher) {
        val file = taskFile()
        if (!file.exists()) {
            null
        } else {
            val values = file.readLines()
                .filter { it.contains("=") }
                .associate { line ->
                    val key = line.substringBefore("=")
                    val value = unescape(line.substringAfter("="))
                    key to value
                }
            if (values.isEmpty()) {
                null
            } else {
                BuildBranchTask(
                    taskId = values["taskId"].orEmpty(),
                    executionId = values["executionId"].orEmpty(),
                    repository = RepositoryRef(values["owner"].orEmpty(), values["name"].orEmpty()),
                    branch = values["branch"].orEmpty(),
                    title = values["title"].orEmpty(),
                    objective = values["objective"].orEmpty(),
                    outputFileName = values["outputFileName"].orEmpty(),
                    baseCommitSha = values["baseCommitSha"].orEmpty(),
                    lifecycle = values["lifecycle"].toEnumOrDefault(BuildBranchLifecycle.DRAFT),
                    repositoryState = values["repositoryState"].toEnumOrDefault(RepositoryState.ABSENT),
                    deliveryState = values["deliveryState"].toEnumOrDefault(DeliveryState.NOT_REQUIRED),
                    contractDigest = values["contractDigest"].orEmpty(),
                    createdAtMillis = values["createdAtMillis"].orEmpty().toLongOrNull() ?: 0L,
                )
            }
        }
    }

    override suspend fun clearTask() = withContext(dispatcher) {
        val file = taskFile()
        if (file.exists()) {
            file.delete()
        }
    }

    override suspend fun saveArtifact(artifact: StoredArtifact) = withContext(dispatcher) {
        val directory = artifactDirectory(artifact.taskId)
        if (!directory.exists() && !directory.mkdirs()) {
            throw java.io.IOException("The folder of the artifact record could not be created.")
        }
        val recordName = artifact.attemptId + "__" + artifact.fileName + ".record"
        File(directory, recordName).writeText(
            listOf(
                "taskId" to artifact.taskId,
                "attemptId" to artifact.attemptId,
                "fileName" to artifact.fileName,
                "localPath" to artifact.localPath,
                "sizeBytes" to artifact.sizeBytes.toString(),
                "sha256" to artifact.sha256,
                "collectedAtMillis" to artifact.collectedAtMillis.toString(),
            ).joinToString("\n") { (key, value) -> key + "=" + escape(value) },
        )
    }

    override suspend fun listArtifacts(taskId: String): List<StoredArtifact> = withContext(dispatcher) {
        val directory = artifactDirectory(taskId)
        if (!directory.exists()) {
            emptyList()
        } else {
            directory.listFiles()
                ?.filter { it.isFile && it.name.endsWith(".record") }
                ?.mapNotNull { file -> readArtifact(file) }
                ?.sortedBy { it.fileName }
                ?: emptyList()
        }
    }

    private fun readArtifact(file: File): StoredArtifact? {
        val values = file.readLines()
            .filter { it.contains("=") }
            .associate { line -> line.substringBefore("=") to unescape(line.substringAfter("=")) }
        if (values.isEmpty()) {
            return null
        }
        return StoredArtifact(
            taskId = values["taskId"].orEmpty(),
            attemptId = values["attemptId"].orEmpty().ifBlank { "legacy" },
            fileName = values["fileName"].orEmpty(),
            localPath = values["localPath"].orEmpty(),
            sizeBytes = values["sizeBytes"].orEmpty().toLongOrNull() ?: 0L,
            sha256 = values["sha256"].orEmpty(),
            collectedAtMillis = values["collectedAtMillis"].orEmpty().toLongOrNull() ?: 0L,
        )
    }

    private fun taskFile(): File = File(File(rootDirectory, "task"), "task.txt")

    private fun artifactDirectory(taskId: String): File = File(File(rootDirectory, "artifacts"), taskId)

    /** Keeps a value on one line, so that the record stays readable. */
    private fun escape(value: String): String = value
        .replace("\\", "\\\\")
        .replace("\n", "\\n")
        .replace("\r", "\\r")

    /** Undoes [escape]. */
    private fun unescape(value: String): String = value
        .replace("\\n", "\n")
        .replace("\\r", "\r")
        .replace("\\\\", "\\")

    private inline fun <reified T : Enum<T>> String?.toEnumOrDefault(default: T): T =
        if (this == null) default else runCatching { enumValueOf<T>(this) }.getOrDefault(default)
}
