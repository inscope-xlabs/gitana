package com.inscopexlabs.gitana.bbranch.v31.delivery

import com.inscopexlabs.gitana.bbranch.contract.Json
import com.inscopexlabs.gitana.bbranch.contract.JsonValue
import com.inscopexlabs.gitana.bbranch.contract.array
import com.inscopexlabs.gitana.bbranch.contract.asString
import com.inscopexlabs.gitana.bbranch.contract.jsonArray
import com.inscopexlabs.gitana.bbranch.contract.jsonObject
import com.inscopexlabs.gitana.bbranch.contract.sha256Hex
import com.inscopexlabs.gitana.bbranch.contract.string
import com.inscopexlabs.gitana.bbranch.v31.records.TrustedRecordStore
import com.inscopexlabs.gitana.bbranch.v31.transfer.OperatorDirectory
import com.inscopexlabs.gitana.bbranch.v31.transfer.OperatorIdentityVerifier
import com.inscopexlabs.gitana.bbranch.v31.transfer.SignOffRecord

/**
 * Result state of the authoritative secret scanner on the delivery tree (`A21`: anything
 * other than [CLEAN] fails Gate P8 closed).
 */
enum class SecretScanStatus {
    CLEAN,
    FINDINGS,
    UNAVAILABLE,
    INDETERMINATE,
}

/**
 * Trusted build, test, and invariant check evidence bound to a specific delivery tree digest.
 *
 * @property targetTreeDigest canonical SHA-256 of the materialized delivery tree checked.
 * @property passed whether all acceptance and build/test checks passed.
 * @property verifiedInvariantIds IDs/paths of checkable invariants verified against the tree.
 * @property summary human-readable CI/check summary.
 * @property checkedAt UTC RFC 3339 timestamp of the run.
 * @property toolVersion runner or workflow version identifier.
 */
data class AcceptanceCheckReport(
    val targetTreeDigest: String,
    val passed: Boolean,
    val verifiedInvariantIds: List<String>,
    val summary: String,
    val checkedAt: String,
    val toolVersion: String,
) {

    companion object {

        /** Computes the canonical digest of a tree's file paths and content hashes. */
        fun treeDigestOf(tree: Map<String, ByteArray>): String {
            val entries = tree.keys.sorted().map { path ->
                jsonObject(
                    "path" to JsonValue.Text(path),
                    "sha256" to JsonValue.Text(sha256Hex(tree.getValue(path))),
                    "size_bytes" to JsonValue.Num(tree.getValue(path).size.toString()),
                )
            }
            return sha256Hex(Json.write(jsonArray(entries)).toByteArray(Charsets.UTF_8))
        }
    }
}

/**
 * Explicit authenticated operator authorization to rebuild `delivery/<task-id>` onto a newer
 * `main` SHA when strict-base policy pauses delivery (`V31-OI-12`).
 */
data class RebuildAuthorization(
    val taskId: String,
    val originalBaseSha: String,
    val newBaseSha: String,
    val operatorSubject: String,
    val operatorIdentityRecordId: String,
    val authorizedAt: String,
    val reason: String,
    val recordId: String = "",
) {

    /** Canonical JSON form stored in the trusted record store. */
    fun toJson(): JsonValue.Obj = jsonObject(
        "record_version" to JsonValue.Text("1"),
        "task_id" to JsonValue.Text(taskId),
        "original_base_sha" to JsonValue.Text(originalBaseSha),
        "new_base_sha" to JsonValue.Text(newBaseSha),
        "operator_subject" to JsonValue.Text(operatorSubject),
        "operator_identity_record_id" to JsonValue.Text(operatorIdentityRecordId),
        "authorized_at" to JsonValue.Text(authorizedAt),
        "reason" to JsonValue.Text(reason),
    )

    companion object {

        const val KIND: String = "delivery-rebuild-auth"

        fun fromJson(value: JsonValue.Obj): RebuildAuthorization = RebuildAuthorization(
            taskId = value.string("task_id") ?: "",
            originalBaseSha = value.string("original_base_sha") ?: "",
            newBaseSha = value.string("new_base_sha") ?: "",
            operatorSubject = value.string("operator_subject") ?: "",
            operatorIdentityRecordId = value.string("operator_identity_record_id") ?: "",
            authorizedAt = value.string("authorized_at") ?: "",
            reason = value.string("reason") ?: "",
        )
    }
}

