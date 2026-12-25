# RORG Credential and Authorization Model v1

**Deliverable:** P1.3 (`modules/rorg/docs/plan-completion-register.md`)  
**Status:** Draft — awaiting owner acceptance (Phase 1)  
**Version:** 1.0.0-draft · **Date:** 2026-12-25  
**Authoritative plan:** [`modules/rorg/rorg-v1.md`](../rorg-v1.md) (v1.0.0)  
**Governing addenda:** [`ADD-RORG-001`](addendum-register.md), [`ADD-RORG-002`](addendum-register.md)  
**Companion docs:** [`P1.1 Architecture`](rorg-architecture-v1.md) · [`P1.2 API Contract`](rorg-api-contract-v1.md) · [`P1.4 Installation & Provisioning`](rorg-installation-and-provisioning-contract-v1.md)

> **Critical blocker notice (`RIR-006`, `ADD-RORG-001` §4):** Under `D-RORG-10`, PAT transfer **fails closed**. No real GitHub PAT may be accepted for transfer until non-mutating write-permission probes are tested against real read-only and write-capable fine-grained PATs, and the owner formally accepts the documented probe limits.

---

## 1. Separation of Credential Types

RORG strictly distinguishes four credential classes that MUST NEVER share storage namespaces, UI masks, or authorization roles:

| Credential Class | Owner | Stored In | Exposed To | Purpose |
|---|---|---|---|---|
| **Cloudflare API Token** (`D-RORG-06`) | User | Gitana Vault (Cloudflare namespace, Keystore-encrypted) | Gitana Installation/lifecycle UI only (never gateway or agents) | Deploy/verify user-owned RORG Worker |
| **Gateway Control Key / Bootstrap Token** | User / Gitana ↔ Gateway | Gitana Vault (Gateway namespace) & Worker Secret binding | Control Plane HMAC signing only (never agents) | Authenticate Gitana ↔ RORG `/v1/admin/*` |
| **GitHub Fine-Grained PAT** (`D-RORG-02`) | User | Gitana Vault (GitHub namespace) + Gateway encrypted envelope (after gate passes) | GitHub private-repo adapter only (never agents, logs, handoffs, or ordinary APIs) | Read-only access to one specific private GitHub repo |
| **Task Grant Token / Link Token** (`D-RORG-07`, `D-RORG-12`) | Task | Gateway stores **SHA-256 hash only**; caller holds opaque token temporarily | Authorized consumer (`RORG-DIRECT` / `RORG-LINK`) or Gitana (`RORG-PASTE`) | Narrow, short-lived, revocable read-only repo access for one task |

**Invariant:** A gateway-level PAT association makes a credential *available* to that gateway; it NEVER authorizes any task or agent to read that repository without an explicit task grant (`rorg-v1.md` §2).

---

## 2. Credential Record Model (Gitana Vault — Phase 2)

### 2.1 GitHub PAT Record

Each saved GitHub PAT record contains non-sensitive metadata alongside a separate encrypted secret blob:

| Field | Type | Sensitive | Notes |
|---|---|---|---|
| `credentialId` | `string` (`cred_<ulid>`) | No | Immutable identifier; never reused |
| `displayName` | `string` | No | User label (max 64 chars) |
| `provider` | `"github"` | No | Extensible provider tag |
| `canonicalRepoId` | `string` | No | `github:<owner>/<repo>` — **immutable** after creation |
| `tokenType` | `"fine_grained_pat"` | No | Classic PATs rejected (`D-RORG-02`) |
| `githubAccountLogin` | `string` \| null | No | Resolved during validation |
| `permissionScope` | `string[]` | No | Expected: `["contents:read"]` |
| `createdAt` | RFC 3339 | No | Creation timestamp |
| `lastValidatedAt` | RFC 3339 \| null | No | Last GitHub check timestamp |
| `expiresAt` | RFC 3339 \| null | No | When available from user input or response headers |
| `status` | Enum | No | `PENDING_VALIDATION`, `ACTIVE`, `VALIDATION_FAILED`, `EXPIRING_SOON`, `EXPIRED`, `REPLACED`, `REVOKED`, `DELETED` |
| `probeStatus` | Enum | No | `UNVERIFIED`, `PASSED_PROBES`, `FAILED_WRITE_CAPABLE`, `AMBIGUOUS_REFUSED` (`RIR-006`) |
| `replacedById` | `string` \| null | No | Supports rotation history without losing old metadata |
| `ciphertextBlob` | `byte[]` | **Encrypted** | AES-256-GCM encrypted with Android Keystore-protected key; never shown after entry |

