package com.inscopexlabs.gitana.bbranch.application

import com.inscopexlabs.gitana.bbranch.contract.Json
import com.inscopexlabs.gitana.bbranch.contract.JsonValue
import com.inscopexlabs.gitana.bbranch.contract.array
import com.inscopexlabs.gitana.bbranch.contract.asObject
import com.inscopexlabs.gitana.bbranch.contract.bool
import com.inscopexlabs.gitana.bbranch.contract.jsonArray
import com.inscopexlabs.gitana.bbranch.contract.jsonObject
import com.inscopexlabs.gitana.bbranch.contract.long
import com.inscopexlabs.gitana.bbranch.contract.obj
import com.inscopexlabs.gitana.bbranch.contract.string
import com.inscopexlabs.gitana.bbranch.contract.toJson
import com.inscopexlabs.gitana.bbranch.delivery.ArchiveResult
import com.inscopexlabs.gitana.bbranch.delivery.ArtifactManifest
import com.inscopexlabs.gitana.bbranch.delivery.Attestation
import com.inscopexlabs.gitana.bbranch.delivery.patch.OperatorAuthorization
import com.inscopexlabs.gitana.bbranch.delivery.patch.PatchAuditEvent
import com.inscopexlabs.gitana.bbranch.delivery.patch.PatchAuditEventType
import com.inscopexlabs.gitana.bbranch.delivery.patch.PatchChangeKind
import com.inscopexlabs.gitana.bbranch.delivery.patch.PatchInputMethod
import com.inscopexlabs.gitana.bbranch.delivery.patch.PatchMetadata
import com.inscopexlabs.gitana.bbranch.provision.DeliverableStatus
import com.inscopexlabs.gitana.bbranch.provision.ProvisionedTask

/**
 * Lightweight, non-secret summary of a staged patch file needed to collect artifacts
 * after an app restart once the patch commit has already been written.
 */
data class StagedPatchFileSummary(
    val path: String,
    val kind: PatchChangeKind,
    val validationState: String,
)

internal object ProvisionedTaskCodecs {

    fun encodeStringList(items: List<String>): String =
        Json.write(jsonArray(items.map { it.toJson() }))

    fun decodeStringList(jsonText: String): List<String> = runCatching {
        val array = Json.parse(jsonText) as? JsonValue.Arr ?: return emptyList()
        array.items.mapNotNull { (it as? JsonValue.Text)?.value }
    }.getOrDefault(emptyList())

    fun encodeDeliverables(items: List<DeliverableStatus>): String = Json.write(
        jsonArray(
            items.map { item ->
                jsonObject(
                    "path" to item.path.toJson(),
                    "required" to item.required.toJson(),
                    "media_type" to item.mediaType.toJson(),
                    "state" to item.state.toJson(),
                )
            },
        ),
    )

    fun decodeDeliverables(jsonText: String): List<DeliverableStatus> = runCatching {
        val array = Json.parse(jsonText) as? JsonValue.Arr ?: return emptyList()
        array.items.mapNotNull { element ->
            val obj = element.asObject() ?: return@mapNotNull null
            DeliverableStatus(
                path = obj.string("path").orEmpty(),
                required = obj.bool("required") ?: true,
                mediaType = obj.string("media_type").orEmpty(),
                state = obj.string("state") ?: "pending",
            )
        }
    }.getOrDefault(emptyList())

    fun encodeAttestation(attestation: Attestation?): String? = attestation?.let {
        Json.write(
            jsonObject(
                "transport" to it.transport.toJson(),
                "agent_id" to it.agentId.toJson(),
                "envelope_digest" to it.envelopeDigest.toJson(),
                "contract_digest" to it.contractDigest.toJson(),
                "uploaded_by" to it.uploadedBy.toJson(),
                "capability_reason" to it.capabilityReason.toJson(),
            ),
        )
    }

    fun decodeAttestation(jsonText: String?): Attestation? {
        if (jsonText.isNullOrBlank()) return null
        return runCatching {
            val obj = Json.parse(jsonText).asObject() ?: return null
            Attestation(
                transport = obj.string("transport").orEmpty(),
                agentId = obj.string("agent_id").orEmpty(),
                envelopeDigest = obj.string("envelope_digest").orEmpty(),
                contractDigest = obj.string("contract_digest").orEmpty(),
                uploadedBy = obj.string("uploaded_by").orEmpty(),
                capabilityReason = obj.string("capability_reason").orEmpty(),
            )
        }.getOrNull()
    }

    fun encodeArchive(archive: ArchiveResult?): Pair<String?, String?> =
        if (archive == null) null to null
        else archive.location to ArtifactManifest.render(archive.manifest)

    fun decodeArchive(location: String?, manifestJson: String?): ArchiveResult? {
        if (location.isNullOrBlank() || manifestJson.isNullOrBlank()) return null
        return ArchiveResult(
            manifest = ArtifactManifest.parse(manifestJson),
            location = location,
        )
    }

