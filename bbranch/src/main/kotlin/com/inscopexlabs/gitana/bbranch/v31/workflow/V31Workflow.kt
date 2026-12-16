package com.inscopexlabs.gitana.bbranch.v31.workflow

import com.inscopexlabs.gitana.bbranch.model.RepositoryRef
import com.inscopexlabs.gitana.bbranch.v31.response.ResponseState
import com.inscopexlabs.gitana.bbranch.v31.transfer.SignOffDecision

/**
 * What the operator sees of one response of a task.
 *
 * The view is a projection of the trusted record store. It holds no state of its own, so a
 * screen that shows it can never disagree with the records that the gates check.
 *
 * @property responseId the identifier of the response.
 * @property agentId the agent that works on the response.
 * @property state where the response stands in its lifecycle.
 * @property revision the revision of the latest submission, or 0 before the first one.
 * @property commitSha the commit of the latest submission, or null before the first one.
 * @property failedGates the gates of the response gate that refused the latest submission.
 * @property signOffDecision the decision of the latest sign-off in its wire form, or null.
 * @property conflictReason why the transfer of the response met a conflict, or null.
 */
data class V31ResponseView(
    val responseId: String,
    val agentId: String,
    val state: ResponseState,
    val revision: Int,
    val commitSha: String?,
    val failedGates: List<String>,
    val signOffDecision: String?,
    val conflictReason: String?,
)

/**
 * What the operator sees of a task.
 *
 * @property taskId the identifier of the task.
 * @property frozen whether the baseline of the task is recorded.
 * @property baseSha the revision that the task is based on, or null before the freeze.
 * @property taskBranch the branch that holds the task and its accepted work, or null.
 * @property responses the responses of the task, in the order they were issued.
 * @property delivered whether the delivery of the task is recorded.
 * @property pullRequestUrl the final pull request, or null before the delivery.
 * @property pausedForStaleMain whether `main` moved and the delivery waits for an operator.
 * @property rebuildAuthorized whether an operator authorized a rebuild after `main` moved.
 */
data class V31TaskView(
    val taskId: String,
    val frozen: Boolean,
    val baseSha: String?,
    val taskBranch: String?,
    val responses: List<V31ResponseView>,
    val delivered: Boolean,
    val pullRequestUrl: String?,
    val pausedForStaleMain: Boolean,
    val rebuildAuthorized: Boolean,
) {

    companion object {

        /** The view of a task that has no records yet. */
        fun empty(taskId: String): V31TaskView = V31TaskView(
            taskId = taskId,
            frozen = false,
            baseSha = null,
            taskBranch = null,
            responses = emptyList(),
            delivered = false,
            pullRequestUrl = null,
            pausedForStaleMain = false,
            rebuildAuthorized = false,
        )
    }
}

/**
 * The result of one action of the workflow.
 *
 * An action that a gate refuses is not an error: it is a normal result with `ok` false and
 * the reasons of the refusal in [messages], so that a screen can show them as they are.
 *
 * @property ok whether the action did what it was asked to do.
 * @property messages the reasons of a refusal, or the notes of a success.
 * @property data the identifiers that the caller needs next, such as `response_id`.
 */
data class V31ActionResult(
    val ok: Boolean,
    val messages: List<String>,
    val data: Map<String, String> = emptyMap(),
) {

    companion object {

        /** A result that did what was asked. */
        fun done(messages: List<String> = emptyList(), data: Map<String, String> = emptyMap()): V31ActionResult =
            V31ActionResult(true, messages, data)

        /** A result that refused what was asked. */
        fun refused(vararg reasons: String): V31ActionResult = V31ActionResult(false, reasons.toList())

        /** A result that refused what was asked, for a list of reasons. */
        fun refused(reasons: List<String>): V31ActionResult = V31ActionResult(false, reasons)
    }
}

/**
 * The lifecycle of POC v3.1 as the operator drives it.
 *
 * Every action checks the state that the records show before it acts, hands the work to the
 * trusted services of the module, and records what happened in the trusted store. No action
 * trusts a value that a caller supplies for a fact that the store already holds.
 */
interface V31Workflow {

    /** Projects the records of a task into what the operator sees. */
    suspend fun view(taskId: String): V31TaskView

    /**
     * Freezes a task: checks the contract and the dossier, writes them, and records the baseline.
     *
     * [token] is the credential of the operator who freezes. The contract must name the
     * verified operator as `created_by`; otherwise nothing is frozen (design section 7, step 3).
     */
    suspend fun freeze(
        repository: RepositoryRef,
        contractText: String,
        files: Map<String, ByteArray>,
        token: String,
    ): V31ActionResult

    /** Cuts a response branch for an agent and records the issuance. Returns `response_id` in the data. */
    suspend fun issueResponse(
        repository: RepositoryRef,
        taskId: String,
        agentId: String,
        assignmentId: String,
    ): V31ActionResult

    /** Writes what an agent handed over onto its response branch, then validates it. */
    suspend fun submitResponse(
        repository: RepositoryRef,
        taskId: String,
        responseId: String,
        files: Map<String, ByteArray>,
        agentVerified: Boolean = false,
    ): V31ActionResult

    /** Records the decision of an authenticated operator on a validated response. */
    suspend fun signOff(
        taskId: String,
        responseId: String,
        token: String,
        decision: SignOffDecision,
        reason: String? = null,
    ): V31ActionResult

    /** Moves the accepted work of a signed-off response into the task branch. */
    suspend fun transfer(repository: RepositoryRef, taskId: String, responseId: String): V31ActionResult

    /** Builds the delivery branch from the accepted work and opens the final pull request. */
    suspend fun deliver(repository: RepositoryRef, taskId: String, targetBranch: String = "main"): V31ActionResult

    /** Lets an authenticated operator authorize a rebuild of the delivery after `main` moved. */
    suspend fun authorizeRebuild(
        taskId: String,
        newBaseSha: String,
        token: String,
        reason: String,
    ): V31ActionResult

    /**
     * Makes an authenticated operator a signer and resolver.
     *
     * With an empty directory the first operator may register with their own token. After
     * that, only a verified operator who already holds the SIGNER role may add another.
     * The default refuses, so an implementation that cannot grant says so.
     *
     * @param token the credential of the operator to add. It is verified and never stored.
     * @param grantorToken the credential of an existing signer, or null for the first operator.
     */
    suspend fun grantOperator(token: String, grantorToken: String? = null): V31ActionResult =
        V31ActionResult.refused("Adding an operator is not available.")
}
