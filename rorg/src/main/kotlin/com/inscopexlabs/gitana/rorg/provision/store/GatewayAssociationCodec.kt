package com.inscopexlabs.gitana.rorg.provision.store

import com.inscopexlabs.gitana.rorg.provision.model.GatewayCredentialAssociation
import com.inscopexlabs.gitana.rorg.provision.model.GatewayCredentialStatus
import org.json.JSONArray
import org.json.JSONObject
import java.nio.charset.StandardCharsets

/**
 * Pure-JVM JSON codec and AAD builder for Phase 5 credential-to-gateway associations (`P5.4`).
 *
 * Security invariant: strictly encodes non-sensitive metadata only.
 * Never encodes PAT values, `kek_v1`, `bootstrapToken`, or HMAC control keys.
 */
object GatewayAssociationCodec {
    const val STORE_DIR = "rorg_gateways"
    const val ALIAS_ASSOCIATIONS = "rorg_credential_associations"

    private const val SCHEMA_VERSION = 1

    fun aadForAssociations(): ByteArray =
        "$STORE_DIR|credential_associations|v$SCHEMA_VERSION".toByteArray(StandardCharsets.UTF_8)

    fun encodeAssociations(list: List<GatewayCredentialAssociation>): String {
        val array = JSONArray()
        for (item in list) {
            array.put(encodeAssociation(item))
        }
        return JSONObject()
            .put("schemaVersion", SCHEMA_VERSION)
            .put("associations", array)
            .toString()
    }

    fun decodeAssociations(raw: String): List<GatewayCredentialAssociation> {
        val root = JSONObject(raw)
        val array = root.optJSONArray("associations") ?: return emptyList()
        return buildList(array.length()) {
            for (i in 0 until array.length()) {
                val obj = array.optJSONObject(i) ?: continue
                add(decodeAssociation(obj))
            }
        }
    }

    private fun encodeAssociation(a: GatewayCredentialAssociation): JSONObject {
        val perms = JSONArray()
        for (p in a.expectedPermissions) perms.put(p)
        return JSONObject()
            .put("gatewayId", a.gatewayId)
            .put("credentialId", a.credentialId)
            .put("canonicalRepoId", a.canonicalRepoId)
            .put("displayName", a.displayName)
            .put("tokenType", a.tokenType)
            .put("expectedPermissions", perms)
            .put("credentialVersion", a.credentialVersion)
            .put("transferId", a.transferId)
            .put("status", a.status.name)
            .put("probeStatus", a.probeStatus)
            .put("createdAtEpochMs", a.createdAtEpochMs)
            .put("syncedAtEpochMs", a.syncedAtEpochMs ?: JSONObject.NULL)
            .put("lastValidatedAtEpochMs", a.lastValidatedAtEpochMs ?: JSONObject.NULL)
            .put("expiresAtEpochMs", a.expiresAtEpochMs ?: JSONObject.NULL)
            .put("lastError", a.lastError ?: JSONObject.NULL)
            .put("lastRevokedGrantsCount", a.lastRevokedGrantsCount)
    }

    private fun decodeAssociation(obj: JSONObject): GatewayCredentialAssociation {
        val permsArr = obj.optJSONArray("expectedPermissions") ?: JSONArray()
        val perms = buildList(permsArr.length()) {
            for (i in 0 until permsArr.length()) {
                permsArr.optString(i).takeIf { it.isNotEmpty() }?.let { add(it) }
            }
        }
        val status = runCatching {
            GatewayCredentialStatus.valueOf(obj.getString("status"))
        }.getOrDefault(GatewayCredentialStatus.VALIDATION_FAILED)

        return GatewayCredentialAssociation(
            gatewayId = obj.getString("gatewayId"),
            credentialId = obj.getString("credentialId"),
            canonicalRepoId = obj.getString("canonicalRepoId"),
            displayName = obj.getString("displayName"),
            tokenType = obj.optString(
                "tokenType",
                GatewayCredentialAssociation.TOKEN_TYPE_FINE_GRAINED_PAT,
            ),
            expectedPermissions = perms.ifEmpty {
                listOf(GatewayCredentialAssociation.SCOPE_CONTENTS_READ)
            },
            credentialVersion = obj.optInt("credentialVersion", 1),
            transferId = obj.getString("transferId"),
            status = status,
            probeStatus = obj.optString(
                "probeStatus",
                GatewayCredentialAssociation.PROBE_UNVERIFIED,
            ),
            createdAtEpochMs = obj.getLong("createdAtEpochMs"),
            syncedAtEpochMs = obj.optNullableLong("syncedAtEpochMs"),
            lastValidatedAtEpochMs = obj.optNullableLong("lastValidatedAtEpochMs"),
            expiresAtEpochMs = obj.optNullableLong("expiresAtEpochMs"),
            lastError = obj.optNullableString("lastError"),
            lastRevokedGrantsCount = obj.optInt("lastRevokedGrantsCount", 0),
        )
    }

    private fun JSONObject.optNullableString(key: String): String? =
        if (!has(key) || isNull(key)) null else optString(key).takeIf { it.isNotEmpty() }

    private fun JSONObject.optNullableLong(key: String): Long? =
        if (!has(key) || isNull(key)) null else optLong(key)
}
