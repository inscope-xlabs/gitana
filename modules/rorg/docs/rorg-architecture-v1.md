# RORG Architecture Specification v1

**Deliverable:** P1.1 (`modules/rorg/docs/plan-completion-register.md`)  
**Status:** Accepted — Phase 1 baseline (owner accepted 2026-12-25)  
**Version:** 1.0.0 · **Date:** 2026-12-25  
**Authoritative plan:** [`modules/rorg/rorg-v1.md`](../rorg-v1.md) (v1.0.0)  
**Governing addenda:** [`ADD-RORG-001`](addendum-register.md), [`ADD-RORG-002`](addendum-register.md)  
**Related terms:** [`docs/agent-classes-and-routes.md`](../../../docs/agent-classes-and-routes.md)

> **Scope notice:** Accepted Phase 1 binding baseline (`D-RORG-01` A, `2026-12-25`). Acceptance closes the Phase 1 specification deliverable; it does not claim any component is implemented, deployed, or tested. Open implementation and verification items (`RIR-003`, `RIR-004`, `RIR-006`, `RIR-008`, `RIR-009`, `RIR-012`, `RIR-013`) remain tracked in [`issues-register.md`](issues-register.md).

---

## 1. Purpose and Guiding Principles

Repository Operations Gateway (**RORG**) is a user-provisioned, independently deployed Gitana infrastructure component that provides controlled, **read-only** access to GitHub repositories (both public and private) for Gitana modules and authorized agents.

Architectural principles:

1. **User-owned deployments:** Each Gitana user deploys one or more RORG gateways into their own Cloudflare account (`D-RORG-04` A). There is no centrally hosted Gitana gateway.
2. **Free-tier baseline:** All v1 base features operate on the Cloudflare Workers free tier (`D-RORG-05`, `ADD-RORG-001`). Non-free components may only be used when the user explicitly enables them.
3. **Read-only by construction:** RORG contains no repository write, commit, push, branch-creation, or pull-request capability.
4. **Repository-visibility agnostic:** Public and private repositories use the same API contract and task grant model. Public repositories use unauthenticated GitHub access by default.
5. **Strict credential separation:** A GitHub PAT is a provider credential, never an agent credential. Agents never receive a GitHub PAT or Cloudflare credential.
6. **Fail-closed defaults:** Ambiguous credential validation refuses transfer (`D-RORG-10`). Private repository access without a valid task grant is refused from Phase 3 onward (`RIR-009`).
7. **Capability class vs. route separation:** Agent capability classes (`A`, `B`, `C`) are independent from transport routes (`RORG-DIRECT`, `RORG-LINK`, `RORG-PASTE`) (`D-RORG-11`).
8. **Independence from Trusted Relay:** RORG and Trusted Relay are separate infrastructure components with separate trust boundaries, credentials, and lifecycles.

---

## 2. Responsibilities and Explicit Non-Responsibilities

### 2.1 RORG Responsibilities

| Layer | Responsibilities |
|---|---|
| **Gitana Credential Vault** (Android) | Store encrypted repository-specific fine-grained GitHub PATs and Cloudflare API tokens locally using Android Keystore; run pre-transfer validation gates; track non-sensitive metadata and lifecycle state (`add`, `test`, `update`, `replace`, `revoke`, `delete`). |
| **RORG Installation Module** (Android) | Connect user's Cloudflare account; validate prerequisites; deploy RORG gateway into the user's account; collect initial provisioning selections; register gateway identity with Gitana; run post-install verification. Does **not** permanently own credentials. |
| **RORG Gateway** (User Cloudflare Worker) | Enforce control-plane authentication; store provisioned PATs encrypted via envelope encryption; validate and enforce task-scoped read-only grants; resolve refs to immutable commit SHAs; enforce canonical path restrictions; fetch public (unauthenticated) or private (PAT) content from GitHub; enforce size, pagination, rate, and timeout bounds; emit credential-free structured audit events. |
| **Gitana Consumers** (Build Branch, GitBridge, future modules) | Discover/select a registered gateway (`D-RORG-04`); request narrow task grants; format handoff instructions for the target agent class/route; mediate `RORG-PASTE` retrieval for Class C agents; handle unavailable gateways, expired grants, and revoked credentials gracefully. |

