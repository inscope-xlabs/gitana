package com.inscopexlabs.gitana.rorg.install.client

import com.inscopexlabs.gitana.rorg.install.crypto.InstallationSecretsGenerator
import com.inscopexlabs.gitana.rorg.install.model.GatewayHealthInfo
import com.inscopexlabs.gitana.rorg.install.model.GatewayIdentityInfo
import com.inscopexlabs.gitana.rorg.install.model.InstallationErrorKind
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * Strict HTTPS-only client for RORG Gateway bootstrap & verification endpoints
 * (`P1.2` §2.1, §2.2, §3.1 and `P1.4` §4).
 *
 * All methods are `open` for pure-JVM unit-test fakes.
 */
open class GatewayBootstrapClient(
    private val client: OkHttpClient = defaultClient(),
    private val clockSeconds: () -> Long = { System.currentTimeMillis() / 1000L },
) {
    companion object {
        private const val TIMEOUT_SECONDS = 15L
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .readTimeout(TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .writeTimeout(TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .followRedirects(false)
            .followSslRedirects(false)
            .build()
    }

    open suspend fun checkHealth(baseUrl: String): GatewayClientResult<GatewayHealthInfo> =
        withContext(Dispatchers.IO) {
            val normalized = validateHttpsOrigin(baseUrl)
                ?: return@withContext GatewayClientResult.Failure(
                    kind = InstallationErrorKind.INSECURE_TRANSPORT,
                    message = "Gateway URL must be a valid HTTPS origin.",
                )
            val request = Request.Builder()
                .url("$normalized/v1/health")
                .header("Accept", "application/json")
                .get()
                .build()
            try {
                client.newCall(request).execute().use { response ->
                    val rawBody = response.body.string()
                    if (!response.isSuccessful) {
                        return@withContext GatewayClientResult.Failure(
                            kind = InstallationErrorKind.HEALTH_CHECK_FAILED,
                            message = "Gateway /v1/health returned HTTP ${response.code}.",
                            httpCode = response.code,
                            retryable = response.code == 429 || response.code >= 500,
                        )
                    }
                    val json = JSONObject(rawBody)
                    val status = json.optString("status")
                    if (status != "ok") {
                        return@withContext GatewayClientResult.Failure(
                            kind = InstallationErrorKind.HEALTH_CHECK_FAILED,
                            message = "Gateway /v1/health reported unexpected status.",
                            httpCode = response.code,
                        )
                    }
                    GatewayClientResult.Success(
                        GatewayHealthInfo(
                            status = status,
                            apiVersion = json.optString("apiVersion", "unknown"),
                            snapshotsSupported = json.optBoolean("snapshotsSupported", true),
                        ),
                    )
                }
            } catch (_: IOException) {
                GatewayClientResult.Failure(
                    kind = InstallationErrorKind.NETWORK_ERROR,
                    message = "Could not reach gateway /v1/health over HTTPS.",
                    retryable = true,
                )
            } catch (e: Exception) {
                GatewayClientResult.Failure(
                    kind = InstallationErrorKind.HEALTH_CHECK_FAILED,
                    message = e.message ?: "Malformed /v1/health response.",
                )
            }
        }

    /**
     * Executes `POST /v1/admin/register` (`P1.4` §4.1) and verifies the gateway's
     * HMAC-SHA256 signed `201 Created` response (`P1.2` §2.2).
     */
    open suspend fun registerGateway(
        baseUrl: String,
        gatewayId: String,
        controlKeyId: String,
        controlKeyBytes: ByteArray,
        bootstrapToken: String,
        clientLabel: String,
        registrationNonce: String,
    ): GatewayClientResult<RegistrationReceipt> = withContext(Dispatchers.IO) {
        val normalized = validateHttpsOrigin(baseUrl)
            ?: return@withContext GatewayClientResult.Failure(
                kind = InstallationErrorKind.INSECURE_TRANSPORT,
                message = "Gateway URL must be a valid HTTPS origin.",
            )
        val payload = JSONObject()
            .put("gatewayId", gatewayId)
            .put("controlKeyId", controlKeyId)
            .put("controlKeyMaterial", InstallationSecretsGenerator.encodeBase64Url(controlKeyBytes))
            .put("clientLabel", clientLabel.take(64))
            .put("registrationNonce", registrationNonce)
            .toString()

        val request = Request.Builder()
            .url("$normalized/v1/admin/register")
            .header("Authorization", "Bearer $bootstrapToken")
            .header("Accept", "application/json")
            .post(payload.toRequestBody(JSON_MEDIA_TYPE))
            .build()

        try {
            client.newCall(request).execute().use { response ->
                val rawBody = response.body.string()
                if (response.code != 201) {
                    val code = runCatching {
                        JSONObject(rawBody).optJSONObject("error")?.optString("code")
                    }.getOrNull()
                    val msg = if (!code.isNullOrBlank()) {
                        "Gateway registration rejected (HTTP ${response.code}, $code)."
                    } else {
                        "Gateway registration rejected (HTTP ${response.code})."
                    }
                    return@withContext GatewayClientResult.Failure(
                        kind = InstallationErrorKind.REGISTRATION_REJECTED,
                        message = msg,
                        httpCode = response.code,
                        retryable = response.code == 429 || response.code >= 500,
                    )
                }

                // Verify P1.2 §2.2 HMAC-SHA256 signature BEFORE trusting the registration receipt.
                val sigCheck = InstallationSecretsGenerator.verifyRegistrationResponseSignature(
                    controlKeyBytes = controlKeyBytes,
                    expectedKeyId = controlKeyId,
                    headerKeyId = response.header("X-RORG-Key-Id"),
                    headerTimestamp = response.header("X-RORG-Timestamp"),
                    headerSignature = response.header("X-RORG-Signature"),
                    registrationNonce = registrationNonce,
                    rawResponseBody = rawBody,
                    nowEpochSeconds = clockSeconds(),
                )
                if (sigCheck is InstallationSecretsGenerator.SignatureVerificationResult.Invalid) {
                    return@withContext GatewayClientResult.Failure(
                        kind = InstallationErrorKind.REGISTRATION_SIGNATURE_INVALID,
                        message = sigCheck.reason,
                        httpCode = response.code,
                    )
                }

                val json = JSONObject(rawBody)
                val returnedGatewayId = json.optString("gatewayId")
                val returnedKeyId = json.optString("controlKeyId")
                if (!InstallationSecretsGenerator.constantTimeEquals(returnedGatewayId, gatewayId) ||
                    !InstallationSecretsGenerator.constantTimeEquals(returnedKeyId, controlKeyId)
                ) {
                    return@withContext GatewayClientResult.Failure(
                        kind = InstallationErrorKind.REGISTRATION_SIGNATURE_INVALID,
                        message = "Registration response gatewayId or controlKeyId did not match request.",
                        httpCode = response.code,
                    )
                }

                GatewayClientResult.Success(
                    RegistrationReceipt(
                        gatewayId = returnedGatewayId,
                        controlKeyId = returnedKeyId,
                        apiVersion = json.optString("apiVersion", "v1"),
                        registeredAt = json.optString("registeredAt", ""),
                    ),
                )
            }
        } catch (_: IOException) {
            GatewayClientResult.Failure(
                kind = InstallationErrorKind.NETWORK_ERROR,
                message = "Could not reach gateway /v1/admin/register over HTTPS.",
                retryable = true,
            )
        } catch (e: Exception) {
            GatewayClientResult.Failure(
                kind = InstallationErrorKind.REGISTRATION_REJECTED,
                message = e.message ?: "Malformed registration response.",
            )
        }
    }

    /**
     * Calls signed `GET /v1/admin/identity` (`P1.2` §2.1 & §3.2) to confirm gateway ID,
     * ownership account hash, control key ID, and `snapshotsSupported == false`.
     */
    open suspend fun verifyIdentity(
        baseUrl: String,
        controlKeyId: String,
        controlKeyBytes: ByteArray,
    ): GatewayClientResult<GatewayIdentityInfo> = withContext(Dispatchers.IO) {
        val normalized = validateHttpsOrigin(baseUrl)
            ?: return@withContext GatewayClientResult.Failure(
                kind = InstallationErrorKind.INSECURE_TRANSPORT,
                message = "Gateway URL must be a valid HTTPS origin.",
            )
        val path = "/v1/admin/identity"
        val timestampSeconds = clockSeconds()
        val nonce = InstallationSecretsGenerator.generateNonce()
        val signature = InstallationSecretsGenerator.signControlRequest(
            controlKeyBytes = controlKeyBytes,
            method = "GET",
            pathWithSortedQuery = path,
            timestampSeconds = timestampSeconds,
            nonce = nonce,
            rawBody = "",
        )

        val request = Request.Builder()
            .url("$normalized$path")
            .header("Accept", "application/json")
            .header("X-RORG-Key-Id", controlKeyId)
            .header("X-RORG-Timestamp", timestampSeconds.toString())
            .header("X-RORG-Nonce", nonce)
            .header("X-RORG-Signature", signature)
            .get()
            .build()

        try {
            client.newCall(request).execute().use { response ->
                val rawBody = response.body.string()
                if (!response.isSuccessful) {
                    return@withContext GatewayClientResult.Failure(
                        kind = InstallationErrorKind.OWNERSHIP_MISMATCH,
                        message = "Signed /v1/admin/identity returned HTTP ${response.code}.",
                        httpCode = response.code,
                        retryable = response.code == 429 || response.code >= 500,
                    )
                }
                val json = JSONObject(rawBody)
                val caps = json.optJSONObject("capabilities") ?: JSONObject()
                val routesArr = caps.optJSONArray("routes") ?: JSONArray()
                val routes = buildList(routesArr.length()) {
                    for (i in 0 until routesArr.length()) {
                        add(routesArr.optString(i))
                    }
                }
                GatewayClientResult.Success(
                    GatewayIdentityInfo(
                        gatewayId = json.optString("gatewayId"),
                        apiVersion = json.optString("apiVersion", "unknown"),
                        cloudflareAccountHash = if (json.isNull("cloudflareAccountHash")) {
                            null
                        } else {
                            json.optString("cloudflareAccountHash").takeIf { it.isNotEmpty() }
                        },
                        keyVersion = json.optString("keyVersion", "v1"),
                        controlKeyId = json.optString("controlKeyId"),
                        readOnly = caps.optBoolean("readOnly", false),
                        snapshotsSupported = caps.optBoolean("snapshotsSupported", true),
                        routes = routes,
                        serverTime = json.optString("serverTime", ""),
                    ),
                )
            }
        } catch (_: IOException) {
            GatewayClientResult.Failure(
                kind = InstallationErrorKind.NETWORK_ERROR,
                message = "Could not reach gateway /v1/admin/identity over HTTPS.",
                retryable = true,
            )
        } catch (e: Exception) {
            GatewayClientResult.Failure(
                kind = InstallationErrorKind.OWNERSHIP_MISMATCH,
                message = e.message ?: "Malformed /v1/admin/identity response.",
            )
        }
    }

    private fun validateHttpsOrigin(baseUrl: String): String? {
        val parsed = baseUrl.trim().trimEnd('/').toHttpUrlOrNull() ?: return null
        if (!parsed.isHttps) return null
        if (parsed.encodedPath != "/" || parsed.query != null || parsed.fragment != null) {
            return null
        }
        val portSuffix = if (parsed.port == 443) "" else ":${parsed.port}"
        return "https://${parsed.host}$portSuffix"
    }
}

data class RegistrationReceipt(
    val gatewayId: String,
    val controlKeyId: String,
    val apiVersion: String,
    val registeredAt: String,
)

sealed class GatewayClientResult<out T> {
    data class Success<T>(val value: T) : GatewayClientResult<T>()
    data class Failure<T>(
        val kind: InstallationErrorKind,
        val message: String,
        val httpCode: Int? = null,
        val retryable: Boolean = false,
    ) : GatewayClientResult<T>()
}
