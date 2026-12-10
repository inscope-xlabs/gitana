// bridge/relay/src/main/kotlin/com/inscopexlabs/gitana/gitbridge/relay/RelayClient.kt
package com.inscopexlabs.gitana.gitbridge.relay

import com.inscopexlabs.gitana.gitbridge.contracts.error.BridgeError
import com.inscopexlabs.gitana.gitbridge.contracts.error.ErrorCategory
import com.inscopexlabs.gitana.gitbridge.contracts.error.ErrorCode
import com.inscopexlabs.gitana.gitbridge.contracts.error.ExecutionState
import com.inscopexlabs.gitana.gitbridge.core.limits.ResourceLimits
import com.inscopexlabs.gitana.gitbridge.core.limits.utf8ByteLengthExceeds
import com.inscopexlabs.gitana.gitbridge.core.ports.ClockPort
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.Base64
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import javax.crypto.Mac
import javax.net.ssl.SSLException
import javax.crypto.spec.SecretKeySpec
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString

/**
 * Standard 1 – Stage 1: The phone opens one outbound WebSocket to the relay,
 *                       authenticates with the relay-device credential and
 *                       exchanges MAC-protected envelopes over it.
 * Standard 1 – Stage 2: The OkHttp client, the configuration, the frame
 *                       limits, the clock, the randomness source, the frame
 *                       mapper and the replay guard are injected, and the
 *                       outcome of every operation is a sealed result rather
 *                       than an exception.
 * Standard 1 – Stage 3: Connection refusal, TLS failure, a refused upgrade, a
 *                       `4401` close, a missing, short, malformed or oversized
 *                       frame, a wrong or missing MAC, a replayed sequence
 *                       number, a duplicate frame, an unknown frame type, an
 *                       expired message and an offline relay are all mapped
 *                       to typed failures.
 *                       No failure path can throw at the caller, so a broken
 *                       relay can never disturb the local bridge.
 *
 * Relay spec 4, 5, 6.2, 6.3, 8, 9, 12, v2 spec 5.2, `RTB-24`, `RTB-25`,
 * `RTB-29`, `RTB-46`, `DV-RTB-WS-FRAME-MAX-BYTES`, `DV-RTB-RELAY-SEQ-WINDOW`,
 * `DV-RTB-RELAY-EXPIRY-S`.
 */
