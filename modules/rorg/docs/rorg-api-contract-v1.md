# RORG API Contract v1

**Deliverable:** P1.2 (`modules/rorg/docs/plan-completion-register.md`)  
**Status:** Accepted — Phase 1 baseline (owner accepted 2026-12-25)  
**Version:** 1.0.0 · **Date:** 2026-12-25  
**Authoritative plan:** [`modules/rorg/rorg-v1.md`](../rorg-v1.md) (v1.0.0)  
**Governing addenda:** [`ADD-RORG-001`](addendum-register.md), [`ADD-RORG-002`](addendum-register.md)  
**Companion docs:** [`P1.1 Architecture`](rorg-architecture-v1.md) · [`P1.3 Credential & Auth Model`](rorg-credential-and-authorization-model-v1.md) · [`P1.4 Installation & Provisioning`](rorg-installation-and-provisioning-contract-v1.md)

> **Scope notice:** Accepted Phase 1 binding API contract (`D-RORG-01` A, `2026-12-25`). No endpoints described here are claimed to be implemented or tested. Snapshots are **deferred from v1** (`D-RORG-03` B, `ADD-RORG-002`).

---

## 1. Transport, Base Path, and Common Conventions

- **Protocol:** HTTPS only (TLS 1.2 minimum; TLS 1.3 preferred). Plain HTTP requests MUST be rejected or refused before reaching handlers.
- **Base URL:** User-owned gateway URL (e.g., `https://<worker-subdomain>.workers.dev`). All routes are prefixed with `/v1`.
- **Content type:** `application/json; charset=utf-8` for metadata, control, and error responses. Raw file downloads return `application/octet-stream` or detected safe media type with forced download/neutralization headers (never rendered as active HTML/SVG).
- **Encoding & IDs:** UTF-8 everywhere; timestamps in RFC 3339 UTC (`2026-12-25T12:00:00Z`); commit SHAs lowercase 40-hex; canonical repo IDs `github:<owner>/<repo>`.
- **Standard security & trust headers on every response:**
  - `Cache-Control: no-store`
  - `Referrer-Policy: no-referrer`
  - `X-Content-Type-Options: nosniff`
  - `X-RORG-Request-Id: <uuid>`
  - `X-RORG-Content-Trust: untrusted` (mandatory on all repository content responses)

---

## 2. Authentication Planes

RORG strictly separates three authentication planes (`RIR-003`, `RIR-007`, `D-RORG-07`, `D-RORG-12`):

| Plane | Caller | Endpoint Prefix | Auth Mechanism |
|---|---|---|---|
| **Unauthenticated liveness** | Any (health probe) | `/v1/health` | None. Returns minimal status only — no repo names, credential IDs, or owner IDs. |
| **Control & Provisioning Plane** | Gitana Android app | `/v1/admin/*` | HMAC-SHA256 signed request using gateway control key (`X-RORG-Key-Id`, `X-RORG-Timestamp`, `X-RORG-Nonce`, `X-RORG-Signature`). Bootstrap uses one-time registration token on `/v1/admin/register` only. |
| **Data Plane — `RORG-DIRECT`** | Class A agents & Gitana client | `/v1/repo/*` | `Authorization: Bearer <grant_token>` (`rorg_g_<base64url-256bit>`). |
| **Data Plane — `RORG-LINK`** | Class B agents (`D-RORG-12`, `ADD-RORG-002`) | `/v1/l/<link_token>/*` | Read-only GET-only opaque token in URL path. **Max TTL 900 s (15 min)**, single `baseSha`, approved paths only, revoked on task end. |

**Default-deny rule (`RIR-009`):** Every `/v1/repo/*` and `/v1/l/*` endpoint rejects missing, malformed, expired, suspended, or revoked grants with `401` / `403`, for both public and private repositories (`rorg-v1.md` §Phase 6). Admin tokens are **not** valid on data-plane endpoints and grant tokens are **not** valid on `/v1/admin/*`.

### 2.1 Control-Plane Signature Format

Canonical string to sign (newline-delimited UTF-8):

```text
<HTTP_METHOD>\n
<PATH_WITH_SORTED_QUERY>\n
<X-RORG-Timestamp>\n
<X-RORG-Nonce>\n
<LOWERCASE_HEX_SHA256_OF_RAW_BODY>
```

- `X-RORG-Timestamp`: Unix epoch seconds; server rejects skew `> ±300 s`.
- `X-RORG-Nonce`: Unique 128-bit random base64url string; server rejects replays within the 10-minute replay window.
- `X-RORG-Signature`: `v1=<lowercase-hex-hmac-sha256>`.
- Comparison MUST be constant-time.

