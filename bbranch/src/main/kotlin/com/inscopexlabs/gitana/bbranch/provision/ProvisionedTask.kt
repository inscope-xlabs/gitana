package com.inscopexlabs.gitana.bbranch.provision

/**
 * Where the execution of a task stands.
 *
 * The full model of the three dimensions of stage 5 replaces this one; until then the
 * states that the agent handoff needs are here (addendum, stage 3).
 */
enum class ProvisioningState {

    /** The contract is published, but the branch does not exist yet. */
    PENDING,

    /** The branch is being created and the task files are being written. */
    PROVISIONING,

    /** The branch exists and carries the contract, the task and the inputs. */
    PROVISIONED,

    /** The instructions were handed to the agent and the agent has not answered yet. */
    SUBMITTED,

    /** The agent confirmed that it started. */
    ACCEPTED,

    /** The agent is working on the task. */
    RUNNING,

    /** The provisioning failed. */
    FAILED,
}

/**
 * One file the task has to deliver, with the state that Gitana knows about it.
 *
 * @property path the repository relative path of the file.
 * @property required true when the task fails without this file.
 * @property mediaType the media type of the file.
 * @property state the state of the file; "pending" until the delivery arrives.
 */
data class DeliverableStatus(
    val path: String,
    val required: Boolean,
    val mediaType: String,
    val state: String,
)

/**
 * The task after the branch was provisioned.
 *
 * @property taskId the identity of the task.
 * @property executionId the identity of this execution attempt.
 * @property repository the repository in the owner/name form.
 * @property branch the disposable task branch.
 * @property title the title of the task.
 * @property baseCommitSha the commit the branch was cut from.
 * @property templateRevision the revision of the layout of the task files.
 * @property contractDigest the digest of the frozen contract.
 * @property writtenPaths the paths that were written on the branch.
 * @property deliverables the files the task has to deliver.
 * @property prompt the instructions for the agent.
 * @property state where the execution stands.
 * @property failure the reason of the failure, when there was one.
 */
data class ProvisionedTask(
    val taskId: String,
    val executionId: String,
    val repository: String,
    val branch: String,
    val title: String,
    val baseCommitSha: String,
    val templateRevision: String,
    val contractDigest: String,
    val writtenPaths: List<String>,
    val deliverables: List<DeliverableStatus>,
    val prompt: String,
    val state: ProvisioningState,
    val failure: String? = null,
    val branchHeadSha: String = baseCommitSha,
) {
    /** The web address of the task branch on the provider. */
    val branchUrl: String get() = "https://github.com/" + repository + "/tree/" + branch
}
