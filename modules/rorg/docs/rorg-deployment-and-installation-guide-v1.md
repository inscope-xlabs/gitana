# RORG Deployment and Installation Guide v1

**Deliverable:** P9.3 ([`plan-completion-register.md`](plan-completion-register.md))  
**Status:** In review  
**Version:** 1.0.0 · **Date:** 2026-12-29  
**Authoritative references:** [`P1.4 Installation & Provisioning Contract`](rorg-installation-and-provisioning-contract-v1.md), [`modules/rorg/gateway/README.md`](../gateway/README.md), [`CR-RORG-004`](change-request-register.md)

---

## 1. Prerequisites

1. **Cloudflare Free-Tier Account** (`D-RORG-05`):
   - Workers enabled with a `workers.dev` subdomain.
   - D1 SQLite enabled (free tier provides strongly consistent storage required for nonces, grants, and revocation).
2. **Minimal Account-Scoped Cloudflare API Token** (`P1.4` §2.1, `RIR-011`):
   - Create a custom token scoped strictly to your account (never Global API Key; never DNS/Billing/Token Admin):
     - *Account* → *Workers Scripts*: **Edit**
     - *Account* → *D1*: **Edit**
     - *Account* → *Account Settings*: **Read**
3. **GitHub Fine-Grained Personal Access Token (Private Repos Only)** (`D-RORG-02`, `CR-RORG-004`):
   - Public repositories need the gateway read token (section 3.1). It is a Worker Secret, not a per-repository credential.
   - For each private repository, create a **fine-grained** PAT (`github_pat_*`; classic `ghp_*` tokens are rejected):
     - *Repository access*: **Only select repositories** → select **one** private repository.
     - *Permissions*: *Contents*: **Read-only** (leave all write permissions at *No access*; ensure *Issues* are enabled on the repository so the write probe receives an explicit `403` permission refusal instead of `410`).
     - Set a finite expiration date.

> **Important:** The token verifier (`GitHubPatReadOnlyVerifier.kt` + `pat-verifier.mjs`) rejects tokens that list more than one private repository and stops at the first non-refusal among the six deliberately invalid write probes (`CR-RORG-004`).

---

## 2. Automated In-App Installation Flow (Recommended)

Open **Setup → RORG Installation** in Gitana. The `InstallationOrchestrator` runs an 8-step idempotent state machine using the build-packaged bundle under `assets/rorg_gateway/`:

| Step | Action | Verification / Safety |
|---|---|---|
| 1 | Verify packaged bundle | Reads `bundle-manifest.json` (`bundleVersion: "1.0.0"`) and validates per-file + aggregate SHA-256 checksums for all 11 ES modules (incl. `pat-verifier.mjs`) and `migrations/0001_init.sql`. |
| 2 | Validate Cloudflare token & account | Resolves account ID, `workers.dev` subdomain, and existing Worker status. |
| 3 | Provision / reuse D1 database | Finds or creates the configured D1 database and applies `migrations/0001_init.sql`. |
| 4 | Deploy Worker ES modules | Multipart upload of `worker.mjs` + modules with `RORG_DB` binding and `compatibility_date = "2026-12-01"`. **Existing registered Worker:** performs code-only redeploy preserving secrets (`keep_bindings`). **Unregistered existing Worker:** stops hard to prevent clobbering another gateway. |
| 5 | Bind Worker Secrets | Writes `RORG_GATEWAY_ID`, `RORG_KEK_V1`, `RORG_BOOTSTRAP_TOKEN_HASH`, and `RORG_EXPECTED_CF_ACCOUNT_HASH` strictly as **Cloudflare Worker Secrets** (never in `wrangler.toml`, KV, or D1). |
| 6 | Register & verify ownership | Persists generated control key locally in Android Keystore *before* calling `POST /v1/admin/register`, verifies HMAC-signed `201` response, checks `/v1/health` + signed `/v1/admin/identity`, and verifies Cloudflare Worker deployment metadata (`D1` binding + `workers.dev` route). |
| 7 | Optional PAT provisioning | Allows selecting vaulted private-repo PATs to transfer via HMAC-signed `POST /v1/admin/credentials`. Gateway installation still succeeds if a PAT is skipped or refused. |
| 8 | Complete | Gateway appears in **Repository access** picker for Build Branch tasks and GitBridge sessions. |

---

## 3. Required Worker Bindings

| Binding Name | Type | Format / Purpose |
|---|---|---|
| `RORG_DB` | D1 Database | Strongly consistent SQLite database initialized with `migrations/0001_init.sql` |
| `RORG_GATEWAY_ID` | Worker Secret | Immutable `gw_<id>` matched on registration and every grant |
| `RORG_KEK_V1` | Worker Secret | 256-bit base64url AES-256-GCM Key Encryption Key wrapping per-credential DEKs and the control key |
| `RORG_BOOTSTRAP_TOKEN_HASH` | Worker Secret | 64-char lowercase hex SHA-256 of the one-time bootstrap token |
| `RORG_EXPECTED_CF_ACCOUNT_HASH` | Worker Secret | 64-char lowercase hex SHA-256 of the owner's Cloudflare account ID |

---

### 3.1 Gateway GitHub read token (required, ADD-RORG-004)

Set it **before** deploying the new gateway code. The in-app installer does not set it yet, and a code-only redeploy keeps it.

