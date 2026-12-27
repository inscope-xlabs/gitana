package com.inscopexlabs.gitana.rorg.install.cloudflare

import com.inscopexlabs.gitana.rorg.install.model.CloudflareAccountInfo
import com.inscopexlabs.gitana.rorg.install.model.InstallationErrorKind
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * Cloudflare REST API v4 deployment client for RORG Phase 4 (`P4.2`, `P4.3`).
 *
 * Uses only the minimum account-scoped token permissions specified in `P1.4` §2.1:
 *  - Account → Workers Scripts: Edit
 *  - Account → D1: Edit
 *  - Account → Account Settings: Read
 *
 * All methods are `open` for clean pure-JVM unit-test fakes. Never logs or embeds
 * API tokens or secret values inside error messages.
 */
open class CloudflareDeploymentClient(
    private val client: OkHttpClient = defaultClient(),
    private val apiBaseUrl: String = DEFAULT_API_BASE_URL,
) {
    companion object {
        const val DEFAULT_API_BASE_URL = "https://api.cloudflare.com/client/v4"
        private const val D1_BINDING_NAME = "RORG_DB"
        private const val CONNECT_TIMEOUT_SECONDS = 15L
        private const val READ_TIMEOUT_SECONDS = 30L
        private const val WRITE_TIMEOUT_SECONDS = 30L
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
        private val ES_MODULE_MEDIA_TYPE = "application/javascript+module".toMediaType()

        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(CONNECT_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .readTimeout(READ_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .writeTimeout(WRITE_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .followRedirects(false)
            .followSslRedirects(false)
            .build()
    }

    init {
        val parsed = apiBaseUrl.toHttpUrlOrNull()
        require(parsed != null && parsed.isHttps) {
            "Cloudflare API base URL must use HTTPS."
        }
    }

    open suspend fun listAccounts(apiToken: String): CloudflareResult<List<CloudflareAccountInfo>> =
        withContext(Dispatchers.IO) {
            val url = "$apiBaseUrl/accounts"
            val request = authedRequest(url, apiToken).get().build()
            executeEnvelope(request) { envelope ->
                val result = envelope.optJSONArray("result") ?: JSONArray()
                buildList(result.length()) {
                    for (i in 0 until result.length()) {
                        val obj = result.optJSONObject(i) ?: continue
                        val id = obj.optString("id").trim()
                        val name = obj.optString("name").trim()
                        if (id.isNotEmpty()) {
                            add(CloudflareAccountInfo(accountId = id, accountName = name.ifEmpty { id }))
                        }
                    }
                }
            }
        }

    open suspend fun getWorkersSubdomain(
        apiToken: String,
        accountId: String,
    ): CloudflareResult<String> = withContext(Dispatchers.IO) {
        val url = "$apiBaseUrl/accounts/$accountId/workers/subdomain"
        val request = authedRequest(url, apiToken).get().build()
        executeEnvelope(request) { envelope ->
            val subdomain = envelope.optJSONObject("result")?.optString("subdomain")?.trim().orEmpty()
            if (subdomain.isEmpty()) {
                throw IllegalStateException("Cloudflare account does not have a workers.dev subdomain configured.")
            }
            subdomain
        }
    }

    open suspend fun workerExists(
        apiToken: String,
        accountId: String,
        scriptName: String,
    ): CloudflareResult<Boolean> = withContext(Dispatchers.IO) {
        val url = "$apiBaseUrl/accounts/$accountId/workers/scripts/$scriptName/settings"
        val request = authedRequest(url, apiToken).get().build()
        try {
            client.newCall(request).execute().use { response ->
                val body = response.body.string()
                when {
                    response.code == 404 -> CloudflareResult.Success(false)
                    response.isSuccessful -> CloudflareResult.Success(true)
                    else -> parseHttpFailure(response.code, body)
                }
            }
        } catch (e: IOException) {
            CloudflareResult.Failure(
                kind = InstallationErrorKind.NETWORK_ERROR,
                message = "Could not reach Cloudflare API to check Worker existence.",
                retryable = true,
            )
        }
    }

    /**
     * Idempotently locates an existing D1 database with [databaseName] or creates a new one.
     * Returns the D1 database UUID.
     */
    open suspend fun createOrFindD1Database(
        apiToken: String,
        accountId: String,
        databaseName: String,
    ): CloudflareResult<String> = withContext(Dispatchers.IO) {
        val listUrl = "$apiBaseUrl/accounts/$accountId/d1/database?name=$databaseName"
        val listReq = authedRequest(listUrl, apiToken).get().build()
        val existing = executeEnvelope(listReq) { envelope ->
            val arr = envelope.optJSONArray("result") ?: JSONArray()
            var found: String? = null
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                if (obj.optString("name") == databaseName) {
                    found = obj.optString("uuid").takeIf { it.isNotBlank() }
                    break
                }
            }
            found
        }
        when (existing) {
            is CloudflareResult.Failure -> return@withContext CloudflareResult.Failure(
                kind = existing.kind,
                message = existing.message,
                httpCode = existing.httpCode,
                retryable = existing.retryable,
            )
            is CloudflareResult.Success -> existing.value?.let {
                return@withContext CloudflareResult.Success(it)
            }
        }

        val createUrl = "$apiBaseUrl/accounts/$accountId/d1/database"
        val payload = JSONObject().put("name", databaseName).toString()
        val createReq = authedRequest(createUrl, apiToken)
            .post(payload.toRequestBody(JSON_MEDIA_TYPE))
            .build()
        executeEnvelope(createReq) { envelope ->
            val uuid = envelope.optJSONObject("result")?.optString("uuid")?.trim().orEmpty()
            if (uuid.isEmpty()) {
                throw IllegalStateException("Cloudflare D1 create response did not include database UUID.")
            }
            uuid
        }
    }

    open suspend fun executeD1Migration(
        apiToken: String,
        accountId: String,
        databaseId: String,
        statements: List<String>,
    ): CloudflareResult<Unit> = withContext(Dispatchers.IO) {
        val url = "$apiBaseUrl/accounts/$accountId/d1/database/$databaseId/query"
        for (statement in statements) {
            val payload = JSONObject().put("sql", statement).toString()
            val request = authedRequest(url, apiToken)
                .post(payload.toRequestBody(JSON_MEDIA_TYPE))
                .build()
            val outcome = executeEnvelope(request) { Unit }
            if (outcome is CloudflareResult.Failure) {
                return@withContext outcome
            }
        }
        CloudflareResult.Success(Unit)
    }

    /** True when the database already holds a registered gateway. Call after the schema migration. */
    open suspend fun hasRegisteredGateway(
        apiToken: String,
        accountId: String,
        databaseId: String,
    ): CloudflareResult<Boolean> = withContext(Dispatchers.IO) {
        val url = "$apiBaseUrl/accounts/$accountId/d1/database/$databaseId/query"
        val payload = JSONObject().put("sql", "SELECT COUNT(*) AS n FROM gateway_meta").toString()
        val request = authedRequest(url, apiToken)
            .post(payload.toRequestBody(JSON_MEDIA_TYPE))
            .build()
        executeEnvelope(request) { envelope ->
            // Throws on an unexpected shape, so an unreadable answer fails closed.
            envelope.getJSONArray("result").getJSONObject(0)
                .getJSONArray("results").getJSONObject(0)
                .getInt("n") > 0
        }
    }

    open suspend fun uploadWorkerModule(
        apiToken: String,
        accountId: String,
        scriptName: String,
        d1DatabaseId: String,
        bundle: WorkerBundle,
    ): CloudflareResult<Unit> = withContext(Dispatchers.IO) {
        val metadata = JSONObject()
            .put("main_module", bundle.mainModule)
            .put("compatibility_date", bundle.compatibilityDate)
            // Without this, a re-upload drops Worker Secrets, including RORG_KEK_V1.
            .put("keep_bindings", JSONArray().put("secret_text"))
            .put(
                "bindings",
                JSONArray().put(
                    JSONObject()
                        .put("type", "d1")
                        .put("name", D1_BINDING_NAME)
                        .put("id", d1DatabaseId),
                ),
            )
            .toString()

        val multipart = MultipartBody.Builder()
            .setType(MultipartBody.FORM)
            .addFormDataPart("metadata", null, metadata.toRequestBody(JSON_MEDIA_TYPE))

        for ((relativePath, source) in bundle.modules) {
            multipart.addFormDataPart(
                name = relativePath,
                filename = relativePath,
                body = source.toRequestBody(ES_MODULE_MEDIA_TYPE),
            )
        }

        val url = "$apiBaseUrl/accounts/$accountId/workers/scripts/$scriptName"
        val request = authedRequest(url, apiToken)
            .put(multipart.build())
            .build()
        executeEnvelope(request) { Unit }
    }

    open suspend fun uploadWorkerSecret(
        apiToken: String,
        accountId: String,
        scriptName: String,
        secretName: String,
        secretValue: String,
    ): CloudflareResult<Unit> = withContext(Dispatchers.IO) {
        val url = "$apiBaseUrl/accounts/$accountId/workers/scripts/$scriptName/secrets"
        val payload = JSONObject()
            .put("name", secretName)
            .put("text", secretValue)
            .put("type", "secret_text")
            .toString()
        val request = authedRequest(url, apiToken)
            .put(payload.toRequestBody(JSON_MEDIA_TYPE))
            .build()
        executeEnvelope(request) { Unit }
    }

    /**
     * Enables the `workers.dev` route for the deployed script so it is reachable at
     * `https://<scriptName>.<subdomain>.workers.dev`.
     */
    open suspend fun enableWorkersDevSubdomain(
        apiToken: String,
        accountId: String,
        scriptName: String,
    ): CloudflareResult<Unit> = withContext(Dispatchers.IO) {
        val url = "$apiBaseUrl/accounts/$accountId/workers/scripts/$scriptName/subdomain"
        val payload = JSONObject().put("enabled", true).toString()
        val request = authedRequest(url, apiToken)
            .post(payload.toRequestBody(JSON_MEDIA_TYPE))
            .build()
        executeEnvelope(request) { Unit }
    }

    /**
     * Reads deployed Worker settings and `workers.dev` route state (`P1.4` §4.2, `Issue 12`)
     * to verify the deployed script is bound to the expected account, D1 binding, and hostname.
     */
    open suspend fun getWorkerDeploymentMetadata(
        apiToken: String,
        accountId: String,
        scriptName: String,
        expectedWorkersSubdomain: String? = null,
    ): CloudflareResult<WorkerDeploymentMetadata> = withContext(Dispatchers.IO) {
        val settingsUrl = "$apiBaseUrl/accounts/$accountId/workers/scripts/$scriptName/settings"
        val settingsReq = authedRequest(settingsUrl, apiToken).get().build()
        val settingsRes = executeEnvelope(settingsReq) { envelope ->
            val result = envelope.optJSONObject("result") ?: JSONObject()
            val bindings = result.optJSONArray("bindings") ?: JSONArray()
            var hasD1Binding = false
            var boundD1DatabaseId: String? = null
            for (i in 0 until bindings.length()) {
                val b = bindings.optJSONObject(i) ?: continue
                if (b.optString("name") == D1_BINDING_NAME && b.optString("type").startsWith("d1")) {
                    hasD1Binding = true
                    boundD1DatabaseId = b.optString("id").takeIf { it.isNotBlank() }
                }
            }
            Triple(hasD1Binding, boundD1DatabaseId, result.optString("compatibility_date").takeIf { it.isNotBlank() })
        }
        if (settingsRes is CloudflareResult.Failure) {
            return@withContext CloudflareResult.Failure(
                kind = settingsRes.kind,
                message = settingsRes.message,
                httpCode = settingsRes.httpCode,
                retryable = settingsRes.retryable,
            )
        }
        val (hasD1Binding, boundD1DatabaseId, compatDate) = (settingsRes as CloudflareResult.Success).value

        val subdomainUrl = "$apiBaseUrl/accounts/$accountId/workers/scripts/$scriptName/subdomain"
        val subdomainReq = authedRequest(subdomainUrl, apiToken).get().build()
        val subdomainRes = executeEnvelope(subdomainReq) { envelope ->
            envelope.optJSONObject("result")?.optBoolean("enabled", false) ?: false
        }
        if (subdomainRes is CloudflareResult.Failure) {
            return@withContext CloudflareResult.Failure(
                kind = subdomainRes.kind,
                message = subdomainRes.message,
                httpCode = subdomainRes.httpCode,
                retryable = subdomainRes.retryable,
            )
        }
        val workersDevEnabled = (subdomainRes as CloudflareResult.Success).value
        val expectedUrl = expectedWorkersSubdomain?.takeIf { it.isNotBlank() }?.let {
            buildWorkersDevUrl(scriptName, it)
        }
        CloudflareResult.Success(
            WorkerDeploymentMetadata(
                scriptName = scriptName,
                hasD1Binding = hasD1Binding,
                d1DatabaseId = boundD1DatabaseId,
                compatibilityDate = compatDate,
                workersDevEnabled = workersDevEnabled,
                expectedWorkersDevUrl = expectedUrl,
            ),
        )
    }

    open fun buildWorkersDevUrl(scriptName: String, subdomain: String): String =
        "https://$scriptName.$subdomain.workers.dev"

    private fun authedRequest(url: String, apiToken: String): Request.Builder =
        Request.Builder()
            .url(url)
            .header("Authorization", "Bearer ${apiToken.trim()}")
            .header("Accept", "application/json")

    private fun <T> executeEnvelope(
        request: Request,
        parser: (JSONObject) -> T,
    ): CloudflareResult<T> = try {
        client.newCall(request).execute().use { response ->
            val rawBody = response.body.string()
            if (!response.isSuccessful) {
                return parseHttpFailure(response.code, rawBody)
            }
            val json = JSONObject(rawBody)
            if (!json.optBoolean("success", false)) {
                val msg = extractErrorMessage(json)
                return CloudflareResult.Failure(
                    kind = InstallationErrorKind.CLOUDFLARE_API_ERROR,
                    message = msg,
                    httpCode = response.code,
                    retryable = response.code >= 500,
                )
            }
            CloudflareResult.Success(parser(json))
        }
    } catch (e: IOException) {
        CloudflareResult.Failure(
            kind = InstallationErrorKind.NETWORK_ERROR,
            message = "Network error communicating with Cloudflare API.",
            retryable = true,
        )
    } catch (e: Exception) {
        CloudflareResult.Failure(
            kind = InstallationErrorKind.CLOUDFLARE_API_ERROR,
            message = e.message ?: "Unexpected Cloudflare API response.",
            retryable = false,
        )
    }

    private fun <T> parseHttpFailure(code: Int, rawBody: String): CloudflareResult.Failure<T> {
        val apiMessage = runCatching { extractErrorMessage(JSONObject(rawBody)) }.getOrNull()
        val kind = when (code) {
            401 -> InstallationErrorKind.CLOUDFLARE_UNAUTHORIZED
            403 -> InstallationErrorKind.CLOUDFLARE_FORBIDDEN
            429 -> InstallationErrorKind.CLOUDFLARE_RATE_LIMITED
            else -> InstallationErrorKind.CLOUDFLARE_API_ERROR
        }
        val fallback = when (code) {
            401 -> "Cloudflare rejected the API token (401). Check that it is valid and active."
            403 -> "Cloudflare refused the request (403). Verify Workers Scripts Edit, D1 Edit, and Account Settings Read permissions."
            429 -> "Cloudflare rate limit reached (429). Wait a moment and retry."
            else -> "Cloudflare API returned HTTP $code."
        }
        val message = if (!apiMessage.isNullOrBlank()) "$fallback ($apiMessage)" else fallback
        return CloudflareResult.Failure(
            kind = kind,
            message = message,
            httpCode = code,
            retryable = code == 429 || code >= 500,
        )
    }

    private fun extractErrorMessage(json: JSONObject): String {
        val errors = json.optJSONArray("errors") ?: return "Unknown Cloudflare error"
        if (errors.length() == 0) return "Unknown Cloudflare error"
        val first = errors.optJSONObject(0) ?: return "Unknown Cloudflare error"
        val code = first.optInt("code", -1)
        val msg = first.optString("message").trim()
        return when {
            code > 0 && msg.isNotEmpty() -> "$code: $msg"
            msg.isNotEmpty() -> msg
            else -> "Unknown Cloudflare error"
        }
    }
}

data class WorkerDeploymentMetadata(
    val scriptName: String,
    val hasD1Binding: Boolean,
    val d1DatabaseId: String?,
    val compatibilityDate: String?,
    val workersDevEnabled: Boolean,
    val expectedWorkersDevUrl: String?,
)

sealed class CloudflareResult<out T> {
    data class Success<T>(val value: T) : CloudflareResult<T>()
    data class Failure<T>(
        val kind: InstallationErrorKind,
        val message: String,
        val httpCode: Int? = null,
        val retryable: Boolean = false,
    ) : CloudflareResult<T>()
}
