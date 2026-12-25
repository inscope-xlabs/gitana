# RORG Installation and Provisioning Contract v1

**Deliverable:** P1.4 (`modules/rorg/docs/plan-completion-register.md`)  
**Status:** Accepted — Phase 1 baseline (owner accepted 2026-12-25)  
**Version:** 1.0.0 · **Date:** 2026-12-25  
**Authoritative plan:** [`modules/rorg/rorg-v1.md`](../rorg-v1.md) (v1.0.0)  
**Governing addenda:** [`ADD-RORG-001`](addendum-register.md), [`ADD-RORG-002`](addendum-register.md)  
**Companion docs:** [`P1.1 Architecture`](rorg-architecture-v1.md) · [`P1.2 API Contract`](rorg-api-contract-v1.md) · [`P1.3 Credential & Auth Model`](rorg-credential-and-authorization-model-v1.md)

> **Scope notice:** Accepted Phase 1 contract baseline for Phases 4 and 5 (`D-RORG-01` A, `2026-12-25`). Defines minimum Cloudflare token permissions and revoke semantics (`RIR-011`) and the PAT transfer protocol (`RIR-004`). `RIR-004` remains `Open` until implementation tests exist; live PAT transfer remains blocked until `RIR-006` closes.

---

## 1. Purpose and Module Boundary

The **RORG Installation Module** provides a guided, in-app experience allowing each Gitana user to deploy, register, verify, and provision credentials to their own Cloudflare Workers RORG gateway without copying code, creating infrastructure manually, or editing deployment files.

Boundaries:
- **Does:** Manage Cloudflare connection credentials (`D-RORG-06`), deploy the packaged Worker, execute registration, orchestrate PAT selection and post-provision add/update/revoke (`D-RORG-08`, `D-RORG-09`), verify gateway health and ownership.
- **Does NOT:** Become a general Cloudflare account dashboard (`D-RORG-09`), permanently own GitHub PATs (owned by Credential Vault), or expose Cloudflare/GitHub credentials to agents.

---

## 2. Cloudflare Credentials: Minimum Permissions & Lifecycle (`D-RORG-06`, `RIR-011`)

### 2.1 Minimum Scoped Cloudflare API Token

Users connect their Cloudflare account using a **user-created, account-scoped API Token** (never the Global API Key).

| Permission Scope | Level | Why Needed |
|---|---|---|
| Account → Workers Scripts | **Edit** | Upload/update the RORG Worker script and Worker Secrets in the user's account |
| Account → D1 (or KV, if fallback) | **Edit** | Create/bind the gateway's strongly consistent state store on the free tier (`D-RORG-05`) |
| Account → Account Settings | **Read** | Verify account ID, eligibility, and `workers.dev` subdomain prerequisites |
| User → User Details *(optional)* | **Read** | Display account confirmation during setup (never required for deployment) |

**Explicitly excluded permissions (must NOT be requested):** Billing, DNS, Zone Settings, SSL/Certificates, Account Members, API Tokens Edit, Access/Zero Trust, R2 (unless user explicitly opts into non-free components in a future version).

### 2.2 Storage & Lifecycle Actions (`D-RORG-06`, `RIR-011`)

- Stored in Android Keystore-protected vault under a dedicated `cloudflare` namespace, completely isolated from GitHub PATs.
- Supported UI actions: **Add**, **Test** (verifies token against Cloudflare read endpoints and account scope), **Update / Replace**, and **Revoke**.
- **Revoke semantics (`RIR-011`, owner chose Direction A):**
  1. Delete Gitana's locally stored encrypted copy of the Cloudflare API token immediately.
  2. Clear any in-memory session token references.
  3. Set local connection record status to `REVOKED_LOCAL` (deployed gateways continue running independently).
  4. Display clear user instructions and a link pointing the user to the **Cloudflare Dashboard → My Profile → API Tokens** to invalidate the token at Cloudflare. Gitana does **not** request API-Token-Edit permission to delete it remotely.

---

## 3. Installation & Deployment State Machine (Phase 4)

Every installation step is **idempotent and safely resumable** after transient network or API failures:

```text
1. CONNECT_ACCOUNT      Validate Cloudflare token + fetch account ID / workers.dev subdomain
        |
        v
2. CHECK_PREREQUISITES  Verify Workers free-tier availability & name uniqueness
        |
        v
3. GENERATE_SECRETS     On device (CSPRNG):
                        - gatewayId (gw_<ulid>)
                        - kek_v1 (256-bit AES-GCM key)
                        - bootstrapToken (256-bit one-time registration token)
                        - controlKey (256-bit HMAC signing key + controlKeyId)
        |
        v
4. DEPLOY_RESOURCES     Via Cloudflare API:
                        - Provision/bind D1 database (or chosen free-tier store) & schema
                        - Upload RORG Worker bundle (pinned release version + checksum)
                        - Set Worker Secrets: RORG_GATEWAY_ID, RORG_KEK_V1,
                          RORG_BOOTSTRAP_TOKEN_HASH, RORG_EXPECTED_CF_ACCOUNT_HASH
        |
        v
5. REGISTER_GATEWAY     Execute authenticated registration handshake (Section 4)
        |
        v
6. VERIFY_INSTALLATION  Call /v1/health + signed /v1/admin/identity; confirm
                        gatewayId, version, account hash, and default-deny private gate
        |
        v
7. OPTIONAL_PAT_PROVISION   Transfer selected pre-validated PATs (Section 5)
                            (Skipped safely if user only uses public repos or adds later)
        |
        v
8. COMPLETE             Persist non-sensitive GatewayRegistration record in Gitana
                        (zero bootstrap tokens, zero KEKs retained in ordinary state)
```

**Failure & retry rule:** If step 4 or 5 fails partway, preserve the `installationAttemptId` and retry idempotently without minting duplicate gateways or leaving orphaned secrets. If registration fails, offer **"Retry Registration"** or **"Rotate Bootstrap & Re-register"**.