1. In GitHub, create a fine-grained token with **Repository access: Public repositories** (read only) and an expiry date.
2. In the Cloudflare dashboard open the Worker → **Settings** → **Variables and Secrets**, and add a secret named `RORG_GITHUB_READ_TOKEN`. (Or run `wrangler secret put RORG_GITHUB_READ_TOKEN`.)

Do not grant it private repositories; those use their own per-repository credential.

## 4. Redeploying an Existing Gateway (Including `pat-verifier.mjs`)

Any gateway deployed **before** 2026-12-29 does not run the updated `pat-verifier.mjs` until redeployed:

1. Install the updated Gitana APK built with `syncRorgGatewayAssets` (which bundles `src/pat-verifier.mjs`).
2. Open **Setup → RORG Installation** for the existing registered gateway and run **Update / Redeploy**.
3. The orchestrator performs a **code-only redeploy** preserving `RORG_GATEWAY_ID`, `RORG_KEK_V1`, `RORG_BOOTSTRAP_TOKEN_HASH`, `RORG_EXPECTED_CF_ACCOUNT_HASH`, and `RORG_DB` contents. Existing encrypted credentials and registrations remain intact.
4. Provision or re-validate your private-repository PAT (`POST /v1/admin/credentials/{id}/validate`).

> **Note:** `modules/rorg/gateway/README.md` still reflects the pre-`RIR-006` note about the default fail-closed verifier; `src/worker.mjs` now explicitly wires `createGitHubPatVerifier()`.

---

## 5. Credential Lifecycle Operations

- **Provision:** Add the fine-grained PAT in **Setup → Credential Vault** (stored in Android Keystore under `noBackupFilesDir/rorg_vault`), then transfer to the chosen gateway.
- **Rotate (`PUT`):** Replace the PAT for the same `credentialId` and `canonicalRepoId`. The gateway re-runs the 6 write probes and single-repo check, increments `credentialVersion`, and **immediately revokes all grants** bound to earlier versions. Revoked credentials cannot be reactivated via `PUT` (`403 GRANT_REVOKED`); create a new `credentialId` instead.
- **Revoke (`POST .../revoke`):** Nulls `wrapped_dek`, `dek_iv`, `pat_ciphertext`, and `pat_iv` in D1 (tombstone) and revokes all dependent grants. Removing/revoking a PAT from Gitana's Vault revokes it across all associated gateways first (offline gateways queue `REVOCATION_PENDING_SYNC` and retry on reconnect).
- **Remove / Decommission Gateway:** Use **Remove gateway** in **RORG Installation**. Gitana attempts remote revocation of all associated credentials before deleting the local control key (with an explicit warning and optional forced local removal if offline).
- **Manual Cloudflare Cleanup (after removal):**
  1. In the **Cloudflare Dashboard → Workers & Pages**, delete the gateway Worker script.
  2. In **Storage & Databases → D1**, delete the associated `RORG_DB` database.
  3. In **My Profile → API Tokens** (or **Manage Account → Account API Tokens**), delete the installation API token (`RIR-011`).

---

## 6. Failure Recovery & Troubleshooting

| Symptom | Cause | Action |
|---|---|---|
| Registration fails after Worker deploy (`Retry Verification` shown) | Network drop or Cloudflare metadata propagation delay after Step 6 | Tap **Retry Verification**; resumes directly at Step 6 using the saved control key without re-uploading or overwriting secrets (`RIR-014`, `RIR-015`). |
| `409 ALREADY_REGISTERED` on fresh install | Worker already exists without a matching local registration | Stop; verify you did not target an existing gateway. Delete the orphan Worker/D1 in Cloudflare Dashboard before retrying. |
| `403 PAT_VALIDATION_FAILED` (`HTTP 410` on `/issues`) | Issues are disabled on the target private repository | Enable **Issues** in the repository's GitHub settings and retry (`GitHubPatReadOnlyVerifier.kt`). |
| `403 PAT_VALIDATION_FAILED` (lists other private repos) | PAT reaches more than one private repository (`CR-RORG-004`) | Re-scope the fine-grained PAT to **Only select repositories** → the single target private repository. |
| `429 RATE_LIMITED` | GitHub token quota or the 60/min per-grant limit | Wait for `Retry-After`. |
| `503 GATEWAY_TOKEN_UNAVAILABLE` | `RORG_GITHUB_READ_TOKEN` is missing, expired or revoked | Set it again (section 3.1). |
| `404 NOT_FOUND` right after granting access | Wrong visibility toggle or typo in allowed path (`RIR-030`) | Verify **Private repository** toggle matches GitHub visibility and every path spelling exists at the pinned branch head. |
| Free-tier limits | Cloudflare Workers free plan allows `10 ms` CPU and `50` subrequests per request (`RIR-008`) | Snapshots are deferred (`501 SNAPSHOT_DEFERRED`). Fetch individual files (`1 MiB` JSON / `5 MiB` raw cap) and paginated directories (`max 100` entries). |

---

## 7. Local Developer Verification (Without Cloudflare)

Requires Node.js 22+ (zero external npm dependencies):

```bash
node --test modules/rorg/gateway/test/*.test.mjs
./gradlew :rorg:testDebugUnitTest
./gradlew :bbranch:testDebugUnitTest --tests "com.inscopexlabs.gitana.bbranch.rorg.*"
./gradlew :app:testDebugUnitTest --tests "com.inscopexlabs.gitana.gitbridge.rorg.*"
```