class RelayClient(
    private val httpClient: OkHttpClient,
    private val configProvider: () -> RelayConfig,
    private val credentialSource: RelayCredentialSource,
    private val clock: ClockPort,
    private val random: RelayRandom,
    private val limits: FrameLimits = FrameLimits,
    mapper: RelayEnvelopeMapper? = null,
    replayGuard: ReplayGuard? = null,
    private val resourceLimits: ResourceLimits = ResourceLimits.DEFAULT,
    private val webSocketOpener: ((OkHttpClient, Request, WebSocketListener) -> WebSocket)? = null,
) {
    constructor(
        httpClient: OkHttpClient,
        config: RelayConfig,
        credentialSource: RelayCredentialSource,
        clock: ClockPort,
        random: RelayRandom,
        limits: FrameLimits = FrameLimits,
        mapper: RelayEnvelopeMapper? = null,
        replayGuard: ReplayGuard? = null,
        resourceLimits: ResourceLimits = ResourceLimits.DEFAULT,
    ) : this(
        httpClient = httpClient,
        configProvider = { config },
        credentialSource = credentialSource,
        clock = clock,
        random = random,
        limits = limits,
        mapper = mapper,
        replayGuard = replayGuard,
        resourceLimits = resourceLimits,
    )

    private val customMapper: RelayEnvelopeMapper? = mapper

    @Volatile
    private var lastMapperDeviceId: String? = null

    @Volatile
    private var cachedDynamicMapper: RelayEnvelopeMapper? = null

    /**
     * The frame mapper (E4). It is the only place a relay frame is read, so
     * a frame that breaks the envelope contract never reaches the adapter.
     */
    private fun currentMapper(config: RelayConfig): RelayEnvelopeMapper {
        customMapper?.let { return it }
        val existing = cachedDynamicMapper
        if (existing != null && lastMapperDeviceId == config.deviceId) {
            return existing
        }
        return RelayEnvelopeMapper(clock = clock, expectedDeviceId = config.deviceId).also {
            cachedDynamicMapper = it
            lastMapperDeviceId = config.deviceId
        }
    }

    /** The replay guard (E4). It owns the accepted sequence numbers. */
    private val guard: ReplayGuard = replayGuard ?: ReplayGuard(
        clock = clock,
        maxLifetimeMillisProvider = { resourceLimits.relayApprovalWindowMillis },
    )

    @Volatile
    private var cachedSocketConfig: Pair<Int, Long>? = null

    @Volatile
    private var cachedWebSocketClient: OkHttpClient? = null

    private fun effectiveMaxFrameBytes(): Int = minOf(limits.MAX_FRAME_BYTES, resourceLimits.maxFrameBytes)

    private fun isFrameOversized(sizeBytes: Int): Boolean = sizeBytes > effectiveMaxFrameBytes()

    /**
     * The injected client is derived, never mutated: the copy carries the
     * protocol heartbeat and the connect timeout this configuration asks for.
     */
    private fun currentWebSocketClient(config: RelayConfig): OkHttpClient {
        val connectTimeoutMillis = minOf(
            config.connectTimeoutSeconds.toLong() * 1_000L,
            resourceLimits.connectTimeoutMillis,
        ).coerceAtLeast(1L)
        val signature = config.pingIntervalSeconds to connectTimeoutMillis
        val existing = cachedWebSocketClient
        if (existing != null && cachedSocketConfig == signature) {
            return existing
        }
        return httpClient.newBuilder()
            .pingInterval(config.pingIntervalSeconds.toLong(), TimeUnit.SECONDS)
            .connectTimeout(connectTimeoutMillis, TimeUnit.MILLISECONDS)
            .build()
            .also {
                cachedWebSocketClient = it
                cachedSocketConfig = signature
            }
    }

    private val events = Channel<RelayClientEvent>(EVENT_BUFFER)

    private val currentConnection = AtomicReference<Connection?>(null)
    private val currentSocket = AtomicReference<WebSocket?>(null)
    private val session = AtomicReference<RelaySession?>(null)
    private val outboundSeq = AtomicLong(0)
    private val lastSentSeq = AtomicLong(NO_SEQUENCE)

    /**
     * The client events, in order.
     *
     * Exactly one consumer may collect from this flow; the connection manager
     * is that consumer and republishes the events.
     */
    fun events(): Flow<RelayClientEvent> = events.receiveAsFlow()

    /** True when the current configuration enables the relay transport. */
    internal fun isEnabled(): Boolean =
        configProvider().validate() !is RelayConfigValidation.Disabled

    /**
     * Opens the outbound WebSocket and waits for the verified session hello.
     *
     * The credential is read from the injected source, used for the upgrade
     * header only and cleared as soon as the upgrade request is built. It
     * never appears in the URL, in a query string or in a log line.
     *
     * @return [RelayConnectResult.Connected] with the session identifier and a
     *   deferred that completes when the connection ends, or
     *   [RelayConnectResult.Failed] with a typed failure. Never throws.
     */
    suspend fun connect(): RelayConnectResult {
        val config = configProvider()
        val validation = config.validate()
        if (validation is RelayConfigValidation.Invalid) {
            return RelayConnectResult.Failed(RelayFailure.ConfigurationInvalid(validation.reason))
        }
        if (validation is RelayConfigValidation.Disabled) {
            return RelayConnectResult.Failed(RelayFailure.ConfigurationInvalid("The relay is disabled"))
        }
        if (currentConnection.get() != null) {
            return RelayConnectResult.Failed(RelayFailure.AlreadyConnected)
        }

        val credentialChars = try {
            credentialSource.readDeviceCredential()
        } catch (_: RuntimeException) {
            return RelayConnectResult.Failed(RelayFailure.CredentialUnavailable)
        }
        if (credentialChars == null || credentialChars.isEmpty()) {
            return RelayConnectResult.Failed(RelayFailure.CredentialMissing)
        }

        // The upgrade header needs a String, so the credential is copied once.
        // The copy cannot be zeroized, so it is used for the header only, is
        // never logged and is never retained (RTB-54, RTB-55).
        val credentialText = String(credentialChars)
        val credentialBytes = try {
            Base64.getUrlDecoder().decode(credentialText)
        } catch (_: IllegalArgumentException) {
            return RelayConnectResult.Failed(RelayFailure.CredentialInvalid)
        } finally {
            // The plaintext copy in the CharArray is cleared as soon as it has
            // been turned into bytes (RTB-55).
            credentialChars.fill('\u0000')
        }
        if (credentialBytes.size != CREDENTIAL_BYTES) {
            credentialBytes.fill(0)
            return RelayConnectResult.Failed(RelayFailure.CredentialInvalid)
        }

        val deviceNonce = try {
            random.nextBytes(NONCE_BYTES)
        } catch (_: RuntimeException) {
            return RelayConnectResult.Failed(RelayFailure.RandomUnavailable)
        }
        if (deviceNonce.size != NONCE_BYTES) {
            return RelayConnectResult.Failed(RelayFailure.RandomUnavailable)
        }

        val connection = Connection(
            ready = CompletableDeferred(),
            termination = CompletableDeferred(),
            deviceNonce = deviceNonce,
            credentialBytes = credentialBytes,
        )
        if (!currentConnection.compareAndSet(null, connection)) {
            credentialBytes.fill(0)
            return RelayConnectResult.Failed(RelayFailure.AlreadyConnected)
        }

        val request = try {
            Request.Builder()
                .url(config.connectUrl)
                .header(HEADER_AUTHORIZATION, "$AUTHORIZATION_SCHEME $credentialText")
                .header(HEADER_DEVICE_NONCE, base64UrlEncode(deviceNonce))
                .header("User-Agent", USER_AGENT)
                .get()
                .build()
        } catch (_: IllegalArgumentException) {
            credentialBytes.fill(0)
            clearConnection(connection)
            return RelayConnectResult.Failed(
                RelayFailure.ConfigurationInvalid("The relay connect URL is not usable"),
            )
        }

        val socket = try {
            val client = currentWebSocketClient(config)
            val listener = RelayListener(connection)
            webSocketOpener?.invoke(client, request, listener) ?: client.newWebSocket(request, listener)
        } catch (_: RuntimeException) {
            clearConnection(connection)
            return RelayConnectResult.Failed(RelayFailure.Transport("The relay socket could not be created"))
        }
        if (currentConnection.get() === connection) {
            currentSocket.compareAndSet(null, socket)
        } else if (!connection.ready.isCompleted) {
            socket.cancel()
        }

        val connectMillis = minOf(
            config.connectTimeoutSeconds.toLong() * 1_000L,
            resourceLimits.connectTimeoutMillis,
        ).coerceAtLeast(1L)
        val deadlineMillis = connectMillis + config.deadPeerTimeoutSeconds.toLong() * 1_000L
        val outcome = try {
            withTimeoutOrNull(deadlineMillis) { connection.ready.await() }
        } catch (ce: CancellationException) {
            socket.close(CLOSE_NORMAL, "")
            clearConnection(connection)
            connection.termination.complete(RelayFailure.ConnectionClosed(CLOSE_NORMAL))
            throw ce
        }
        if (outcome == null) {
            socket.cancel()
            clearConnection(connection)
            connection.termination.complete(RelayFailure.Timeout("The relay session hello did not arrive in time"))
            return RelayConnectResult.Failed(
                RelayFailure.Timeout("The relay session hello did not arrive in time"),
            )
        }
        return outcome
    }

    /**
     * Allocates the next strictly increasing outbound sequence number.
     *
     * The number must be placed in the `seq` field of the envelope that is
     * sent with it.
     */
    fun nextOutboundSeq(): Long = outboundSeq.incrementAndGet()

    /**
     * Signs [envelopeJson] with the phone-to-relay key and sends it.
     *
     * The tag is computed over the exact UTF-8 bytes of [envelopeJson]; the
     * frame that goes on the wire is the base64url tag, a separator and those
     * same bytes.
     *
     * @return [RelaySendResult.Sent] with the frame size, or
     *   [RelaySendResult.Failed] with a typed failure. Never throws.
     */
    fun send(envelopeJson: String): RelaySendResult {
        val current = session.get() ?: return RelaySendResult.Failed(RelayFailure.NotConnected)
        return try {
            val macOverhead = limits.MAC_TAG_BASE64URL_LENGTH + 1
            val maxFrameBytes = effectiveMaxFrameBytes()
            val maxEnvelopeBytes = (maxFrameBytes - macOverhead).coerceAtLeast(0).toLong()
            if (utf8ByteLengthExceeds(envelopeJson, maxEnvelopeBytes)) {
                val frameBytes = utf8Length(envelopeJson) + macOverhead
                return RelaySendResult.Failed(RelayFailure.OversizedFrame(frameBytes))
            }
            // The outbound envelope is read by the same mapper as the inbound
            // one, so a frame that breaks the contract is never put on the
            // wire.
            val parsed = currentMapper(configProvider()).parse(envelopeJson)
            if (parsed is RelayFrameResult.Rejected) {
                return RelaySendResult.Failed(failureForRejection(parsed))
            }
            val seq = (parsed as RelayFrameResult.Parsed).frame.seq
            if (seq <= lastSentSeq.get()) {
                return RelaySendResult.Failed(
                    RelayFailure.OutboundSequenceViolation("The outbound sequence number did not advance"),
                )
            }
            val envelopeBytes = envelopeJson.toByteArray(StandardCharsets.UTF_8)
            val frameBytes = envelopeBytes.size + macOverhead
            if (isFrameOversized(frameBytes)) {
                return RelaySendResult.Failed(RelayFailure.OversizedFrame(frameBytes))
            }
            val tag = RelayMac.sign(current.sendKey, envelopeBytes)
            val frame = RelayMac.encodeTag(tag) + limits.MAC_SEPARATOR + envelopeJson
            val socket = currentSocket.get()
                ?: return RelaySendResult.Failed(RelayFailure.NotConnected)
            if (!socket.send(frame)) {
                return RelaySendResult.Failed(RelayFailure.Transport("The relay socket refused the frame"))
            }
            lastSentSeq.set(seq)
            RelaySendResult.Sent(frameBytes)
        } catch (_: RuntimeException) {
            RelaySendResult.Failed(RelayFailure.Internal("The relay frame could not be sent"))
        }
    }

    /**
     * Issues a capability and registers its hash with the relay.
     *
     * The capability is `cap_` plus 22 base64url characters drawn from a
     * cryptographically secure source. The phone keeps the value; the relay
     * keeps only its hash, the device it belongs to and the expiry, and uses
     * the hash to route. The phone's own record is authoritative, so a stale
     * relay entry can never widen the grant (E2).
     *
     * @param lifetimeMillis How long the capability stays routable. The
     *   default is the ten minute lifetime of XGN-29.
     * @return [RelayCapabilityResult.Registered] with the issued capability,
     *   or [RelayCapabilityResult.Failed] with a typed reason. Never throws.
     */
    fun registerCapability(
        lifetimeMillis: Long = DEFAULT_CAPABILITY_LIFETIME_MILLIS,
    ): RelayCapabilityResult =
        try {
            val capability = CAPABILITY_PREFIX + Base64.getUrlEncoder().withoutPadding()
                .encodeToString(random.nextBytes(CAPABILITY_RANDOM_BYTES))
            registerCapabilityValue(capability, clock.nowMillis() + lifetimeMillis)
        } catch (_: RuntimeException) {
            RelayCapabilityResult.Failed(RelayFailure.Internal("The capability could not be registered"))
        }

    /**
     * Tells the relay to route a link the phone issued elsewhere: the rolling links of the
     * navigation adapter, which the capability registry creates and binds. Only the hash is sent.
     */
    fun registerCapabilityValue(capability: String, expiresAtMillis: Long): RelayCapabilityResult {
        val current = session.get() ?: return RelayCapabilityResult.Failed(RelayFailure.NotConnected)
        return try {
            if (!CAPABILITY_PATTERN.matches(capability)) {
                return RelayCapabilityResult.Failed(
                    RelayFailure.Internal("The issued capability is not in the expected format"),
                )
            }
            val hash = Base64.getUrlEncoder().withoutPadding().encodeToString(
                MessageDigest.getInstance("SHA-256")
                    .digest(capability.toByteArray(StandardCharsets.UTF_8)),
            )
            val control = buildJsonObject {
                put("kind", CONTROL_KIND_CAPABILITY_REGISTER)
                put("hash", hash)
                put("expires_at", expiresAtMillis)
            }.toString()
            when (val sent = sendControlFrame(current, control)) {
                is RelaySendResult.Sent -> RelayCapabilityResult.Registered(
                    RelayCapability(value = capability, hash = hash, expiresAtMillis = expiresAtMillis),
                )
                is RelaySendResult.Failed -> RelayCapabilityResult.Failed(sent.failure)
            }
        } catch (_: RuntimeException) {
            RelayCapabilityResult.Failed(RelayFailure.Internal("The capability could not be registered"))
        }
    }

    /**
     * Signs a control frame with the phone-to-relay key and sends it.
     *
     * A control frame is not a relay envelope, so it carries no sequence
     * number; the MAC covers it exactly as it covers an envelope.
     */
    private fun sendControlFrame(current: RelaySession, frameJson: String): RelaySendResult {
        val frameBytes = frameJson.toByteArray(StandardCharsets.UTF_8)
        val size = frameBytes.size + limits.MAC_TAG_BASE64URL_LENGTH + 1
        if (isFrameOversized(size)) {
            return RelaySendResult.Failed(RelayFailure.OversizedFrame(size))
        }
        val tag = RelayMac.sign(current.sendKey, frameBytes)
        val frame = RelayMac.encodeTag(tag) + limits.MAC_SEPARATOR + frameJson
        val socket = currentSocket.get()
            ?: return RelaySendResult.Failed(RelayFailure.NotConnected)
        if (!socket.send(frame)) {
            return RelaySendResult.Failed(RelayFailure.Transport("The relay socket refused the frame"))
        }
        return RelaySendResult.Sent(size)
    }

    /** Closes the socket, if one is open, without sending any detail. */
    fun close() {
        val connection = currentConnection.get()
        val socket = currentSocket.getAndSet(null)
        socket?.close(CLOSE_NORMAL, "")
        if (connection != null) {
            finish(connection, RelayFailure.ConnectionClosed(CLOSE_NORMAL))
        }
    }

    // --- Inbound handling ------------------------------------------------

    private fun handleTextFrame(connection: Connection, text: String) {
        if (connection !== currentConnection.get()) return

        val sizeBytes = utf8Length(text)
        if (isFrameOversized(sizeBytes)) {
            fail(connection, RelayFailure.OversizedFrame(sizeBytes))
            return
        }
        val separatorIndex = text.indexOf(limits.MAC_SEPARATOR)
        if (separatorIndex != limits.MAC_TAG_BASE64URL_LENGTH) {
            fail(connection, RelayFailure.MalformedFrame("The frame has no MAC prefix"))
            return
        }
        val tagText = text.substring(0, separatorIndex)
        val envelopeText = text.substring(separatorIndex + 1)

        val current = session.get()
        if (current == null) {
            establishSession(connection, tagText, envelopeText)
            return
        }
        if (!RelayMac.verify(current.receiveKey, envelopeText.toByteArray(StandardCharsets.UTF_8), tagText)) {
            fail(connection, RelayFailure.MalformedMac("The frame MAC did not verify"))
            return
        }
        deliverEnvelope(connection, current, envelopeText)
    }

    /**
     * Derives the session keys from the session hello and then verifies the
     * hello's own MAC. Nothing is accepted before that check passes.
     */
    private fun establishSession(connection: Connection, tagText: String, envelopeText: String) {
        val config = configProvider()
        val parsed = currentMapper(config).parse(envelopeText)
        if (parsed is RelayFrameResult.Rejected) {
            fail(connection, failureForRejection(parsed))
            return
        }
        val frame = (parsed as RelayFrameResult.Parsed).frame
        if (frame.rawType != TYPE_SESSION_HELLO) {
            fail(connection, RelayFailure.MalformedFrame("The first frame is not a session hello"))
            return
        }
        val sessionId = frame.sessionId
        val relayNonceText = frame.payloadString("relay_nonce")
        if (relayNonceText == null) {
            fail(connection, RelayFailure.MalformedFrame("The session hello has no relay nonce"))
            return
        }
        val relayNonce = try {
            Base64.getUrlDecoder().decode(relayNonceText)
        } catch (_: IllegalArgumentException) {
            fail(connection, RelayFailure.MalformedFrame("The relay nonce is not base64url"))
            return
        }
        if (relayNonce.size != NONCE_BYTES) {
            fail(connection, RelayFailure.MalformedFrame("The relay nonce has the wrong length"))
            return
        }
        val keys = try {
            RelayMac.deriveKeys(
                credential = connection.credentialBytes,
                deviceNonce = connection.deviceNonce,
                relayNonce = relayNonce,
                deviceId = config.deviceId,
                sessionId = sessionId,
            )
        } catch (_: RuntimeException) {
            fail(connection, RelayFailure.MalformedMac("The session keys could not be derived"))
            return
        } finally {
            // The decoded credential is only needed to derive the session keys.
            connection.credentialBytes.fill(0)
        }
        if (!RelayMac.verify(keys.toPhone, envelopeText.toByteArray(StandardCharsets.UTF_8), tagText)) {
            fail(connection, RelayFailure.MalformedMac("The session hello MAC did not verify"))
            return
        }
        // The frame is authentic now, so the replay rules apply to it as well.
        when (val decision = guard.evaluate(frame)) {
            is ReplayDecision.Accept -> {
                session.set(RelaySession(sessionId, keys.toRelay, keys.toPhone))
                connection.ready.complete(RelayConnectResult.Connected(sessionId, connection.termination))
                publish(RelayClientEvent.SessionEstablished(sessionId))
            }

            is ReplayDecision.Drop -> fail(
                connection,
                when (decision.kind) {
                    ReplayDropKind.EXPIRED ->
                        RelayFailure.MalformedFrame("The session hello had expired")

                    ReplayDropKind.DUPLICATE -> RelayFailure.ReplayDetected(decision.reason)
                },
            )

            is ReplayDecision.Reject -> {
                fail(connection, RelayFailure.ReplayDetected(decision.reason))
            }
        }
    }

    /**
     * Parses one verified envelope, applies the replay rules and publishes
     * the frames that may reach the adapter.
     *
     * The order is fixed. The MAC is verified first, so a frame that was
     * altered is refused before it is read. The envelope is then parsed
     * against the contract, so a malformed frame is refused before it is
     * understood. The replay rules come last, so a duplicate or an expired
     * frame is dropped rather than acted on. A frame that breaks any of the
     * three never reaches the adapter.
     */
    private fun deliverEnvelope(connection: Connection, activeSession: RelaySession, envelopeText: String) {
        val parsed = currentMapper(configProvider()).parse(envelopeText)
        if (parsed is RelayFrameResult.Rejected) {
            fail(connection, failureForRejection(parsed))
            return
        }
        val frame = (parsed as RelayFrameResult.Parsed).frame
        if (frame.sessionId != activeSession.sessionId) {
            fail(connection, RelayFailure.AuthenticationFailed)
            return
        }
        when (val decision = guard.evaluate(frame)) {
            is ReplayDecision.Accept -> publishFrame(frame)

            is ReplayDecision.Drop -> publish(RelayClientEvent.FrameDropped(failureForDrop(decision)))

            is ReplayDecision.Reject -> fail(connection, RelayFailure.ReplayDetected(decision.reason))
        }
    }

    /**
     * Publishes one accepted frame.
     *
     * The heartbeat is a protocol ping and never an application frame (O6),
     * and a frame the relay does not know is dropped rather than handed on.
     */
    private fun publishFrame(frame: RelayFrame) {
        val type = frame.type
        if (type == RelayFrameType.PING || type == RelayFrameType.PONG) return
        if (type == null) {
            publish(RelayClientEvent.FrameDropped(RelayFailure.UnknownFrameType(frame.rawType)))
            return
        }
        if (type == RelayFrameType.ERROR && reportsDeviceOffline(frame)) {
            publish(RelayClientEvent.FrameDropped(RelayFailure.DeviceOffline))
            return
        }
        publish(
            RelayClientEvent.EnvelopeReceived(
                RelayEnvelopeMeta(
                    type = frame.rawType,
                    seq = frame.seq,
                    correlationId = frame.correlationId,
                    envelopeJson = frame.envelopeJson,
                ),
            ),
        )
    }

    /** True when an error frame reports that the relay has no live device. */
    private fun reportsDeviceOffline(frame: RelayFrame): Boolean {
        val code = frame.payloadString("code")
            ?: frame.payloadString("error_code")
        return code == RELAY_CODE_DEVICE_OFFLINE
    }

    // --- Failure handling ------------------------------------------------

    /**
     * Maps a refused frame to the failure it produces.
     *
     * A frame that belongs to another device is an authentication failure;
     * every other breach of the envelope contract is a protocol failure.
     */
    private fun failureForRejection(rejected: RelayFrameResult.Rejected): RelayFailure =
        when (rejected.kind) {
            RelayFrameRejection.DEVICE_MISMATCH -> RelayFailure.DeviceMismatch
            else -> RelayFailure.MalformedFrame(rejected.reason)
        }

    /**
     * Maps a dropped frame to the failure it produces.
     *
     * A dropped frame ends nothing: the connection stays open and the frame
     * is reported so the drop is visible in the event stream.
     */
    private fun failureForDrop(dropped: ReplayDecision.Drop): RelayFailure =
        when (dropped.kind) {
            ReplayDropKind.DUPLICATE -> RelayFailure.DuplicateFrame(dropped.reason)
            ReplayDropKind.EXPIRED -> RelayFailure.SessionExpired
        }

    /**
     * Handles a failure. A fatal failure closes the socket with the code that
     * matches the cause and ends the connection; a non-fatal failure only
     * drops the frame.
     */
    private fun fail(connection: Connection, failure: RelayFailure) {
        if (connection !== currentConnection.get()) return
        if (!failure.fatal) {
            publish(RelayClientEvent.FrameDropped(failure))
            return
        }
        val socket = currentSocket.get()
        session.set(null)
        socket?.close(closeCodeFor(failure), "")
        finish(connection, failure)
    }

    private fun finish(connection: Connection, failure: RelayFailure) {
        if (connection !== currentConnection.get()) return
        connection.ready.complete(RelayConnectResult.Failed(failure))
        connection.termination.complete(failure)
        clearConnection(connection)
        publish(RelayClientEvent.Disconnected(failure))
    }

    private fun clearConnection(connection: Connection) {
        if (currentConnection.compareAndSet(connection, null)) {
            currentSocket.set(null)
            session.set(null)
            // A new session starts a new sequence space, so the accepted
            // sequence numbers are forgotten with the connection.
            guard.reset()
            lastSentSeq.set(NO_SEQUENCE)
        }
        connection.credentialBytes.fill(0)
    }

    private fun publish(event: RelayClientEvent) {
        if (!events.trySend(event).isSuccess) {
            // The consumer is not keeping up; the frame is dropped rather than
            // buffered without bound.
            publishOverflow()
        }
    }

    private fun publishOverflow() {
        val failure = RelayFailure.LocalBufferOverflow
        session.set(null)
        currentSocket.getAndSet(null)?.close(CLOSE_TRY_AGAIN_LATER, "")
        val connection = currentConnection.getAndSet(null)
        if (connection != null) {
            connection.ready.complete(RelayConnectResult.Failed(failure))
            connection.termination.complete(failure)
        }
    }

    private fun closeCodeFor(failure: RelayFailure): Int = when (failure) {
        is RelayFailure.MalformedMac,
        is RelayFailure.ReplayDetected,
        is RelayFailure.AuthenticationFailed,
        is RelayFailure.DeviceMismatch,
        -> CLOSE_UNAUTHORIZED

        is RelayFailure.MalformedFrame -> CLOSE_PROTOCOL_ERROR
        is RelayFailure.OversizedFrame -> CLOSE_MESSAGE_TOO_BIG
        is RelayFailure.ConfigurationInvalid,
        is RelayFailure.CredentialMissing,
        is RelayFailure.CredentialInvalid,
        -> CLOSE_UNAUTHORIZED

        else -> CLOSE_INTERNAL_ERROR
    }

    // --- OkHttp listener -------------------------------------------------

    private inner class RelayListener(private val connection: Connection) : WebSocketListener() {

        override fun onOpen(webSocket: WebSocket, response: Response) {
            if (connection === currentConnection.get()) {
                currentSocket.set(webSocket)
            } else {
                webSocket.close(CLOSE_NORMAL, "")
            }
        }

        override fun onMessage(webSocket: WebSocket, text: String) {
            handleTextFrame(connection, text)
        }

        override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
            // The wire form is one text message; a binary frame is refused.
            fail(connection, RelayFailure.MalformedFrame("The frame is not a text frame"))
        }

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            webSocket.close(CLOSE_NORMAL, "")
        }

        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
            finish(connection, failureForCloseCode(code))
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            finish(connection, failureForThrowable(t, response))
        }
    }

    private fun failureForCloseCode(code: Int): RelayFailure = when (code) {
        CLOSE_UNAUTHORIZED -> RelayFailure.AuthenticationFailed
        CLOSE_MESSAGE_TOO_BIG -> RelayFailure.OversizedFrame(effectiveMaxFrameBytes())
        CLOSE_PROTOCOL_ERROR -> RelayFailure.MalformedFrame("The relay reported a protocol error")
        else -> RelayFailure.ConnectionClosed(code)
    }

    private fun failureForThrowable(cause: Throwable, response: Response?): RelayFailure {
        if (response != null && response.code != HTTP_SWITCHING_PROTOCOLS) {
            return RelayFailure.UpgradeRejected(response.code)
        }
        return when (cause) {
            is SSLException -> RelayFailure.TlsFailure("The TLS handshake failed")
            is SocketTimeoutException -> RelayFailure.Timeout("The relay did not answer in time")
            is ConnectException -> RelayFailure.ConnectionRefused("The relay refused the connection")
            is UnknownHostException -> RelayFailure.ConnectionRefused("The relay host could not be resolved")
            is IOException -> RelayFailure.Transport("The relay connection failed")
            else -> RelayFailure.Internal("The relay connection failed")
        }
    }

    // --- Session state ---------------------------------------------------

    private class Connection(
        val ready: CompletableDeferred<RelayConnectResult>,
        val termination: CompletableDeferred<RelayFailure>,
        val deviceNonce: ByteArray,
        val credentialBytes: ByteArray,
    )

    private class RelaySession(
        val sessionId: String,
        val sendKey: ByteArray,
        val receiveKey: ByteArray,
    )

    companion object {
        /** Header carrying the relay-device credential on the upgrade request. */
        const val HEADER_AUTHORIZATION: String = "Authorization"

        /** Header carrying the device nonce on the upgrade request (O6). */
        const val HEADER_DEVICE_NONCE: String = "Gitana-Device-Nonce"

        /** Authorization scheme used for the relay-device credential. */
        const val AUTHORIZATION_SCHEME: String = "Bearer"

        /** The prefix of a capability value (XGN-29). */
        const val CAPABILITY_PREFIX: String = "cap_"

        /** Random bytes behind one capability value; 16 bytes are 128 bits. */
        const val CAPABILITY_RANDOM_BYTES: Int = 16

        /** The kind of the control frame that registers a capability hash. */
        const val CONTROL_KIND_CAPABILITY_REGISTER: String = "capability_register"

        /** The default capability lifetime, ten minutes (XGN-29). */
        const val DEFAULT_CAPABILITY_LIFETIME_MILLIS: Long = 600_000L

        /** The production format of a capability value (XGN-29). */
        private val CAPABILITY_PATTERN = Regex("^cap_[A-Za-z0-9_-]{22}$")

        /** User agent sent with the upgrade request. */
        const val USER_AGENT: String = "GitanaToolBridge/0.1"

        /** Close code used when a frame fails authentication (O6). */
        const val CLOSE_UNAUTHORIZED: Int = 4401

        /** Close code used when the relay reports a protocol violation. */
        const val CLOSE_PROTOCOL_ERROR: Int = 4402

        /** Close code used when a frame is over the size ceiling. */
        const val CLOSE_MESSAGE_TOO_BIG: Int = 1009

        /** Close code used when the relay asks the phone to retry later. */
        const val CLOSE_TRY_AGAIN_LATER: Int = 1013

        /** Close code used for an internal transport error. */
        const val CLOSE_INTERNAL_ERROR: Int = 1011

        /** Normal closure code. */
        const val CLOSE_NORMAL: Int = 1000

        /** HTTP status that means the upgrade succeeded. */
        const val HTTP_SWITCHING_PROTOCOLS: Int = 101

        /** Size of the relay-device credential in bytes. */
        const val CREDENTIAL_BYTES: Int = 32

        /** Size of each nonce in bytes. */
        const val NONCE_BYTES: Int = 32

        /** Sentinel for "no sequence number accepted yet". */
        const val NO_SEQUENCE: Long = -1L

        private const val EVENT_BUFFER: Int = 256

        private const val TYPE_SESSION_HELLO: String = "session_hello"
        private const val RELAY_CODE_DEVICE_OFFLINE: String = "DEVICE_OFFLINE"
    }
}

