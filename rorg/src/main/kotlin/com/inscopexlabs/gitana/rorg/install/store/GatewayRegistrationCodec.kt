package com.inscopexlabs.gitana.rorg.install.store

import com.inscopexlabs.gitana.rorg.install.model.GatewayRegistration
import com.inscopexlabs.gitana.rorg.install.model.GatewayStatus
import com.inscopexlabs.gitana.rorg.install.model.InstallationAttempt
import com.inscopexlabs.gitana.rorg.install.model.InstallationConfig
import com.inscopexlabs.gitana.rorg.install.model.InstallationError
import com.inscopexlabs.gitana.rorg.install.model.InstallationErrorKind
import com.inscopexlabs.gitana.rorg.install.model.InstallationStep
import com.inscopexlabs.gitana.rorg.install.model.ProvisionedCredentialRef
import org.json.JSONArray
import org.json.JSONObject
import java.nio.charset.StandardCharsets

/**
 * Pure-JVM JSON codec and AAD builders for the Phase 4 Gateway Registration Store.
 *
 * Security invariant: strictly serializes non-sensitive metadata only.
 * Never encodes `kek_v1`, `bootstrapToken`, Cloudflare API tokens, or GitHub PATs.
 */
object GatewayRegistrationCodec {
    const val STORE_DIR = "rorg_gateways"
    const val ALIAS_REGISTRATIONS = "rorg_gateway_registrations"
    const val ALIAS_ATTEMPTS = "rorg_installation_attempts"
    const val ALIAS_CONTROL_KEY_PREFIX = "rorg_control_key_"

    private const val SCHEMA_VERSION = 1

    fun aadForRegistrations(): ByteArray =
        "$STORE_DIR|registrations|v$SCHEMA_VERSION".toByteArray(StandardCharsets.UTF_8)

    fun aadForAttempts(): ByteArray =
        "$STORE_DIR|attempts|v$SCHEMA_VERSION".toByteArray(StandardCharsets.UTF_8)

    fun aadForControlKey(gatewayId: String, controlKeyId: String): ByteArray =
        "$STORE_DIR|control_key|$gatewayId|$controlKeyId|v$SCHEMA_VERSION".toByteArray(StandardCharsets.UTF_8)

    fun encodeRegistrations(list: List<GatewayRegistration>): String {
        val array = JSONArray()
        for (item in list) {
            array.put(encodeRegistration(item))
        }
        return JSONObject()
            .put("schemaVersion", SCHEMA_VERSION)
            .put("registrations", array)
            .toString()
    }

    fun decodeRegistrations(raw: String): List<GatewayRegistration> {
        val root = JSONObject(raw)
        val array = root.optJSONArray("registrations") ?: return emptyList()
        return buildList(array.length()) {
            for (i in 0 until array.length()) {
                val obj = array.optJSONObject(i) ?: continue
                add(decodeRegistration(obj))
            }
        }
    }

    fun encodeAttempts(list: List<InstallationAttempt>): String {
        val array = JSONArray()
        for (item in list) {
            array.put(encodeAttempt(item))
        }
        return JSONObject()
            .put("schemaVersion", SCHEMA_VERSION)
            .put("attempts", array)
            .toString()
    }

    fun decodeAttempts(raw: String): List<InstallationAttempt> {
        val root = JSONObject(raw)
        val array = root.optJSONArray("attempts") ?: return emptyList()
        return buildList(array.length()) {
            for (i in 0 until array.length()) {
                val obj = array.optJSONObject(i) ?: continue
                add(decodeAttempt(obj))
            }
        }
    }

    private fun encodeRegistration(r: GatewayRegistration): JSONObject {
        val creds = JSONArray()
        for (c in r.provisionedCredentials) {
            creds.put(
                JSONObject()
                    .put("credentialId", c.credentialId)
                    .put("canonicalRepoId", c.canonicalRepoId)
                    .put("status", c.status)
                    .put("syncedAtEpochMs", c.syncedAtEpochMs),
            )
        }
        return JSONObject()
            .put("gatewayId", r.gatewayId)
            .put("displayName", r.displayName)
            .put("baseUrl", r.baseUrl)
            .put("hostingProvider", r.hostingProvider)
            .put("cloudflareAccountId", r.cloudflareAccountId)
            .put("cloudflareAccountHash", r.cloudflareAccountHash)
            .put("cloudflareCredentialId", r.cloudflareCredentialId ?: JSONObject.NULL)
            .put("workerName", r.workerName)
            .put("d1DatabaseId", r.d1DatabaseId)
            .put("d1DatabaseName", r.d1DatabaseName)
            .put("controlKeyId", r.controlKeyId)
            .put("gatewayVersion", r.gatewayVersion)
            .put("status", r.status.name)
            .put("ownershipVerified", r.ownershipVerified)
            .put("snapshotsSupported", r.snapshotsSupported)
            .put("provisionedCredentials", creds)
            .put("registeredAtEpochMs", r.registeredAtEpochMs)
            .put("lastVerifiedAtEpochMs", r.lastVerifiedAtEpochMs)
    }

