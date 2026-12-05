/**
 * E4 — Shared test fixtures for envelope parsing, replay guard, MAC ordering,
 * and correlation suites.
 *
 * Cross-references [RelayTestHelpers] for clocks, nonces, credentials, and
 * WebSocket mocks without duplicating them.
 */
package com.inscopexlabs.gitana.gitbridge.relay

import java.time.Instant
import java.util.Base64
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

internal object EnvelopeTestFixtures {
    const val DEFAULT_DEVICE_ID: String = MockRelayHarness.DEFAULT_DEVICE_ID
    const val DEFAULT_SESSION_ID: String = "ses_test_e4"
    const val DEFAULT_CAPABILITY: String = "cap_AbCdEfGhIjKlMnOpQrStUv"
    const val DEFAULT_CORRELATION_ID: String = "corr_e4_1"
    const val DEFAULT_SECRET_BODY: String = "STATE confidential_panel_body_xyz"

    private val jsonParser = Json { }

    fun validCommandJson(
        deviceId: String = DEFAULT_DEVICE_ID,
        sessionId: String = DEFAULT_SESSION_ID,
        seq: Long = 2L,
        correlationId: String = DEFAULT_CORRELATION_ID,
        capability: String = DEFAULT_CAPABILITY,
        command: String? = "new",
        commandSeq: Long? = 1L,
        paramsJson: String = """[{"name":"op","value":"read_file"}]""",
        issuedAtMillis: Long = TestRelayClock.DEFAULT_NOW_MILLIS,
        expiresAtMillis: Long = issuedAtMillis + FrameLimits.RELAY_REQUEST_EXPIRY_SECONDS * 1_000L,
    ): String {
        val cmdField = if (command != null) ""","cmd":"$command"""" else ""
        val cmdSeqField = if (commandSeq != null) ""","seq":$commandSeq""" else ""
        return """{"relay_version":"1.0","type":"nav_command","device_id":"$deviceId","session_id":"$sessionId","seq":$seq,"correlation_id":"$correlationId","issued_at":"${Instant.ofEpochMilli(issuedAtMillis)}","expires_at":"${Instant.ofEpochMilli(expiresAtMillis)}","payload":{"t":"$capability"$cmdField$cmdSeqField,"params":$paramsJson}}"""
    }

    fun validReplyJson(
        deviceId: String = DEFAULT_DEVICE_ID,
        sessionId: String = DEFAULT_SESSION_ID,
        seq: Long = 2L,
        correlationId: String = DEFAULT_CORRELATION_ID,
        httpStatus: Int = 200,
        body: String = DEFAULT_SECRET_BODY,
        errorCode: String? = null,
        issuedAtMillis: Long = TestRelayClock.DEFAULT_NOW_MILLIS,
        expiresAtMillis: Long = issuedAtMillis + FrameLimits.RELAY_REQUEST_EXPIRY_SECONDS * 1_000L,
    ): String {
        val errField = if (errorCode != null) ""","error_code":"$errorCode"""" else ""
        return """{"relay_version":"1.0","type":"nav_reply","device_id":"$deviceId","session_id":"$sessionId","seq":$seq,"correlation_id":"$correlationId","issued_at":"${Instant.ofEpochMilli(issuedAtMillis)}","expires_at":"${Instant.ofEpochMilli(expiresAtMillis)}","payload":{"http_status":$httpStatus,"body":"$body"$errField}}"""
    }

    fun validHelloJson(
        deviceId: String = DEFAULT_DEVICE_ID,
        sessionId: String = DEFAULT_SESSION_ID,
        seq: Long = 1L,
        relayNonceB64: String = Base64.getUrlEncoder().withoutPadding()
            .encodeToString(ByteArray(RelayClient.NONCE_BYTES) { 7 }),
        issuedAtMillis: Long = TestRelayClock.DEFAULT_NOW_MILLIS,
        expiresAtMillis: Long = issuedAtMillis + FrameLimits.RELAY_REQUEST_EXPIRY_SECONDS * 1_000L,
    ): String =
        buildSessionHelloJson(
            deviceId = deviceId,
            sessionId = sessionId,
            seq = seq,
            issuedAtMillis = issuedAtMillis,
            expiresAtMillis = expiresAtMillis,
            relayNonceB64 = relayNonceB64,
        )

