package com.inscopexlabs.gitana.bbranch.data.migration

import com.inscopexlabs.gitana.bbranch.contract.BuildBranchContract
import com.inscopexlabs.gitana.bbranch.contract.Json
import com.inscopexlabs.gitana.bbranch.contract.array
import com.inscopexlabs.gitana.bbranch.contract.asObject
import com.inscopexlabs.gitana.bbranch.contract.long
import com.inscopexlabs.gitana.bbranch.contract.obj
import com.inscopexlabs.gitana.bbranch.contract.sha256Hex
import com.inscopexlabs.gitana.bbranch.contract.string
import com.inscopexlabs.gitana.bbranch.delivery.ArtifactManifestEntry
import com.inscopexlabs.gitana.bbranch.model.BuildBranchLifecycle
import com.inscopexlabs.gitana.bbranch.model.BuildBranchTask
import com.inscopexlabs.gitana.bbranch.model.DeliveryState
import com.inscopexlabs.gitana.bbranch.model.RepositoryRef
import com.inscopexlabs.gitana.bbranch.model.RepositoryState
import com.inscopexlabs.gitana.bbranch.setup.PublishedContract
import com.inscopexlabs.gitana.bbranch.setup.TaskSetupDraft
import com.inscopexlabs.gitana.bbranch.setup.TaskSetupDraftCodec
import java.io.File

internal sealed class ParseOutcome<out T> {
    data class Success<T>(val value: T) : ParseOutcome<T>()
    data class Failure(val issue: MigrationIssue) : ParseOutcome<Nothing>()
}

internal data class ParsedLegacyArtifactRecord(
    val taskId: String,
    val attemptId: String?,
    val fileName: String,
    val localPath: String,
    val sizeBytes: Long,
    val sha256: String,
    val collectedAtMillis: Long,
    val sourceFile: File,
)

internal data class ParsedPublishedContract(
    val published: PublishedContract,
    val canonicalBytes: ByteArray,
    val wireVersion: String,
    val digestMatches: Boolean,
    val isLegacyReadOnly: Boolean,
    val validationMessages: List<String>,
    val sourceFile: File,
)

internal data class ParsedArchiveManifest(
    val taskId: String,
    val attemptId: String?,
    val manifestFile: File,
    val entries: List<ArtifactManifestEntry>,
)

/**
 * Strict, non-destructive parsers for all legacy Build Branch file formats (`MIG-4`, `CON-1`..`CON-5`).
 *
 * Legacy stores sometimes silently swallowed parse errors or downgraded unknown enum strings;
 * these parsers report explicit [MigrationIssue] diagnostics and never mutate source files.
 */
internal object LegacySourceParsers {