**Key-hygiene note:** `kek_v1` is uploaded strictly as a Cloudflare Worker Secret binding during step 4 and is **discarded from Android memory immediately after upload confirmation** (never stored in Gitana preferences, backups, or Credential Vault). Loss of a Worker's `kek_v1` only requires re-provisioning PATs from Gitana's Credential Vault (where the user's source PATs remain encrypted).

---

## 4. Authenticated Gateway Registration & Ownership Verification

### 4.1 Registration Handshake (`POST /v1/admin/register`)

1. Gitana calls `POST https://<gateway-url>/v1/admin/register` over TLS 1.2+ with:
   - Header: `Authorization: Bearer <bootstrapToken>` (one-time token whose SHA-256 hash was deployed as a Worker Secret).
   - Body:
     ```json
     {
       "gatewayId": "gw_01j8w...",
       "controlKeyId": "ck_01j8w...",
       "controlKeyMaterial": "<base64url-256bit-hmac-key>",
       "clientLabel": "Gitana Android",
       "registrationNonce": "<base64url-128bit>"
     }
     ```
2. Gateway validates:
   - Gateway is **not** already registered (`409 ALREADY_REGISTERED`).
   - `gatewayId` matches `RORG_GATEWAY_ID` Worker Secret.
   - `SHA-256(bootstrapToken)` matches `RORG_BOOTSTRAP_TOKEN_HASH` (constant-time).
3. Gateway persists `(controlKeyId, wrappedControlKey)` encrypted under `RORG_KEK_V1` in `StateStorePort`, sets `registered = true`, and permanently **disables** `/v1/admin/register` (bootstrap token becomes unusable even if replayed).
4. Gateway returns `201 Created` signed with the **newly registered** `controlKey` (format in `P1.2` §2.2) so Gitana verifies both sides hold the same key.

### 4.2 Ownership Verification

To demonstrate the deployed gateway belongs to the user's Cloudflare account:
- During step 4, Gitana writes `RORG_EXPECTED_CF_ACCOUNT_HASH = SHA-256(cloudflareAccountId)` as a Worker Secret.
- During step 6, Gitana fetches Worker deployment metadata from Cloudflare API **and** calls signed `GET /v1/admin/identity` on the gateway, verifying:
  - Worker script URL matches Cloudflare API output for the connected account.
  - `identity.gatewayId == expected gatewayId`.
  - `identity.cloudflareAccountHash == expected SHA-256(cloudflareAccountId)`.
  - `identity.snapshotsSupported == false` (confirms v1 contract compliance).

---

## 5. Secure PAT Transfer Protocol (`RIR-004`, `D-RORG-08`, `D-RORG-09`, `D-RORG-10`)

Transfers occur both during optional step 7 of installation **and** later as an explicit **"Add credential to this gateway"** action (`D-RORG-08`).

### 5.1 Pre-Conditions (Fail-Closed)

Gitana MUST refuse to initiate transfer unless:
1. Local PAT record has `tokenType == "fine_grained_pat"` (`D-RORG-02`).
2. Local fail-closed validation gate (`P1.3` §4) passed — `probeStatus == "PASSED_PROBES"` (blocked until `RIR-006` tests pass and owner accepts probe limits).
3. Gateway is `REGISTERED` and reachable over TLS 1.2+ with valid certificate chain (reject self-signed/HTTP).
4. `canonicalRepoId` is explicitly confirmed in UI.

### 5.2 Transfer Request (`POST /v1/admin/credentials`)

Authenticated with Control-Plane HMAC-SHA256 signature (`P1.2` §2.1) — **defense in depth on top of TLS 1.2+**:

```json
{
  "credentialId": "cred_01j8x...",
  "canonicalRepoId": "github:inscopexlabs/gitana",
  "displayName": "gitana-ro",
  "tokenType": "fine_grained_pat",
  "patValue": "github_pat_...",
  "expectedPermissions": ["contents:read"],
  "expiresAt": "2027-03-01T00:00:00Z",
  "transferId": "tx_01j92..."
}
```

*(Optional hardening for future revision: HPKE / ECDH payload encryption inside HMAC-signed envelope if gateway-specific asymmetric transport keys are added; baseline v1 mandates TLS 1.2+ with certificate validation + HMAC-SHA256 authentication + timestamp/nonce replay defense + zero intermediary proxies.)*

### 5.3 Gateway Handling (Independent Re-Validation)

1. Verify HMAC signature, timestamp skew (`≤ ±300 s`), and unique nonce (reject replays).
2. Verify `tokenType == "fine_grained_pat"` and reject classic PAT prefixes (`400 CLASSIC_PAT_REJECTED`).
3. Verify identity and idempotency (`P1.3` §3.2): a repeated `transferId` returns the original result; an existing `credentialId` with a new `transferId` returns `409 CREDENTIAL_EXISTS`, or `409 REPO_MISMATCH` if the repository differs.
4. **Independently execute** the fail-closed validation gate (`P1.3` §4) directly from the gateway to GitHub (`GET` repo/branches + non-mutating write probes). If failed or ambiguous → discard `patValue` from memory and return `403 PAT_VALIDATION_FAILED`.
5. Envelope-encrypt `patValue` with fresh DEK wrapped by `RORG_KEK_V1` (`P1.3` §3.1) and persist.
6. Emit credential-free audit event (`credential.provisioned`) and return `201 Created` with non-sensitive metadata only (never echo `patValue`).

### 5.4 Post-Provision Update & Revoke (`D-RORG-09`)

- **Update / Replace (`PUT /v1/admin/credentials/{credentialId}`):** Same transfer checks and HMAC signing. Rejects changing `canonicalRepoId` (`409 REPO_MISMATCH`). On success, increments `credentialVersion` and revokes all grants bound to earlier versions. A failed check leaves the old token and version in place.
- **Revoke (`POST /v1/admin/credentials/{credentialId}/revoke`):** Erases encrypted envelope on gateway, revokes all dependent grants immediately, returns updated tombstone metadata. Also remind the user to revoke the PAT in GitHub Settings if they wish to invalidate it at GitHub.
- **Partial/offline handling:** If a gateway is unreachable during revoke, mark local association `REVOCATION_PENDING_SYNC`, display a warning banner, prevent new grants using that credential, and retry on next connectivity.

---

## 6. Installation Configuration Model & Gateway Registration Record

Persisted in Gitana (non-sensitive only):

| Field | Example | Notes |
|---|---|---|
| `gatewayId` | `gw_01j8w...` | Globally unique immutable ID |
| `displayName` | `"Personal CF Gateway"` | User label for multi-gateway selection (`D-RORG-04`) |
| `baseUrl` | `"https://rorg-abc.workers.dev"` | Normalized HTTPS origin |
| `hostingProvider` | `"cloudflare_workers"` | Initial target |
| `cloudflareAccountId` | `"<account-id>"` | Non-secret account reference |
| `cloudflareCredentialId` | `"cf_01j8v..."` | Link to Vault record (nullable after local revoke) |
| `controlKeyId` | `"ck_01j8w..."` | Key ID (actual HMAC key lives in Keystore vault) |
| `gatewayVersion` | `"1.0.0"` | Reported by `/v1/admin/identity` |
| `status` | `REGISTERED \| UNREACHABLE \| ERROR \| DECOMMISSIONED` | Updated by health/verify checks |
| `provisionedCredentials` | `[{ credentialId, canonicalRepoId, status, syncedAt }]` | Metadata only; zero secrets |
| `lastVerifiedAt` | RFC 3339 | Last successful signed identity check |

---

## 7. Retry, Recovery, and Redeployment Rules

- **Worker code upgrade / redeploy:** Preserves `RORG_KEK_V1`, `RORG_GATEWAY_ID`, and `StateStorePort` bindings so existing provisioned PATs and active grants remain intact without re-registration.
- **Control key rotation:** Future-compatible via `controlKeyId` — new key provisioned before retiring old key.
- **Decommission:** Revokes all known grants/credentials (best-effort if online), removes local registration record, and guides the user to delete the Worker in Cloudflare Dashboard.