### 2.2 Explicit Non-Responsibilities (v1 Out of Scope)

RORG v1 is **not**:

- A GitHub write proxy, editor, commit/push service, branch creator, or pull-request creator.
- A repository snapshot builder, packager, or archive-delivery service (**deferred** per `D-RORG-03` B, `CR-RORG-002`, `ADD-RORG-002`).
- A general-purpose Cloudflare account administration console or monitoring/analytics dashboard (`D-RORG-09`).
- A replacement for Gitana Build Branch, GitBridge, or Trusted Relay.
- A general agent-management subsystem or identity provider (`D-RORG-07`).
- A multi-provider VCS abstraction (GitHub only in v1; provider field kept canonical for future extensibility).
- A centralized Gitana-operated gateway service.

---

## 3. Three-Layer System Architecture

```text
+-------------------------------------------------------------------+
| Layer 1: Gitana Android Application (User Device)                 |
|                                                                   |
|  [Credential Vault]     [RORG Installation]     [Build Branch /   |
|  - GitHub PATs (RO)     - Cloudflare setup       GitBridge]       |
|  - Cloudflare token     - Deploy & register     - Shared RORG     |
|  - Keystore keys        - Post-install test       client          |
|  - Transfer gate        - Add/update/revoke     - Task grant req  |
|    (fail-closed)          PAT UX                - Handoff builder |
+--------------------+---------------+------------------+-----------+
                     |               |                  |
    Control Plane    |  Cloudflare   |  Control Plane   |  Data Plane
    (Signed HTTPS)   |  API (TLS)    |  (Signed HTTPS)  |  (RORG-PASTE
                     v               v                  |   relay)
+-------------------------------------------------------------------+
| Layer 2: User-Owned RORG Gateway (Cloudflare Workers, Free Tier)  |
|                                                                   |
|  [API Router & Limits]  ->  [Auth & Grant Gate (default-deny)]    |
|  [Control Plane API]    ->  [Envelope Credential Store + KEK]     |
|  [Audit Logger]         ->  [Deployment Adapter (CF Workers)]     |
|  [GitHub Read-Only Provider Adapter (GET allowlist only)]         |
+------------------------------------+------------------------------+
                                     |  HTTPS GET only
                                     |  Public: anonymous
                                     |  Private: decrypted PAT
                                     v
                        +-------------------------+
                        | GitHub REST API         |
                        | (Read-only endpoints)   |
                        +-------------------------+

Layer 3: Agent Execution Environment
- Class A (Shell):      RORG-DIRECT (Bearer grant header over HTTPS)
- Class B (HTTPS GET):  RORG-LINK (<=15 min read-only URL, D-RORG-12)
- Class C (Text):       RORG-PASTE (Gitana fetches & pastes/attaches)
- Never receives GitHub PATs or Cloudflare tokens.
```

---

## 4. Component Boundaries and Adapter Isolation

### 4.1 Hosting Independence

Although Cloudflare Workers is the initial target, gateway business logic is isolated from hosting-specific bindings behind narrow port interfaces:

| Port Interface | Purpose | Cloudflare Workers v1 Adapter |
|---|---|---|
| `ClockPort` | Monotonic/UTC time for TTL, replay window, audit timestamps | `Date.now()` |
| `CryptoPort` | AES-256-GCM, HMAC-SHA256, SHA-256, CSPRNG | Web Crypto API (`crypto.subtle`) |
| `SecretKeyPort` | Read versioned KEK and bootstrap token | Worker Secret bindings (never KV/D1) |
| `StateStorePort` | Persist encrypted PAT envelopes, grants, revocations, nonces, audit metadata | Strongly consistent store preferred (e.g., Cloudflare D1 free tier); KV only if revocation consistency limitations are accepted and documented |
| `ProviderPort` | Read-only repository metadata, refs, commits, trees, and file blobs | GitHub REST API `GET`-only adapter |
| `RateLimitPort` | Per-gateway and per-grant request throttling | Store-backed window counter / Worker limiter adapter |

### 4.2 Module Dependency Rules