/**
 * The outcome of a connection attempt.
 */
sealed class RelayConnectResult {

    /**
     * The session is established.
     *
     * @property sessionId The relay session identifier.
     * @property termination Completes when the connection ends, with the
     *   failure that ended it.
     */
    data class Connected(
        val sessionId: String,
        val termination: Deferred<RelayFailure>,
    ) : RelayConnectResult()

    /** The attempt failed; [failure] carries the typed reason. */
    data class Failed(val failure: RelayFailure) : RelayConnectResult()
}

/**
 * The outcome of sending one frame.
 */
sealed class RelaySendResult {

    /** The frame was handed to the socket; [frameBytes] is its size. */
    data class Sent(val frameBytes: Int) : RelaySendResult()

    /** The frame was not sent; [failure] carries the typed reason. */
    data class Failed(val failure: RelayFailure) : RelaySendResult()
}

/**
 * A capability the phone issued.
 *
 * The value is opaque: it encodes neither the session, the node nor the
 * sequence number, so an observer learns nothing from it. The phone keeps the
 * value; the relay keeps only the hash.
 *
 * @property value The capability value, `cap_` plus 22 base64url characters.
 * @property hash The base64url SHA-256 of the value, which is what the relay
 *   stores.
 * @property expiresAtMillis Epoch milliseconds after which the capability is
 *   no longer routable.
 */
