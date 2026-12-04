// bridge/core/src/main/kotlin/com/inscopexlabs/gitana/gitbridge/core/session/RelayNavigationAdapter.kt
package com.inscopexlabs.gitana.gitbridge.core.session

import com.inscopexlabs.gitana.gitbridge.contracts.authz.Principal
import com.inscopexlabs.gitana.gitbridge.core.application.BridgeService
import com.inscopexlabs.gitana.gitbridge.core.ports.PrincipalResolverPort

/**
 * Path B cross-cutting navigation adapter.
 *
 * Status: SCAFFOLDED.
 *
 * Standard 1 structure:
 *   Stage 1 — Happy path: handle() routes a verified nav_command through
 *             BridgeService and returns a bounded nav_reply.
 *   Stage 2 — Wired: principal, capability, claim, draft and bridge
 *             dependencies are injected; no in-memory substitutes.
 *   Stage 3 — Error/edge: sealed NavReplyOutcome distinguishes Forwarded /
 *             Refused / Failed; claim released on every terminal path
 *             including CancellationException.
 *
 * Trust boundaries:
 *   - Only receives MAC-verified, schema-valid, replay-checked frames.
 *   - Principal, session, request ID and timestamps are phone-owned;
 *     never copied from the frame payload.
 *   - Reply body is not logged, stored or cached.
 *   - Relay failure does not affect local transport (adapter holds no
 *     socket reference).
 *
 * Scaffold notes, read before the first implementation:
 *
 *  - Only [handle] is implemented. It is the orchestration of the ten pipeline
 *    steps; every step body is a TODO except step 10, which is the documented
 *    no-op invariant. The scaffold therefore compiles and shows the sequence
 *    but performs no behaviour.
 *  - The frame this adapter receives is [VerifiedNavCommandFrame], the core-side
 *    projection of the relay's verified `nav_command` frame. The relay module
 *    owns `RelayFrame` (E4) and `RelayPrincipalMapper` (E5), and `bridge/relay`
 *    depends on `bridge/core`, so this module cannot import them without a
 *    Gradle cycle. Converting `RelayFrame` into [VerifiedNavCommandFrame] is
 *    E3 follow-up work; the conversion is the only place a relay type may be
 *    read.
 *  - The principal is produced by [PrincipalResolverPort] from the phone-owned
 *    session. The relay's own mapper (E5) is the relay-side implementation of
 *    the same rule and is applied to the relay frame before it reaches this
 *    module.
 *  - The reply this adapter returns is [NavReply], the core-side projection of
 *    the `nav_reply` payload (`http_status`, `body`, `error_code`). The relay
 *    module encodes it back into a `nav_reply` frame.
 */