    fun validAckJson(
        deviceId: String = DEFAULT_DEVICE_ID,
        sessionId: String = DEFAULT_SESSION_ID,
        seq: Long = 2L,
        correlationId: String = DEFAULT_CORRELATION_ID,
        issuedAtMillis: Long = TestRelayClock.DEFAULT_NOW_MILLIS,
        expiresAtMillis: Long = issuedAtMillis + FrameLimits.RELAY_REQUEST_EXPIRY_SECONDS * 1_000L,
    ): String =
        """{"relay_version":"1.0","type":"ack","device_id":"$deviceId","session_id":"$sessionId","seq":$seq,"correlation_id":"$correlationId","issued_at":"${Instant.ofEpochMilli(issuedAtMillis)}","expires_at":"${Instant.ofEpochMilli(expiresAtMillis)}"}"""

    fun withTypeField(envelopeJson: String, newType: String): String {
        val obj = jsonParser.parseToJsonElement(envelopeJson) as JsonObject
        val updated = buildJsonObject {
            obj.forEach { (k, v) ->
                if (k == "type") put("type", newType) else put(k, v)
            }
        }
        return updated.toString()
    }

    fun withField(envelopeJson: String, key: String, value: JsonElement): String {
        val obj = jsonParser.parseToJsonElement(envelopeJson) as JsonObject
        val updated = buildJsonObject {
            obj.forEach { (k, v) -> if (k != key) put(k, v) }
            put(key, value)
        }
        return updated.toString()
    }

    fun withoutField(envelopeJson: String, key: String): String {
        val obj = jsonParser.parseToJsonElement(envelopeJson) as JsonObject
        val updated = buildJsonObject {
            obj.forEach { (k, v) -> if (k != key) put(k, v) }
        }
        return updated.toString()
    }

    fun withPayloadField(envelopeJson: String, key: String, value: JsonElement): String {
        val obj = jsonParser.parseToJsonElement(envelopeJson) as JsonObject
        val payload = obj["payload"] as JsonObject
        val updatedPayload = buildJsonObject {
            payload.forEach { (k, v) -> if (k != key) put(k, v) }
            put(key, value)
        }
        return withField(envelopeJson, "payload", updatedPayload)
    }

    fun withoutPayloadField(envelopeJson: String, key: String): String {
        val obj = jsonParser.parseToJsonElement(envelopeJson) as JsonObject
        val payload = obj["payload"] as JsonObject
        val updatedPayload = buildJsonObject {
            payload.forEach { (k, v) -> if (k != key) put(k, v) }
        }
        return withField(envelopeJson, "payload", updatedPayload)
    }

    fun fakeRelayFrame(
        seq: Long = 1L,
        issuedAtMillis: Long = TestRelayClock.DEFAULT_NOW_MILLIS,
        expiresAtMillis: Long = issuedAtMillis + FrameLimits.RELAY_REQUEST_EXPIRY_SECONDS * 1_000L,
        type: RelayFrameType? = RelayFrameType.NAV_COMMAND,
        rawType: String = type?.wireName ?: "unknown_frame",
        deviceId: String = DEFAULT_DEVICE_ID,
        sessionId: String = DEFAULT_SESSION_ID,
        correlationId: String? = DEFAULT_CORRELATION_ID,
        envelopeJson: String = """{"stub":"frame_$seq"}""",
    ): RelayFrame = RelayFrame(
        type = type,
        rawType = rawType,
        deviceId = deviceId,
        sessionId = sessionId,
        seq = seq,
        correlationId = correlationId,
        issuedAtMillis = issuedAtMillis,
        expiresAtMillis = expiresAtMillis,
        principalAssertion = null,
        payload = null,
        navCommand = null,
        navReply = null,
        envelopeJson = envelopeJson,
    )

    fun jsonString(value: String): JsonPrimitive = JsonPrimitive(value)
}