/**
 * Issues authenticated operator authorizations for controlled delivery rebuilds when `main`
 * advances after task freeze (`V31-OI-12`).
 */
class RebuildAuthority(
    private val store: TrustedRecordStore,
    private val directory: OperatorDirectory,
    private val verifier: OperatorIdentityVerifier,
) {

    /** Authorizes rebuilding `delivery/<task-id>` against [newBaseSha]. */
    suspend fun authorizeRebuild(
        taskId: String,
        originalBaseSha: String,
        newBaseSha: String,
        token: String,
        at: String,
        reason: String,
    ): Result<RebuildAuthorization> {
        if (taskId.isBlank() || reason.isBlank() || at.isBlank()) {
            return Result.failure(IllegalArgumentException("Rebuild authorization requires taskId, timestamp, and reason."))
        }
        if (!GitRefValidator.isExplicitCommitSha(originalBaseSha) || !GitRefValidator.isExplicitCommitSha(newBaseSha)) {
            return Result.failure(IllegalArgumentException("Rebuild authorization requires explicit full commit SHAs."))
        }
        val identity = verifier.verify(token).getOrElse { error ->
            return Result.failure(IllegalArgumentException("Operator identity verification failed: ${error.message}"))
        }
        if (!identity.verified) {
            return Result.failure(IllegalArgumentException("Operator identity is not verified."))
        }
        val maySignOff = runCatching { directory.maySignOff(identity.subject) }.getOrElse { failure ->
            return Result.failure(
                IllegalArgumentException(
                    "The operator directory could not be read: " +
                        (failure.message ?: failure::class.java.simpleName),
                ),
            )
        }
        if (!maySignOff) {
            return Result.failure(IllegalArgumentException("Operator ${identity.subject} is not authorized to approve delivery rebuilds."))
        }
        val identityRecord = store.append(
            SignOffRecord.IDENTITY_KIND,
            jsonObject(
                "subject" to JsonValue.Text(identity.subject),
                "provider" to JsonValue.Text(identity.provider),
                "authenticated_at" to JsonValue.Text(identity.authenticatedAt),
                "assurance" to JsonValue.Text(identity.assurance),
                "task_id" to JsonValue.Text(taskId),
                "action" to JsonValue.Text("delivery-rebuild"),
            ),
            at,
        )
        val auth = RebuildAuthorization(
            taskId = taskId,
            originalBaseSha = originalBaseSha,
            newBaseSha = newBaseSha,
            operatorSubject = identity.subject,
            operatorIdentityRecordId = identityRecord.id,
            authorizedAt = at,
            reason = reason,
        )
        val stored = store.append(RebuildAuthorization.KIND, auth.toJson(), at)
        return Result.success(auth.copy(recordId = stored.id))
    }
}

/**
 * Trusted record appended whenever strict-base policy pauses delivery due to an advanced
 * `main` branch (`V31-OI-12`, test A18).
 */
data class StaleMainRecord(
    val taskId: String,
    val originalBaseSha: String,
    val observedTargetSha: String,
    val targetBranch: String,
    val policy: String,
    val detectedAt: String,
    val recordId: String = "",
) {

    fun toJson(): JsonValue.Obj = jsonObject(
        "record_version" to JsonValue.Text("1"),
        "task_id" to JsonValue.Text(taskId),
        "original_base_sha" to JsonValue.Text(originalBaseSha),
        "observed_target_sha" to JsonValue.Text(observedTargetSha),
        "target_branch" to JsonValue.Text(targetBranch),
        "policy" to JsonValue.Text(policy),
        "detected_at" to JsonValue.Text(detectedAt),
    )

    companion object {

        const val KIND: String = "delivery-stale-main"

        fun fromJson(value: JsonValue.Obj): StaleMainRecord = StaleMainRecord(
            taskId = value.string("task_id") ?: "",
            originalBaseSha = value.string("original_base_sha") ?: "",
            observedTargetSha = value.string("observed_target_sha") ?: "",
            targetBranch = value.string("target_branch") ?: "",
            policy = value.string("policy") ?: "",
            detectedAt = value.string("detected_at") ?: "",
        )
    }
}