    private fun decodeRegistration(obj: JSONObject): GatewayRegistration {
        val credsArr = obj.optJSONArray("provisionedCredentials") ?: JSONArray()
        val creds = buildList(credsArr.length()) {
            for (i in 0 until credsArr.length()) {
                val c = credsArr.optJSONObject(i) ?: continue
                add(
                    ProvisionedCredentialRef(
                        credentialId = c.getString("credentialId"),
                        canonicalRepoId = c.getString("canonicalRepoId"),
                        status = c.getString("status"),
                        syncedAtEpochMs = c.getLong("syncedAtEpochMs"),
                    ),
                )
            }
        }
        val status = runCatching { GatewayStatus.valueOf(obj.getString("status")) }
            .getOrDefault(GatewayStatus.ERROR)
        return GatewayRegistration(
            gatewayId = obj.getString("gatewayId"),
            displayName = obj.getString("displayName"),
            baseUrl = obj.getString("baseUrl"),
            hostingProvider = obj.optString(
                "hostingProvider",
                InstallationConfig.HOSTING_PROVIDER_CLOUDFLARE,
            ),
            cloudflareAccountId = obj.getString("cloudflareAccountId"),
            cloudflareAccountHash = obj.getString("cloudflareAccountHash"),
            cloudflareCredentialId = obj.optNullableString("cloudflareCredentialId"),
            workerName = obj.getString("workerName"),
            d1DatabaseId = obj.getString("d1DatabaseId"),
            d1DatabaseName = obj.getString("d1DatabaseName"),
            controlKeyId = obj.getString("controlKeyId"),
            gatewayVersion = obj.getString("gatewayVersion"),
            status = status,
            ownershipVerified = obj.optBoolean("ownershipVerified", false),
            snapshotsSupported = obj.optBoolean("snapshotsSupported", false),
            provisionedCredentials = creds,
            registeredAtEpochMs = obj.getLong("registeredAtEpochMs"),
            lastVerifiedAtEpochMs = obj.getLong("lastVerifiedAtEpochMs"),
        )
    }

    private fun encodeAttempt(a: InstallationAttempt): JSONObject =
        JSONObject()
            .put("installationAttemptId", a.installationAttemptId)
            .put(
                "config",
                JSONObject()
                    .put("cloudflareCredentialId", a.config.cloudflareCredentialId)
                    .put("displayName", a.config.displayName)
                    .put("workerName", a.config.workerName)
                    .put("d1DatabaseName", a.config.d1DatabaseName)
                    .put("selectedAccountId", a.config.selectedAccountId ?: JSONObject.NULL)
                    .put("clientLabel", a.config.clientLabel)
                    .put("selectedPatCredentialIds", JSONArray(a.config.selectedPatCredentialIds))
                    .put("confirmedPatRepos", JSONObject(a.config.confirmedPatRepos)),
            )
            .put("lastCompletedStep", a.lastCompletedStep?.name ?: JSONObject.NULL)
            .put("failedStep", a.failedStep?.name ?: JSONObject.NULL)
            .put(
                "error",
                a.error?.let {
                    JSONObject()
                        .put("kind", it.kind.name)
                        .put("step", it.step.name)
                        .put("message", it.message)
                        .put("httpCode", it.httpCode ?: JSONObject.NULL)
                        .put("retryable", it.retryable)
                } ?: JSONObject.NULL,
            )
            .put("accountId", a.accountId ?: JSONObject.NULL)
            .put("workersSubdomain", a.workersSubdomain ?: JSONObject.NULL)
            .put("gatewayId", a.gatewayId ?: JSONObject.NULL)
            .put("controlKeyId", a.controlKeyId ?: JSONObject.NULL)
            .put("d1DatabaseId", a.d1DatabaseId ?: JSONObject.NULL)
            .put("workerUrl", a.workerUrl ?: JSONObject.NULL)
            .put("migrationApplied", a.migrationApplied)
            .put("workerUploaded", a.workerUploaded)
            .put("secretsUploaded", a.secretsUploaded)
            .put("registered", a.registered)
            .put("patProvisionSkippedReason", a.patProvisionSkippedReason ?: JSONObject.NULL)
            .put("startedAtEpochMs", a.startedAtEpochMs)
            .put("updatedAtEpochMs", a.updatedAtEpochMs)

