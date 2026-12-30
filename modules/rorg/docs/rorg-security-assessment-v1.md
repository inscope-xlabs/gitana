# RORG Security Assessment v1

**Deliverable:** P9.1 ([`plan-completion-register.md`](plan-completion-register.md))  
**Status:** In review (awaiting owner acceptance and live Gate A/B/C verification)  
**Version:** 1.0.0 · **Date:** 2026-12-29  
**Authoritative plan:** [`modules/rorg/rorg-v1.md`](../rorg-v1.md) (Phase 9)  
**Threat model baseline:** [`rorg-threat-model-v1.md`](rorg-threat-model-v1.md) (v1.0.0, accepted 2026-12-25)  
**Governing addenda / CRs:** [`ADD-RORG-001`](addendum-register.md), [`ADD-RORG-002`](addendum-register.md), [`CR-RORG-003`](change-request-register.md) (Proposed), [`CR-RORG-004`](change-request-register.md) (Approved 2026-12-29)

> **Honesty boundary:** All code audits and automated tests below ran locally against the repository on 2026-12-29 (`41/41` Node.js gateway tests, `144/144` `:rorg`, `3/3` `:bbranch` RORG, `4/4` `:app` RORG unit tests). No new live Cloudflare deployment, private-repository PAT transfer, or physical-device Keystore test was executed in this turn.

---

## 1. Executive Summary

The RORG v1 codebase satisfies its structural read-only boundary, envelope-encryption design, HMAC control-plane authentication, default-deny grant gate, path canonicalization, and zero-secret audit requirements in automated testing. The Phase 9 Gate C suite (`modules/rorg/gateway/test/security-phase9.test.mjs`) closed the remaining automated test gaps in [`rorg-threat-model-v1.md`](rorg-threat-model-v1.md) §6.

**Overall Gate C verdict:** **Conditional / Not yet cleared for unconditional production release.** Automated security tests pass (`15/15` §6 scenarios covered), and `RIR-006` closed on 2026-12-29 (`CR-RORG-004`). However, live Cloudflare deployment of the updated `pat-verifier.mjs`, live private-repo `RIR-009` verification with a stored PAT, on-device Android Keystore verification, and two low-severity audit findings (`RIR-031`, `RIR-032`) remain open.

---

## 2. STRIDE Threat Matrix Audit (`T-01`–`T-18`)