data class RelayCapability(
    val value: String,
    val hash: String,
    val expiresAtMillis: Long,
) {
    /** The value is a credential, so it never appears in a log line. */
    override fun toString(): String =
        "RelayCapability(hash=$hash, expiresAtMillis=$expiresAtMillis, value=<redacted>)"
}

/**
 * The outcome of issuing a capability.
 */
sealed class RelayCapabilityResult {

    /**
     * The capability was issued and its hash was registered with the relay.
     *
     * @property capability The issued capability.
     */
    data class Registered(val capability: RelayCapability) : RelayCapabilityResult()

    /** The capability was not issued; [failure] carries the typed reason. */
    data class Failed(val failure: RelayFailure) : RelayCapabilityResult()
}

/**
 * The metadata of one verified inbound envelope.
 *
 * @property type The envelope type.
 * @property seq The sequence number the relay assigned.
 * @property correlationId The correlation identifier, when the frame carries
 *   one.
 * @property envelopeJson The exact envelope text as it arrived. It is never
 *   logged.
 */
data class RelayEnvelopeMeta(
    val type: String,
    val seq: Long,
    val correlationId: String?,
    val envelopeJson: String,
)

/**
 * The events published by the client.
 */
sealed class RelayClientEvent {

    /** The session is established and the frame keys are derived. */
    data class SessionEstablished(val sessionId: String) : RelayClientEvent()

