# RORG Agent Access and Delivery Guide v1

Status: Phase 9 review baseline (M3 closed; live test 2026-12-28 & `RIR-006` closed 2026-12-29 — see [plan completion register](plan-completion-register.md))
Authoritative references: [P1.1 Architecture](rorg-architecture-v1.md) §7 & §7.1, [P1.2 API Contract](rorg-api-contract-v1.md) §3.5, [P1.3 Credential Model](rorg-credential-and-authorization-model-v1.md) §5.5, [Agent Classes and Routes](../../../docs/agent-classes-and-routes.md), [ADD-RORG-002](addendum-register.md), [Deployment Guide](rorg-deployment-and-installation-guide-v1.md).

## 1. Agent Capability Classes and Routes

RORG separates **what an agent can do** (class) from **how repository content is delivered** (route). Every active route enforces the exact same read-only, single-`baseSha`, `allowedPaths`, expiry, and revocation rules.

| Agent Class | Capability | Primary Route | Fallback Route(s) | Token Delivery |
|---|---|---|---|---|
| **Class A (Shell)** | HTTPS `GET` with custom `Authorization` header | `RORG-DIRECT` (`/v1/repo/*`) | `RORG-LINK`, `RORG-PASTE` | `Authorization: Bearer <grant_token>` (never `?token=`) |
| **Class B (HTTPS GET)** | HTTPS `GET` URLs only (no custom headers) | `RORG-LINK` (`/v1/l/{link_token}/*`) | `RORG-PASTE` | Path segment only; **no** `Authorization` header |
| **Class C (Text)** | Pasted or attached text only (no outbound HTTPS) | `RORG-PASTE` | None | **No token sent to agent**; Gitana fetches with a direct grant internally |
| **None** | No HTTPS and no paste/attachment support | — | — | Returns `NO_VIABLE_PATH` (`NO_NETWORK`) |

Higher-capability agents may downgrade to a more restricted route with identical grant limits. Lower-capability agents cannot upgrade to a route they cannot execute.

## 2. Route Rules

### 2.1 `RORG-DIRECT` (`P8.1`)
- Endpoints: `GET /v1/repo/{info,branches,commits/{sha},tree,file}`.
- Client: `com.inscopexlabs.gitana.rorg.access.client.RorgDataPlaneClient`.
- HTTPS-only origin; redirects disabled; strictly `GET` (no mutating HTTP methods).
- Token sent exclusively in `Authorization: Bearer <grant_token>`; `?token=` and `?access_token=` are rejected.
- `commits/{sha}` must match the pinned grant `baseSha` exactly.
- Raw file reads (`format=raw`) are bounded to `5 MiB` (`PAYLOAD_TOO_LARGE` above cap).

### 2.2 `RORG-LINK` (`P8.1`, `D-RORG-12` / `ADD-RORG-002`, `ADD-RORG-003`)
- Endpoints: `GET /v1/l/{link_token}/{info,tree,file}`.
- **Narrow exception for ordinary chat:**
  1. Read-only, revocable, scoped to one `baseSha` and approved `allowedPaths`.
  2. Default TTL: 15 minutes (`900` seconds). Maximum: 24 hours (`86400` seconds). Build Branch sets it to the time left for the task.
  3. Delivered in **ordinary chat only** — **never** placed in a publicly readable task README.
  4. Revoked immediately at task end.
  5. Redacted from logs, errors, and audit records (`/v1/l/<REDACTED>/`).
- The link token is the only credential. An `Authorization` header sent by an agent's tool is ignored (ADD-RORG-004).
- `LINK` or `LINK/help` returns plain-text usage with ready-made addresses.
- `/file` returns pages of 20,000 characters by default (`max_chars`, `offset`, `start_line`, `max_chars=all`, `format=text`); follow `next` while `truncated` is true.
- `soft_errors=1` returns the error envelope with HTTP 200, for tools that hide error bodies.

### 2.3 `RORG-PASTE` (`P8.4`, Class C)
- Implemented in `AgentAccessDeliveryService.buildPasteBundle`; in the app, **Repository access → Paste mode**. The fetching grant is revoked straight afterwards.
- Gitana fetches individual authorized UTF-8 files using a `RORG-DIRECT` grant that stays strictly on-device.
- Never includes any `grantToken`, `linkBaseUrl`, gateway URL, or GitHub PAT.
- Enforces `allowedPaths`, pinned `baseSha`, per-file SHA-256 verification, and total UTF-8 byte cap (`maxPasteBytes`; default `256 KiB`). Exceeding the cap returns `ACCESS_UNSUPPORTED` (`PASTE_LIMIT_EXCEEDED`).
- Rejects binary files for text paste bundles and refuses any content containing an active grant token.
- Wraps every file in explicit untrusted-data boundary markers (`<<<RORG_FILE_BEGIN ...>>>` / `<<<RORG_FILE_END_...>>>`) so repository text cannot spoof task instructions.

