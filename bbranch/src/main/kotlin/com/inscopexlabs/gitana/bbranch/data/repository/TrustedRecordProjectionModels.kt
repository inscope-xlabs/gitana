package com.inscopexlabs.gitana.bbranch.data.repository

import com.inscopexlabs.gitana.bbranch.contract.Json
import com.inscopexlabs.gitana.bbranch.contract.JsonValue
import com.inscopexlabs.gitana.bbranch.contract.asObject
import com.inscopexlabs.gitana.bbranch.contract.string
import com.inscopexlabs.gitana.bbranch.v31.credential.CredentialRevocationRegistry
import com.inscopexlabs.gitana.bbranch.v31.records.CorruptRecordLine
import com.inscopexlabs.gitana.bbranch.v31.records.TruncatedTrailingLine
import com.inscopexlabs.gitana.bbranch.v31.records.TrustedRecord
import java.time.Instant

/**
 * Overall integrity classification observed while projecting [TrustedRecordStore] into Room.
 *
 * Note (`PER-5`): the hash chain detects accidental damage and naive edits (modified payloads,
 * deleted/reordered entries, or crash-truncated trailing lines); it does not protect against
 * adversarial modification by a party that controls device storage.
 */
enum class ChainHealthStatus {
    INTACT,
    TRUNCATED_TAIL,
    BROKEN_CHAIN,
}

/**
 * Outcome of projecting records from a trusted-record store port into Room (`PER-2`, `PER-4`, `PER-6`).
 */
data class TrustedRecordProjectionReport(
    val status: ChainHealthStatus,
    val totalRecordsInspected: Int,
    val intactPrefixCount: Int,
    val projectedRecordsApplied: Int,
    val alreadyProjectedCount: Int,
    val skippedDamagedRecordCount: Int,
    val globalRecordsSeen: Int,
    val affectedTaskIds: Set<String>,
    val storeWideDamage: Boolean,
    val truncatedFinalLine: TruncatedTrailingLine?,
    val corruptLines: List<CorruptRecordLine>,
    val problems: List<String>,
    val operatorNotices: List<String>,
) {
    /** True when the chain verified cleanly with no truncated or corrupt lines. */
    val isIntact: Boolean
        get() = status == ChainHealthStatus.INTACT && problems.isEmpty()

    /** True when operator attention is required before affected tasks can proceed. */
    val requiresOperatorAttention: Boolean
        get() = !isIntact

    /**
     * Reports whether [taskId] must fail closed (`PER-4`) due to a broken link, corrupt line,
     * truncated trailing line, or unattributable store damage.
     */
    fun isTaskBlocked(taskId: String): Boolean =
        storeWideDamage || taskId in affectedTaskIds
}

internal object TrustedRecordProjectionHelpers {

    const val KIND_OPERATOR_GRANT = "operator-grant"
    const val PROFILE_DOSSIER = "dossier"
    const val MODE_PULL_REQUEST = "pull_request"
    const val BRANCH_ROLE_TASK = "task"
    const val BRANCH_ROLE_DELIVERY = "delivery"
    const val BRANCH_ROLE_RESPONSE_PREFIX = "response:"
    const val OWNERSHIP_OWNED = "OWNED"

    fun buildResponseToTaskMap(records: List<TrustedRecord>): Map<String, String> {
        val map = linkedMapOf<String, String>()
        records.forEach { record ->
            val obj = record.payload.asObject() ?: return@forEach
            val taskId = obj.string("task_id")?.takeIf { it.isNotBlank() } ?: return@forEach
            val responseId = obj.string("response_id")?.takeIf { it.isNotBlank() } ?: return@forEach
            map[responseId] = taskId
        }
        return map
    }

    fun resolveTaskId(
        record: TrustedRecord,
        responseToTask: Map<String, String>,
    ): String? {
        val obj = record.payload.asObject() ?: return null
        obj.string("task_id")?.takeIf { it.isNotBlank() }?.let { return it }
        if (record.kind == CredentialRevocationRegistry.ISSUED_KIND) {
            val branch = obj.string("branch").orEmpty()
            extractTaskIdFromResponseBranch(branch)?.let { return it }
        }
        val responseId = obj.string("response_id")?.takeIf { it.isNotBlank() }
        return if (responseId != null) responseToTask[responseId] else null
    }

    fun extractTaskIdFromResponseBranch(branch: String): String? {
        if (!branch.startsWith("response/")) return null
        val parts = branch.split('/')
        return parts.getOrNull(1)?.takeIf { it.isNotBlank() }
    }

    fun extractProjectedRecordId(payloadJson: String): String? =
        runCatching {
            (Json.parse(payloadJson) as? JsonValue.Obj)?.string("recordId")
        }.getOrNull()

    fun parseIsoMillis(iso: String): Long =
        runCatching { Instant.parse(iso).toEpochMilli() }.getOrElse { 0L }

    fun mapBaselinePhase(state: String): String = when (state.lowercase()) {
        "active" -> "ACTIVE"
        "collecting" -> "COLLECTING"
        "delivering" -> "DELIVERING"
        "complete" -> "COMPLETE"
        "aborted" -> "ABORTED"
        else -> "FROZEN"
    }

    fun phaseRank(phase: String): Int = when (phase.uppercase()) {
        "DRAFT" -> 0
        "FROZEN" -> 1
        "ACTIVE" -> 2
        "COLLECTING" -> 3
        "DELIVERING" -> 4
        "COMPLETE" -> 5
        "ABORTED" -> 6
        else -> -1
    }

    fun buildOperatorNotices(
        status: ChainHealthStatus,
        truncatedFinalLine: TruncatedTrailingLine?,
        corruptLines: List<CorruptRecordLine>,
        problems: List<String>,
        affectedTaskIds: Set<String>,
        storeWideDamage: Boolean,
    ): List<String> {
        if (status == ChainHealthStatus.INTACT && problems.isEmpty()) return emptyList()
        val notices = mutableListOf<String>()
        if (truncatedFinalLine != null) {
            val scope = truncatedFinalLine.suspectedTaskId?.let { "task $it" } ?: "an unidentified task"
            notices += "Truncated final record at line ${truncatedFinalLine.lineNumber} ($scope) was preserved on disk and requires operator review."
        }
        if (corruptLines.isNotEmpty()) {
            notices += "${corruptLines.size} corrupt line(s) detected in trusted record store; affected tasks fail closed."
        }
        if (storeWideDamage) {
            notices += "Chain damage cannot be scoped to a single task; all dossier tasks fail closed until inspected."
        } else if (affectedTaskIds.isNotEmpty()) {
            notices += "Affected task(s) failed closed: ${affectedTaskIds.sorted().joinToString(", ")}."
        }
        if (problems.isNotEmpty()) {
            notices += problems
        }
        return notices.distinct()
    }
}