    /** A verified envelope arrived. */
    data class EnvelopeReceived(val envelope: RelayEnvelopeMeta) : RelayClientEvent()

    /** A frame was dropped; the connection stays open. */
    data class FrameDropped(val failure: RelayFailure) : RelayClientEvent()

    /** The connection ended. */
    data class Disconnected(val failure: RelayFailure) : RelayClientEvent()
}

/**
 * Every failure the relay transport can produce.
 *
 * The sealed type is the only failure surface of the client and of the
 * connection manager: no failure throws at the caller, so a broken relay
 * cannot disturb the local bridge (`RTB-29`).
 */
sealed class RelayFailure {

    /** The sanitized, typed error for this failure. */
    abstract val error: BridgeError

    /** True when the socket must be closed and the connection restarted. */
    abstract val fatal: Boolean

    /** The relay is switched off or its configuration is unusable. */
    data class ConfigurationInvalid(val reason: String) : RelayFailure() {
        override val error: BridgeError = relayError(
            ErrorCode.VALIDATION_FAILED,
            ErrorCategory.VALIDATION,
            400,
            false,
            ExecutionState.NOT_STARTED,
            "The relay configuration is invalid: $reason",
        )
        override val fatal: Boolean = true
    }

    /** No relay-device credential is provisioned. */
    data object CredentialMissing : RelayFailure() {
        override val error: BridgeError = relayError(
            ErrorCode.AUTH_FAILED,
            ErrorCategory.AUTHENTICATION,
            401,
            false,
            ExecutionState.NOT_STARTED,
            "The relay device credential is not provisioned",
        )
        override val fatal: Boolean = true
    }