    private fun decodeAttempt(obj: JSONObject): InstallationAttempt {
        val cfgObj = obj.getJSONObject("config")
        val selectedPatIdsArr = cfgObj.optJSONArray("selectedPatCredentialIds") ?: JSONArray()
        val selectedPatIds = buildList(selectedPatIdsArr.length()) {
            for (i in 0 until selectedPatIdsArr.length()) {
                selectedPatIdsArr.optString(i).takeIf { it.isNotBlank() }?.let { add(it) }
            }
        }
        val confirmedReposObj = cfgObj.optJSONObject("confirmedPatRepos")
        val confirmedRepos = buildMap {
            if (confirmedReposObj != null) {
                val keys = confirmedReposObj.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    confirmedReposObj.optString(key).takeIf { it.isNotBlank() }?.let { put(key, it) }
                }
            }
        }
        val config = InstallationConfig(
            cloudflareCredentialId = cfgObj.getString("cloudflareCredentialId"),
            displayName = cfgObj.getString("displayName"),
            workerName = cfgObj.getString("workerName"),
            d1DatabaseName = cfgObj.optString(
                "d1DatabaseName",
                InstallationConfig.DEFAULT_D1_DATABASE_NAME,
            ),
            selectedAccountId = cfgObj.optNullableString("selectedAccountId"),
            clientLabel = cfgObj.optString(
                "clientLabel",
                InstallationConfig.DEFAULT_CLIENT_LABEL,
            ),
            selectedPatCredentialIds = selectedPatIds,
            confirmedPatRepos = confirmedRepos,
        )
        val errObj = obj.optJSONObject("error")
        val error = errObj?.let {
            InstallationError(
                kind = runCatching { InstallationErrorKind.valueOf(it.getString("kind")) }
                    .getOrDefault(InstallationErrorKind.UNEXPECTED),
                step = runCatching { InstallationStep.valueOf(it.getString("step")) }
                    .getOrDefault(InstallationStep.CONNECT_ACCOUNT),
                message = it.getString("message"),
                httpCode = if (it.isNull("httpCode")) null else it.optInt("httpCode"),
                retryable = it.optBoolean("retryable", false),
            )
        }
        return InstallationAttempt(
            installationAttemptId = obj.getString("installationAttemptId"),
            config = config,
            lastCompletedStep = obj.optNullableString("lastCompletedStep")
                ?.let { runCatching { InstallationStep.valueOf(it) }.getOrNull() },
            failedStep = obj.optNullableString("failedStep")
                ?.let { runCatching { InstallationStep.valueOf(it) }.getOrNull() },
            error = error,
            accountId = obj.optNullableString("accountId"),
            workersSubdomain = obj.optNullableString("workersSubdomain"),
            gatewayId = obj.optNullableString("gatewayId"),
            controlKeyId = obj.optNullableString("controlKeyId"),
            d1DatabaseId = obj.optNullableString("d1DatabaseId"),
            workerUrl = obj.optNullableString("workerUrl"),
            migrationApplied = obj.optBoolean("migrationApplied", false),
            workerUploaded = obj.optBoolean("workerUploaded", false),
            secretsUploaded = obj.optBoolean("secretsUploaded", false),
            registered = obj.optBoolean("registered", false),
            patProvisionSkippedReason = obj.optNullableString("patProvisionSkippedReason"),
            startedAtEpochMs = obj.getLong("startedAtEpochMs"),
            updatedAtEpochMs = obj.getLong("updatedAtEpochMs"),
        )
    }

    private fun JSONObject.optNullableString(key: String): String? =
        if (!has(key) || isNull(key)) null else optString(key).takeIf { it.isNotEmpty() }
}
