package com.inscopexlabs.gitana.rorg.auth.store

import com.inscopexlabs.gitana.rorg.auth.model.GrantRouteMode
import com.inscopexlabs.gitana.rorg.auth.model.GrantStatus
import com.inscopexlabs.gitana.rorg.auth.model.GrantVisibility
import com.inscopexlabs.gitana.rorg.auth.model.TaskGrantRecord
import com.inscopexlabs.gitana.rorg.auth.model.TaskGrantRequest
import org.json.JSONArray
import org.json.JSONObject
import java.nio.charset.StandardCharsets

/**
 * Pure-JVM JSON codec and AAD builder for Phase 6 task grant metadata (`P6.4`).
 *
 * Security invariant: strictly encodes non-sensitive grant metadata only.
 * NEVER encodes `grantToken`, `linkToken`, `linkBaseUrl`, PAT values, or control keys.
 */
object TaskGrantCodec {
    const val STORE_DIR = "rorg_gateways"
    const val ALIAS_GRANTS = "rorg_task_grants"

    private const val SCHEMA_VERSION = 1

    fun aadForGrants(): ByteArray =
        "$STORE_DIR|task_grants|v$SCHEMA_VERSION".toByteArray(StandardCharsets.UTF_8)

    fun encodeGrants(list: List<TaskGrantRecord>): String {
        val array = JSONArray()
        for (grant in list) {
            array.put(encodeGrant(grant))
        }
        return JSONObject()
            .put("schemaVersion", SCHEMA_VERSION)
            .put("grants", array)
            .toString()
    }

    fun decodeGrants(raw: String): List<TaskGrantRecord> {
        val root = JSONObject(raw)
        val array = root.optJSONArray("grants") ?: return emptyList()
        return buildList(array.length()) {
            for (i in 0 until array.length()) {
                val obj = array.optJSONObject(i) ?: continue
                add(decodeGrant(obj))
            }
        }
    }

    private fun encodeGrant(g: TaskGrantRecord): JSONObject {
        val paths = JSONArray()
        for (p in g.allowedPaths) paths.put(p)
        val perms = JSONArray()
        for (p in g.permissions) perms.put(p)
        return JSONObject()
            .put("grantId", g.grantId)
            .put("gatewayId", g.gatewayId)
            .put("taskId", g.taskId)
            .put("canonicalRepoId", g.canonicalRepoId)
            .put("visibility", g.visibility.wireValue)
            .put("credentialId", g.credentialId ?: JSONObject.NULL)
            .put("credentialVersion", g.credentialVersion ?: JSONObject.NULL)
            .put("ref", g.ref ?: JSONObject.NULL)
            .put("baseSha", g.baseSha)
            .put("allowedPaths", paths)
            .put("permissions", perms)
            .put("routeMode", g.routeMode.wireValue)
            .put("status", g.status.wireValue)
            .put("createdAtIso", g.createdAtIso)
            .put("expiresAtIso", g.expiresAtIso)
            .put("revocationPendingSync", g.revocationPendingSync)
            .put("suspensionPendingSync", g.suspensionPendingSync)
            .put("lastError", g.lastError ?: JSONObject.NULL)
    }

    private fun decodeGrant(obj: JSONObject): TaskGrantRecord {
        val pathsArr = obj.optJSONArray("allowedPaths") ?: JSONArray()
        val paths = buildList(pathsArr.length()) {
            for (i in 0 until pathsArr.length()) {
                pathsArr.optString(i).takeIf { it.isNotEmpty() }?.let { add(it) }
            }
        }
        val permsArr = obj.optJSONArray("permissions") ?: JSONArray()
        val perms = buildList(permsArr.length()) {
            for (i in 0 until permsArr.length()) {
                permsArr.optString(i).takeIf { it.isNotEmpty() }?.let { add(it) }
            }
        }
        val visibility = GrantVisibility.fromWire(obj.optString("visibility", "private"))
            ?: GrantVisibility.PRIVATE
        val routeMode = GrantRouteMode.fromWire(obj.optString("routeMode", "direct"))
            ?: GrantRouteMode.DIRECT
        // Fail closed on unknown status strings.
        val status = GrantStatus.fromWire(obj.optString("status", "revoked"))
        return TaskGrantRecord(
            grantId = obj.getString("grantId"),
            gatewayId = obj.getString("gatewayId"),
            taskId = obj.getString("taskId"),
            canonicalRepoId = obj.getString("canonicalRepoId"),
            visibility = visibility,
            credentialId = obj.optNullableString("credentialId"),
            credentialVersion = obj.optNullableInt("credentialVersion"),
            ref = obj.optNullableString("ref"),
            baseSha = obj.getString("baseSha"),
            allowedPaths = paths,
            permissions = perms.ifEmpty { listOf(TaskGrantRequest.READ_PERMISSION) },
            routeMode = routeMode,
            status = status,
            createdAtIso = obj.getString("createdAtIso"),
            expiresAtIso = obj.getString("expiresAtIso"),
            revocationPendingSync = obj.optBoolean("revocationPendingSync", false),
            suspensionPendingSync = obj.optBoolean("suspensionPendingSync", false),
            lastError = obj.optNullableString("lastError"),
        )
    }

    private fun JSONObject.optNullableString(key: String): String? =
        if (!has(key) || isNull(key)) null else optString(key).takeIf { it.isNotEmpty() }

    private fun JSONObject.optNullableInt(key: String): Int? =
        if (!has(key) || isNull(key)) null else optInt(key)
}