### 2.2 Registration Response Signature

The `201 Created` reply to `/v1/admin/register` is signed with the newly registered control key. The request body carries a `registrationNonce` (128-bit random, base64url). The response carries `X-RORG-Key-Id`, `X-RORG-Timestamp` (epoch seconds) and `X-RORG-Signature: v1=<lowercase-hex-hmac-sha256>` over this newline-delimited UTF-8 string:

```text
RORG-RESPONSE-V1
201
/v1/admin/register
<X-RORG-Timestamp>
<registrationNonce>
<LOWERCASE_HEX_SHA256_OF_RAW_RESPONSE_BODY>
```

The response body includes `gatewayId` and `controlKeyId`. Gitana rejects the registration if the signature (compared in constant time), key ID, gateway ID or timestamp (`±300 s`) does not match.

---

## 3. Endpoint Inventory

### 3.1 Liveness & Identity

| Method | Path | Plane | Purpose |
|---|---|---|---|
| `GET` | `/v1/health` | Public | Returns `{ "status": "ok", "apiVersion": "v1", "snapshotsSupported": false }`. No sensitive metadata. |
| `GET` | `/v1/admin/identity` | Control | Returns `gatewayId`, `apiVersion`, `cloudflareAccountHash`, `keyVersion`, `controlKeyId`, `capabilities`, `serverTime`. |

### 3.2 Registration & Credential Provisioning (Control Plane)

Detailed protocol in [`P1.4`](rorg-installation-and-provisioning-contract-v1.md) and [`P1.3`](rorg-credential-and-authorization-model-v1.md).

| Method | Path | Plane | Purpose |
|---|---|---|---|
| `POST` | `/v1/admin/register` | Bootstrap | One-time registration handshake; binds `gatewayId` & Gitana control public/signing key; invalidates bootstrap token. |
| `POST` | `/v1/admin/credentials` | Control | Add a repository-specific fine-grained PAT (`D-RORG-08`); gateway runs independent fail-closed check (`D-RORG-10`, `RIR-006`) before storing encrypted envelope. |
| `GET` | `/v1/admin/credentials` | Control | List non-sensitive metadata for provisioned credentials (paginated; **never** returns PAT values or prefixes). |
| `PUT` | `/v1/admin/credentials/{credentialId}` | Control | Replace/rotate PAT material for the **same** `canonicalRepoId` only (`D-RORG-09`). Increments `credentialVersion` and revokes all grants bound to earlier versions. Rejects repo change with `409 REPO_MISMATCH`. |
| `POST` | `/v1/admin/credentials/{credentialId}/validate` | Control | Re-run reachability and read-only probe checks; updates validation metadata/status. |
| `POST` | `/v1/admin/credentials/{credentialId}/revoke` | Control | Mark credential `REVOKED`, erase ciphertext envelope, and revoke dependent active grants. |

### 3.3 Repository Validation & Metadata (Control Plane — pre-grant setup)

Used by Gitana modules when creating a task to resolve a branch/tag to an immutable `baseSha` before minting a grant.

| Method | Path | Plane | Purpose |
|---|---|---|---|
| `POST` | `/v1/admin/repos/validate` | Control | Validate `canonicalRepoId` reachability, visibility (`public`/`private`), and optional `credentialId` eligibility. |
| `GET` | `/v1/admin/repos/{owner}/{repo}/branches` | Control | Paginated branch list with current tip `commitSha` (`credentialId` optional for public repos). |
| `GET` | `/v1/admin/repos/{owner}/{repo}/commits/{ref}` | Control | Resolve branch, tag, or SHA to immutable `commitSha`, timestamp, and parent SHAs. |

### 3.4 Task Grants (Control Plane)

No `agentIdentity` field is included or accepted as a binding (`D-RORG-07`).

| Method | Path | Plane | Purpose |
|---|---|---|---|
| `POST` | `/v1/admin/grants` | Control | Create a task-scoped grant. Returns `grantId`, `routeMode` (`direct` \| `link`), `grantToken` (shown **once**), `expiresAt`, and effective scope. |
| `GET` | `/v1/admin/grants` | Control | List grant metadata filtered by `taskId` / `status` (paginated; never returns `grantToken`). |
| `GET` | `/v1/admin/grants/{grantId}` | Control | Fetch metadata and status of a single grant. |
| `POST` | `/v1/admin/grants/{grantId}/validate` | Control | Verify whether a grant is currently `ACTIVE` (does not return token). |
| `POST` | `/v1/admin/grants/{grantId}/suspend` | Control | Temporarily set `ACTIVE → SUSPENDED`; data-plane reads fail with `403 GRANT_SUSPENDED`. |
| `POST` | `/v1/admin/grants/{grantId}/resume` | Control | Set `SUSPENDED → ACTIVE` if not expired/revoked and underlying credential remains `ACTIVE`. |
| `POST` | `/v1/admin/grants/{grantId}/revoke` | Control | Permanently transition grant to `REVOKED` (idempotent). |