/**
 * Trusted record of final delivery materialization and PR creation (section 10.1 chain end).
 */
data class DeliveryRecord(
    val taskId: String,
    val deliveryBranch: String,
    val targetBranch: String,
    val originalBaseSha: String,
    val deliveryBaseSha: String,
    val deliveryCommitSha: String,
    val contractSha: String,
    val dossierManifestSha: String,
    val responseIds: List<String>,
    val signOffRecordIds: List<String>,
    val transferRecordIds: List<String>,
    val deliveredPaths: List<String>,
    val deletedPaths: List<String>,
    val rebuildAuthorizationRecordId: String?,
    val prNumber: Int?,
    val prUrl: String?,
    val deliveredAt: String,
    val recordId: String = "",
) {

    fun toJson(): JsonValue.Obj = jsonObject(
        "record_version" to JsonValue.Text("1"),
        "task_id" to JsonValue.Text(taskId),
        "delivery_branch" to JsonValue.Text(deliveryBranch),
        "target_branch" to JsonValue.Text(targetBranch),
        "original_base_sha" to JsonValue.Text(originalBaseSha),
        "delivery_base_sha" to JsonValue.Text(deliveryBaseSha),
        "delivery_commit_sha" to JsonValue.Text(deliveryCommitSha),
        "contract_sha" to JsonValue.Text(contractSha),
        "dossier_manifest_sha" to JsonValue.Text(dossierManifestSha),
        "response_ids" to jsonArray(responseIds.map { JsonValue.Text(it) }),
        "sign_off_record_ids" to jsonArray(signOffRecordIds.map { JsonValue.Text(it) }),
        "transfer_record_ids" to jsonArray(transferRecordIds.map { JsonValue.Text(it) }),
        "delivered_paths" to jsonArray(deliveredPaths.map { JsonValue.Text(it) }),
        "deleted_paths" to jsonArray(deletedPaths.map { JsonValue.Text(it) }),
        "rebuild_authorization_record_id" to (rebuildAuthorizationRecordId?.let { JsonValue.Text(it) } ?: JsonValue.Null),
        "pr_number" to (prNumber?.let { JsonValue.Num(it.toString()) } ?: JsonValue.Null),
        "pr_url" to (prUrl?.let { JsonValue.Text(it) } ?: JsonValue.Null),
        "delivered_at" to JsonValue.Text(deliveredAt),
    )

    companion object {

        const val KIND: String = "delivery"
        const val CONFLICT_KIND: String = "delivery-conflict"

        fun fromJson(value: JsonValue.Obj): DeliveryRecord = DeliveryRecord(
            taskId = value.string("task_id") ?: "",
            deliveryBranch = value.string("delivery_branch") ?: "",
            targetBranch = value.string("target_branch") ?: "",
            originalBaseSha = value.string("original_base_sha") ?: "",
            deliveryBaseSha = value.string("delivery_base_sha") ?: "",
            deliveryCommitSha = value.string("delivery_commit_sha") ?: "",
            contractSha = value.string("contract_sha") ?: "",
            dossierManifestSha = value.string("dossier_manifest_sha") ?: "",
            responseIds = value.array("response_ids")?.mapNotNull { it.asString() } ?: emptyList(),
            signOffRecordIds = value.array("sign_off_record_ids")?.mapNotNull { it.asString() } ?: emptyList(),
            transferRecordIds = value.array("transfer_record_ids")?.mapNotNull { it.asString() } ?: emptyList(),
            deliveredPaths = value.array("delivered_paths")?.mapNotNull { it.asString() } ?: emptyList(),
            deletedPaths = value.array("deleted_paths")?.mapNotNull { it.asString() } ?: emptyList(),
            rebuildAuthorizationRecordId = value.string("rebuild_authorization_record_id"),
            prNumber = (value.fields["pr_number"] as? JsonValue.Num)?.literal?.toIntOrNull(),
            prUrl = value.string("pr_url"),
            deliveredAt = value.string("delivered_at") ?: "",
        )
    }
}