Multiple records MAY share the same `canonicalRepoId` to enable safe key rotation and replacement. A credential MUST NOT be reassigned to a different `canonicalRepoId` (delete/revoke and create a new record instead).

### 2.2 Local Encryption Requirements (Android)

- Generate a hardware-backed AES-256-GCM master key in **Android Keystore** (no exportable key material; prefer StrongBox where available with TEE fallback).
- Encrypt each PAT and Cloudflare token individually with a random 96-bit IV and **Additional Authenticated Data (AAD)** binding `namespace | credentialId | canonicalRepoId`.
- Clear in-memory char/byte buffers promptly after encryption/transmission.
- **Zero-exposure rules:** Never show full PAT values after initial entry (at most a non-sensitive confirmation badge, not trailing secret chars if avoidable); never write secrets to `Logcat`, Crashlytics, `SharedPreferences`, unencrypted Room/SQLite columns, Android backup (`allowBackup`), clipboard, task descriptions, or handoff artifacts.

---

## 3. Gateway-Side Credential Storage (Phases 3 & 5)

Per `rorg-v1.md` §Phase 2: *"Cloudflare KV must not be treated as a secret vault."*

### 3.1 Envelope Encryption Design

1. **Key Encryption Key (KEK):** 256-bit random AES-256-GCM key stored strictly in a **Cloudflare Worker Secret** binding (e.g., `RORG_KEK_V1`), separate from database/KV records. Supports `kekVersion` for future rotation.
2. **Data Encryption Key (DEK):** Fresh 256-bit random AES-256-GCM key generated per credential write.
3. **Encryption:**
   - Encrypt PAT UTF-8 bytes with `DEK` + random 96-bit IV, AAD = `gatewayId|credentialId|canonicalRepoId|pat|v1`.
   - Wrap `DEK` with `KEK` + random 96-bit IV, AAD = `gatewayId|credentialId|canonicalRepoId|dek|<kekVersion>`.
4. **Storage:** Store `{ credentialId, canonicalRepoId, kekVersion, wrappedDek, dekIv, patCiphertext, patIv, status, metadata }` in the gateway's `StateStorePort` (prefer strongly consistent Cloudflare D1 on free tier). The plaintext PAT exists only transiently in memory during an authorized GitHub private-repo request.
5. **Erasure on revoke:** Overwrite/delete `wrappedDek` and `patCiphertext` immediately and mark record `REVOKED` (retaining minimal non-sensitive audit tombstone if needed).

### 3.2 Gateway ↔ Credential Association Model

- Each `credentialId` provisioned to a gateway creates a binding `(gatewayId, credentialId) → canonicalRepoId` with state `ACTIVE | VALIDATION_FAILED | REVOKED`.
- Provisioning is **idempotent** by `credentialId`: re-sending the same `credentialId` updates metadata only if `canonicalRepoId` matches; mismatched `canonicalRepoId` returns `409 REPO_MISMATCH`.
- Deleting or revoking a PAT in Gitana prompts/executes remote revocation (`POST /v1/admin/credentials/{id}/revoke`) if connected, and marks local state clearly if the gateway is unreachable (`REVOCATION_PENDING_SYNC` — warns user loudly).

---

## 4. Mandatory Fail-Closed PAT Transfer Gate (`D-RORG-02`, `D-RORG-10`, `ADD-RORG-001`, `RIR-006`)

Because GitHub provides no API to inspect a fine-grained PAT's permission grant, a successful read never proves write access is absent. The gate runs **both** in Gitana (before the PAT leaves the device) **and** independently on RORG (before accepting/storing the PAT).

### 4.1 Gate Stages (All Must Pass)

