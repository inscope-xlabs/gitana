package com.inscopexlabs.gitana.rorg.install.crypto

import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * CSPRNG secret generation and P1.2 §2.1 / §2.2 canonical HMAC-SHA256 signing
 * utilities for RORG Phase 4 (and shared with Phase 5).
 *
 * Uses only platform `java.security` / `javax.crypto` APIs (zero dependencies).
 * Produces exact byte-for-byte parity with `modules/rorg/gateway/src/crypto.mjs`.
 */
object InstallationSecretsGenerator {

    private const val KEY_BYTES = 32
    private const val ID_RANDOM_BYTES = 12
    private const val NONCE_BYTES = 16
    private const val HMAC_SHA256 = "HmacSHA256"
    private const val SHA_256 = "SHA-256"
    const val MAX_TIMESTAMP_SKEW_SECONDS = 300L

    private val secureRandom = SecureRandom()
    private val urlEncoder = Base64.getUrlEncoder().withoutPadding()
    private val urlDecoder = Base64.getUrlDecoder()

    /**
     * Generates fresh per-gateway ephemeral + registration secrets on device (`P1.4` §3 step 3).
     *
     * Callers MUST invoke [GeneratedSecrets.clearEphemeral] in a `finally` block
     * immediately after uploading Worker Secrets and completing registration.
     */
    fun generate(
        random: SecureRandom = secureRandom,
    ): GeneratedSecrets {
        val gatewaySuffix = randomHex(ID_RANDOM_BYTES, random)
        val controlKeySuffix = randomHex(ID_RANDOM_BYTES, random)
        val kekBytes = randomBytes(KEY_BYTES, random)
        val bootstrapTokenBytes = randomBytes(KEY_BYTES, random)
        val controlKeyBytes = randomBytes(KEY_BYTES, random)
        val nonceBytes = randomBytes(NONCE_BYTES, random)

        val bootstrapTokenChars = urlEncoder.encodeToString(bootstrapTokenBytes).toCharArray()
        val bootstrapTokenHash = sha256Hex(bootstrapTokenChars)
        bootstrapTokenBytes.fill(0)

        return GeneratedSecrets(
            gatewayId = "gw_$gatewaySuffix",
            controlKeyId = "ck_$controlKeySuffix",
            kekBytes = kekBytes,
            bootstrapTokenChars = bootstrapTokenChars,
            bootstrapTokenHash = bootstrapTokenHash,
            controlKeyBytes = controlKeyBytes,
            registrationNonce = urlEncoder.encodeToString(nonceBytes),
        )
    }

    fun generateNonce(byteLength: Int = NONCE_BYTES, random: SecureRandom = secureRandom): String {
        require(byteLength >= 12) { "Nonce must be at least 12 bytes (16+ base64url chars)." }
        return urlEncoder.encodeToString(randomBytes(byteLength, random))
    }

    fun randomBytes(length: Int, random: SecureRandom = secureRandom): ByteArray =
        ByteArray(length).also { random.nextBytes(it) }

    fun randomHex(byteLength: Int, random: SecureRandom = secureRandom): String =
        bytesToHex(randomBytes(byteLength, random))

    fun encodeBase64Url(bytes: ByteArray): String = urlEncoder.encodeToString(bytes)

    fun decodeBase64Url(encoded: String): ByteArray = urlDecoder.decode(encoded)

    fun bytesToHex(bytes: ByteArray): String {
        val hex = CharArray(bytes.size * 2)
        val digits = "0123456789abcdef"
        for (i in bytes.indices) {
            val v = bytes[i].toInt() and 0xFF
            hex[i * 2] = digits[v ushr 4]
            hex[i * 2 + 1] = digits[v and 0x0F]
        }
        return String(hex)
    }

    fun sha256Hex(input: String): String = sha256Hex(input.toByteArray(StandardCharsets.UTF_8))

    fun sha256Hex(input: CharArray): String {
        val bytes = StandardCharsets.UTF_8.encode(java.nio.CharBuffer.wrap(input))
        val copy = ByteArray(bytes.remaining())
        bytes.get(copy)
        return try {
            sha256Hex(copy)
        } finally {
            copy.fill(0)
        }
    }

    fun sha256Hex(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance(SHA_256).digest(bytes)
        return bytesToHex(digest)
    }

    fun hmacSha256Hex(keyBytes: ByteArray, message: String): String {
        val mac = Mac.getInstance(HMAC_SHA256)
        mac.init(SecretKeySpec(keyBytes, HMAC_SHA256))
        return bytesToHex(mac.doFinal(message.toByteArray(StandardCharsets.UTF_8)))
    }

    fun constantTimeEquals(a: String, b: String): Boolean =
        MessageDigest.isEqual(
            a.toByteArray(StandardCharsets.UTF_8),
            b.toByteArray(StandardCharsets.UTF_8),
        )

    /**
     * Canonical control-plane request signature string (`P1.2` §2.1).
     * Exact parity with `buildControlSignatureString` in `modules/rorg/gateway/src/crypto.mjs`.
     */
    fun buildControlSignatureString(
        method: String,
        pathWithSortedQuery: String,
        timestampSeconds: Long,
        nonce: String,
        rawBody: String,
    ): String {
        val bodyHash = sha256Hex(rawBody)
        return "${method.uppercase()}\n$pathWithSortedQuery\n$timestampSeconds\n$nonce\n$bodyHash"
    }

