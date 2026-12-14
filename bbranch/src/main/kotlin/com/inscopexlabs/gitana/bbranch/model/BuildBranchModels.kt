package com.inscopexlabs.gitana.bbranch.model

/**
 * Domain model of one Build Branch task.
 *
 * The models in this file carry no Android and no GitHub type. They are the contract between
 * the workflow layer, the provider adapters and the operator interface
 * (spec v3, section 12.2: "Domain models MUST remain independent of Android and provider
 * specific APIs").
 */

/**
 * The repository a task runs in. [owner] and [name] are the two halves of the GitHub
 * owner/name pair that the operator typed.
 */
data class RepositoryRef(
    val owner: String,
    val name: String,
) {
    /** The owner/name form used by the provider and by the agent prompt. */
    val fullName: String get() = "$owner/$name"

    companion object {
        /** Parses an `owner/name` repository slug, failing closed if malformed. */
        fun parse(slug: String): RepositoryRef {
            val parts = slug.split('/')
            require(parts.size == 2 && parts[0].isNotBlank() && parts[1].isNotBlank()) {
                "The repository slug '$slug' must be in owner/name form."
            }
            val owner = parts[0].trim()
            val name = parts[1].trim()
            require(owner == parts[0] && name == parts[1]) {
                "The repository slug '$slug' must not contain leading or trailing whitespace."
            }
            return RepositoryRef(owner = owner, name = name)
        }
    }
}

/**
 * The lifecycle of a task, from an operator draft to a collected deliverable.
 *
 * The states are the minimum set of the POC plan (section 7). The repository side and the
 * delivery side are tracked separately in [RepositoryState] and [DeliveryState], because the
 * specification forbids collapsing the whole workflow into one status field
 * (spec v3, section 7.1).
 */
enum class BuildBranchLifecycle {
    /** The operator has not created the task yet. */
    DRAFT,

    /** The task branch and the task files are being provisioned. */
    CREATING,

    /** The branch exists and carries the task files; the prompt is ready. */
    READY_FOR_AGENT,

    /** The prompt was handed to an operator; the agent has not reported anything yet. */
    WAITING_FOR_AGENT,

    /** At least one output file was found under the task output directory. */
    OUTPUT_AVAILABLE,

    /** The output was verified and stored on the device. */
    COLLECTED,

    /** The branch is about to be deleted. */
    CLEANUP_PENDING,

    /** The output is collected and the branch is gone. */
    COMPLETE,

    /** An operation failed. The failure reason is kept with the task. */
    FAILED,
}

/**
 * The state of the repository side of the task.
 *
 * GitHub is the authority for this dimension (spec v3, section 7.2); the app only mirrors it.
 */
enum class RepositoryState {
    /** No task branch exists. */
    ABSENT,

    /** The task branch exists and was read back from the provider. */
    BRANCH_CREATED,

    /** The task branch exists and was updated after the task branch was created. */
    BRANCH_UPDATED,

    /** The task branch was deleted and its absence was verified. */
    BRANCH_DELETED,

    /** The provider refused or failed a repository operation. */
    REPOSITORY_ERROR,
}

/**
 * The state of the delivery side of the task.
 *
 * The POC uses the outputs-only delivery mode, so no pull request is involved
 * (spec v3, section 9.1).
 */
enum class DeliveryState {
    /** No deliverable is expected yet. */
    NOT_REQUIRED,

    /** A deliverable is expected but was not collected. */
    PENDING,

    /** The deliverable is being downloaded and verified. */
    PREPARING,

    /** The deliverable was archived and verified on the device. */
    DELIVERED,

    /** The delivery failed and the task is not complete. */
    FAILED,
}

/**
 * One Build Branch task.
 *
 * @property taskId stable identity of the operator's requested work.
 * @property executionId identity of this execution attempt.
 * @property repository the repository the task branch lives in.
 * @property branch the disposable task branch, bbranch/<taskId>.
 * @property title the operator's short task title.
 * @property objective the operator's objective, handed to the agent verbatim.
 * @property outputFileName the single file the agent is expected to commit.
 * @property baseCommitSha the commit the task branch was cut from.
 * @property lifecycle the lifecycle position of the task.
 * @property repositoryState the mirrored repository state.
 * @property deliveryState the mirrored delivery state.
 * @property contractDigest digest of the approved task contract.
 * @property createdAtMillis epoch milliseconds of the creation of the task.
 */
data class BuildBranchTask(
    val taskId: String,
    val executionId: String,
    val repository: RepositoryRef,
    val branch: String,
    val title: String,
    val objective: String,
    val outputFileName: String,
    val baseCommitSha: String,
    val lifecycle: BuildBranchLifecycle,
    val repositoryState: RepositoryState,
    val deliveryState: DeliveryState,
    val contractDigest: String,
    val createdAtMillis: Long,
) {
    /** The directory that holds the task files, relative to the repository root. */
    val taskDirectory: String get() = ".bbranch/tasks/$taskId"

    /** The path of the machine readable task contract on the task branch. */
    val contractPath: String get() = "$taskDirectory/task.json"

    /** The path of the human readable instruction file on the task branch. */
    val instructionPath: String get() = "$taskDirectory/TASK.md"

    /** The directory the agent may write to, relative to the repository root. */
    val outputDirectory: String get() = "$taskDirectory/outputs"

    /** The exact path the agent must commit. */
    val outputPath: String get() = "$outputDirectory/$outputFileName"

    /** The web address of the task branch on the provider. */
    val branchUrl: String get() = "https://github.com/" + repository.fullName + "/tree/" + branch
}

/**
 * A file that was found under the task output directory.
 *
 * @property path the repository relative path of the file.
 * @property sizeBytes the size the provider reported.
 * @property sha the blob identifier the provider reported.
 */
data class DiscoveredOutput(
    val path: String,
    val sizeBytes: Long,
    val sha: String,
)

/**
 * A file that was found under the task output directory but must not be collected.
 *
 * @property path the repository relative path that was rejected.
 * @property reason why the file was rejected.
 */
data class RejectedOutput(
    val path: String,
    val reason: String,
)

/**
 * A file that was collected from the task branch and stored on the device.
 *
 * @property taskId the task the file belongs to.
 * @property fileName the name of the file inside the task output directory.
 * @property localPath the absolute path of the stored copy.
 * @property sizeBytes the number of bytes that were written.
 * @property sha256 the digest of the stored bytes.
 * @property collectedAtMillis epoch milliseconds of the collection.
 */
data class StoredArtifact(
    val taskId: String,
    val attemptId: String,
    val fileName: String,
    val localPath: String,
    val sizeBytes: Long,
    val sha256: String,
    val collectedAtMillis: Long,
)