    fun encodePatchMetadata(metadata: PatchMetadata?): String? = metadata?.let {
        val entries = mutableListOf<Pair<String, JsonValue>>(
            "patch_set_id" to it.patchSetId.toJson(),
            "task_id" to it.taskId.toJson(),
            "execution_id" to it.executionId.toJson(),
            "attempt" to it.attempt.toJson(),
            "contract_digest" to it.contractDigest.toJson(),
            "repository" to it.repository.toJson(),
            "task_branch" to it.taskBranch.toJson(),
            "expected_base_revision" to it.expectedBaseRevision.toJson(),
            "received_timestamp_millis" to it.receivedTimestampMillis.toJson(),
            "input_method" to it.inputMethod.name.toJson(),
            "format" to it.format.toJson(),
            "byte_length" to it.byteLength.toJson(),
            "payload_sha256" to it.payloadSha256.toJson(),
            "parser_version" to it.parserVersion.toJson(),
            "derived_changed_paths" to jsonArray(it.derivedChangedPaths.map { path -> path.toJson() }),
            "validation_outcome" to it.validationOutcome.toJson(),
        )
        it.commitSha?.let { sha -> entries += "commit_sha" to sha.toJson() }
        it.operatorAuthorization?.let { auth ->
            entries += "operator_authorization" to jsonObject(
                "operator_login" to auth.operatorLogin.toJson(),
                "authorized_at_millis" to auth.authorizedAtMillis.toJson(),
                "patch_set_id" to auth.patchSetId.toJson(),
                "payload_sha256" to auth.payloadSha256.toJson(),
                "staged_tree_digest" to auth.stagedTreeDigest.toJson(),
            )
        }
        Json.write(JsonValue.Obj(entries.toMap()))
    }

    fun decodePatchMetadata(jsonText: String?): PatchMetadata? {
        if (jsonText.isNullOrBlank()) return null
        return runCatching {
            val obj = Json.parse(jsonText).asObject() ?: return null
            val auth = obj.obj("operator_authorization")?.let { authObj ->
                OperatorAuthorization(
                    operatorLogin = authObj.string("operator_login").orEmpty(),
                    authorizedAtMillis = authObj.long("authorized_at_millis") ?: 0L,
                    patchSetId = authObj.string("patch_set_id").orEmpty(),
                    payloadSha256 = authObj.string("payload_sha256").orEmpty(),
                    stagedTreeDigest = authObj.string("staged_tree_digest").orEmpty(),
                )
            }
            PatchMetadata(
                patchSetId = obj.string("patch_set_id").orEmpty(),
                taskId = obj.string("task_id").orEmpty(),
                executionId = obj.string("execution_id").orEmpty(),
                attempt = obj.long("attempt")?.toInt() ?: 0,
                contractDigest = obj.string("contract_digest").orEmpty(),
                repository = obj.string("repository").orEmpty(),
                taskBranch = obj.string("task_branch").orEmpty(),
                expectedBaseRevision = obj.string("expected_base_revision").orEmpty(),
                receivedTimestampMillis = obj.long("received_timestamp_millis") ?: 0L,
                inputMethod = runCatching {
                    PatchInputMethod.valueOf(obj.string("input_method") ?: PatchInputMethod.PASTE.name)
                }.getOrDefault(PatchInputMethod.PASTE),
                format = obj.string("format").orEmpty(),
                byteLength = obj.long("byte_length") ?: 0L,
                payloadSha256 = obj.string("payload_sha256").orEmpty(),
                parserVersion = obj.string("parser_version").orEmpty(),
                derivedChangedPaths = obj.array("derived_changed_paths")
                    ?.mapNotNull { (it as? JsonValue.Text)?.value }
                    .orEmpty(),
                validationOutcome = obj.string("validation_outcome").orEmpty(),
                commitSha = obj.string("commit_sha"),
                operatorAuthorization = auth,
            )
        }.getOrNull()
    }

    fun encodeAuditEvents(events: List<PatchAuditEvent>): String = Json.write(
        jsonArray(
            events.map { event ->
                jsonObject(
                    "timestamp_millis" to event.timestampMillis.toJson(),
                    "type" to event.type.name.toJson(),
                    "message" to event.message.toJson(),
                    "correlation_id" to event.correlationId.toJson(),
                )
            },
        ),
    )

    fun decodeAuditEvents(jsonText: String): List<PatchAuditEvent> = runCatching {
        val array = Json.parse(jsonText) as? JsonValue.Arr ?: return emptyList()
        array.items.mapNotNull { element ->
            val obj = element.asObject() ?: return@mapNotNull null
            val type = runCatching {
                PatchAuditEventType.valueOf(obj.string("type").orEmpty())
            }.getOrNull() ?: return@mapNotNull null
            PatchAuditEvent(
                timestampMillis = obj.long("timestamp_millis") ?: 0L,
                type = type,
                message = obj.string("message").orEmpty(),
                correlationId = obj.string("correlation_id").orEmpty(),
            )
        }
    }.getOrDefault(emptyList())

    fun encodeStagedPatchFiles(files: List<StagedPatchFileSummary>): String = Json.write(
        jsonArray(
            files.map { file ->
                jsonObject(
                    "path" to file.path.toJson(),
                    "kind" to file.kind.name.toJson(),
                    "validation_state" to file.validationState.toJson(),
                )
            },
        ),
    )

    fun decodeStagedPatchFiles(jsonText: String): List<StagedPatchFileSummary> = runCatching {
        val array = Json.parse(jsonText) as? JsonValue.Arr ?: return emptyList()
        array.items.mapNotNull { element ->
            val obj = element.asObject() ?: return@mapNotNull null
            val kind = runCatching {
                PatchChangeKind.valueOf(obj.string("kind").orEmpty())
            }.getOrNull() ?: return@mapNotNull null
            StagedPatchFileSummary(
                path = obj.string("path").orEmpty(),
                kind = kind,
                validationState = obj.string("validation_state").orEmpty(),
            )
        }
    }.getOrDefault(emptyList())

    fun extractContractWireVersion(contractJson: String?): String {
        if (contractJson.isNullOrBlank()) return "1.3"
        return runCatching {
            Json.parse(contractJson).asObject()?.obj("contract")?.string("version") ?: "1.3"
        }.getOrDefault("1.3")
    }

    fun isFrozenContract(contractJson: String?): Boolean =
        extractContractWireVersion(contractJson) == "1.3"

    fun ProvisionedTask.updatedPhaseCheck() = Unit
}