- The RORG Installation module may read credential selections from the Credential Vault to orchestrate provisioning, but MUST NOT persist raw PATs or Cloudflare tokens itself (`rorg-v1.md` §5).
- Build Branch and GitBridge interact exclusively through a shared **Gitana RORG Client** implementing the API contract (`P1.2`). They have no knowledge of Cloudflare Workers internals or gateway encryption format.
- Existing GitHub write and patch-delivery flows in Build Branch remain completely outside RORG.

---

## 5. Multi-Gateway Architecture (`D-RORG-04` A)

A user may deploy and register multiple independent RORG gateways (for example, one per organization or risk domain).

- Each gateway has a globally unique, immutable `gatewayId` (UUIDv4 or `gw_<random>` generated at registration).
- Each registered gateway stores its own `baseUrl`, `gatewayId`, `cloudflareAccountId`, `controlKeyId`, `status`, and list of provisioned `credentialId → canonicalRepoId` associations (metadata only).
- Keys, grants, PAT envelopes, and revocation records are **strictly isolated per gateway**. A grant issued by Gateway A MUST fail validation on Gateway B.
- Tasks that require repository access MUST explicitly select a `gatewayId` (no silent fallback across gateways when ambiguity exists).

---

## 6. Canonical Data Conventions

### 6.1 Canonical Repository Identity

Every repository reference across Gitana, RORG APIs, credentials, grants, and audit events uses:

- `provider`: `"github"` (lowercase ASCII; only `"github"` accepted in v1).
- `owner`: normalized lowercase GitHub owner/org login (`^[a-z0-9](?:[a-z0-9-]{0,37}[a-z0-9])?$`).
- `repo`: normalized lowercase GitHub repository name (`^[a-z0-9._-]{1,100}$`; reject `.`, `..`, leading/trailing spaces, slashes, `\`, `%`).
- `canonicalId`: `github:<owner>/<repo>`.
- `visibility`: `"public" | "private" | "unknown"` (informational; never assumed private).

### 6.2 Immutable Commit-SHA Pinning

- Mutable references (`refs/heads/*`, `refs/tags/*`, branch names) are resolved via metadata endpoints to an exact 40-character lowercase hexadecimal commit SHA (`^[0-9a-f]{40}$`).
- Task grants and content retrieval endpoints **require** an exact `baseSha`. Content reads MUST NOT float to a moving branch HEAD after a grant is issued.

### 6.3 Canonical Path Normalization

All path inputs (in grants and file/directory requests) are normalized and validated identically by both Gitana and RORG:

1. Reject raw or URL-decoded `%2f`, `%5c`, `\`, null bytes (`\u0000`), control characters (`< 0x20`), leading `/`, and trailing `/`.
2. Split on `/`; reject empty segments, `.`, and `..`.
3. Enforce maximum path length (`1024` bytes UTF-8) and max segment depth (`32`).
4. Match against grant `allowedPaths` using strict segment-boundary prefix matching (e.g., `allowedPaths: ["src"]` matches `src/App.kt`, NOT `src-old/App.kt`).

---

## 7. Agent Capability Classes, Routes, and Retrieval Matrix (`D-RORG-03`, `D-RORG-11`, `D-RORG-12`, `RIR-005`, `RIR-010`)

Settling the retrieval-method matrix here resolves Phase 7/8 ordering (`RIR-010`) and documents the `RIR-005` fallback matrix.

| Agent Class | Capability | Proposed RORG Route | Grant Transport | V1 Status | Limitations / Fallback |
|---|---|---|---|---|---|
| **Class A** (Shell) | Shell, Git, curl / HTTPS client | `RORG-DIRECT` | `Authorization: Bearer <grant_token>` header | In scope (v1) | If outbound HTTPS is blocked, may fall back to `RORG-LINK` or `RORG-PASTE` with identical limits (`agent-classes-and-routes.md` §5 #1). |
| **Class B** (HTTPS GET) | Open HTTPS GET links; no custom headers | `RORG-LINK` | Short-lived read-only GET link (`D-RORG-12`, `ADD-RORG-002`) | In scope (v1) | Max **15 minutes** TTL; pinned to one `baseSha` and approved paths; revoked at task end; never in public task README. Falls back to `RORG-PASTE` if link opening fails. |
| **Class C** (Text) | Text input/output and attachments; no network | `RORG-PASTE` | No token sent to agent; Gitana fetches under a grant and pastes/attaches files | In scope (v1, file-based only) | **Snapshots deferred** (`D-RORG-03` B). Individual authorized files only within context/attachment size caps. |
| **Connector-mediated** | Platform-approved HTTP tool | Treated as a route (not a class) | Defined per connector when chosen | Deferred | Use `RORG-DIRECT`, `RORG-LINK`, or `RORG-PASTE` until a connector is selected. |
| **No network & no attachment/paste** | None | None | N/A | Unsupported | Explicitly signal `ACCESS_UNSUPPORTED` (`NO_VIABLE_PATH`) in task/handoff UI; do not silently omit repository context or downgrade security. |

### 7.1 `NO_VIABLE_PATH` Signalling

When no supported route can deliver required repository files for a task (for example, an environment without network access, without attachment/paste capacity, or where required files exceed paste limits while snapshots are deferred), Gitana MUST surface an explicit status code `ACCESS_UNSUPPORTED` with reason (`NO_NETWORK`, `PASTE_LIMIT_EXCEEDED`, `SNAPSHOT_DEFERRED`, or `GATEWAY_UNAVAILABLE`) so the operator can choose another agent class, narrow `allowedPaths`, or supply preloaded context manually.

---

## 8. Free-Tier Execution Budget (`D-RORG-05`, `RIR-008`)

Cloudflare Workers free plan enforces **10 ms CPU time** and **50 subrequests per incoming request** (cited in `issues-register.md`, `RIR-008`).

Design constraints derived for v1:

- **One GitHub subrequest per file read** whenever possible (plus optional bounded metadata lookups).
- **No recursive tree-to-blob fan-out or archive zipping** inside a single Worker request (snapshots are deferred per `D-RORG-03` B).
- **Paginated directory listings** (default 50 entries, max 100 entries per page).
- **Streaming / pass-through file bodies** to stay within CPU and memory budgets.
- **Verification note:** `RIR-008` remains `Open` until a Phase 3 prototype confirms that v1 single-file, directory, ref-resolution, and auth flows execute comfortably within free-tier limits.
- **Anonymous GitHub rate-limit risk (`RIR-013`):** Public-repository reads are unauthenticated by default and share GitHub's 60 requests/hour per IP allowance across Cloudflare Workers egress IPs. This remains `Open` until measured from a deployed Worker; if limiting impacts public reads, an optional user-supplied read-only token for public repositories is permitted (`rorg-v1.md` §2).

---

## 9. Cross-Phase Contract Alignment

| Deliverable | Primary Contract Owned |
|---|---|
| `P1.1` Architecture (this doc) | System layers, responsibilities, non-goals, multi-gateway isolation, canonical IDs, class/route fallback matrix, free-tier budget |
| `P1.2` [`rorg-api-contract-v1.md`](rorg-api-contract-v1.md) | Endpoints, auth headers/URLs, schemas, error codes, pagination, payload/rate/timeout limits, `501 SNAPSHOT_DEFERRED` |
| `P1.3` [`rorg-credential-and-authorization-model-v1.md`](rorg-credential-and-authorization-model-v1.md) | Credential records, `credentialVersion`, vault & envelope encryption, fail-closed PAT gate & repo-scope tests (`RIR-006`), grant bindings (no agent identity), lifecycle & revocation |
| `P1.4` [`rorg-installation-and-provisioning-contract-v1.md`](rorg-installation-and-provisioning-contract-v1.md) | Cloudflare token min scopes & revoke (`RIR-011`), deploy & bootstrap flow, signed registration handshake, PAT transfer protocol (`RIR-004`), post-provision add/update/revoke (`D-RORG-08`/`09`) |
| `P1.5` [`rorg-threat-model-v1.md`](rorg-threat-model-v1.md) | Trust boundaries, STRIDE threat matrix, mitigations, residual risks (`RIR-006`–`009`, `RIR-013`), security acceptance test plan |