    /** Produces the `v1=<hex>` header value for control-plane requests (`P1.2` §2.1). */
    fun signControlRequest(
        controlKeyBytes: ByteArray,
        method: String,
        pathWithSortedQuery: String,
        timestampSeconds: Long,
        nonce: String,
        rawBody: String,
    ): String {
        val canonical = buildControlSignatureString(
            method = method,
            pathWithSortedQuery = pathWithSortedQuery,
            timestampSeconds = timestampSeconds,
            nonce = nonce,
            rawBody = rawBody,
        )
        return "v1=${hmacSha256Hex(controlKeyBytes, canonical)}"
    }

    /**
     * Canonical registration response signature string (`P1.2` §2.2).
     * Exact parity with `signRegistrationResponse` in `modules/rorg/gateway/src/crypto.mjs`.
     */
    fun buildRegistrationResponseSignatureString(
        timestampHeader: String,
        registrationNonce: String,
        rawResponseBody: String,
    ): String {
        val bodyHash = sha256Hex(rawResponseBody)
        return listOf(
            "RORG-RESPONSE-V1",
            "201",
            "/v1/admin/register",
            timestampHeader,
            registrationNonce,
            bodyHash,
        ).joinToString("\n")
    }

    /**
     * Verifies the gateway's signed `201 Created` response to `POST /v1/admin/register` (`P1.2` §2.2).
     *
     * Checks:
     *  - `X-RORG-Key-Id` matches expected `controlKeyId` (constant-time)
     *  - `X-RORG-Timestamp` is digits-only and within `±300 s` of [nowEpochSeconds]
     *  - `X-RORG-Signature` starts with `v1=` and matches HMAC-SHA256 over the canonical string (constant-time)
     */
    fun verifyRegistrationResponseSignature(
        controlKeyBytes: ByteArray,
        expectedKeyId: String,
        headerKeyId: String?,
        headerTimestamp: String?,
        headerSignature: String?,
        registrationNonce: String,
        rawResponseBody: String,
        nowEpochSeconds: Long,
    ): SignatureVerificationResult {
        if (headerKeyId.isNullOrBlank() || headerTimestamp.isNullOrBlank() || headerSignature.isNullOrBlank()) {
            return SignatureVerificationResult.Invalid("Missing required signature response headers.")
        }
        if (!constantTimeEquals(headerKeyId, expectedKeyId)) {
            return SignatureVerificationResult.Invalid("Response control key ID mismatch.")
        }
        if (!headerTimestamp.all { it.isDigit() }) {
            return SignatureVerificationResult.Invalid("Response timestamp header is not numeric.")
        }
        val tsSec = headerTimestamp.toLongOrNull()
            ?: return SignatureVerificationResult.Invalid("Response timestamp header overflow.")
        if (kotlin.math.abs(nowEpochSeconds - tsSec) > MAX_TIMESTAMP_SKEW_SECONDS) {
            return SignatureVerificationResult.Invalid("Response timestamp exceeds ±300 s skew window.")
        }
        if (!headerSignature.startsWith("v1=")) {
            return SignatureVerificationResult.Invalid("Unsupported response signature version.")
        }
        val canonical = buildRegistrationResponseSignatureString(
            timestampHeader = headerTimestamp,
            registrationNonce = registrationNonce,
            rawResponseBody = rawResponseBody,
        )
        val expectedSig = "v1=${hmacSha256Hex(controlKeyBytes, canonical)}"
        return if (constantTimeEquals(headerSignature, expectedSig)) {
            SignatureVerificationResult.Valid
        } else {
            SignatureVerificationResult.Invalid("Registration response HMAC signature mismatch.")
        }
    }

    sealed class SignatureVerificationResult {
        data object Valid : SignatureVerificationResult()
        data class Invalid(val reason: String) : SignatureVerificationResult()
    }
}

/**
 * Container for freshly generated installation secrets.
 *
 * `kekBytes` and `bootstrapTokenChars` are ephemeral: call [clearEphemeral]
 * immediately once Worker Secrets are uploaded and registration completes.
 * `controlKeyBytes` must be persisted only in the Android Keystore-backed
 * `GatewayRegistrationStore` and then cleared with [clearAll].
 */
class GeneratedSecrets(
    val gatewayId: String,
    val controlKeyId: String,
    val kekBytes: ByteArray,
    val bootstrapTokenChars: CharArray,
    val bootstrapTokenHash: String,
    val controlKeyBytes: ByteArray,
    val registrationNonce: String,
) {
    @Volatile
    var kekCleared: Boolean = false
        private set

    @Volatile
    var ephemeralCleared: Boolean = false
        private set

    fun kekBase64Url(): String {
        check(!kekCleared && !ephemeralCleared) { "Ephemeral KEK has already been cleared." }
        return InstallationSecretsGenerator.encodeBase64Url(kekBytes)
    }

    fun bootstrapTokenString(): String {
        check(!ephemeralCleared) { "Ephemeral bootstrap token has already been cleared." }
        return String(bootstrapTokenChars)
    }

    fun controlKeyBase64Url(): String =
        InstallationSecretsGenerator.encodeBase64Url(controlKeyBytes)

    /** Zero out `kek_v1` immediately after uploading it to Cloudflare Worker Secrets. */
    fun clearKek() {
        kekBytes.fill(0)
        kekCleared = true
    }

    /** Zero out `kek_v1` and `bootstrapToken` from memory immediately after deployment/registration. */
    fun clearEphemeral() {
        clearKek()
        bootstrapTokenChars.fill('\u0000')
        ephemeralCleared = true
    }

    /** Zero out all in-memory key material including the control key after Keystore persistence. */
    fun clearAll() {
        clearEphemeral()
        controlKeyBytes.fill(0)
    }
}