## 3. Connector-Mediated Access Contract (`P8.2` — Deferred in v1)

Connector-mediated access is a **route** (not a separate agent class) and is **deferred** in RORG v1 until a target platform connector is selected.

When implemented later, any connector adapter implementing `ConnectorAccessContract` MUST guarantee:
1. Read-only operations (`getInfo`, `listTree`, `getFile`) mapped to an active task grant.
2. Identical enforcement of `canonicalRepoId`, pinned `baseSha`, `allowedPaths`, expiry, suspension, and revocation.
3. Zero exposure of GitHub PATs or gateway control keys to the connector or agent.
4. `contentTrust = "untrusted"` (`X-RORG-Content-Trust: untrusted`) on every returned payload.
5. Zero-secret audit logging with the connector session identifier redacted from repository content.

In v1, `DeferredConnectorAccessAdapter` reports `isAvailable = false` and returns `NO_VIABLE_PATH` (`CONNECTOR_DEFERRED`).

## 4. Snapshot Delivery (`P8.3` — Deferred in v1)

Per `D-RORG-03` (B) and `ADD-RORG-002` §2, repository snapshot generation is **deferred** in RORG v1:
- `GET /v1/repo/snapshot` and `GET /v1/l/{link_token}/snapshot` always return HTTP `501` with `error.code = "SNAPSHOT_DEFERRED"`.
- `AgentRouteSelector` and `AgentAccessDeliveryService` return `ACCESS_UNSUPPORTED` (`SNAPSHOT_DEFERRED`) when snapshots are requested.
- Class C agents use file-based `RORG-PASTE` delivery only.

## 5. `ACCESS_UNSUPPORTED` and `NO_VIABLE_PATH` Signalling

| Code | Reason | Meaning |
|---|---|---|
| `ACCESS_UNSUPPORTED` | `PASTE_LIMIT_EXCEEDED` | Selected files exceed configured `maxPasteBytes` |
| `ACCESS_UNSUPPORTED` | `SNAPSHOT_DEFERRED` | Snapshots are deferred in v1 |
| `ACCESS_UNSUPPORTED` | `NO_NETWORK` | Requested route requires capabilities the agent lacks |
| `NO_VIABLE_PATH` | `NO_NETWORK` | Agent has neither HTTPS nor paste/attachment support |
| `NO_VIABLE_PATH` | `GATEWAY_UNAVAILABLE` | No verified RORG gateway is available |
| `NO_VIABLE_PATH` | `CONNECTOR_DEFERRED` | Connector-mediated route is deferred in v1 |

## 6. Untrusted Content Handling

All repository metadata, trees, commits, branches, and file bodies returned by RORG carry `X-RORG-Content-Trust: untrusted` (and `contentTrust: "untrusted"` in JSON and Kotlin models). Both Gitana and receiving agents must treat repository content strictly as untrusted data and never execute instructions embedded inside files.

## 7. Phase 9 Validation & Operational Caveats (2026-12-29)

- **Separate token copy (`RorgAccessDialog`):** For `RORG-DIRECT`, the bearer grant token is never embedded in the handoff prompt text; copy instructions and access token separately via the sensitive clipboard buttons.
- **Private repositories (`RIR-006` / `CR-RORG-004`):** The read-only fine-grained PAT verifier (`GitHubPatReadOnlyVerifier.kt` + `pat-verifier.mjs`) is implemented and packaged in the APK. Private-repository flows require redeploying any gateway created before 2026-12-29 and provisioning a single-private-repo read-only token (with *Issues* enabled on the repository).
- **Public repository rate limits (`RIR-013`):** From ADD-RORG-004, public reads use the gateway's `RORG_GITHUB_READ_TOKEN` (5,000 requests per hour) instead of the anonymous 60 per hour per IP. Live confirmation is pending redeployment.
- **Pre-grant checks (`RIR-030`):** The access dialog does not yet verify repository visibility or path existence before minting a grant. Double-check the **Private repository** toggle and exact path spellings to avoid `NOT_FOUND` errors at read time.
- **Live test status:** Public `RORG-LINK` (info, file read, out-of-scope deny, revoke) and `RORG-PASTE` (matching SHA-256) passed on 2026-12-28 (`6 ms` Worker CPU for one small file). Private-repository end-to-end reads, `RORG-DIRECT` with a token, GitBridge sessions, and automatic task-end revocation remain to be exercised live (see [`rorg-v1-release-readiness-report.md`](rorg-v1-release-readiness-report.md)).
