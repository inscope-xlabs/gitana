// bridge/relay/src/main/kotlin/com/inscopexlabs/gitana/gitbridge/relay/RelayEnvelopeMapper.kt
package com.inscopexlabs.gitana.gitbridge.relay

import com.inscopexlabs.gitana.gitbridge.core.ports.ClockPort
import java.time.Instant
import java.time.format.DateTimeParseException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * The relay frame types (`schemas/relay-envelope.v1.json`).
 */
enum class RelayFrameType {
    REQUEST,
    RESPONSE,
    ACK,
    STATUS,
    CANCEL,
    PING,
    PONG,
    ERROR,
    SESSION_HELLO,
    NAV_COMMAND,
    NAV_REPLY,
    ;

    /** The wire name of this type. */
    val wireName: String
        get() = name.lowercase()

    companion object {
        /**
         * The type named by [name], or null when the name is not a known type.
         *
         * An unknown type is not an error here: the relay may add one, and the
         * caller decides what to do with a frame it does not understand.
         */
        fun fromWireName(name: String): RelayFrameType? =
            entries.firstOrNull { it.wireName == name }
    }
}

/**
 * A principal assertion as the relay sends it.
 *
 * The assertion is advisory. It is never a grant, and on the navigation path
 * it must not be present at all (E5, `RTB-D22`).
 *
 * @property agentId The agent the relay believes it is acting for.
 * @property scopes The scopes the relay believes the agent holds. They are
 *   advisory; the phone decides what they allow.
 * @property assertedBy The party that built the assertion; always the relay.
 * @property assertedAt When the assertion was built.
 */
data class RelayPrincipalAssertion(
    val agentId: String,
    val scopes: List<String>,
    val assertedBy: String,
    val assertedAt: String,
)

/**
 * One parameter of a navigation command, in URL order (O5 draft).
 *
 * @property name The parameter name.
 * @property value The parameter value, percent-encoding left as it arrived,
 *   so the phone decodes it exactly once.
 */
data class RelayNavParam(
    val name: String,
    val value: String,
)

/**
 * The `nav_command` payload: relay to phone (O5 draft).
 *
 * @property capability The capability the command acts on. It is forwarded
 *   because the phone's own record is authoritative.
 * @property command The command name, or null when the frame carries no
 *   command. A frame without a command reads the capability base and
 *   consumes nothing.
 * @property params The command parameters, in URL order.
 * @property seq The command sequence number, when the frame carries one. It
 *   is present with a command and absent without one, and it is separate from
 *   the envelope sequence number.
 */
data class RelayNavCommand(
    val capability: String,
    val command: String?,
    val params: List<RelayNavParam>,
    val seq: Long?,
)

/**
 * The `nav_reply` payload: phone to relay (O5 draft).
 *
 * @property httpStatus The status the panel was served with.
 * @property body The plain UTF-8 panel.
 * @property errorCode The catalogue code, for relay metadata only.
 */
data class RelayNavReply(
    val httpStatus: Int,
    val body: String,
    val errorCode: String?,
)

/**
 * One parsed relay frame.
 *
 * @property type The frame type, when it is a known one.
 * @property rawType The type exactly as it arrived.
 * @property deviceId The device the frame belongs to.
 * @property sessionId The session the frame belongs to.
 * @property seq The sequence number the relay assigned.
 * @property correlationId The correlation identifier, when the frame carries
 *   one.
 * @property issuedAtMillis When the frame was issued.
 * @property expiresAtMillis When the frame expires.
 * @property principalAssertion The asserted principal, when the frame carries
 *   one.
 * @property payload The payload object, when the frame carries one. The
 *   adapter re-validates the payload against its own contract.
 * @property navCommand The navigation command, for a `nav_command` frame.
 * @property navReply The navigation reply, for a `nav_reply` frame.
 * @property envelopeJson The exact envelope text as it arrived. It is never
 *   logged.
 */
data class RelayFrame(
    val type: RelayFrameType?,
    val rawType: String,
    val deviceId: String,
    val sessionId: String,
    val seq: Long,
    val correlationId: String?,
    val issuedAtMillis: Long,
    val expiresAtMillis: Long,
    val principalAssertion: RelayPrincipalAssertion?,
    val payload: JsonObject?,
    val navCommand: RelayNavCommand?,
    val navReply: RelayNavReply?,
    val envelopeJson: String,
) {
    /** The string at [key] in the payload, or null. */
    fun payloadString(key: String): String? =
        (payload?.get(key) as? JsonPrimitive)?.takeIf { it.isString }?.content

    /** The integer at [key] in the payload, or null. */
    fun payloadInt(key: String): Int? =
        (payload?.get(key) as? JsonPrimitive)?.content?.trim()?.toIntOrNull()
}