    /** The relay-device credential could not be read. */
    data object CredentialUnavailable : RelayFailure() {
        override val error: BridgeError = relayError(
            ErrorCode.AUTH_FAILED,
            ErrorCategory.AUTHENTICATION,
            401,
            false,
            ExecutionState.NOT_STARTED,
            "The relay device credential could not be read",
        )
        override val fatal: Boolean = true
    }

    /** The relay-device credential is not 32 base64url-encoded bytes. */
    data object CredentialInvalid : RelayFailure() {
        override val error: BridgeError = relayError(
            ErrorCode.AUTH_FAILED,
            ErrorCategory.AUTHENTICATION,
            401,
            false,
            ExecutionState.NOT_STARTED,
            "The relay device credential is malformed",
        )
        override val fatal: Boolean = true
    }

    /** The randomness source failed; no session can be started. */
    data object RandomUnavailable : RelayFailure() {
        override val error: BridgeError = relayError(
            ErrorCode.INTERNAL,
            ErrorCategory.INTERNAL,
            500,
            false,
            ExecutionState.NOT_STARTED,
            "The device nonce could not be generated",
        )
        override val fatal: Boolean = true
    }

    /** The relay refused the TCP connection or the host name. */
    data class ConnectionRefused(val detail: String) : RelayFailure() {
        override val error: BridgeError = relayError(
            ErrorCode.UPSTREAM_UNAVAILABLE,
            ErrorCategory.PROVIDER,
            503,
            true,
            ExecutionState.FAILED,
            detail,
        )
        override val fatal: Boolean = true
    }

    /** The TLS handshake failed. */
    data class TlsFailure(val detail: String) : RelayFailure() {
        override val error: BridgeError = relayError(
            ErrorCode.UPSTREAM_UNAVAILABLE,
            ErrorCategory.PROVIDER,
            503,
            true,
            ExecutionState.FAILED,
            detail,
        )
        override val fatal: Boolean = true
    }

    /** The relay answered the upgrade request with an error status. */
    data class UpgradeRejected(val statusCode: Int) : RelayFailure() {
        override val error: BridgeError = when (statusCode) {
            401 -> relayError(
                ErrorCode.AUTH_FAILED,
                ErrorCategory.AUTHENTICATION,
                401,
                false,
                ExecutionState.NOT_STARTED,
                "The relay rejected the device credential",
            )
            403 -> relayError(
                ErrorCode.FORBIDDEN,
                ErrorCategory.AUTHORIZATION,
                403,
                false,
                ExecutionState.NOT_STARTED,
                "The relay refused this device",
            )
            404 -> relayError(
                ErrorCode.NOT_FOUND,
                ErrorCategory.PROVIDER,
                404,
                false,
                ExecutionState.FAILED,
                "The relay connect route does not exist",
            )
            429 -> relayError(
                ErrorCode.RATE_LIMITED,
                ErrorCategory.RESOURCE_LIMIT,
                429,
                true,
                ExecutionState.NOT_STARTED,
                "The relay rate limit refused the upgrade",
            )
            else -> relayError(
                ErrorCode.UPSTREAM_UNAVAILABLE,
                ErrorCategory.PROVIDER,
                503,
                true,
                ExecutionState.FAILED,
                "The relay refused the upgrade",
            )
        }
        override val fatal: Boolean = true
    }

    /** The relay closed the connection with an authentication code. */
    data object AuthenticationFailed : RelayFailure() {
        override val error: BridgeError = relayError(
            ErrorCode.AUTH_FAILED,
            ErrorCategory.AUTHENTICATION,
            401,
            false,
            ExecutionState.NOT_STARTED,
            "The relay rejected the session",
        )
        override val fatal: Boolean = true
    }

    /** The session hello named a different device. */
    data object DeviceMismatch : RelayFailure() {
        override val error: BridgeError = relayError(
            ErrorCode.AUTH_FAILED,
            ErrorCategory.AUTHENTICATION,
            401,
            false,
            ExecutionState.NOT_STARTED,
            "The relay session belongs to another device",
        )
        override val fatal: Boolean = true
    }

    /** The relay closed the connection; [code] is the close code. */
    data class ConnectionClosed(val code: Int) : RelayFailure() {
        override val error: BridgeError = relayError(
            ErrorCode.UPSTREAM_UNAVAILABLE,
            ErrorCategory.TRANSPORT,
            503,
            true,
            ExecutionState.FAILED,
            "The relay closed the connection",
        )
        override val fatal: Boolean = true
    }

