package com.inscopexlabs.gitana.bbranch.setup

import com.inscopexlabs.gitana.bbranch.application.ProvisionedTaskRecord
import com.inscopexlabs.gitana.bbranch.contract.BuildTaskContract
import com.inscopexlabs.gitana.bbranch.github.BBranchGitHubPort
import com.inscopexlabs.gitana.bbranch.model.RepositoryRef
import com.inscopexlabs.gitana.bbranch.task.TaskIdentityGenerator
import kotlinx.coroutines.CancellationException

/**
 * The inputs of a provisioned task.
 *
 * @property contents the content of every input that was found, keyed by input path.
 * @property missing the declared inputs that could not be read and verified.
 */
data class FrozenInputs(
    val contents: Map<String, String>,
    val missing: List<String>,
)

/**
 * Reads the inputs that the frozen contract of [record] declares: first what is kept on the
 * device, then the task branch. Content counts only when it matches the declared digest.
 * What is read from the branch is kept in [store].
 */
suspend fun loadVerifiedInputs(
    record: ProvisionedTaskRecord,
    store: TaskInputStore,
    gitHub: BBranchGitHubPort,
    identity: TaskIdentityGenerator,
): FrozenInputs {
    val contract = record.frozenContractJson
        ?.takeIf { it.isNotBlank() }
        ?.let { BuildTaskContract.parse(it).contract }
        ?: return FrozenInputs(emptyMap(), emptyList())
    val stored = store.load(record.taskId)
    val parts = record.provisioned.repository.split("/")
    val repository = if (parts.size == 2 && parts.none { it.isBlank() }) {
        RepositoryRef(parts[0], parts[1])
    } else {
        null
    }
    val directory = identity.taskDirectory(record.taskId)
    val contents = linkedMapOf<String, String>()
    val fetched = linkedMapOf<String, String>()
    val missing = mutableListOf<String>()
    contract.inputs.forEach { input ->
        fun verified(content: String): Boolean =
            input.digest.isNullOrBlank() || input.digest == TaskSetupContractBuilder.digestOf(content)

        val kept = stored[input.path]?.takeIf(::verified)
        if (kept != null) {
            contents[input.path] = kept
            return@forEach
        }
        val downloaded = repository?.let {
            try {
                gitHub.downloadFile(it, record.provisioned.branch, "$directory/inputs/${input.path}")
                    .toString(Charsets.UTF_8)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
        }?.takeIf(::verified)
        if (downloaded != null) {
            contents[input.path] = downloaded
            fetched[input.path] = downloaded
        } else {
            missing += input.path
        }
    }
    if (fetched.isNotEmpty()) {
        // A full disk must not hide inputs that were just read.
        runCatching { store.save(record.taskId, fetched) }
    }
    return FrozenInputs(contents, missing)
}