/**
 * Why a frame was refused.
 */
enum class RelayFrameRejection {
    /** The text is not JSON. */
    MALFORMED_JSON,

    /** The text is JSON but not an object. */
    NOT_AN_OBJECT,

    /** The envelope version is not one this client speaks. */
    UNSUPPORTED_VERSION,

    /** A field the contract requires is missing or has the wrong shape. */
    MISSING_FIELD,

    /** A field the contract forbids for this frame type is present. */
    FORBIDDEN_FIELD,

    /** The payload does not have the shape its frame type requires. */
    MALFORMED_PAYLOAD,

    /** The frame belongs to another device. */
    DEVICE_MISMATCH,
}

/**
 * The outcome of parsing one frame.
 */
sealed class RelayFrameResult {

    /** The frame was parsed and satisfies the relay envelope contract. */
    data class Parsed(val frame: RelayFrame) : RelayFrameResult()

    /**
     * The frame was refused.
     *
     * @property reason A sanitized explanation; it never quotes the frame.
     * @property kind Why the frame was refused.
     */
    data class Rejected(
        val reason: String,
        val kind: RelayFrameRejection,
    ) : RelayFrameResult()
}

/**
 * Maps relay frames to and from the canonical contracts.
 *
 * The mapper is the only place that reads a relay envelope. Everything the
 * rest of the module sees is a typed [RelayFrame], so a frame that does not
 * satisfy the contract never reaches the adapter.
 *
 * Standard 1 – Stage 1: A well formed relay frame is parsed into a typed
 *                       value, and the navigation frames are read and written.
 * Standard 1 – Stage 2: The JSON configuration, the clock and the expected
 *                       device are injected, so the mapping holds no state of
 *                       its own and can be exercised on its own.
 * Standard 1 – Stage 3: Every field the relay envelope contract requires is
 *                       checked. A frame that is malformed, of an unknown
 *                       major version, missing a field its type requires,
 *                       carrying a field its type forbids, or carrying a
 *                       navigation payload that does not match the O5 draft,
 *                       is refused before it reaches the adapter.
 *
 * Relay spec 6.2, 6.3, v2 spec 5.2, `RTB-22`, `RTB-27`, `RTB-D22`,
 * `schemas/relay-envelope.v1.json`, `schemas/common.v1.json`, and the O5
 * payload draft.
 */