    /** The frame is missing, short or malformed. */
    data class MalformedFrame(val detail: String) : RelayFailure() {
        override val error: BridgeError = relayError(
            ErrorCode.VALIDATION_FAILED,
            ErrorCategory.VALIDATION,
            400,
            false,
            ExecutionState.NOT_STARTED,
            detail,
        )
        override val fatal: Boolean = true
    }

    /** The frame is over the size ceiling. */
    data class OversizedFrame(val sizeBytes: Int) : RelayFailure() {
        override val error: BridgeError = relayError(
            ErrorCode.PAYLOAD_TOO_LARGE,
            ErrorCategory.RESOURCE_LIMIT,
            413,
            false,
            ExecutionState.NOT_STARTED,
            "The relay frame is over the size ceiling",
        )
        override val fatal: Boolean = true
    }

    /** The MAC is missing, malformed or does not verify. */
    data class MalformedMac(val detail: String) : RelayFailure() {
        override val error: BridgeError = relayError(
            ErrorCode.AUTH_FAILED,
            ErrorCategory.AUTHENTICATION,
            401,
            false,
            ExecutionState.NOT_STARTED,
            detail,
        )
        override val fatal: Boolean = true
    }

    /** The frame sequence number is a replay or is outside the window. */
    data class ReplayDetected(val detail: String) : RelayFailure() {
        override val error: BridgeError = relayError(
            ErrorCode.REPLAY_DETECTED,
            ErrorCategory.VALIDATION,
            409,
            false,
            ExecutionState.NOT_STARTED,
            detail,
        )
        override val fatal: Boolean = true
    }

    /**
     * The frame repeats a sequence number that was already accepted.
     *
     * A duplicate is dropped rather than refused: the relay may re-send a
     * frame it has already delivered, and the session continues.
     */
    data class DuplicateFrame(val detail: String) : RelayFailure() {
        override val error: BridgeError = relayError(
            ErrorCode.REPLAY_DETECTED,
            ErrorCategory.VALIDATION,
            409,
            false,
            ExecutionState.NOT_STARTED,
            detail,
        )
        override val fatal: Boolean = false
    }

    /** The frame type is not one this client knows. */
    data class UnknownFrameType(val type: String) : RelayFailure() {
        override val error: BridgeError = relayError(
            ErrorCode.VALIDATION_FAILED,
            ErrorCategory.VALIDATION,
            400,
            false,
            ExecutionState.NOT_STARTED,
            "The relay frame type is not supported",
        )
        override val fatal: Boolean = false
    }

    /** The message passed its expiry and was dropped. */
    data object SessionExpired : RelayFailure() {
        override val error: BridgeError = relayError(
            ErrorCode.EXPIRED,
            ErrorCategory.VALIDATION,
            400,
            false,
            ExecutionState.NOT_STARTED,
            "The relay message had expired",
        )
        override val fatal: Boolean = false
    }

    /** The relay has no live connection to this device. */
    data object DeviceOffline : RelayFailure() {
        override val error: BridgeError = relayError(
            ErrorCode.DEVICE_OFFLINE,
            ErrorCategory.TRANSPORT,
            503,
            true,
            ExecutionState.NOT_STARTED,
            "The relay reports the device as offline",
        )
        override val fatal: Boolean = true
    }

    /** The relay did not answer within the deadline. */
    data class Timeout(val detail: String) : RelayFailure() {
        override val error: BridgeError = relayError(
            ErrorCode.TIMEOUT,
            ErrorCategory.TRANSPORT,
            504,
            false,
            ExecutionState.FAILED,
            detail,
        )
        override val fatal: Boolean = true
    }

    /** The transport failed for another reason. */
    data class Transport(val detail: String) : RelayFailure() {
        override val error: BridgeError = relayError(
            ErrorCode.UPSTREAM_UNAVAILABLE,
            ErrorCategory.TRANSPORT,
            503,
            true,
            ExecutionState.FAILED,
            detail,
        )
        override val fatal: Boolean = true
    }

    /** No session is established, so nothing can be sent. */
    data object NotConnected : RelayFailure() {
        override val error: BridgeError = relayError(
            ErrorCode.VALIDATION_FAILED,
            ErrorCategory.VALIDATION,
            400,
            false,
            ExecutionState.NOT_STARTED,
            "The relay session is not established",
        )
        override val fatal: Boolean = false
    }

    /** A session is already established. */
    data object AlreadyConnected : RelayFailure() {
        override val error: BridgeError = relayError(
            ErrorCode.CONFLICT,
            ErrorCategory.VALIDATION,
            409,
            false,
            ExecutionState.NOT_STARTED,
            "The relay session is already established",
        )
        override val fatal: Boolean = false
    }

    /** The outbound sequence number did not advance. */
    data class OutboundSequenceViolation(val detail: String) : RelayFailure() {
        override val error: BridgeError = relayError(
            ErrorCode.VALIDATION_FAILED,
            ErrorCategory.VALIDATION,
            400,
            false,
            ExecutionState.NOT_STARTED,
            detail,
        )
        override val fatal: Boolean = false
    }

    /** The inbound buffer is full; the frame is not buffered without bound. */
    data object LocalBufferOverflow : RelayFailure() {
        override val error: BridgeError = relayError(
            ErrorCode.RATE_LIMITED,
            ErrorCategory.RESOURCE_LIMIT,
            429,
            true,
            ExecutionState.NOT_STARTED,
            "The relay inbound buffer is full",
        )
        override val fatal: Boolean = true
    }

    /** An unexpected local fault; the relay path is unaffected. */
    data class Internal(val detail: String) : RelayFailure() {
        override val error: BridgeError = relayError(
            ErrorCode.INTERNAL,
            ErrorCategory.INTERNAL,
            500,
            false,
            ExecutionState.FAILED,
            detail,
        )
        override val fatal: Boolean = true
    }
}

/**
 * The per-message MAC of the relay transport (O6 draft, Q24 option A).
 *
 * The byte layout is fixed and must match the relay worker exactly:
 *  - the input keying material is the decoded relay-device credential,
 *    32 bytes;
 *  - the salt is the device nonce followed by the relay nonce, 32 bytes each,
 *    so 64 bytes in that order;
 *  - the info is the ASCII bytes of `gitana-relay-mac/v1`, then one zero byte,
 *    then the UTF-8 bytes of the device identifier, then one zero byte, then
 *    the UTF-8 bytes of the session identifier;
 *  - the derived key material is 64 bytes: the first 32 bytes are the
 *    phone-to-relay key, the last 32 bytes are the relay-to-phone key;
 *  - the tag is HMAC-SHA-256 over the exact UTF-8 bytes of the envelope as it
 *    is sent, with no re-serialization and no canonicalization;
 *  - the wire form is the base64url tag without padding, a period and the
 *    envelope.
 *
 * This is not end-to-end protection: the relay itself can compute the tag.
 */
internal object RelayMac {

    /** The HKDF info prefix, in ASCII bytes. */
    const val INFO_PREFIX: String = "gitana-relay-mac/v1"

    /** Size of one tag in bytes. */
    const val TAG_BYTES: Int = 32

    /** Length of the base64url tag in the wire form. */
    const val TAG_BASE64URL_LENGTH: Int = 43