class RelayNavigationAdapter(
    private val sessions: SessionRepository,
    private val capabilities: CapabilityRegistry,
    private val principalMapper: PrincipalResolverPort,
    private val claimService: ChannelQualificationService,
    private val commands: DraftCommandService,
    private val bridge: BridgeService,
    private val accessGate: SessionAccessGate,
    private val panelBuilder: NavigationPanelBuilder,
) {

    /**
     * Routes one verified `nav_command` frame and returns its bounded reply.
     *
     * The order of the ten steps is fixed by the parent plan (section 15). Every
     * terminal path — success, refusal, failure, timeout, cancellation and
     * exception — releases the concurrent-delivery claim in the `finally`
     * block, so a claim is never held after this call returns (D8, D12).
     *
     * The claim is nullable because the claim step itself may fail before a
     * claim exists; releasing a claim that was never taken is a no-op.
     *
     * @param frame The already-verified frame. The adapter never re-verifies it:
     *   the MAC check, the schema check and the replay check belong to E3/E4.
     * @return The outcome. A refusal and a failure are different outcomes, so a
     *   caller can tell "the agent may not do this" from "the phone could not
     *   do it".
     */
    suspend fun handle(frame: VerifiedNavCommandFrame): NavReplyOutcome {
        var claim: ConcurrentDeliveryResult? = null
        try {
            validateFrameIsVerified(frame)                                   // step 1 (S3)
            val session = resolveSessionAndCapability(frame)                 // step 2 (S2)
            val principal = mapPrincipal(session, frame)                     // step 3 (S2)
            validateCapability(session, frame)                               // step 4 (S3)
            claim = claimDelivery(frame)                                     // step 5 (S2)
            val result = routeThroughBridge(session, principal, frame)       // step 6 (S1)
            val reply = buildReply(frame, result)                            // step 7 (S1)
            val outcome = applyIdempotency(frame, reply)                     // step 8 (S3)
            preserveLocalTransport()                                        // step 10 (S3)
            return outcome
        } finally {
            releaseClaim(claim, frame)                                      // step 9 (S3)
        }
    }

    /**
     * Step 1 — asserts that the frame is one the relay path already verified.
     *
     * Stage 3. Depends on E3/E4: `bridge.relay.RelayClient` verifies the
     * per-message MAC, `bridge.relay.RelayEnvelopeMapper` parses and validates
     * the envelope against `relay-envelope.v1.json`, and `bridge.relay.ReplayGuard`
     * drops duplicates and expired frames. A frame that fails any of those never
     * reaches this adapter, so this step asserts the precondition and never
     * repeats the verification.
     */
    private fun validateFrameIsVerified(frame: VerifiedNavCommandFrame) {
        throw NotImplementedError(
            "TODO: S3: bridge.relay.RelayEnvelopeMapper / RelayClient (E3/E4)",
        )
    }

    /**
     * Step 2 — resolves the session and the capability binding the frame names.
     *
     * Stage 2. Depends on the phone-owned session store: the capability names
     * the session through the phone's own capability record, and the session
     * itself comes from [SessionRepository]. The frame carries no session, agent
     * or request identifier, so nothing about the acting party is taken from
     * the relay (D9).
     */
    private suspend fun resolveSessionAndCapability(
        frame: VerifiedNavCommandFrame,
    ): Session {
        throw NotImplementedError("TODO: S2: core.session.SessionRepository (phone-owned session store)")
    }

    /**
     * Step 3 — maps the phone-owned session to a canonical principal.
     *
     * Stage 2. Depends on E5: `bridge.relay.RelayPrincipalMapper` is the relay
     * side of this rule, and [PrincipalResolverPort] is the phone-side
     * implementation used here. The principal is derived from the phone-owned
     * session only: the agent id, session id and request id are never copied
     * from the frame payload (D9).
     */
    private fun mapPrincipal(
        session: Session,
        frame: VerifiedNavCommandFrame,
    ): Principal {
        throw NotImplementedError("TODO: S2: bridge.relay.RelayPrincipalMapper / core.ports.PrincipalResolverPort (E5)")
    }

    /**
     * Step 4 — validates the presented capability against its binding.
     *
     * Stage 3. Depends on E8: `core.session.CapabilityRegistry` holds the
     * single-use rolling capability on the phone, with its session, grant
     * digest, node, expected sequence number and permitted commands. An unknown,
     * expired, consumed or mis-bound capability is refused here, before any
     * command is handled.
     */
    private fun validateCapability(
        session: Session,
        frame: VerifiedNavCommandFrame,
    ): CapabilityDecision {
        throw NotImplementedError("TODO: S3: core.session.CapabilityRegistry (E8)")
    }

    /**
     * Step 5 — takes the concurrent-delivery claim for the capability.
     *
     * Stage 2. Depends on E9: `core.session.ChannelQualificationService` holds
     * the claim registry, so two concurrent deliveries of one capability
     * forward exactly one and the other is refused. Offline fails fast here.
     */
    private suspend fun claimDelivery(
        frame: VerifiedNavCommandFrame,
    ): ConcurrentDeliveryResult {
        throw NotImplementedError("TODO: S2: core.session.ChannelQualificationService (E9)")
    }

    /**
     * Step 6 — routes the command through the phone's draft surface and the
     * bridge.
     *
     * Stage 1. Depends on E7: `core.session.DraftCommandService` owns the
     * command set, the per-session sequence number and the draft, and
     * `core.application.BridgeService` owns the policy graph and the dispatch.
     * The guard for the request comes from [accessGate], the one access gate
     * every transport shares.
     */
    private suspend fun routeThroughBridge(
        session: Session,
        principal: Principal,
        frame: VerifiedNavCommandFrame,
    ): CommandResult {
        throw NotImplementedError("TODO: S1: core.session.DraftCommandService + core.application.BridgeService (E7)")
    }

    /**
     * Step 7 — builds the bounded `nav_reply`.
     *
     * Stage 1. Depends on E6: `core.session.NavigationPanelBuilder` renders the
     * five-block panel, already bounded to 120 characters per line and 8192
     * bytes in total. The reply body is returned to the caller and is not
     * logged, stored or cached here (D10).
     */
    private fun buildReply(
        frame: VerifiedNavCommandFrame,
        result: CommandResult,
    ): NavReply {
        throw NotImplementedError("TODO: S1: core.session.NavigationPanelBuilder (E6)")
    }

    /**
     * Step 8 — applies idempotency to the reply.
     *
     * Stage 3. A correlation id that has already been answered is not executed
     * a second time; the recorded reply is reused instead. Only the correlation
     * id is retained: the reply body is never stored or cached by this adapter
     * (D10). The authoritative dedupe for a byte-identical retry inside the
     * idempotency window is E8's `CapabilityRegistry`.
     */
    private suspend fun applyIdempotency(
        frame: VerifiedNavCommandFrame,
        reply: NavReply,
    ): NavReplyOutcome {
        throw NotImplementedError("TODO: S3: core.session.CapabilityRegistry exact-retry cache (E8)")
    }

    /**
     * Step 9 — releases the concurrent-delivery claim.
     *
     * Stage 3. Depends on E9: `core.session.ChannelQualificationService` owns
     * the claim registry. This runs on every terminal path, including timeout,
     * cancellation and exception, so a claim is never left held (D8, D12). A
     * claim that was never taken releases nothing.
     */
    private fun releaseClaim(
        claim: ConcurrentDeliveryResult?,
        frame: VerifiedNavCommandFrame,
    ) {
        throw NotImplementedError("TODO: S3: core.session.ChannelQualificationService (E9)")
    }

    /**
     * Step 10 — the local-transport invariant, structurally present.
     *
     * Stage 3. This adapter holds no socket, no relay client and no transport
     * state, so a relay failure cannot reach the local path: the local
     * transport is preserved by the adapter's own shape, not by a runtime
     * check. The body is deliberately empty (parent plan section 15, bullet 10;
     * D11). It is called at the end of [handle] so that the invariant is
     * visible in the orchestration.
     */
    private fun preserveLocalTransport() {
        // Documented invariant, not code: this adapter has no transport
        // dependency at all, so the local path is unaffected by construction.
    }
}

