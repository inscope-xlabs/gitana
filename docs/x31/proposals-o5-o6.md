# Proposals for approval: navigation frames (O5) and per-message MAC (O6)

**Status: DRAFT, NOT APPROVED (29 November 2026).** Nothing here is part of a specification or schema until the owner
approves it. The frame type names `nav_command` and `nav_reply` are already decided (`RTB-D22`). E1, E3 and E4 stay
blocked on this document.

## O5. Navigation payload fields

The envelope is `relay-envelope.v1.json`. Both types require `correlation_id` and `payload`, carry no
`principal_assertion`, and keep the 300 second maximum expiry. Unknown payload fields are rejected.

### `nav_command` (relay to phone)

| Field | Type | Rule |
|---|---|---|
| `t` | string | The capability, `cap_` plus 22 base64url characters. Forwarded because the phone's record is authoritative. Never logged or stored by the relay |
| `cmd` | string, optional | `new`, `set`, `append`, `replace`, `unset`, `preview`, `show`, `commit`, `cancel` or `status`. Absent means a read of the capability base, which consumes nothing |
| `params` | array of `{name, value}` | The command's parameters in URL order, percent-encoding left as received so the phone decodes exactly once. Empty if none |
| `seq` | integer, optional | The command sequence number from the URL. Required with `cmd`, absent without it. Separate from the envelope `seq` |

Parameters and order follow XGN-28 section 3: `new(op)`, `set(field, value)`, `append(field, enc?, data)`,
`replace(part, enc?, data)`, `unset(field)`, `show(field, page)`, `commit(hash)`; `preview`, `cancel` and `status` take
none. `batch` is not provided. The relay checks form only. The 900 character URL limit applies before forwarding, so it
limits data per command well below the 2 KB ceiling.

### `nav_reply` (phone to relay)

| Field | Type | Rule |
|---|---|---|
| `http_status` | integer | 200 for a processed command, 4xx for a refusal, 503 where the phone cannot serve it |
| `body` | string | Plain UTF-8 panel with the five blocks `STATE`, `TASK`, `DRAFT`, `LAST`, `COMMANDS`; at most 8192 bytes |
| `error_code` | string, optional | A catalog code, for relay metadata only. The relay never rewrites the body |

The relay returns the body as `text/plain; charset=utf-8` with `no-store` headers, then drops it.

**Consequence to approve:** the 8192 byte panel limit (XGN-10 section 9) is not among the limits approved under Q17.
Adopting it means `read_file` results are returned to the agent in pages.

## O6. Per-message MAC

### What it does and does not do

It authenticates each frame between the phone and the device's Durable Object, on top of TLS. It detects frames injected
or altered by anything that lacks the connection key. It does **not** protect against the relay itself, a relay
administrator or deployed Worker code, all of which can compute it. It is not end-to-end protection.

### Definition

| Item | Proposal |
|---|---|
| Device credential | 32 random bytes, base64url without padding, sent in the `Authorization` header on upgrade |
| Nonces | 32 random bytes each. The phone sends `Gitana-Device-Nonce` on the upgrade request. The relay returns `relay_nonce` in `session_hello` |
| Key derivation | HKDF-SHA-256. Input key: the decoded credential. Salt: device nonce followed by relay nonce. Info: `gitana-relay-mac/v1`, a zero byte, `device_id`, a zero byte, `session_id`. Output: 64 bytes |
| Directions | First 32 bytes: phone to relay. Last 32 bytes: relay to phone. A frame is never accepted under the other direction's key |
| Algorithm | HMAC-SHA-256, full 32 byte tag, constant-time comparison |
| Covered data | The exact UTF-8 bytes of the whole envelope as sent. No re-serialization or canonicalization |
| Wire form | One text message: base64url tag (43 characters), `.`, envelope JSON. The size limit includes the prefix. The envelope schema is unchanged |
| First frame | `session_hello` from the relay. The phone reads `session_id` and `relay_nonce` from it, derives the keys, then verifies its tag before accepting anything |
| Replay | Relay to phone: envelope `seq` and the 64 window. Phone to relay: its own strictly increasing `seq` |
| Key lifetime | One WebSocket connection. Discarded on close; new nonces and keys on reconnect |
| Hibernation | The Durable Object keeps the keys in the socket attachment so they survive hibernation. This amends relay §8, which limits attachments to metadata |
| Heartbeat | WebSocket protocol ping and pong only, which carry no MAC. No application `ping` or `pong` frames |
| Failure | Missing, malformed or wrong tag, or replayed `seq`: do not process the frame, send no error detail, close the socket with code 4401, record a metadata-only event, reconnect with backoff. Requests sent but unconfirmed become `OUTCOME_UNKNOWN` |
| Tests | Shared test vectors run by both the Kotlin and TypeScript implementations: derivation, valid tag, altered byte, wrong direction, replay |

**Review:** required before production (`RTB-D23`).

**Alternative:** `RTB-D23` could be revisited to defer the MAC for the proof of concept (Q24 option B), given its
limited protection under the trusted-relay profile. The approved decision stands unless the owner changes it.