    /** The separator between the tag and the envelope in the wire form. */
    const val SEPARATOR: Char = '.'

    private const val HMAC_ALGORITHM: String = "HmacSHA256"
    private const val NONCE_BYTES: Int = 32
    private const val DERIVED_KEY_BYTES: Int = 64
    private const val INFO_SEPARATOR: Byte = 0

    /**
     * The two direction keys of one connection.
     *
     * @property toRelay The phone-to-relay key, the first 32 derived bytes.
     * @property toPhone The relay-to-phone key, the last 32 derived bytes.
     */
    class Keys(val toRelay: ByteArray, val toPhone: ByteArray)

    /**
     * Derives the two direction keys.
     *
     * @param credential The decoded relay-device credential.
     * @param deviceNonce The device nonce sent on the upgrade request.
     * @param relayNonce The relay nonce returned in the session hello.
     * @param deviceId The device identifier.
     * @param sessionId The relay session identifier.
     */
    fun deriveKeys(
        credential: ByteArray,
        deviceNonce: ByteArray,
        relayNonce: ByteArray,
        deviceId: String,
        sessionId: String,
    ): Keys {
        require(credential.isNotEmpty()) { "The credential must not be empty" }
        require(deviceNonce.size == NONCE_BYTES) { "The device nonce must be $NONCE_BYTES bytes" }
        require(relayNonce.size == NONCE_BYTES) { "The relay nonce must be $NONCE_BYTES bytes" }

        val salt = ByteArray(deviceNonce.size + relayNonce.size)
        System.arraycopy(deviceNonce, 0, salt, 0, deviceNonce.size)
        System.arraycopy(relayNonce, 0, salt, deviceNonce.size, relayNonce.size)

        val info = ByteArrayOutputStreamLite().apply {
            write(INFO_PREFIX.toByteArray(StandardCharsets.UTF_8))
            write(INFO_SEPARATOR)
            write(deviceId.toByteArray(StandardCharsets.UTF_8))
            write(INFO_SEPARATOR)
            write(sessionId.toByteArray(StandardCharsets.UTF_8))
        }.toByteArray()

        val derived = hkdf(salt, credential, info, DERIVED_KEY_BYTES)
        return Keys(
            toRelay = derived.copyOfRange(0, TAG_BYTES),
            toPhone = derived.copyOfRange(TAG_BYTES, DERIVED_KEY_BYTES),
        )
    }

    /**
     * Computes the tag over the exact bytes of the envelope.
     *
     * @param key The direction key.
     * @param envelopeBytes The exact UTF-8 bytes of the envelope as sent.
     */
    fun sign(key: ByteArray, envelopeBytes: ByteArray): ByteArray {
        val mac = Mac.getInstance(HMAC_ALGORITHM)
        mac.init(SecretKeySpec(key, HMAC_ALGORITHM))
        return mac.doFinal(envelopeBytes)
    }

    /**
     * Encodes a tag as base64url without padding.
     */
    fun encodeTag(tag: ByteArray): String = Base64.getUrlEncoder().withoutPadding().encodeToString(tag)

    /**
     * Decodes a base64url tag, or returns null when it is malformed.
     */
    fun decodeTag(tagText: String): ByteArray? {
        if (tagText.length != TAG_BASE64URL_LENGTH) return null
        return try {
            Base64.getUrlDecoder().decode(tagText)
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    /**
     * Verifies a tag in constant time.
     *
     * @param key The direction key.
     * @param envelopeBytes The exact UTF-8 bytes of the envelope as received.
     * @param tagText The base64url tag that arrived with the frame.
     */
    fun verify(key: ByteArray, envelopeBytes: ByteArray, tagText: String): Boolean {
        val expected = decodeTag(tagText) ?: return false
        val actual = sign(key, envelopeBytes)
        return MessageDigest.isEqual(expected, actual)
    }

    /**
     * HKDF-SHA-256 (RFC 5869), implemented here because neither the JDK nor
     * Android provides it.
     *
     * The extract step is `PRK = HMAC-SHA-256(salt, ikm)`; the expand step is
     * the usual chain of `T(i) = HMAC-SHA-256(PRK, T(i-1) || info || i)`.
     */
    fun hkdf(salt: ByteArray, ikm: ByteArray, info: ByteArray, length: Int): ByteArray {
        require(length > 0) { "The output length must be positive" }
        val extract = Mac.getInstance(HMAC_ALGORITHM)
        val saltKey = if (salt.isEmpty()) ByteArray(TAG_BYTES) else salt
        extract.init(SecretKeySpec(saltKey, HMAC_ALGORITHM))
        val prk = extract.doFinal(ikm)

        val output = ByteArray(length)
        var previous = ByteArray(0)
        var counter = 1
        var offset = 0
        while (offset < length) {
            val mac = Mac.getInstance(HMAC_ALGORITHM)
            mac.init(SecretKeySpec(prk, HMAC_ALGORITHM))
            mac.update(previous)
            mac.update(info)
            mac.update(counter.toByte())
            previous = mac.doFinal()
            val count = minOf(previous.size, length - offset)
            System.arraycopy(previous, 0, output, offset, count)
            offset += count
            counter++
        }
        return output
    }
}

/**
 * A minimal byte buffer, so the info string is built without a platform
 * dependency.
 */
private class ByteArrayOutputStreamLite {

    private var buffer = ByteArray(64)
    private var size = 0

    fun write(value: Byte) {
        ensure(1)
        buffer[size] = value
        size++
    }

    fun write(value: ByteArray) {
        ensure(value.size)
        System.arraycopy(value, 0, buffer, size, value.size)
        size += value.size
    }

    fun toByteArray(): ByteArray = buffer.copyOf(size)

    private fun ensure(extra: Int) {
        if (size + extra <= buffer.size) return
        var capacity = buffer.size * 2
        while (capacity < size + extra) capacity *= 2
        buffer = buffer.copyOf(capacity)
    }
}

/**
 * Encodes bytes as base64url without padding.
 */
private fun base64UrlEncode(bytes: ByteArray): String =
    Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)

/**
 * Builds a sanitized [BridgeError].
 */
private fun relayError(
    code: ErrorCode,
    category: ErrorCategory,
    httpStatus: Int,
    retryable: Boolean,
    state: ExecutionState,
    message: String,
): BridgeError = BridgeError(
    code = code,
    category = category,
    httpStatus = httpStatus,
    retryable = retryable,
    executionState = state,
    message = message,
)

/**
 * The number of UTF-8 bytes of [value], computed without copying it.
 */
private fun utf8Length(value: String): Int {
    var bytes = 0
    var index = 0
    while (index < value.length) {
        val ch = value[index]
        val code = ch.code
        val isPair = Character.isHighSurrogate(ch) &&
            index + 1 < value.length &&
            Character.isLowSurrogate(value[index + 1])
        bytes += when {
            code < 0x80 -> 1
            code < 0x800 -> 2
            isPair -> 4
            // A lone surrogate is written as one replacement byte.
            code in 0xD800..0xDFFF -> 1
            else -> 3
        }
        index += if (isPair) 2 else 1
    }
    return bytes
}