    fun parseTaskTxtStrict(file: File): ParseOutcome<BuildBranchTask> {
        val raw = runCatching { file.readLines(Charsets.UTF_8) }
        if (raw.isFailure) {
            return ParseOutcome.Failure(
                corruptIssue(file, null, "Failed to read task.txt: ${raw.exceptionOrNull()?.message}"),
            )
        }
        val values = raw.getOrThrow()
            .filter { it.contains('=') }
            .associate { line -> line.substringBefore('=') to unescape(line.substringAfter('=')) }
        if (values.isEmpty()) {
            return ParseOutcome.Failure(corruptIssue(file, null, "task.txt contains no key=value fields."))
        }
        val taskId = values["taskId"]?.takeIf { it.isNotBlank() }
            ?: return ParseOutcome.Failure(corruptIssue(file, null, "task.txt is missing taskId."))
        val owner = values["owner"].orEmpty()
        val name = values["name"].orEmpty()
        val repo = runCatching { RepositoryRef.parse("$owner/$name") }.getOrElse {
            return ParseOutcome.Failure(corruptIssue(file, taskId, "task.txt has invalid repository '$owner/$name'."))
        }
        val branch = values["branch"]?.takeIf { it.isNotBlank() }
            ?: return ParseOutcome.Failure(corruptIssue(file, taskId, "task.txt is missing branch."))
        val lifecycleRaw = values["lifecycle"]
        val lifecycle = enumOrNull<BuildBranchLifecycle>(lifecycleRaw)
            ?: return ParseOutcome.Failure(corruptIssue(file, taskId, "Unrecognised lifecycle enum '$lifecycleRaw' in task.txt."))
        val repoStateRaw = values["repositoryState"]
        val repoState = enumOrNull<RepositoryState>(repoStateRaw)
            ?: return ParseOutcome.Failure(corruptIssue(file, taskId, "Unrecognised repositoryState enum '$repoStateRaw' in task.txt."))
        val deliveryStateRaw = values["deliveryState"]
        val deliveryState = enumOrNull<DeliveryState>(deliveryStateRaw)
            ?: return ParseOutcome.Failure(corruptIssue(file, taskId, "Unrecognised deliveryState enum '$deliveryStateRaw' in task.txt."))
        val createdMillis = values["createdAtMillis"]?.toLongOrNull()
            ?: return ParseOutcome.Failure(corruptIssue(file, taskId, "Invalid createdAtMillis in task.txt."))

        return ParseOutcome.Success(
            BuildBranchTask(
                taskId = taskId,
                executionId = values["executionId"].orEmpty(),
                repository = repo,
                branch = branch,
                title = values["title"].orEmpty(),
                objective = values["objective"].orEmpty(),
                outputFileName = values["outputFileName"].orEmpty(),
                baseCommitSha = values["baseCommitSha"].orEmpty(),
                lifecycle = lifecycle,
                repositoryState = repoState,
                deliveryState = deliveryState,
                contractDigest = values["contractDigest"].orEmpty(),
                createdAtMillis = createdMillis,
            ),
        )
    }

    fun parseArtifactRecordStrict(file: File, expectedTaskId: String): ParseOutcome<ParsedLegacyArtifactRecord> {
        val lines = runCatching { file.readLines(Charsets.UTF_8) }
        if (lines.isFailure) {
            return ParseOutcome.Failure(
                corruptIssue(file, expectedTaskId, "Cannot read artifact record: ${lines.exceptionOrNull()?.message}"),
            )
        }
        val values = lines.getOrThrow()
            .filter { it.contains('=') }
            .associate { line -> line.substringBefore('=') to unescape(line.substringAfter('=')) }
        if (values.isEmpty()) {
            return ParseOutcome.Failure(corruptIssue(file, expectedTaskId, "Artifact record ${file.name} is empty."))
        }
        val taskId = values["taskId"]?.takeIf { it.isNotBlank() } ?: expectedTaskId
        val attemptId = values["attemptId"]?.takeIf { it.isNotBlank() }
        val fileName = values["fileName"]?.takeIf { it.isNotBlank() }
            ?: return ParseOutcome.Failure(corruptIssue(file, taskId, "Artifact record ${file.name} is missing fileName."))
        val localPath = values["localPath"]?.takeIf { it.isNotBlank() }
            ?: return ParseOutcome.Failure(corruptIssue(file, taskId, "Artifact record ${file.name} is missing localPath."))
        val sizeBytes = values["sizeBytes"]?.toLongOrNull()?.takeIf { it >= 0L }
            ?: return ParseOutcome.Failure(corruptIssue(file, taskId, "Artifact record ${file.name} has invalid sizeBytes."))
        val sha256 = values["sha256"]?.takeIf { it.isNotBlank() }
            ?: return ParseOutcome.Failure(corruptIssue(file, taskId, "Artifact record ${file.name} is missing sha256."))
        val collectedAt = values["collectedAtMillis"]?.toLongOrNull() ?: 0L
        return ParseOutcome.Success(
            ParsedLegacyArtifactRecord(
                taskId = taskId,
                attemptId = attemptId,
                fileName = fileName,
                localPath = localPath,
                sizeBytes = sizeBytes,
                sha256 = sha256,
                collectedAtMillis = collectedAt,
                sourceFile = file,
            ),
        )
    }