open class RelayEnvelopeMapper(
    private val clock: ClockPort,
    private val json: Json = DEFAULT_JSON,
    private val expectedDeviceId: String = "",
) {

    /**
     * Parses one relay frame.
     *
     * The frame is checked against the envelope contract: the required fields
     * must be present and well shaped, the fields the frame type forbids must
     * be absent, and the navigation payloads must match the O5 draft. A frame
     * that breaks any of these rules is refused.
     *
     * @param text The exact bytes of the envelope as they arrived, without the
     *   MAC prefix.
     * @return [RelayFrameResult.Parsed] or [RelayFrameResult.Rejected] with a
     *   sanitized reason. Never throws.
     */
    open fun parse(text: String): RelayFrameResult {
        val root = runCatching { json.parseToJsonElement(text) }.getOrNull()
            ?: return reject("The frame is not JSON", RelayFrameRejection.MALFORMED_JSON)
        val envelope = root as? JsonObject
            ?: return reject("The frame is not a JSON object", RelayFrameRejection.NOT_AN_OBJECT)

        val unknownField = envelope.keys.firstOrNull { it !in ALLOWED_ENVELOPE_FIELDS }
        if (unknownField != null) {
            return reject(
                "The frame carries a field the envelope contract does not define",
                RelayFrameRejection.FORBIDDEN_FIELD,
            )
        }

        val version = stringField(envelope, "relay_version")
            ?: return reject("The frame has no relay version", RelayFrameRejection.MISSING_FIELD)
        if (!VERSION_PATTERN.matches(version)) {
            return reject("The frame has no usable relay version", RelayFrameRejection.MISSING_FIELD)
        }
        if (majorVersion(version) != SUPPORTED_MAJOR_VERSION) {
            return reject(
                "The frame uses an unsupported relay version",
                RelayFrameRejection.UNSUPPORTED_VERSION,
            )
        }
        val rawType = stringField(envelope, "type")
            ?: return reject("The frame has no type", RelayFrameRejection.MISSING_FIELD)
        val type = RelayFrameType.fromWireName(rawType)

        val deviceId = stringField(envelope, "device_id")
            ?: return reject("The frame has no device identifier", RelayFrameRejection.MISSING_FIELD)
        if (!DEVICE_ID_PATTERN.matches(deviceId)) {
            return reject(
                "The frame has a malformed device identifier",
                RelayFrameRejection.MISSING_FIELD,
            )
        }
        if (expectedDeviceId.isNotEmpty() && deviceId != expectedDeviceId) {
            return reject("The frame belongs to another device", RelayFrameRejection.DEVICE_MISMATCH)
        }

        val sessionId = stringField(envelope, "session_id")
            ?: return reject("The frame has no session identifier", RelayFrameRejection.MISSING_FIELD)
        if (sessionId.isEmpty() || sessionId.length > MAX_SESSION_ID_LENGTH) {
            return reject(
                "The frame has a malformed session identifier",
                RelayFrameRejection.MISSING_FIELD,
            )
        }

        val seq = longField(envelope, "seq")
            ?: return reject("The frame has no sequence number", RelayFrameRejection.MISSING_FIELD)
        if (seq < 0L) {
            return reject("The frame has a negative sequence number", RelayFrameRejection.MISSING_FIELD)
        }

        val issuedAt = timestampField(envelope, "issued_at")
            ?: return reject("The frame has no issue time", RelayFrameRejection.MISSING_FIELD)
        val expiresAt = timestampField(envelope, "expires_at")
            ?: return reject("The frame has no expiry", RelayFrameRejection.MISSING_FIELD)

        val correlationId = stringField(envelope, "correlation_id")
        if (correlationId != null && !CORRELATION_ID_PATTERN.matches(correlationId)) {
            return reject(
                "The frame has a malformed correlation identifier",
                RelayFrameRejection.MISSING_FIELD,
            )
        }

        val carriesAssertion = envelope.containsKey(PRINCIPAL_ASSERTION_FIELD)
        if (carriesAssertion && (type == RelayFrameType.NAV_COMMAND || type == RelayFrameType.NAV_REPLY)) {
            return reject(
                "The navigation frame carries a principal assertion",
                RelayFrameRejection.FORBIDDEN_FIELD,
            )
        }
        val assertion = if (carriesAssertion) {
            parseAssertion(envelope[PRINCIPAL_ASSERTION_FIELD])
                ?: return reject(
                    "The frame carries a malformed principal assertion",
                    RelayFrameRejection.MISSING_FIELD,
                )
        } else {
            null
        }
        val payload = envelope["payload"] as? JsonObject
        if (envelope.containsKey(PAYLOAD_FIELD) && payload == null) {
            return reject(
                "The frame carries a payload that is not an object",
                RelayFrameRejection.MALFORMED_PAYLOAD,
            )
        }

        // The contract states, per frame type, which fields are required and
        // which are forbidden.
        when (type) {
            RelayFrameType.REQUEST -> {
                if (correlationId == null) {
                    return reject(
                        "The request has no correlation identifier",
                        RelayFrameRejection.MISSING_FIELD,
                    )
                }
                if (payload == null) {
                    return reject("The request has no payload", RelayFrameRejection.MISSING_FIELD)
                }
                if (assertion == null) {
                    return reject(
                        "The request has no principal assertion",
                        RelayFrameRejection.MISSING_FIELD,
                    )
                }
            }

            RelayFrameType.RESPONSE -> {
                if (correlationId == null) {
                    return reject(
                        "The response has no correlation identifier",
                        RelayFrameRejection.MISSING_FIELD,
                    )
                }
                if (payload == null) {
                    return reject("The response has no payload", RelayFrameRejection.MISSING_FIELD)
                }
            }

            RelayFrameType.NAV_COMMAND, RelayFrameType.NAV_REPLY -> {
                if (correlationId == null) {
                    return reject(
                        "The navigation frame has no correlation identifier",
                        RelayFrameRejection.MISSING_FIELD,
                    )
                }
                if (payload == null) {
                    return reject(
                        "The navigation frame has no payload",
                        RelayFrameRejection.MISSING_FIELD,
                    )
                }
                // A navigation frame carries no principal assertion: the phone
                // derives the principal from its own session record.
                if (carriesAssertion) {
                    return reject(
                        "The navigation frame carries a principal assertion",
                        RelayFrameRejection.FORBIDDEN_FIELD,
                    )
                }
            }

            RelayFrameType.ACK, RelayFrameType.STATUS,
            RelayFrameType.CANCEL, RelayFrameType.ERROR,
            -> if (correlationId == null) {
                return reject(
                    "The frame has no correlation identifier",
                    RelayFrameRejection.MISSING_FIELD,
                )
            }

            RelayFrameType.PING, RelayFrameType.PONG, RelayFrameType.SESSION_HELLO -> Unit
            null -> Unit
        }

        val navCommand = if (type == RelayFrameType.NAV_COMMAND) {
            parseNavCommand(payload) ?: return reject(
                "The navigation command payload is malformed",
                RelayFrameRejection.MALFORMED_PAYLOAD,
            )
        } else {
            null
        }
        val navReply = if (type == RelayFrameType.NAV_REPLY) {
            parseNavReply(payload) ?: return reject(
                "The navigation reply payload is malformed",
                RelayFrameRejection.MALFORMED_PAYLOAD,
            )
        } else {
            null
        }

        return RelayFrameResult.Parsed(
            RelayFrame(
                type = type,
                rawType = rawType,
                deviceId = deviceId,
                sessionId = sessionId,
                seq = seq,
                correlationId = correlationId,
                issuedAtMillis = issuedAt,
                expiresAtMillis = expiresAt,
                principalAssertion = assertion,
                payload = payload,
                navCommand = navCommand,
                navReply = navReply,
                envelopeJson = text,
            ),
        )
    }

    /**
     * Builds a `nav_reply` frame for the phone to send to the relay.
     *
     * The frame carries no principal assertion: the navigation path derives
     * the principal from the phone's own session record (E5).
     *
     * @return The frame text, or null when the arguments cannot form one.
     */
    fun buildNavReply(
        deviceId: String,
        sessionId: String,
        seq: Long,
        correlationId: String,
        reply: RelayNavReply,
    ): String? = buildEnvelope(
        type = RelayFrameType.NAV_REPLY,
        deviceId = deviceId,
        sessionId = sessionId,
        seq = seq,
        correlationId = correlationId,
        payload = buildJsonObject {
            put("http_status", reply.httpStatus)
            put("body", reply.body)
            if (reply.errorCode != null) put("error_code", reply.errorCode)
        },
    )

    /**
     * Builds a `nav_command` frame for the relay to send to the phone.
     *
     * The frame carries no principal assertion: the navigation path derives
     * the principal from the phone's own session record (E5).
     *
     * @return The frame text, or null when the arguments cannot form one.
     */
    fun buildNavCommand(
        deviceId: String,
        sessionId: String,
        seq: Long,
        correlationId: String,
        command: RelayNavCommand,
    ): String? = buildEnvelope(
        type = RelayFrameType.NAV_COMMAND,
        deviceId = deviceId,
        sessionId = sessionId,
        seq = seq,
        correlationId = correlationId,
        payload = buildJsonObject {
            put("t", command.capability)
            if (command.command != null) put("cmd", command.command)
            if (command.seq != null) put("seq", command.seq)
            put(
                "params",
                JsonArray(
                    command.params.map { param ->
                        buildJsonObject {
                            put("name", param.name)
                            put("value", param.value)
                        }
                    },
                ),
            )
        },
    )

    /**
     * Builds an `ack` frame.
     *
     * @return The frame text, or null when the arguments cannot form one.
     */
    fun buildAck(
        deviceId: String,
        sessionId: String,
        seq: Long,
        correlationId: String,
    ): String? = buildEnvelope(
        type = RelayFrameType.ACK,
        deviceId = deviceId,
        sessionId = sessionId,
        seq = seq,
        correlationId = correlationId,
        payload = null,
    )

    /**
     * Builds the common part of every frame.
     *
     * The issue time comes from the injected clock, so a built frame is
     * reproducible in a test. The expiry is the relay message lifetime.
     *
     * @return The frame text, or null when the arguments cannot form one.
     */
    private fun buildEnvelope(
        type: RelayFrameType,
        deviceId: String,
        sessionId: String,
        seq: Long,
        correlationId: String?,
        payload: JsonObject?,
    ): String? {
        if (deviceId.isEmpty() || sessionId.isEmpty() || seq < 0L) return null
        if (correlationId != null && correlationId.isEmpty()) return null
        // A frame for another device is never built: the phone speaks only
        // for the device it was provisioned as.
        if (expectedDeviceId.isNotEmpty() && deviceId != expectedDeviceId) return null
        val issuedAt = Instant.ofEpochMilli(clock.nowMillis())
        val expiresAt = issuedAt.plusSeconds(FrameLimits.RELAY_REQUEST_EXPIRY_SECONDS.toLong())
        return buildJsonObject {
            put("relay_version", RELAY_VERSION)
            put("type", type.wireName)
            put("device_id", deviceId)
            put("session_id", sessionId)
            put("seq", seq)
            if (correlationId != null) put("correlation_id", correlationId)
            put("issued_at", issuedAt.toString())
            put("expires_at", expiresAt.toString())
            if (payload != null) put("payload", payload)
        }.toString()
    }

    /** Reads the `nav_command` payload, or null when it is malformed. */
    private fun parseNavCommand(payload: JsonObject?): RelayNavCommand? {
        if (payload == null) return null
        if (!ALLOWED_NAV_COMMAND_FIELDS.containsAll(payload.keys)) return null
        val capability = stringField(payload, "t") ?: return null
        if (!CAPABILITY_PATTERN.matches(capability)) return null
        val command = stringField(payload, "cmd")
        if (command != null && !NAV_COMMANDS.contains(command)) return null
        val seq = longField(payload, "seq")
        // The command sequence number is present with a command and absent
        // without one (O5).
        if (command != null && seq == null) return null
        if (command == null && seq != null) return null
        val rawParams = payload["params"]
        val params = if (rawParams == null) {
            emptyList()
        } else {
            val array = rawParams as? JsonArray ?: return null
            array.map { element ->
                val entry = element as? JsonObject ?: return null
                if (!ALLOWED_NAV_PARAM_FIELDS.containsAll(entry.keys)) return null
                val name = stringField(entry, "name") ?: return null
                val value = stringField(entry, "value") ?: return null
                RelayNavParam(name = name, value = value)
            }
        }
        return RelayNavCommand(capability = capability, command = command, params = params, seq = seq)
    }

    /** Reads the `nav_reply` payload, or null when it is malformed. */
    private fun parseNavReply(payload: JsonObject?): RelayNavReply? {
        if (payload == null) return null
        if (!ALLOWED_NAV_REPLY_FIELDS.containsAll(payload.keys)) return null
        val status = (payload["http_status"] as? JsonPrimitive)?.content?.trim()?.toIntOrNull()
            ?: return null
        if (status < MIN_HTTP_STATUS || status > MAX_HTTP_STATUS) return null
        val body = stringField(payload, "body") ?: return null
        val errorCode = stringField(payload, "error_code")
        return RelayNavReply(httpStatus = status, body = body, errorCode = errorCode)
    }

    /** Reads the principal assertion, or null when it is malformed. */
    private fun parseAssertion(raw: JsonElement?): RelayPrincipalAssertion? {
        val assertion = raw as? JsonObject ?: return null
        if (!ALLOWED_ASSERTION_FIELDS.containsAll(assertion.keys)) return null
        val agentId = stringField(assertion, "agent_id") ?: return null
        if (!AGENT_ID_PATTERN.matches(agentId)) return null
        val assertedBy = stringField(assertion, "asserted_by") ?: return null
        if (assertedBy != ASSERTED_BY_RELAY) return null
        val assertedAt = stringField(assertion, "asserted_at") ?: return null
        if (timestampField(assertion, "asserted_at") == null) return null
        val scopes = if (!assertion.containsKey("scopes")) {
            emptyList()
        } else {
            val rawScopes = assertion["scopes"] as? JsonArray ?: return null
            val parsedScopes = ArrayList<String>(rawScopes.size)
            for (element in rawScopes) {
                val primitive = element as? JsonPrimitive ?: return null
                if (!primitive.isString) return null
                val scope = primitive.content
                if (scope.length > RelayPrincipalMapper.MAX_SCOPE_LENGTH) return null
                parsedScopes += scope
            }
            if (parsedScopes.toSet().size != parsedScopes.size) return null
            parsedScopes
        }
        return RelayPrincipalAssertion(
            agentId = agentId,
            scopes = scopes,
            assertedBy = assertedBy,
            assertedAt = assertedAt,
        )
    }

    /** The string at [key], or null. */
    private fun stringField(source: JsonObject, key: String): String? =
        (source[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

    /** The integer at [key], or null. */
    private fun longField(source: JsonObject, key: String): Long? =
        (source[key] as? JsonPrimitive)?.content?.trim()?.toLongOrNull()

    /** The epoch milliseconds at [key], or null. */
    private fun timestampField(source: JsonObject, key: String): Long? {
        val raw = stringField(source, key) ?: return null
        if (!TIMESTAMP_PATTERN.matches(raw)) return null
        return try {
            Instant.parse(raw).toEpochMilli()
        } catch (_: DateTimeParseException) {
            null
        } catch (_: RuntimeException) {
            null
        }
    }

    /** Builds a refusal. */
    private fun reject(reason: String, kind: RelayFrameRejection): RelayFrameResult =
        RelayFrameResult.Rejected(reason = reason, kind = kind)

    companion object {
        /** The envelope version this client speaks. */
        const val RELAY_VERSION: String = "1.0"

        /** The major version this client accepts. */
        const val SUPPORTED_MAJOR_VERSION: Int = 1

        /** The longest accepted session identifier. */
        const val MAX_SESSION_ID_LENGTH: Int = 128

        /** The lowest HTTP status a reply may carry. */
        const val MIN_HTTP_STATUS: Int = 100

        /** The highest HTTP status a reply may carry. */
        const val MAX_HTTP_STATUS: Int = 599

        /** The party that builds a principal assertion. */
        const val ASSERTED_BY_RELAY: String = "relay"

        private const val PRINCIPAL_ASSERTION_FIELD: String = "principal_assertion"
        private const val PAYLOAD_FIELD: String = "payload"

        /** The fields the envelope contract defines. */
        private val ALLOWED_ENVELOPE_FIELDS: Set<String> = setOf(
            "relay_version",
            "type",
            "device_id",
            "session_id",
            "seq",
            "correlation_id",
            "issued_at",
            "expires_at",
            PRINCIPAL_ASSERTION_FIELD,
            PAYLOAD_FIELD,
        )

        /** The fields the principal assertion defines. */
        private val ALLOWED_ASSERTION_FIELDS: Set<String> = setOf(
            "agent_id",
            "scopes",
            "asserted_by",
            "asserted_at",
        )

        /** The fields the `nav_command` payload defines (O5). */
        private val ALLOWED_NAV_COMMAND_FIELDS: Set<String> = setOf(
            "t",
            "cmd",
            "params",
            "seq",
        )

        /** The fields one navigation parameter defines (O5). */
        private val ALLOWED_NAV_PARAM_FIELDS: Set<String> = setOf(
            "name",
            "value",
        )

        /** The fields the `nav_reply` payload defines (O5). */
        private val ALLOWED_NAV_REPLY_FIELDS: Set<String> = setOf(
            "http_status",
            "body",
            "error_code",
        )

        /** The navigation command names (O5). */
        private val NAV_COMMANDS: Set<String> = setOf(
            "new",
            "set",
            "append",
            "replace",
            "unset",
            "preview",
            "show",
            "commit",
            "cancel",
            "status",
        )

        /**
         * The shape of a relay version.
         *
         * The shape is checked before the major version, so a version this
         * client does not speak is reported as unsupported rather than as
         * malformed.
         */
        private val VERSION_PATTERN = Regex("^[0-9]+\\.[0-9]+$")

        /** The shape of a device identifier. */
        private val DEVICE_ID_PATTERN = Regex("^dev_[A-Za-z0-9_-]{1,128}$")

        /** The shape of an agent identifier. */
        private val AGENT_ID_PATTERN = Regex("^agent_[A-Za-z0-9_-]{1,128}$")

        /** The shape of a capability value (XGN-29). */
        private val CAPABILITY_PATTERN = Regex("^cap_[A-Za-z0-9_-]{22}$")

        /** The shape of a correlation identifier (`common.v1`). */
        private val CORRELATION_ID_PATTERN = Regex("^[A-Za-z0-9._:-]{1,128}$")

        /** The shape of a timestamp (`common.v1`). */
        private val TIMESTAMP_PATTERN =
            Regex("^[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}(\\.[0-9]+)?Z$")

        /** The JSON configuration used when none is injected. */
        private val DEFAULT_JSON: Json = Json { }
    }
}

/**
 * The major version of a `major.minor` string, or -1 when it has none.
 */
internal fun majorVersion(version: String): Int =
    version.substringBefore('.').toIntOrNull() ?: -1
