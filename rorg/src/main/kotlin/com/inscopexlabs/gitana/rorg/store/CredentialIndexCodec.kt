package com.inscopexlabs.gitana.rorg.store

import com.inscopexlabs.gitana.rorg.model.CredentialKind
import com.inscopexlabs.gitana.rorg.model.CredentialMetadata
import com.inscopexlabs.gitana.rorg.model.CredentialStatus
import com.inscopexlabs.gitana.rorg.model.ProbeStatus
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.nio.charset.StandardCharsets

/**
 * Pure-JVM codec for encrypted RORG vault metadata and AAD binding strings.
 *
 * Extracted from [CredentialStore] so metadata round-trips and P1.3 §2.2
 * AAD binding construction are thoroughly testable without Android Keystore.
 */
internal object CredentialIndexCodec {

    const val STORE_DIR = "rorg_vault"
    const val ALIAS_METADATA_INDEX = "rorg_metadata_index"

    /**
     * Build Additional Authenticated Data binding a secret blob to its vault
     * namespace, credential kind, credential ID, and immutable canonical repo ID
     * (`P1.3` §2.2).
     */
    fun aadBytesForSecret(metadata: CredentialMetadata): ByteArray {
        val repo = metadata.canonicalRepoId ?: "none"
        return "$STORE_DIR|${metadata.kind.name}|${metadata.id}|$repo"
            .toByteArray(StandardCharsets.UTF_8)
    }

    /** AAD for the encrypted metadata index blob. */
    fun aadBytesForIndex(): ByteArray =
        "$STORE_DIR|$ALIAS_METADATA_INDEX".toByteArray(StandardCharsets.UTF_8)

    fun encode(items: List<CredentialMetadata>): String {
        val array = JSONArray()
        items.forEach { item ->
            val scopes = JSONArray().apply { item.permissionScope.forEach { put(it) } }
            val obj = JSONObject()
                .put("id", item.id)
                .put("kind", item.kind.name)
                .put("label", item.label)
                .put("provider", item.provider)
                .put("tokenType", item.tokenType)
                .put("permissionScope", scopes)
                .put("status", item.status.name)
                .put("probeStatus", item.probeStatus.name)
                .put("rir006Accepted", item.rir006Accepted)
                .put("rir006ProbesVerified", item.rir006ProbesVerified)
                .put("createdAtEpochMs", item.createdAtEpochMs)
            item.repoId?.let { obj.put("repoId", it) }
            item.canonicalRepoId?.let { obj.put("canonicalRepoId", it) }
            item.githubAccountLogin?.let { obj.put("githubAccountLogin", it) }
            item.lastValidatedEpochMs?.let { obj.put("lastValidatedEpochMs", it) }
            item.expiresAtEpochMs?.let { obj.put("expiresAtEpochMs", it) }
            item.replacedById?.let { obj.put("replacedById", it) }
            item.replacesId?.let { obj.put("replacesId", it) }
            array.put(obj)
        }
        return array.toString()
    }

    fun decode(raw: String): List<CredentialMetadata> = try {
        val array = JSONArray(raw)
        buildList {
            for (i in 0 until array.length()) {
                val obj = array.getJSONObject(i)
                val kind = CredentialKind.entries.firstOrNull { it.name == obj.optString("kind") }
                    ?: continue
                val status = CredentialStatus.entries.firstOrNull {
                    it.name == obj.optString("status")
                } ?: CredentialStatus.INVALID
                val probeStatus = ProbeStatus.entries.firstOrNull {
                    it.name == obj.optString("probeStatus")
                } ?: ProbeStatus.NOT_RUN
                val scopes = buildList {
                    val arr = obj.optJSONArray("permissionScope")
                    if (arr != null) {
                        for (j in 0 until arr.length()) {
                            val s = arr.optString(j)
                            if (s.isNotBlank()) add(s)
                        }
                    }
                }
                add(
                    CredentialMetadata(
                        id = obj.getString("id"),
                        kind = kind,
                        label = obj.optString("label"),
                        repoId = obj.optNullableString("repoId"),
                        status = status,
                        probeStatus = probeStatus,
                        rir006Accepted = obj.optBoolean("rir006Accepted", false),
                        createdAtEpochMs = obj.getLong("createdAtEpochMs"),
                        lastValidatedEpochMs = obj.optNullableLong("lastValidatedEpochMs"),
                        provider = obj.optNullableString("provider") ?: when (kind) {
                            CredentialKind.GITHUB_FINE_GRAINED_PAT -> "github"
                            CredentialKind.CLOUDFLARE_API_TOKEN -> CredentialMetadata.PROVIDER_CLOUDFLARE
                        },
                        canonicalRepoId = obj.optNullableString("canonicalRepoId"),
                        tokenType = obj.optNullableString("tokenType") ?: when (kind) {
                            CredentialKind.GITHUB_FINE_GRAINED_PAT ->
                                CredentialMetadata.TOKEN_TYPE_FINE_GRAINED_PAT
                            CredentialKind.CLOUDFLARE_API_TOKEN ->
                                CredentialMetadata.TOKEN_TYPE_CLOUDFLARE_API_TOKEN
                        },
                        githubAccountLogin = obj.optNullableString("githubAccountLogin"),
                        permissionScope = scopes.ifEmpty {
                            when (kind) {
                                CredentialKind.GITHUB_FINE_GRAINED_PAT ->
                                    listOf(CredentialMetadata.SCOPE_CONTENTS_READ)
                                CredentialKind.CLOUDFLARE_API_TOKEN -> emptyList()
                            }
                        },
                        expiresAtEpochMs = obj.optNullableLong("expiresAtEpochMs"),
                        replacedById = obj.optNullableString("replacedById"),
                        replacesId = obj.optNullableString("replacesId"),
                        rir006ProbesVerified = obj.optBoolean("rir006ProbesVerified", false),
                    ),
                )
            }
        }
    } catch (_: JSONException) {
        emptyList()
    }

    private fun JSONObject.optNullableString(key: String): String? =
        if (has(key) && !isNull(key)) getString(key).takeIf { it.isNotEmpty() } else null

    private fun JSONObject.optNullableLong(key: String): Long? =
        if (has(key) && !isNull(key)) getLong(key) else null
}
