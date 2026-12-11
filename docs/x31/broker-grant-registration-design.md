# Design note: wire broker grant registration into response issuance (Track C)

## Confirmed by search

- No Kotlin code calls `POST /gitana/broker/v1/grant`.
- No code signs a broker write against the deployed relay.
- Local `BrokerPolicy` and `ResponseGrant` in `bbranch/.../v31/credential/` decide writes on-device only.
- `ResponseBranchProvisioner` builds a local `ResponseGrant` at issuance and does not register it with the relay.

## Proposed smallest slice

### Where the grant is registered

At response issuance, inside (or immediately after) the successful path of
`ResponseBranchProvisioner` / the issuance service that produces a
`ResponseGrant`. Registration is a required step of issuance: if it fails,
issuance fails closed and no grant is handed to the agent.

### Which capability authenticates the grant

`POST /gitana/broker/v1/grant` requires `Authorization: Bearer <capability>`
where the capability is registered under `cap:<hash>` for the same `deviceId`
that appears in the grant body.

**Owner decision required:** which capability does the phone use?

Options observed in the architecture:

1. A long-lived device capability provisioned once (alongside the device
   credential) and stored encrypted on the phone.
2. A short-lived capability minted by the relay after the device connects over
   the WebSocket (session-scoped).
3. A capability derived from the device credential (would require a new relay
   rule and is not currently specified).

Until the owner chooses, implementation cannot proceed without inventing an
answer. The interface below is written so any of the three can be injected.

### How the device gets that capability

Depends on the owner decision above. The design requires a
`BrokerCapabilitySource` port that returns the current capability (or fails
closed). Production wiring is left to the chosen option; tests use a double.

### When the relay is offline

Issuance **must fail closed**. There is no fallback to a repository-wide GitHub
token for the agent write path. A transport error, non-2xx response, or missing
capability is a refused issuance; the local grant is not returned to the agent
and no trusted record of a registered grant is written.

### Revocation and expiry

- Expiry is already carried in the grant body (`expires_at`) and enforced by the
  broker and by local `BrokerPolicy`.
- Revocation: when the phone revokes a response credential, it must also call a
  broker revoke path (or rely on expiry). The current Worker grant registry
  supports a `revoked` flag; the minimal slice can leave revoke-as-a-follow-up
  if the owner prefers, but the design note records that issuance without a
  later revoke path leaves grants live until `expires_at`.

### Interface (smallest slice)

```kotlin
interface BrokerGrantRegistrar {
    /**
     * Registers [grant] with the relay. Fails closed on transport or policy error.
     * Must not log the grant secret or the capability.
     */
    suspend fun register(grant: ResponseGrant): Result<Unit>
}

class HttpBrokerGrantRegistrar(
    private val host: String,
    private val capabilitySource: BrokerCapabilitySource,
    private val http: HttpClient,
) : BrokerGrantRegistrar { /* POST /gitana/broker/v1/grant */ }

class RecordingBrokerGrantRegistrar : BrokerGrantRegistrar { /* test double */ }
```

### Tests required by the assignment

1. Request body shape matches `BrokerGrant` in `relay/worker/src/broker.ts`
   (field names and types).
2. A relay failure (non-2xx or transport error) refuses issuance.
3. No secret appears in logs or in the trusted record store.

### Implementation gate

Do **not** implement the HTTP path until the owner answers:

1. Which capability authenticates `POST /grant` (device-long-lived, session, or other)?
2. How is that capability provisioned onto the phone and rotated/revoked?
3. Should issuance still succeed if the grant registry write fails after the
   local branch was already created (compensation / rollback policy)?

