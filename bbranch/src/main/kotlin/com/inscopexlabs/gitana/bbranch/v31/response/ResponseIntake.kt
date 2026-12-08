package com.inscopexlabs.gitana.bbranch.v31.response

import com.inscopexlabs.gitana.bbranch.delivery.GitDataCommitter
import com.inscopexlabs.gitana.bbranch.github.BBranchGitHubPort
import com.inscopexlabs.gitana.bbranch.model.RepositoryRef
import com.inscopexlabs.gitana.bbranch.provision.OperationJournal
import com.inscopexlabs.gitana.bbranch.v31.dossier.DossierTree
import com.inscopexlabs.gitana.bbranch.v31.records.TaskBaselineRecord

/**
 * The result of the intake of a response.
 *
 * @property commitSha the commit that carries the submitted files.
 * @property agentVerified whether the identity of the agent was proven by the host.
 * @property paths the paths that were written.
 * @property problems the reasons why nothing was written.
 */
data class ResponseIntakeResult(
    val commitSha: String,
    val agentVerified: Boolean,
    val paths: List<String>,
    val problems: List<String>,
)

/**
 * The intake of a response.
 *
 * The intake is the trusted path that writes a response into the branch of the response.
 * It exists because an agent does not always hold a credential that may write to the
 * branch: V31-OI-04 decides that an agent without write access hands its patch over, and
 * that Gitana writes it and records that the agent was not verified.
 *
 * The intake refuses a response that writes outside the roots of the response, and it
 * refuses a response that changed the inherited dossier.
 */
class ResponseIntake(
    private val gitHub: BBranchGitHubPort,
    private val journal: OperationJournal,
) {

    /**
     * Writes the files of a response onto the branch of the response.
     *
     * @param repository the repository in the owner/name form.
     * @param issuance the record of the issuance of the response.
     * @param files the files that the agent submitted, by their path.
     * @param inheritedDossier the dossier that the branch of the response carries.
     * @param baseline the baseline record of the task.
     * @param agentVerified whether the identity of the agent was proven by the host.
     * @return the commit that carries the response, or the reasons why nothing was written.
     */
    suspend fun submit(
        repository: RepositoryRef,
        issuance: ResponseIssuance,
        files: Map<String, ByteArray>,
        inheritedDossier: DossierTree?,
        baseline: TaskBaselineRecord?,
        agentVerified: Boolean,
    ): ResponseIntakeResult {
        val problems = mutableListOf<String>()
        problems += ResponseWritePolicy.refusals(files.keys.toList())
        if (inheritedDossier != null) {
            // The identity of the frozen dossier is the only evidence that the inherited
            // dossier is unchanged. Without it the dossier cannot be proven, so the
            // response is refused.
            if (baseline == null) {
                problems += "The identity of the frozen dossier is unknown, so the inherited dossier cannot be proven."
            } else {
                problems += ResponseWritePolicy.dossierRefusals(inheritedDossier, baseline)
            }
        }
        if (problems.isNotEmpty()) {
            return ResponseIntakeResult("", agentVerified, emptyList(), problems)
        }
        val head = gitHub.readBranchHead(repository, issuance.permittedBranch)
            ?: return ResponseIntakeResult(
                "",
                agentVerified,
                emptyList(),
                listOf("The branch of the response does not exist."),
            )
        val committer = GitDataCommitter(gitHub, journal)
        val commit = committer.commit(
            repository = repository,
            branch = issuance.permittedBranch,
            files = files,
            message = message(issuance, agentVerified),
            parentSha = head,
            operationId = "response-" + issuance.responseId + "-" + issuance.contractSha,
        )
        return ResponseIntakeResult(commit.sha, agentVerified, commit.paths, emptyList())
    }

    /** The message of the commit that carries a response. */
    private fun message(issuance: ResponseIssuance, agentVerified: Boolean): String {
        val lines = mutableListOf<String>()
        lines += "The response " + issuance.responseId + " of the task " + issuance.taskId
        lines += ""
        lines += "Build-Branch-Task: " + issuance.taskId
        lines += "Build-Branch-Response: " + issuance.responseId
        lines += "Build-Branch-Assignment: " + issuance.assignmentId
        lines += "Build-Branch-Contract-SHA: " + issuance.contractSha
        lines += "Build-Branch-Issue-Base-SHA: " + issuance.issueBaseSha
        lines += "Build-Branch-Agent-Verified: " + agentVerified.toString()
        return lines.joinToString("\n") + "\n"
    }
}
