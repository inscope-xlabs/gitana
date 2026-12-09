package com.inscopexlabs.gitana.bbranch.v31.response

import com.inscopexlabs.gitana.bbranch.contract.JsonValue
import com.inscopexlabs.gitana.bbranch.contract.asObject
import com.inscopexlabs.gitana.bbranch.contract.jsonObject
import com.inscopexlabs.gitana.bbranch.contract.long
import com.inscopexlabs.gitana.bbranch.contract.string
import com.inscopexlabs.gitana.bbranch.v31.records.TrustedRecordStore

/**
 * Outcome of registering a response submission (`A23`, section 11.3 of the addendum).
 */
enum class SubmissionIntakeStatus {
    /** First submission of a response (`revision == 1`, no superseded commit). */
    ACCEPTED_INITIAL,

    /** Valid retry or correction referencing the prior submission commit. */
    ACCEPTED_RETRY,

    /** Exact replay of an already recorded `(responseId, revision, commitSha)` — idempotent no-op. */
    IDEMPOTENT_REPLAY,

    /** Conflicting or non-idempotent duplicate submission — refused fail-closed. */
    REJECTED_DUPLICATE,
}

/**
 * Result of attempting to register a [ResponseSubmission].
 */
data class SubmissionRegistrationResult(
    val status: SubmissionIntakeStatus,
    val submission: ResponseSubmission,
    val recordId: String?,
    val reason: String,
) {
    val accepted: Boolean
        get() = status == SubmissionIntakeStatus.ACCEPTED_INITIAL ||
            status == SubmissionIntakeStatus.ACCEPTED_RETRY ||
            status == SubmissionIntakeStatus.IDEMPOTENT_REPLAY
}

/**
 * Tracks immutable response submissions in [TrustedRecordStore] and enforces idempotent replay
 * and explicit duplicate rejection (`A23`, section 11.3 of the addendum).
 */
class ResponseSubmissionRegistry(private val store: TrustedRecordStore) {

    /**
     * Registers [submission] in [store] or handles replay/duplicate rejection deterministically.
     */
    fun register(submission: ResponseSubmission, at: String): SubmissionRegistrationResult {
        val existing = submissionsFor(submission.taskId, submission.responseId)
        val exactMatch = existing.firstOrNull { (stored, _) ->
            stored.revision == submission.revision && stored.commitSha == submission.commitSha
        }
        if (exactMatch != null) {
            return SubmissionRegistrationResult(
                status = SubmissionIntakeStatus.IDEMPOTENT_REPLAY,
                submission = exactMatch.first,
                recordId = exactMatch.second,
                reason = "Exact replay of revision ${submission.revision} at commit ${submission.commitSha}; idempotent no-op.",
            )
        }

        if (existing.isEmpty()) {
            if (submission.revision != 1 || submission.supersedesCommitSha != null) {
                return SubmissionRegistrationResult(
                    status = SubmissionIntakeStatus.REJECTED_DUPLICATE,
                    submission = submission,
                    recordId = null,
                    reason = "Initial submission must use revision 1 with no supersedes_commit_sha.",
                )
            }
            val appended = store.append(KIND, toJson(submission), at)
            return SubmissionRegistrationResult(
                status = SubmissionIntakeStatus.ACCEPTED_INITIAL,
                submission = submission,
                recordId = appended.id,
                reason = "Initial response submission recorded.",
            )
        }

        val sameCommitDifferentRevision = existing.firstOrNull { (stored, _) ->
            stored.commitSha == submission.commitSha && stored.revision != submission.revision
        }
        if (sameCommitDifferentRevision != null) {
            return SubmissionRegistrationResult(
                status = SubmissionIntakeStatus.REJECTED_DUPLICATE,
                submission = submission,
                recordId = null,
                reason = "Duplicate submission commit ${submission.commitSha} replayed under revision ${submission.revision}.",
            )
        }

        val latest = existing.last().first
        if (submission.revision != latest.revision + 1) {
            return SubmissionRegistrationResult(
                status = SubmissionIntakeStatus.REJECTED_DUPLICATE,
                submission = submission,
                recordId = null,
                reason = "Conflicting revision ${submission.revision}; expected ${latest.revision + 1} to supersede ${latest.commitSha}.",
            )
        }
        if (submission.supersedesCommitSha != latest.commitSha) {
            return SubmissionRegistrationResult(
                status = SubmissionIntakeStatus.REJECTED_DUPLICATE,
                submission = submission,
                recordId = null,
                reason = "Retry revision ${submission.revision} must supersede prior commit ${latest.commitSha}.",
            )
        }

        val appended = store.append(KIND, toJson(submission), at)
        return SubmissionRegistrationResult(
            status = SubmissionIntakeStatus.ACCEPTED_RETRY,
            submission = submission,
            recordId = appended.id,
            reason = "Retry submission revision ${submission.revision} superseding ${latest.commitSha} recorded.",
        )
    }

    /** Returns recorded submissions for `(taskId, responseId)` paired with their trusted record IDs. */
    fun submissionsFor(taskId: String, responseId: String): List<Pair<ResponseSubmission, String>> =
        store.all()
            .filter { it.kind == KIND }
            .mapNotNull { record ->
                val obj = record.payload.asObject() ?: return@mapNotNull null
                val item = fromJson(obj)
                if (item.taskId == taskId && item.responseId == responseId) item to record.id else null
            }

    companion object {

        const val KIND: String = "response-submission"

        fun toJson(s: ResponseSubmission): JsonValue.Obj = jsonObject(
            "record_version" to JsonValue.Text("1"),
            "task_id" to JsonValue.Text(s.taskId),
            "response_id" to JsonValue.Text(s.responseId),
            "revision" to JsonValue.Num(s.revision.toString()),
            "supersedes_commit_sha" to (s.supersedesCommitSha?.let { JsonValue.Text(it) } ?: JsonValue.Null),
            "commit_sha" to JsonValue.Text(s.commitSha),
            "contract_sha" to JsonValue.Text(s.contractSha),
            "dossier_manifest_sha" to JsonValue.Text(s.dossierManifestSha),
            "issue_base_sha" to JsonValue.Text(s.issueBaseSha),
            "transport" to JsonValue.Text(s.transport),
            "agent_verified" to JsonValue.Bool(s.agentVerified),
            "submitted_at" to JsonValue.Text(s.submittedAt),
        )

        fun fromJson(obj: JsonValue.Obj): ResponseSubmission = ResponseSubmission(
            taskId = obj.string("task_id") ?: "",
            responseId = obj.string("response_id") ?: "",
            revision = obj.long("revision")?.toInt() ?: 0,
            supersedesCommitSha = obj.string("supersedes_commit_sha"),
            commitSha = obj.string("commit_sha") ?: "",
            contractSha = obj.string("contract_sha") ?: "",
            dossierManifestSha = obj.string("dossier_manifest_sha") ?: "",
            issueBaseSha = obj.string("issue_base_sha") ?: "",
            transport = obj.string("transport") ?: "",
            agentVerified = (obj.fields["agent_verified"] as? JsonValue.Bool)?.value ?: false,
            submittedAt = obj.string("submitted_at") ?: "",
        )
    }
}