| ID | Category | Audited Implementation Control | Automated Evidence | Live / Residual Status |
|---|---|---|---|---|
| **T-01** | Spoofing | One-time bootstrap token disabled on `setGatewayMeta` (`409 ALREADY_REGISTERED`); HMAC-SHA256 control plane with `±300 s` skew, `10 min` D1 nonce table, hashed-IP `20/min` unauth flood limit (`control-plane.mjs`, `crypto.mjs`) | `gateway.test.mjs`, `d1-adapter.test.mjs`, `security-phase9.test.mjs` | Automated Pass; live first-time register passed 2026-12-28. `CR-RORG-003` proposed |
| **T-02** | Spoofing / Tampering | `RORG_EXPECTED_CF_ACCOUNT_HASH` verified via signed `/v1/admin/identity`; registration `201` HMAC signature checked by `GatewayBootstrapClient` | `GatewayBootstrapClientTest`, `security-phase9.test.mjs`, `InstallationOrchestratorTest` | Automated Pass; live install/ownership check passed 2026-12-28 |
| **T-03** | Tampering | Data plane rejects non-`GET`/`HEAD` and mutating `X-HTTP-Method-Override` (`405`); `github-adapter.mjs` contains only `GET` allowlist; grant schema rejects `["write"]` (`WRITE_NOT_PERMITTED`) | `security-phase9.test.mjs` (all 6 direct + link routes × 4 methods + overrides), `gateway.test.mjs` | Automated Pass |
| **T-04** | Tampering / Elevation | Classic PATs rejected (`D-RORG-02`); `GitHubPatReadOnlyVerifier.kt` and `pat-verifier.mjs` enforce target repo privacy, `/user/repos` single-private-repo check (`CR-RORG-004`), and 6 non-mutating write probes; `worker.mjs` wires `createGitHubPatVerifier()` | `pat-verifier.test.mjs`, `security-phase9.test.mjs`, `GitHubPatReadOnlyVerifierTest`, `PatFormatValidatorTest` | `RIR-006` **Closed** 2026-12-29; live redeploy & private-repo run pending |
| **T-05** | Tampering | `normalizeRepoPath` blocks `../`, `%2e%2e`, `%252e%252e`, `\`, `\0`, leading/trailing `/`; `isPathAllowed` enforces segment boundaries (`src` ≠ `src-old`); `assertNotSymlink` rejects symlinks in JSON and raw modes; `/tree` filters sibling names | `security-phase9.test.mjs` (11-vector HTTP matrix), `gateway.test.mjs` | Automated Pass; live out-of-scope denial passed 2026-12-28 |
| **T-06** | Tampering | Grants pin exact 40-hex lowercase `baseSha`; `/commits/{sha}` enforces `constantTimeEqual` (`403 SHA_MISMATCH`) | `gateway.test.mjs`, `CanonicalRepoIdTest` | Automated Pass |
| **T-07** | Information Disclosure | `PROHIBITED_AUDIT_KEYS` strips secret fields; `redactLinkTokenInPath` scrubs `/v1/l/<REDACTED>/`; `IssuedGrantSecret.toString()` and `AccessIssue.Issued.toString()` redact tokens; `RorgAccessDialog` uses `SensitiveClipboardCopier` separately for token | `security-phase9.test.mjs` (audit + error leak scan), `gateway.test.mjs`, `RorgTaskAccessTest` | Automated Pass; Android still holds tokens as `String` in memory while in use (M1 limit) |
| **T-08** | Information Disclosure | Per-credential 256-bit DEK + AES-256-GCM envelope wrapped with Worker Secret `RORG_KEK_V1`; AAD binds `gatewayId\|credentialId\|canonicalRepoId\|pat\|v1` (and `dek\|${kekVersion}`); plaintext buffers zeroed in `finally` (`crypto.mjs`) | `gateway.test.mjs`, `security-phase9.test.mjs`, `d1-adapter.test.mjs` | Automated Pass; D1 strongly consistent storage used in `worker.mjs` |
| **T-09** | Information Disclosure | Immutable `canonicalRepoId` on credentials (`409 REPO_MISMATCH` on `PUT`/`POST` conflict); AAD fails decrypt if `patCiphertext` is swapped across repo records | `gateway.test.mjs`, `security-phase9.test.mjs` | Automated Pass |
| **T-10** | Information Disclosure | Default-deny grant gate on all `/v1/repo/*` and `/v1/l/*` routes even immediately after PAT provisioning (`401 GRANT_MISSING` / `GRANT_INVALID`) | `security-phase9.test.mjs` (all 6 routes post-PAT), `gateway.test.mjs` | **`RIR-009` Open:** live test ran without a stored PAT |
| **T-11** | Information Disclosure | `RORG-LINK` max TTL `900 s` (`D-RORG-12`, `ADD-RORG-002`); `Authorization` forbidden on `/v1/l/*`; `Referrer-Policy: no-referrer`, `Cache-Control: no-store`; `/v1/l/<REDACTED>/` audit scrubbing | `gateway.test.mjs`, `security-phase9.test.mjs`, `AgentAccessDeliveryServiceTest` | Accepted narrow trade-off (`D-RORG-12`) |
| **T-12** | Information Disclosure | 256-bit random grant tokens stored as SHA-256 hash only; constant-time comparison; no `agentIdentity` binding (`D-RORG-07`); revocable on pause/end/manual action | `gateway.test.mjs`, `TaskAuthorizationServiceTest` | Accepted trade-off (`D-RORG-07`) |
| **T-13** | Information Disclosure | Independent per-user Worker deployment; `gatewayId` checked in `data-plane.mjs` step 4 (`constantTimeEqual`); unique KEK/control keys per gateway | `security-phase9.test.mjs` (cross-gateway DB-row copy replay → `403`) | Automated Pass |
| **T-14** | Information Disclosure | `X-RORG-Content-Trust: untrusted` header and `"contentTrust": "untrusted"` JSON field on all content responses; `RORG-PASTE` wraps each file in `<<<RORG_FILE_BEGIN ...>>>` / `<<<RORG_FILE_END_...>>>` | `security-phase9.test.mjs`, `gateway.test.mjs`, `AgentAccessDeliveryServiceTest` | Residual risk (agent must honor instruction hierarchy) |
| **T-15** | Denial of Service | Snapshots return `501 SNAPSHOT_DEFERRED`; `1 MiB` JSON / `5 MiB` raw caps; `100` tree limit; `10 s` upstream timeout; `60/min` grant limit; `30/min` admin limit; `20/min` unauth IP limit | `gateway.test.mjs`, `d1-adapter.test.mjs` | **`RIR-008` Open:** live CPU was `6 ms` (1 small file); large files/subrequests unmeasured |
| **T-16** | Repudiation | Structured zero-secret D1 `audit_events` rows recorded across auth failures, provisioning, grant lifecycle, and data-plane allow/deny outcomes | `d1-adapter.test.mjs`, `gateway.test.mjs`, `security-phase9.test.mjs` | Automated Pass |
| **T-17** | Elevation of Privilege | Strongly consistent D1 store; compare-and-set `transitionGrantStatus` prevents concurrent `resume` undoing `revoke`; credential revoke nulls ciphertext and cascades grant revocation; credential rotation bumps `credentialVersion` and revokes old grants | `gateway.test.mjs`, `d1-adapter.test.mjs`, `TaskAuthorizationServiceTest` | Automated Pass |
| **T-18** | Elevation of Privilege | Minimal scoped Cloudflare API token guidance in `P1.4` §2.1 and in-app UI; local revoke deletes stored copy and directs user to Cloudflare Dashboard (`RIR-011`) | `RorgInstallViewModelTest`, `CredentialProvisioningServiceTest` | Accepted (`RIR-011`) |

---

## 3. Release Gate C Security Invariants (`rorg-threat-model-v1.md` §4)

| # | Invariant | Status | Notes |
|---|---|---|---|
| 1 | Zero repository write operations reachable through RORG | **Verified (automated)** | Data plane strictly `GET`/`HEAD` (`405`); `github-adapter.mjs` strictly `GET`; only `pat-verifier.mjs` issues the 6 fixed deliberately invalid `POST` probes during admin provisioning/validation (`API contract §7`). |
| 2 | Zero GitHub PATs or Cloudflare tokens returned to agents, logs, or error bodies | **Verified (automated)** | Verified by `security-phase9.test.mjs`, `gateway.test.mjs`, `RorgDataPlaneClientTest`, `AgentAccessDeliveryServiceTest`, and `RorgTaskAccessTest`. |
| 3 | No ungranted request reads private repo content (incl. post-Phase 5) | **Automated pass; live pending** | Covered across all 6 routes in `security-phase9.test.mjs` (`RIR-009` remains Open pending live deploy with stored PAT). |
| 4 | No classic PAT or ambiguous probe passes transfer gate | **Verified (automated)** | Classic prefixes rejected; `404`/`410`/`422`/`429`/`500`/`201`/timeout all fail closed (`pat-verifier.test.mjs`, `security-phase9.test.mjs`, `GitHubPatReadOnlyVerifierTest`). |
| 5 | No `RORG-LINK` token lives > `900 s` or works on `/v1/repo/*` or `/v1/admin/*` | **Verified (automated)** | Checked on grant creation (`400`) and on data-plane step 4 (`403 GRANT_EXPIRED` / `403 ROUTE_MISMATCH`). |
| 6 | No credential silently reassigned to another `canonicalRepoId` or auto-selected on ambiguity | **Verified (automated)** | `409 REPO_MISMATCH`, `409 CREDENTIAL_AMBIGUOUS`, and AES-GCM AAD binding verified. |
| 7 | Trusted Relay remains strictly separate from RORG | **Verified (code audit)** | `:rorg` has zero dependency on `:bridge:relay` and shares no runtime secrets or bindings. |

---

## 4. Required Security Test Traceability (`rorg-threat-model-v1.md` §6)

| # | Required §6 Scenario | Test File(s) & Test Name(s) | Result |
|---|---|---|---|
| 1 | Method-override & mutation fuzzing on all data-plane routes → `405` | `security-phase9.test.mjs` — `blocks HTTP mutations and X-HTTP-Method-Override on every direct and link data-plane route`; `gateway.test.mjs` | Pass |
| 2 | Path traversal matrix (`../`, `a/../../b`, `%2e%2e%2f`, `%252e%252e`, `\`, `\0`, `src-old` vs `src`) → `400`/`403` | `security-phase9.test.mjs` — `rejects the full path-traversal and prefix-confusion matrix over HTTP`; `gateway.test.mjs` | Pass |
| 3 | Classic PAT rejection & ambiguous probe (`404`, `422`, `500`, timeout, `429`, `410`, `201`) | `gateway.test.mjs`, `pat-verifier.test.mjs`, `security-phase9.test.mjs`, `GitHubPatReadOnlyVerifierTest` | Pass |
| 4 | Ungranted private access on freshly provisioned gateway → `401 GRANT_MISSING` (`RIR-009`) | `security-phase9.test.mjs` — `blocks ungranted private reads across every data-plane route even after PAT provisioning (RIR-009)`; `gateway.test.mjs` | Pass (mocked) |
| 5 | Cross-gateway grant replay (Gateway A → Gateway B) → `401`/`403` | `security-phase9.test.mjs` — `blocks cross-gateway grant replay even if a grant row is copied between gateway databases` | Pass |
| 6 | Cross-route token confusion (`direct` on `/v1/l/*`, `link` on `/v1/repo/*`) → `403 ROUTE_MISMATCH` | `gateway.test.mjs` (both directions) | Pass |
| 7 | Class B link enforcement (`ttlSeconds: 901`, `t+901s`, revoke, absent from logs) | `gateway.test.mjs`, `AgentAccessDeliveryServiceTest` | Pass |
| 8 | Secret-leak scan across audit logs, error JSONs, and handoffs | `security-phase9.test.mjs` — `leaks zero secrets across audit records and error payloads on failure paths`; `AgentPromptRorgIntegrationTest`; `RorgTaskAccessTest` | Pass |
| 9 | Rotation invalidates old `credentialVersion`; `POST` existing `credentialId` refused | `gateway.test.mjs` — `enforces grant validation, D-RORG-07, D-RORG-12, ambiguity, rotation, and revocation` & `rejects classic PATs and enforces idempotency...` | Pass |
| 10 | Registration response with wrong signature, nonce, or timestamp rejected | `GatewayBootstrapClientTest` (`forged signature`); `security-phase9.test.mjs` (`detects registration signature tampering`) | Pass |
| 11 | Token scoped to >1 repository refused (`ADD-RORG-001` §4 / `CR-RORG-004`) | `pat-verifier.test.mjs`, `GitHubPatReadOnlyVerifierTest` | Pass |
| 12 | Envelope AAD tamper (swap `patCiphertext` between two `canonicalRepoId` records) | `security-phase9.test.mjs` — `rejects swapping patCiphertext between two credential records for different repos`; `gateway.test.mjs` | Pass |
| 13 | HMAC replay, `±301 s` clock skew, tampered body → `401` | `gateway.test.mjs` (`+301 s`, replay), `security-phase9.test.mjs` (`-301 s`, tampered body) | Pass |
| 14 | Snapshot routes → `501 SNAPSHOT_DEFERRED` | `gateway.test.mjs` (`/v1/repo/snapshot` & `/v1/l/{token}/snapshot`), `RorgDataPlaneClientTest` | Pass |
| 15 | Content-trust & security headers (`nosniff`, `no-referrer`, `no-store`, `untrusted`) | `security-phase9.test.mjs`, `gateway.test.mjs`, `RorgDataPlaneClientTest` | Pass |

---

## 5. Additional Code Audit Findings (2026-12-29)

1. **`RIR-031` (Low, Risk, Open) — `github-adapter.mjs` uses `redirect: 'follow'`:**  
   Unlike `pat-verifier.mjs` (`redirect: 'manual'`) and `GitHubPatReadOnlyVerifier.kt` (`followRedirects(false)`), `modules/rorg/gateway/src/github-adapter.mjs:61` uses `redirect: 'follow'`. Web `fetch` strips `Authorization` on cross-origin redirects, but a same-origin GitHub API redirect for a renamed or transferred repository would follow the redirect with the `Authorization` header attached, and only `getRepo` verifies `full_name`. Recommended fix: switch `githubGet` to `redirect: 'manual'` after verifying live raw blob behavior against GitHub.
2. **`RIR-032` (Low, Defect, Open) — Control-plane ID decoding & `HTTP 410` parity:**  
   In `modules/rorg/gateway/src/control-plane.mjs` lines 424, 467, 589, and 598, `decodeURIComponent` is called without `try/catch` or `isSafeId(...)` validation (malformed `%` throws `URIError` → `500` instead of `400 INVALID_REQUEST`; SQL injection is still prevented because `cloudflare-d1-store.mjs` uses parameterized `.bind(...)` statements on every query). Separately, `pat-verifier.mjs` returns a generic `HTTP 410` `AMBIGUOUS_REFUSED` message instead of the Kotlin verifier's `"Enable Issues on the repository, then check again."` Both fail closed safely.
3. **Asset packaging check (Pass):**  
   `rorg/build.gradle.kts` (`syncRorgGatewayAssets`) and `WorkerBundleLoader.kt` (`MODULE_RELATIVE_PATHS`) both include `src/pat-verifier.mjs`, and `src/worker.mjs` wires `patTransferVerifier: createGitHubPatVerifier()`. The APK therefore packages the real verifier; a fresh build and gateway redeploy are required to activate it on existing live deployments.
4. **Runtime token memory handling (known M1 limit):**  
   Android holds PATs and grant tokens as `String` objects while in use rather than wipeable `CharArray`/`ByteArray` buffers everywhere (`P1.3` §2.2 partially met).
5. **Pre-auth admin rate limit & revoked `PUT` contract sync (`CR-RORG-003`):**  
   `control-plane.mjs` enforces `ADMIN_UNAUTH_RATE_LIMIT_PER_MIN: 20` (hashed IP) and returns `403 GRANT_REVOKED` on `PUT` to a revoked credential; `CR-RORG-003` remains `Proposed` awaiting formal owner sign-off into `rorg-api-contract-v1.md`.
6. **Pre-grant repository check (`RIR-030`):**  
   `RorgAccessDialog` does not yet pre-validate repository visibility or path existence before creating a grant. No unauthorized data is exposed, but misconfigured grants fail only at read time.