### 3.5 Repository Content Retrieval (Data Plane — Read-Only)

All endpoints accept **only** `GET` and `HEAD` (plus `OPTIONS` if CORS is explicitly enabled). `POST`, `PUT`, `PATCH`, `DELETE` return `405 Method Not Allowed`.

#### `RORG-DIRECT` (Class A & Gitana client — Bearer header)

| Method | Path | Purpose |
|---|---|---|
| `GET` | `/v1/repo/info` | Effective grant scope (`canonicalRepoId`, `ref`, `baseSha`, `allowedPaths`, `expiresAt`, `routeMode`). |
| `GET` | `/v1/repo/branches` | Returns branch metadata restricted to the grant's repository (read-only; indicates `baseSha` is pinned). |
| `GET` | `/v1/repo/commits/{sha}` | Commit metadata for the pinned commit only; returns `403 SHA_MISMATCH` unless `{sha}` equals the grant `baseSha`. Ancestors are not readable in v1. |
| `GET` | `/v1/repo/tree` | Paginated directory listing (`?path=&cursor=&limit=`) at pinned `baseSha`, filtered to `allowedPaths`. |
| `GET` | `/v1/repo/file` | Retrieve single file (`?path=<canonical-path>&format=raw\|json`) at pinned `baseSha`. |
| `GET` | `/v1/repo/snapshot` | **Deferred in v1 (`D-RORG-03` B).** Always returns `501 Not Implemented` (`SNAPSHOT_DEFERRED`). |

#### `RORG-LINK` (Class B — `D-RORG-12`, `ADD-RORG-002`, URL token, GET/HEAD only)

Mirrors read-only file/tree/info endpoints under `/v1/l/{link_token}/`:

- `GET /v1/l/{link_token}/info`
- `GET /v1/l/{link_token}/tree?path=<dir>&cursor=<c>&limit=<n>`
- `GET /v1/l/{link_token}/file?path=<canonical-path>&format=raw|json`
- `GET /v1/l/{link_token}/snapshot` → `501 SNAPSHOT_DEFERRED`

Restrictions enforced on `/v1/l/*`:
- Rejects any grant whose `routeMode != "link"` (`403 ROUTE_MISMATCH`).
- Rejects any grant whose original TTL exceeded `86400 s` or whose `expiresAt` has passed.
- Returns `Content-Disposition: attachment` for `format=raw` and strips dangerous rendering headers.
- Ignores any `Authorization` header (ADD-RORG-004).
- Returns link URLs (`next`, `help`) only to the holder of the link; never writes `{link_token}` to audit logs.

Added by ADD-RORG-004:
- `GET /v1/l/{link_token}` and `/help` (also `/v1/repo/help`): plain-text usage.
- `/file`: `format=json|text|raw`; `max_chars` (500–200000, or `all`), `offset`, `start_line`. Link reads are paged at 20000 characters by default; direct reads only when a paging option is given. Paged responses add `offset`, `totalChars`, `startLine`, `endLine`, `totalLines`, `nextOffset`, `next`; `sha256` is of the whole file. Paging serves files up to 5 MiB.
- A folder requested through `/file` on a link returns its listing (`type: "directory"`).
- `soft_errors=1` returns errors with HTTP 200 and `error.details.httpStatus`.
- New codes: `503 GATEWAY_TOKEN_UNAVAILABLE`, `500 INTERNAL_ERROR`.

---

## 4. Key Request / Response Schemas

### 4.1 Create Grant Request (`POST /v1/admin/grants`)

```json
{
  "taskId": "task_01j8z...",
  "repository": {
    "provider": "github",
    "owner": "inscopexlabs",
    "repo": "gitana"
  },
  "visibility": "private",
  "credentialSelection": {
    "mode": "explicit",
    "credentialId": "cred_01j8x..."
  },
  "ref": "refs/heads/main",
  "baseSha": "7f9960135d0108d4baa778fa38fdc174de702597",
  "allowedPaths": ["modules/rorg", "docs/agent-classes-and-routes.md"],
  "routeMode": "direct",
  "ttlSeconds": 3600
}
```

