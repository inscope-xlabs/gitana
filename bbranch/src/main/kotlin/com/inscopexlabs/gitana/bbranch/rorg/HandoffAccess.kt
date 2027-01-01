package com.inscopexlabs.gitana.bbranch.rorg

import com.inscopexlabs.gitana.bbranch.contract.BuildTaskContract
import com.inscopexlabs.gitana.bbranch.contract.Json
import com.inscopexlabs.gitana.bbranch.contract.asObject
import com.inscopexlabs.gitana.bbranch.contract.obj
import com.inscopexlabs.gitana.bbranch.contract.string
import com.inscopexlabs.gitana.bbranch.provision.ProvisionedTask
import java.io.File
import java.time.Instant
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Read-only repository access that is added to a handoff automatically.
 *
 * The link is a secret. It is appended only to the text that leaves through the clipboard or
 * the share sheet. It is never stored in the task record, committed or logged.
 */

/** Remembers the tasks for which the operator turned automatic access off. */
interface AccessPreferenceStore {
    suspend fun isEnabled(taskId: String): Boolean

    suspend fun setEnabled(taskId: String, enabled: Boolean)
}

/** An [AccessPreferenceStore] that lives only as long as the process. */
class InMemoryAccessPreferenceStore : AccessPreferenceStore {
    private val off = mutableSetOf<String>()

    override suspend fun isEnabled(taskId: String): Boolean = taskId !in off

    override suspend fun setEnabled(taskId: String, enabled: Boolean) {
        if (enabled) off.remove(taskId) else off.add(taskId)
    }
}

/** One marker file for each task that has access turned off. Access is on when there is none. */
class FileAccessPreferenceStore(
    private val rootDirectory: File,
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
) : AccessPreferenceStore {

    override suspend fun isEnabled(taskId: String): Boolean = withContext(dispatcher) {
        !marker(taskId).exists()
    }

    override suspend fun setEnabled(taskId: String, enabled: Boolean) {
        withContext(dispatcher) {
            val file = marker(taskId)
            if (enabled) {
                file.delete()
            } else {
                file.parentFile?.mkdirs()
                file.createNewFile()
            }
        }
    }

    private fun marker(taskId: String): File = File(File(rootDirectory, "task-access-off"), taskId)
}

/** What happened to repository access when the handoff was copied or shared. */
sealed interface HandoffAccessResult {
    /**
     * @property block the text to append to the handoff. It holds the secret link.
     * @property shortened true when the gateway refused the task length and gave 15 minutes.
     */
    class Attached(
        val block: String,
        val expiresAtIso: String,
        val shortened: Boolean = false,
    ) : HandoffAccessResult {
        override fun toString(): String = "Attached(expiresAtIso=$expiresAtIso, block=<REDACTED>)"
    }

    /** The operator turned access off, or the host has no gateway support. */
    data object Off : HandoffAccessResult

    /** The deadline of the task has passed. */
    data object TimeOver : HandoffAccessResult

    data class Unavailable(val message: String) : HandoffAccessResult
}

/**
 * Issues a link-mode grant that ends when the task ends.
 *
 * @property branchHead the latest commit of a branch, or null when it cannot be read.
 * @property isPrivate whether the repository needs the stored read credential.
 */