| Stage | Check | Pass Condition | Fail / Ambiguous Action |
|---|---|---|---|
| **1. Token format** | Reject classic/OAuth/App prefixes (`ghp_`, `gho_`, `ghu_`, `ghs_`, `ghr_`) | Prefix matches fine-grained PAT format (`github_pat_`) | Reject (`CLASSIC_PAT_REJECTED`) |
| **2. Repo access & identity** | `GET /repos/{owner}/{repo}` | `200 OK` and returned `full_name` (lowercased) matches `canonicalRepoId` | Reject (`REPO_MISMATCH` / `PAT_VALIDATION_FAILED`) |
| **3. Read capability** | `GET /repos/{owner}/{repo}/branches?per_page=1` | `200 OK` | Reject (`PAT_VALIDATION_FAILED`) |
| **4. Non-mutating write probes** | Controlled invalid write requests targeting the exact repo (designed so they cannot mutate state even if allowed) | **Explicit permission refusal** (`403` indicating resource not accessible by PAT) for **every** probed write capability | Any `2xx`, `404`, `422` validation error (ambiguous!), `5xx`, timeout, or unexpected status → **Refuse (`AMBIGUOUS_REFUSED` / `FAILED_WRITE_CAPABLE`)** |
| **5. Explicit user attestation** | UI reminds user to create single-repository, `Contents: Read-only`, expiring fine-grained PAT | User acknowledges stated probe limits | Do not proceed |

### 4.2 Documented Limitations (Must Be Accepted by Owner per `RIR-006`)

- GitHub does not officially document whether permission checks precede payload validation on every endpoint.
- Probes can only cover explicitly probed write capabilities; they cannot guarantee absence of unprobed permissions or prove the token does not also grant access to **other** repositories.
- **Gate status:** Until real-token tests validate the exact probe set and the owner accepts these limits, `probeStatus` remains `UNVERIFIED` and live PAT transfer stays **blocked (fail-closed)**.

---

## 5. Task-Scoped Authorization & Grant Model (Phase 6)

### 5.1 Grant Binding Fields

Per `D-RORG-07` and `ADD-RORG-001` §5, **agent/execution identity is removed** from task grant bindings. Holding a valid grant token is sufficient, so every grant MUST be narrow, short-lived, and revocable.

| Field | Binding Rule |
|---|---|
| `grantId` | Unique immutable ID (`gr_<ulid>`) |
| `taskId` | Gitana task ID that requested the grant |
| `gatewayId` | Exact gateway that issued the grant (cross-gateway rejected) |
| `canonicalRepoId` | Exact `github:<owner>/<repo>` |
| `visibility` | `"public"` (no PAT used) or `"private"` (bound to specific `credentialId`) |
| `credentialId` | Bound PAT ID for private repos; `null` for public repos |
| `ref` | Original requested branch/tag reference (informational provenance) |
| `baseSha` | Immutable 40-hex commit SHA enforced on every read |
| `allowedPaths` | Non-empty list of canonical relative path prefixes (or explicit `["*"]`) |
| `permissions` | Fixed `["read"]` — cannot express write/delete/admin |
| `routeMode` | `"direct"` (`RORG-DIRECT`) or `"link"` (`RORG-LINK`) — not interchangeable |
| `tokenHash` | SHA-256 hex digest of the 256-bit opaque token (plaintext never persisted) |
| `createdAt` | Issuance UTC timestamp |
| `expiresAt` | Hard expiry (`direct`: max 24h, default 1h; `link`: **max 15 min / 900s**, `D-RORG-12`) |
| `status` | `ACTIVE`, `SUSPENDED`, `REVOKED`, `EXPIRED` |

### 5.2 Effective Permission Intersection Rule

```text
effective_grant ⊆ gateway_authorization ∩ selected_credential_permissions ∩ task_request
```

No request can expand `allowedPaths`, change `baseSha`, extend `expiresAt`, switch `routeMode`, or switch `credentialId` after issuance. To change scope, revoke the grant and issue a new one.

### 5.3 Credential Selection Rules

1. **Public repository:** Always uses `credentialSelection.mode = "none"` (anonymous GitHub access).
2. **Private repository — explicit:** Uses the exact `credentialId` specified by the task; verifies `credentialId` is `ACTIVE` on the selected `gatewayId` and matches `canonicalRepoId`.
3. **Private repository — inherit:** Allowed **only** if exactly **one** `ACTIVE` credential on `gatewayId` matches `canonicalRepoId`. Zero matches → `403 PAT_VALIDATION_FAILED`; two or more matches → `409 CREDENTIAL_AMBIGUOUS` (no silent guessing).

### 5.4 Grant Lifecycle State Machine