Validation rules:
- `credentialSelection.mode` is `"none"` (public repo only), `"explicit"` (requires `credentialId`), or `"inherit"` (succeeds **only** if exactly one active eligible credential matches `canonicalRepoId`; otherwise `409 CREDENTIAL_AMBIGUOUS`).
- Reject unknown fields (strict JSON parsing; reject duplicate keys).
- For `routeMode: "link"`, `ttlSeconds` MUST be `1..900` (default `900`). For `routeMode: "direct"`, `ttlSeconds` MUST be `1..86400` (recommended default `3600`).
- `allowedPaths` MUST be non-empty and canonical; explicit `["*"]` required to allow full-repository read.
- `permissions` is implicitly `["read"]`; passing any write/admin permission fails with `400 WRITE_NOT_PERMITTED`.

### 4.2 Create Grant Response (`201 Created`)

```json
{
  "grantId": "gr_01j90...",
  "gatewayId": "gw_01j8w...",
  "taskId": "task_01j8z...",
  "canonicalRepoId": "github:inscopexlabs/gitana",
  "baseSha": "7f9960135d0108d4baa778fa38fdc174de702597",
  "allowedPaths": ["modules/rorg", "docs/agent-classes-and-routes.md"],
  "permissions": ["read"],
  "routeMode": "direct",
  "status": "active",
  "createdAt": "2026-12-25T12:00:00Z",
  "expiresAt": "2026-12-25T13:00:00Z",
  "grantToken": "rorg_g_<shown-once-only>",
  "linkBaseUrl": null
}
```

For `routeMode: "link"`, `grantToken` is omitted and `linkBaseUrl` contains `https://<gateway>/v1/l/<link_token>` (shown **once**; handle strictly per `ADD-RORG-002`).

### 4.3 File Retrieval Response (`format=json`)

```json
{
  "canonicalRepoId": "github:inscopexlabs/gitana",
  "baseSha": "7f9960135d0108d4baa778fa38fdc174de702597",
  "path": "modules/rorg/README.md",
  "blobSha": "abc123...",
  "sizeBytes": 9739,
  "encoding": "utf-8",
  "content": "...",
  "sha256": "<hex-sha256-of-bytes>",
  "truncated": false,
  "contentTrust": "untrusted"
}
```

Binary files or files requested with `format=raw` return the byte stream directly with `X-RORG-Blob-SHA`, `X-RORG-Base-SHA`, and `Content-Disposition: attachment`. `X-RORG-Blob-SHA` is the Git blob object ID, known from file metadata before streaming starts; clients verify integrity by computing the Git blob hash of the received bytes. The gateway does not buffer a raw file to hash it.

### 4.4 Directory Listing Response (`GET /v1/repo/tree`)

```json
{
  "canonicalRepoId": "github:inscopexlabs/gitana",
  "baseSha": "7f9960135d0108d4baa778fa38fdc174de702597",
  "path": "modules/rorg",
  "entries": [
    { "name": "README.md", "path": "modules/rorg/README.md", "type": "file", "sizeBytes": 9739, "sha": "..." },
    { "name": "docs", "path": "modules/rorg/docs", "type": "dir", "sizeBytes": null, "sha": "..." }
  ],
  "nextCursor": null,
  "truncated": false,
  "contentTrust": "untrusted"
}
```

Only entries permitted by `allowedPaths` (or ancestor directories leading to an allowed prefix, marked `"type": "dir"` without leaking sibling names) are returned.

---

## 5. Error Envelope and Status Codes

All errors return:

```json
{
  "error": {
    "code": "PATH_FORBIDDEN",
    "message": "Requested path is outside the grant's permitted scope.",
    "requestId": "req_01j91...",
    "retryable": false,
    "details": {}
  }
}
```

Never include PAT values, grant tokens, link tokens, raw stack traces, or unredacted upstream GitHub payloads in `message` or `details`.