    fun parseDraftStrict(file: File): ParseOutcome<TaskSetupDraft> {
        val text = runCatching { file.readText(Charsets.UTF_8) }.getOrElse { ex ->
            return ParseOutcome.Failure(corruptIssue(file, null, "Failed to read draft ${file.name}: ${ex.message}"))
        }
        val parsedJson = runCatching { Json.parse(text) }.getOrElse { ex ->
            return ParseOutcome.Failure(corruptIssue(file, null, "Malformed JSON in draft ${file.name}: ${ex.message}"))
        }
        val draft = TaskSetupDraftCodec.fromJson(parsedJson)
            ?: return ParseOutcome.Failure(corruptIssue(file, null, "Draft ${file.name} is missing required id or object structure."))
        return ParseOutcome.Success(draft)
    }

    fun parsePublishedContractStrict(file: File): ParseOutcome<ParsedPublishedContract> {
        val text = runCatching { file.readText(Charsets.UTF_8) }.getOrElse { ex ->
            return ParseOutcome.Failure(corruptIssue(file, null, "Failed to read contract ${file.name}: ${ex.message}"))
        }
        val root = runCatching { Json.parse(text).asObject() }.getOrElse { ex ->
            return ParseOutcome.Failure(corruptIssue(file, null, "Malformed JSON in contract ${file.name}: ${ex.message}"))
        } ?: return ParseOutcome.Failure(corruptIssue(file, null, "Published contract ${file.name} is not a JSON object."))

        val taskId = root.string("task_id")?.takeIf { it.isNotBlank() }
            ?: return ParseOutcome.Failure(corruptIssue(file, null, "Published contract ${file.name} is missing task_id."))
        val contractJson = root.string("contract_json")?.takeIf { it.isNotBlank() }
            ?: return ParseOutcome.Failure(corruptIssue(file, taskId, "Published contract ${file.name} is missing contract_json."))
        val digest = root.string("digest")?.takeIf { it.isNotBlank() }
            ?: return ParseOutcome.Failure(corruptIssue(file, taskId, "Published contract ${file.name} is missing digest."))

        val canonicalBytes = contractJson.toByteArray(Charsets.UTF_8)
        val digestMatches = sha256Hex(canonicalBytes).equals(digest, ignoreCase = true)

        val innerObj = runCatching { Json.parse(contractJson).asObject() }.getOrElse { ex ->
            return ParseOutcome.Failure(
                corruptIssue(file, taskId, "Published contract ${file.name} contains invalid inner contract_json: ${ex.message}"),
            )
        } ?: return ParseOutcome.Failure(
            corruptIssue(file, taskId, "Published contract ${file.name} inner contract_json is not an object."),
        )

        val wireVersion = innerObj.obj("contract")?.string("version") ?: "1.1"
        val contractWrap = runCatching {
            when (wireVersion) {
                BuildBranchContract.BTC_VERSION_13 -> BuildBranchContract.fromBtc13(
                    document = innerObj,
                    frozenBytes = canonicalBytes,
                    frozenDigest = digest,
                )
                "1.1", "1.2" -> BuildBranchContract.wrapLegacy(
                    wireVersion = wireVersion,
                    canonicalBytes = canonicalBytes,
                )
                else -> throw IllegalArgumentException("Unsupported BTC wire version '$wireVersion'.")
            }
        }.getOrElse { ex ->
            return ParseOutcome.Failure(
                corruptIssue(file, taskId, "Published contract ${file.name} could not be wrapped as BuildBranchContract: ${ex.message}"),
            )
        }

        val validationMessages = contractWrap.validate().map { "${it.field}: ${it.message}" }
        return ParseOutcome.Success(
            ParsedPublishedContract(
                published = PublishedContract(
                    taskId = taskId,
                    repository = root.string("repository").orEmpty(),
                    branch = root.string("branch").orEmpty(),
                    title = root.string("title").orEmpty(),
                    contractJson = contractJson,
                    digest = digest,
                    publishedAtMillis = root.long("published_at_millis") ?: 0L,
                ),
                canonicalBytes = canonicalBytes,
                wireVersion = wireVersion,
                digestMatches = digestMatches,
                isLegacyReadOnly = contractWrap.isLegacyReadOnly,
                validationMessages = validationMessages,
                sourceFile = file,
            ),
        )
    }