```text
                    +------------+
   mint grant ----> |   ACTIVE   | ---- task end / manual / PAT revoke ----> +---------+
                    +-----+------+                                            | REVOKED |
                      |   ^   |                                               +---------+
              suspend |   |   | TTL elapsed
                      v   |   v
             +-----------+  +---------+
             | SUSPENDED |  | EXPIRED |
             +-----+-----+  +---------+
                   |
        revoke /   |
       TTL elapsed v
               [REVOKED / EXPIRED]
```

| Event | Consequence |
|---|---|
| Task **paused / suspended** | Active grants transition to `SUSPENDED` (all reads return `403 GRANT_SUSPENDED`). |
| Task **resumed** | `SUSPENDED → ACTIVE` only if not expired, not revoked, and bound credential is still `ACTIVE`. |
| Task **completed / cancelled / failed** | All active/suspended grants transition to `REVOKED` immediately (mandatory for `RORG-LINK`, `D-RORG-12`). |
| PAT **replaced / rotated** | Existing grants bound to the old `credentialId` MUST either be revoked (safe default) or explicitly re-bound only by operator policy; **v1 default: revoke grants tied to revoked/replaced credential** so old access cannot linger silently. |
| PAT **revoked** | Gateway immediately revokes all active/suspended grants bound to that `credentialId` and deletes ciphertext. |
| **TTL elapsed** | Checked on every request before GitHub access; lazy status update to `EXPIRED`. |

### 5.5 Class B Link Policy (`D-RORG-12`, `ADD-RORG-002`)

Because Class B agents cannot send HTTP headers, `routeMode: "link"` grants travel inside the GET URL path (`/v1/l/{link_token}/...`). This narrow exception to the Phase 8 bar on bearer tokens in handoff text requires **all** of the following:

- Delivered only in task-specific chat/handoff — **never** in a publicly readable task README, issue, commit message, or shared repository file.
- Strictly read-only (`GET` / `HEAD` only), pinned to a single `baseSha` and minimal `allowedPaths`.
- Maximum lifetime **15 minutes (`900 s`)** — enforced server-side.
- Immediately revoked when the task ends.
- Never logged in gateway audit events, analytics, or Gitana logs (redact `/v1/l/<REDACTED>/`).

---

## 6. Per-Request Authorization Check Order

Every data-plane request MUST pass **in order** before any upstream GitHub call:

1. Verify HTTP method is `GET` or `HEAD` (`405` otherwise).
2. Extract grant/link token from the plane-appropriate location (`Authorization` header for `/v1/repo/*`, path segment for `/v1/l/*`). Never accept tokens from both or from `/v1/repo/*?token=`.
3. Compute `SHA-256(token)` and look up grant record (constant-time digest comparison).
4. Verify `grant.gatewayId == this.gatewayId` and `grant.routeMode` matches the endpoint prefix.
5. Verify `grant.status == ACTIVE` and `now < grant.expiresAt`.
6. If `grant.visibility == private`, verify bound `credentialId` exists on this gateway, matches `grant.canonicalRepoId`, and has `status == ACTIVE`.
7. Validate canonical path (or `baseSha` exact match) against `grant.allowedPaths` / `grant.baseSha`.
8. Check rate limit budget.
9. Emit structured audit event metadata (excluding token/PAT/file body) and invoke read-only GitHub adapter.

---

## 7. Structured Audit Event Schema (Zero-Secret)

Every grant creation, suspension, resumption, revocation, credential lifecycle action, failed auth check, and data-plane retrieval emits:

```json
{
  "timestamp": "2026-12-25T12:05:12Z",
  "requestId": "req_01j91...",
  "gatewayId": "gw_01j8w...",
  "eventType": "data.file.read",
  "outcome": "allow",
  "httpStatus": 200,
  "taskId": "task_01j8z...",
  "grantId": "gr_01j90...",
  "credentialId": "cred_01j8x...",
  "canonicalRepoId": "github:inscopexlabs/gitana",
  "baseSha": "7f9960135d0108d4baa778fa38fdc174de702597",
  "path": "modules/rorg/README.md",
  "routeMode": "direct",
  "errorCode": null
}
```

**Prohibited fields in audit logs:** `pat`, `token`, `grantToken`, `linkToken`, `authorization`, `cookie`, `wrappedDek`, `kek`, `cloudflareToken`, file contents.