| HTTP | Code | Meaning | Retryable |
|---|---|---|---|
| `400` | `INVALID_REQUEST` | Malformed JSON, duplicate keys, unknown fields, invalid SHA/repo/path | No |
| `400` | `WRITE_NOT_PERMITTED` | Request attempted to declare or invoke write permissions | No |
| `400` | `CLASSIC_PAT_REJECTED` | Classic/non-fine-grained PAT supplied (`D-RORG-02`) | No |
| `401` | `AUTH_MISSING` / `GRANT_MISSING` | Missing control signature or data-plane grant token | No |
| `401` | `AUTH_INVALID` / `GRANT_INVALID` | Signature/token mismatch, replay nonce, or expired timestamp | No |
| `403` | `GRANT_EXPIRED` | Grant TTL elapsed | No |
| `403` | `GRANT_REVOKED` | Grant or underlying credential was revoked | No |
| `403` | `GRANT_SUSPENDED` | Grant temporarily suspended | Maybe (after resume) |
| `403` | `ROUTE_MISMATCH` | `direct` token used on `/v1/l/*` or `link` token used on `/v1/repo/*` | No |
| `403` | `PATH_FORBIDDEN` | Path outside `allowedPaths` or failed traversal check | No |
| `403` | `SHA_MISMATCH` | Requested SHA differs from pinned `baseSha` | No |
| `403` | `REPO_MISMATCH` | Credential or grant does not match target `canonicalRepoId` | No |
| `403` | `PAT_VALIDATION_FAILED` | Transfer gate refused token (failed or ambiguous read-only check, `D-RORG-10`) | No |
| `404` | `NOT_FOUND` | Repository/commit/file not found (avoid leaking private existence to unauthorized callers) | No |
| `405` | `METHOD_NOT_ALLOWED` | Disallowed HTTP method (e.g., mutation on data plane) | No |
| `409` | `CREDENTIAL_AMBIGUOUS` | Multiple eligible credentials exist for `inherit` mode | No |
| `409` | `CREDENTIAL_EXISTS` | `POST` used with an existing `credentialId`; use `PUT` to replace the token | No |
| `409` | `ALREADY_REGISTERED` | `/v1/admin/register` invoked on an already-registered gateway | No |
| `413` | `PAYLOAD_TOO_LARGE` | Request or upstream file exceeds configured cap | No |
| `429` | `RATE_LIMITED` | Gateway or upstream GitHub rate limit exceeded (include `Retry-After`) | Yes |
| `501` | `SNAPSHOT_DEFERRED` | Snapshot endpoint called while deferred (`D-RORG-03` B) | No |
| `502` | `UPSTREAM_ERROR` | GitHub returned unexpected error | Maybe |
| `504` | `UPSTREAM_TIMEOUT` | GitHub request timed out | Yes |

---

## 6. Pagination, Payload, Rate, and Timeout Limits (v1 Baseline)

| Limit | Default / Cap | Notes |
|---|---|---|
| Control-plane request body | Max **64 KiB** | Reject larger bodies with `413` |
| Directory listing page size | Default **50**, max **100** | Opaque cursor pagination; bounded per request |
| Single file size (`format=json`) | Max **1 MiB** (UTF-8) | Larger files return `413` with guidance to use `format=raw` or narrow task |
| Single file size (`format=raw`) | Max **5 MiB** | Streamed pass-through to respect Workers free-tier limits |
| Upstream GitHub timeout | **10 s** connect/read timeout | Fail with `504 UPSTREAM_TIMEOUT` |
| Per-grant data-plane rate limit | **60 req/min** (burst 20) | Configurable per gateway; protects GitHub quota |
| Per-gateway admin rate limit | **30 req/min** | Protects provisioning/probe endpoints |
| Snapshot endpoint | **Disabled (`501`)** | Deferred per `D-RORG-03` B / `ADD-RORG-002` |
| Free-tier subrequest target | **≤ 3 GitHub subrequests** per call | Aligns with 50-subrequest free-tier ceiling (`RIR-008`, pending prototype) |

---

## 7. GitHub Upstream Read-Only Allowlist

The GitHub provider adapter is restricted to these `GET` endpoints only (no other methods or paths permitted in code):

- `GET /repos/{owner}/{repo}` (metadata & visibility)
- `GET /repos/{owner}/{repo}/branches` (paginated branch list)
- `GET /repos/{owner}/{repo}/commits/{ref}` (ref → immutable SHA resolution)
- `GET /repos/{owner}/{repo}/contents/{path}?ref={baseSha}` (file/dir metadata & small files)
- `GET /repos/{owner}/{repo}/git/trees/{sha}` (non-recursive by default; used for bounded directory listings)
- `GET /repos/{owner}/{repo}/git/blobs/{blob_sha}` (raw/large single-file retrieval)

*Credential validator, `CR-RORG-004`:* it may also send `GET /user/repos` to check repository scope.

*Exception for Phase 2/5 PAT validation gate only (`RIR-006`):* Non-mutating write-permission probe requests (the candidate set in `P1.3` §4.2, usable only once tested and approved) are strictly isolated inside the credential validator service and MUST NEVER be callable from data-plane or GitHub content-adapter code.