/**
 * One verified `nav_command` frame, as the adapter receives it.
 *
 * The relay module verifies the envelope before the frame arrives: the
 * per-message MAC is checked, the envelope is validated against
 * `relay-envelope.v1.json`, and the replay guard drops duplicates and expired
 * frames. What crosses into this module is therefore already trusted, and the
 * adapter never repeats that work.
 *
 * The type is the core-side projection of `bridge.relay.RelayFrame`: the relay
 * module cannot be imported here, because `bridge/relay` depends on
 * `bridge/core`. Converting one into the other is E3 follow-up work.
 *
 * @property capability The capability the command acts on. It names the
 *   session and the binding through the phone's own capability record.
 * @property command The command name, or null when the frame carries no
 *   command.
 * @property params The command parameters, in URL order.
 * @property commandSeq The command sequence number, when the frame carries one.
 * @property correlationId The correlation identifier. It may be retained for
 *   idempotency; it never identifies the acting party.
 * @property deviceId The device the frame was addressed to, when it carries
 *   one. It is a routing key, not an identity.
 */
data class VerifiedNavCommandFrame(
    val capability: String,
    val command: String?,
    val params: List<NavCommandParam> = emptyList(),
    val commandSeq: Long? = null,
    val correlationId: String,
    val deviceId: String? = null,
)

/**
 * One parameter of a navigation command, in URL order.
 *
 * @property name The parameter name.
 * @property value The parameter value, percent-encoding left as it arrived, so
 *   the phone decodes it exactly once.
 */
data class NavCommandParam(
    val name: String,
    val value: String,
)

/**
 * The `nav_reply` the adapter returns to the relay path.
 *
 * The core-side projection of the `nav_reply` payload: `http_status`, `body`
 * and an optional `error_code`. The relay module encodes it into a `nav_reply`
 * frame.
 *
 * @property httpStatus The status the panel was served with.
 * @property body The plain UTF-8 panel.
 * @property errorCode The catalogue code, for relay metadata only.
 */
data class NavReply(
    val httpStatus: Int,
    val body: String,
    val errorCode: String? = null,
)

/**
 * Why an outcome is a refusal or a failure.
 *
 * @property INVALID_FRAME The frame is not a usable `nav_command`.
 * @property CAPABILITY_REFUSED The capability is unknown, expired, consumed
 *   or mis-bound.
 * @property SESSION_NOT_PAIRED The session is locked, ended or not active.
 * @property POLICY_DENIED The policy engine refused the operation.
 * @property OFFLINE The device is offline; the operation is not queued.
 * @property TIMEOUT The operation ran out of time.
 * @property DUPLICATE_DELIVERY The same capability was already delivered.
 * @property INTERNAL_ERROR The phone could not complete the operation.
 */
enum class NavReplyReason {
    INVALID_FRAME,
    CAPABILITY_REFUSED,
    SESSION_NOT_PAIRED,
    POLICY_DENIED,
    OFFLINE,
    TIMEOUT,
    DUPLICATE_DELIVERY,
    INTERNAL_ERROR,
}

/**
 * The outcome of handling one navigation command.
 *
 * A refusal and a failure are different things: a refusal is the phone saying
 * no, and a failure is the phone not being able to say anything. Conflating
 * them hides bugs, so they are separate subtypes.
 */
sealed interface NavReplyOutcome {

    /** The reply the relay path carries back. */
    val reply: NavReply

    /**
     * The command was carried out and a reply was produced.
     *
     * @property reply The bounded reply.
     */
    data class Forwarded(override val reply: NavReply) : NavReplyOutcome

    /**
     * The phone refused the command.
     *
     * @property reply The bounded refusal reply.
     * @property reason Why it was refused.
     */
    data class Refused(
        override val reply: NavReply,
        val reason: NavReplyReason,
    ) : NavReplyOutcome

    /**
     * The phone could not carry the command out.
     *
     * @property reply The bounded error reply.
     * @property reason Why it failed.
     */
    data class Failed(
        override val reply: NavReply,
        val reason: NavReplyReason,
    ) : NavReplyOutcome
}