class HandoffAccessProvider(
    private val port: RepositoryAccessPort,
    private val preferences: AccessPreferenceStore,
    private val branchHead: suspend (repository: String, branch: String) -> String?,
    private val isPrivate: suspend (repository: String) -> Boolean,
    private val clock: () -> Long = { System.currentTimeMillis() },
) {

    suspend fun isEnabled(taskId: String): Boolean = preferences.isEnabled(taskId)

    suspend fun setEnabled(taskId: String, enabled: Boolean) = preferences.setEnabled(taskId, enabled)

    suspend fun accessFor(
        task: ProvisionedTask,
        contract: BuildTaskContract,
        frozenContractJson: String?,
    ): HandoffAccessResult {
        if (!preferences.isEnabled(task.taskId)) return HandoffAccessResult.Off
        val ttl = remainingSeconds(contract, frozenContractJson)
        if (ttl < 1) return HandoffAccessResult.TimeOver

        val head = orNull { branchHead(task.repository, task.branch) }
            ?: task.branchHeadSha.ifBlank { task.baseCommitSha }
        val private = orNull { isPrivate(task.repository) } ?: false
        val directory = ".bbranch/tasks/" + task.taskId

        suspend fun request(seconds: Int): BbranchAccessResult = port.authorize(
            taskId = task.taskId,
            canonicalRepoId = "github:" + task.repository,
            baseSha = head,
            ref = task.branch,
            defaultPaths = readPaths(directory, contract),
            config = BbranchRorgConfig(
                enabled = true,
                visibility = if (private) "private" else "public",
                credentialSelection = if (private) "inherit" else "none",
                routeMode = "link",
                ttlSeconds = seconds,
            ),
        )

        var shortened = false
        var result = request(ttl)
        // A gateway deployed before ADD-RORG-003 refuses links longer than 15 minutes.
        if (ttl > OLD_GATEWAY_LIMIT_SECONDS && result is BbranchAccessResult.Unavailable &&
            "ttlSeconds" in result.message
        ) {
            shortened = true
            result = request(OLD_GATEWAY_LIMIT_SECONDS)
        }

        return when (result) {
            is BbranchAccessResult.Authorized -> {
                val link = result.instructions.linkBaseUrl?.trimEnd('/')
                    ?: return HandoffAccessResult.Unavailable("The gateway returned no link.")
                HandoffAccessResult.Attached(
                    block = block(directory, link, result.instructions),
                    expiresAtIso = result.instructions.expiresAtIso,
                    shortened = shortened,
                )
            }
            is BbranchAccessResult.Unavailable -> HandoffAccessResult.Unavailable(result.message)
            BbranchAccessResult.NotConfigured -> HandoffAccessResult.Off
        }
    }

    /** Seconds until the deadline of the task, no more than the longest grant. */
    private fun remainingSeconds(contract: BuildTaskContract, frozenContractJson: String?): Int {
        val duration = contract.execution.maxDurationSeconds.toLong()
        val createdAt = frozenContractJson?.let { text ->
            runCatching {
                Instant.parse(Json.parse(text).asObject()?.obj("contract")?.string("created_at")).toEpochMilli()
            }.getOrNull()
        }
        val remaining = if (createdAt == null) duration else (createdAt + duration * 1000 - clock()) / 1000
        return remaining.coerceIn(0L, minOf(duration, MAX_GRANT_SECONDS)).toInt()
    }

    private fun readPaths(directory: String, contract: BuildTaskContract): List<String> {
        val deliverableFolders = contract.delivery.requiredArtifacts.map { artifact ->
            if ('/' in artifact.path) artifact.path.substringBeforeLast('/') else artifact.path
        }
        return (listOf(directory) + contract.policy.approvedWritePaths + deliverableFolders + SHARED_PATHS)
            .map { it.trim().trim('/') }
            .filter { it.isNotEmpty() }
            .distinct()
    }

    private fun block(directory: String, link: String, access: BbranchAccessInstructions): String =
        buildString {
            appendLine("## Repository access (read only)")
            appendLine()
            appendLine("LINK: " + link)
            appendLine("Commit: " + access.baseSha)
            appendLine("Ends: " + access.expiresAtIso)
            appendLine("Readable paths: " + access.allowedPaths.joinToString(", "))
            appendLine()
            appendLine("Open these with GET using any tool, such as a web page fetcher or curl. The link is the")
            appendLine("only credential, so headers your tool adds are fine.")
            appendLine("- LINK/help shows usage, ready-made addresses and what to do when a request fails")
            appendLine("- LINK/info shows the scope")
            appendLine("- LINK/tree?path=<folder> lists a folder")
            appendLine("- LINK/file?path=<file>&format=json reads a file; while truncated is true, open next")
            appendLine("If a failure shows no detail, add &soft_errors=1 to the address.")
            appendLine()
            appendLine("Usage pages, when present: LINK/file?path=$directory/rorg/README.md&format=json")
            appendLine("Never copy LINK into a file, patch or report. If you cannot open links, say so.")
        }

    private suspend fun <T> orNull(read: suspend () -> T): T? = try {
        read()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }

    private companion object {
        const val OLD_GATEWAY_LIMIT_SECONDS = 900
        const val MAX_GRANT_SECONDS = 86_400L

        /** Readable in every task: the run procedures, the plans and the standards. */
        val SHARED_PATHS = listOf("service-tasks", "docs")
    }
}
