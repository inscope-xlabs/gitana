package com.inscopexlabs.gitana.bbranch.v31.response

import com.inscopexlabs.gitana.bbranch.github.BBranchGitHubPort
import com.inscopexlabs.gitana.bbranch.model.RepositoryRef
import com.inscopexlabs.gitana.bbranch.provision.InMemoryOperationJournal
import com.inscopexlabs.gitana.bbranch.provision.OperationIntent
import com.inscopexlabs.gitana.bbranch.provision.OperationJournal
import com.inscopexlabs.gitana.bbranch.provision.OperationType
import com.inscopexlabs.gitana.bbranch.v31.V31
import com.inscopexlabs.gitana.bbranch.v31.credential.ResponseGrant

/**
 * The result of the issuance of a response.
 *
 * @property branch the branch that was created.
 * @property head the revision that the branch points at.
 * @property grant the authorisation grant that the response carries.
 * @property problems the reasons why no response was issued.
 */
data class ResponseIssueResult(
    val branch: String,
    val head: String,
    val grant: ResponseGrant?,
    val problems: List<String>,
)

/**
 * The issuer of a response.
 *
 * The issuer creates the branch of a response from the revision that the task branch
 * pointed at when the response was issued, and it hands the agent the authorisation grant
 * that names the one branch and the roots that the agent may write (section 4.1 of the
 * addendum).
 *
 * The dossier of the task is inherited: the branch of the response starts at the task
 * branch, so the frozen dossier is already there and cannot be changed by the agent
 * without being detected.
 */
class ResponseBranchProvisioner(
    private val gitHub: BBranchGitHubPort,
    private val journal: OperationJournal = InMemoryOperationJournal(),
) {

    /**
     * Issues a response.
     *
     * @param repository the repository in the owner/name form.
     * @param issuance the record of the issuance.
     * @param expiresAt when the credential of the response expires.
     * @return the branch, the revision and the grant, or the reasons why nothing was issued.
     */
    suspend fun issue(
        repository: RepositoryRef,
        issuance: ResponseIssuance,
        expiresAt: String,
    ): ResponseIssueResult {
        val problems = mutableListOf<String>()
        val taskBranch = V31.taskBranch(issuance.taskId)
        val head = gitHub.readBranchHead(repository, taskBranch)
        if (head == null) {
            problems += "The branch of the task does not exist."
            return ResponseIssueResult("", "", null, problems)
        }
        if (head != issuance.taskIssueHeadSha) {
            problems += "The task branch moved after the issuance was recorded."
            return ResponseIssueResult("", "", null, problems)
        }
        if (head != issuance.issueBaseSha) {
            problems += "The recorded issue base is not the head of the task branch."
            return ResponseIssueResult("", "", null, problems)
        }
        if (gitHub.branchExists(repository, issuance.permittedBranch)) {
            problems += "The branch of the response already exists."
            return ResponseIssueResult("", "", null, problems)
        }
        val operationId = "issue-response-${issuance.taskId}-${issuance.responseId}-branch"
        journal.recordIntent(
            OperationIntent(
                operationId = operationId,
                taskId = issuance.taskId,
                operationType = OperationType.CREATE_BRANCH,
                repository = repository.fullName,
                branch = issuance.permittedBranch,
                baseSha = issuance.issueBaseSha,
                recordedAtMillis = System.currentTimeMillis(),
            ),
        )
        val branch = gitHub.createBranch(repository, issuance.permittedBranch, issuance.issueBaseSha)
        journal.record(
            operationId,
            "the response branch ${issuance.permittedBranch} was created from ${issuance.issueBaseSha}",
        )
        val grant = ResponseGrant(
            credentialId = issuance.credentialId,
            agentId = issuance.agentId,
            assignmentId = issuance.assignmentId,
            repository = repository.fullName,
            branch = issuance.permittedBranch,
            writeRoots = issuance.permittedWriteRoots,
            issuedAt = issuance.issuedAt,
            expiresAt = expiresAt,
        )
        return ResponseIssueResult(issuance.permittedBranch, branch.sha, grant, emptyList())
    }
}