    fun parseManifestStrict(
        manifestFile: File,
        taskId: String,
        attemptId: String?,
    ): ParseOutcome<ParsedArchiveManifest> {
        val text = runCatching { manifestFile.readText(Charsets.UTF_8) }.getOrElse { ex ->
            return ParseOutcome.Failure(
                corruptIssue(manifestFile, taskId, "Failed to read archive manifest: ${ex.message}"),
            )
        }
        val root = runCatching { Json.parse(text).asObject() }.getOrElse { ex ->
            return ParseOutcome.Failure(
                corruptIssue(manifestFile, taskId, "Malformed JSON in archive manifest: ${ex.message}"),
            )
        } ?: return ParseOutcome.Failure(
            corruptIssue(manifestFile, taskId, "Archive manifest is not a JSON object."),
        )

        val arr = root.array("artifacts")
            ?: return ParseOutcome.Failure(corruptIssue(manifestFile, taskId, "Archive manifest is missing 'artifacts' array."))

        val entries = mutableListOf<ArtifactManifestEntry>()
        for ((idx, item) in arr.withIndex()) {
            val obj = item.asObject() ?: return ParseOutcome.Failure(
                corruptIssue(manifestFile, taskId, "Archive manifest artifact entry[$idx] is not an object."),
            )
            val path = obj.string("path")?.takeIf { it.isNotBlank() } ?: return ParseOutcome.Failure(
                corruptIssue(manifestFile, taskId, "Archive manifest artifact entry[$idx] is missing path."),
            )
            val sha = obj.string("sha256")?.takeIf { it.isNotBlank() } ?: return ParseOutcome.Failure(
                corruptIssue(manifestFile, taskId, "Archive manifest artifact entry[$idx] is missing sha256."),
            )
            val size = obj.long("size_bytes") ?: return ParseOutcome.Failure(
                corruptIssue(manifestFile, taskId, "Archive manifest artifact entry[$idx] is missing size_bytes."),
            )
            entries += ArtifactManifestEntry(
                artifactId = obj.string("artifact_id").orEmpty().ifBlank { "archive-$idx-${sha.take(12)}" },
                path = path,
                mediaType = obj.string("media_type").orEmpty(),
                sizeBytes = size,
                sha256 = sha,
                executionId = obj.string("execution_id").orEmpty(),
                validation = obj.string("validation").orEmpty(),
                archiveLocation = obj.string("archive_location").orEmpty(),
                archiveStatus = obj.string("archive_status").orEmpty(),
            )
        }
        return ParseOutcome.Success(
            ParsedArchiveManifest(
                taskId = taskId,
                attemptId = attemptId,
                manifestFile = manifestFile,
                entries = entries,
            ),
        )
    }

    fun validateOperatorDirectoryFile(file: File): MigrationIssue? {
        if (!file.exists()) return null
        val text = runCatching { file.readText(Charsets.UTF_8) }.getOrElse { ex ->
            return corruptIssue(file, null, "Operator directory cannot be read: ${ex.message}")
        }
        if (text.isBlank()) return null
        val root = runCatching { Json.parse(text).asObject() }.getOrElse { ex ->
            return corruptIssue(file, null, "Operator directory v31/operators.json has corrupt JSON: ${ex.message}")
        } ?: return corruptIssue(file, null, "Operator directory v31/operators.json is not a JSON object.")

        if (root.array("operators") == null) {
            return corruptIssue(file, null, "Operator directory v31/operators.json is missing 'operators' array.")
        }
        return null
    }

    private fun corruptIssue(file: File, taskId: String?, message: String): MigrationIssue =
        MigrationIssue(
            sourcePath = file.absolutePath,
            taskId = taskId,
            severity = MigrationSeverity.CORRUPT_PRESERVED,
            message = message,
        )

    private inline fun <reified T : Enum<T>> enumOrNull(raw: String?): T? =
        if (raw.isNullOrBlank()) null else runCatching { enumValueOf<T>(raw) }.getOrNull()

    private fun unescape(value: String): String = value
        .replace("\\n", "\n")
        .replace("\\r", "\r")
        .replace("\\\\", "\\")
}
