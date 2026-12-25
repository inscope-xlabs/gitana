# RORG Threat Model and Trust Boundary Specification v1

**Deliverable:** P1.5 (`modules/rorg/docs/plan-completion-register.md`)  
**Status:** Accepted — Phase 1 baseline (owner accepted 2026-12-25)  
**Version:** 1.0.0 · **Date:** 2026-12-25  
**Authoritative plan:** [`modules/rorg/rorg-v1.md`](../rorg-v1.md) (v1.0.0)  
**Governing addenda:** [`ADD-RORG-001`](addendum-register.md), [`ADD-RORG-002`](addendum-register.md)  
**Companion docs:** [`P1.1 Architecture`](rorg-architecture-v1.md) · [`P1.2 API Contract`](rorg-api-contract-v1.md) · [`P1.3 Credential & Auth Model`](rorg-credential-and-authorization-model-v1.md) · [`P1.4 Installation & Provisioning`](rorg-installation-and-provisioning-contract-v1.md)

> **Purpose:** Enumerate trust boundaries, protected assets, STRIDE threats, required mitigations, accepted residual risks, and Phase 9 security test expectations. No mitigations are claimed to be implemented or verified until Phase 9 test evidence exists.

---

## 1. Protected Assets

| Asset | Sensitivity | Consequence of Compromise |
|---|---|---|
| **GitHub Fine-Grained PAT** | Critical | Unauthorized read (or write, if mis-scoped) of private repositories |
| **Cloudflare API Token** | Critical | Unauthorized deployment/modification of user's Workers or storage |
| **Gateway KEK (`RORG_KEK_V1`)** | Critical | Decryption of all stored PAT envelopes on that gateway |
| **Gateway Control Key / Bootstrap Token** | High | Forged admin requests, unauthorized grant minting, credential replacement |
| **Task Grant / Class B Link Token** | High (short-lived) | Unauthorized read within the grant's pinned repo/SHA/paths until expiry or revocation |
| **Private Repository Content** | High | Confidentiality breach of user source code/documents |
| **Integrity of Task Baseline (`baseSha`)** | Medium–High | Agent builds against tampered or wrong revision |
| **Trusted Relay Isolation** | High | Blast-radius expansion across unrelated Gitana infrastructure |

---

## 2. Trust Boundaries

```text
[TB-1: Android Device / Gitana Vault]
   Trusted for user secrets encrypted by Android Keystore.
   Untrusted: ordinary logs, SharedPreferences, clipboard, task READMEs, backups.
        |
        |  TB-2: Network — Gitana <-> Cloudflare API (TLS 1.2+)
        |  TB-3: Network — Gitana <-> RORG Control Plane (TLS 1.2+ + HMAC-SHA256)
        v
[TB-4: User-Owned RORG Gateway (Cloudflare Worker)]
   Separate per user and per gateway (D-RORG-04).
   Internal boundary: Worker Secret (KEK) <-> StateStorePort (ciphertext envelopes).
   Separate boundary from Trusted Relay (zero shared secrets or runtime coupling).
        |
        |  TB-5: Network — RORG <-> GitHub REST API (TLS 1.2+, GET-only allowlist)
        v
[TB-6: GitHub Repository Provider]
   Authoritative source of repo visibility, content, and PAT enforcement.
   Returned content is UNTRUSTED DATA (prompt-injection risk).
        |
        |  TB-7: RORG <-> Agent Execution Environment
        |  Class A: RORG-DIRECT (Bearer header)
        |  Class B: RORG-LINK (<=15 min URL in chat — D-RORG-12 exception)
        |  Class C: RORG-PASTE (Gitana mediates; no token sent to agent)
        v
[TB-8: Agent / External LLM Execution Environment]
   Semi-trusted / untrusted with respect to raw provider credentials.
   MUST NEVER receive GitHub PATs, Cloudflare tokens, or control keys.
```

---

## 3. STRIDE Threat Matrix

| ID | Category | Threat Scenario | Required Mitigation | Residual Risk / Status |
|---|---|---|---|---|
| **T-01** | Spoofing | Attacker invokes `/v1/admin/*` or `/v1/admin/register` to hijack gateway or mint grants | One-time bootstrap token disabled permanently upon registration; HMAC-SHA256 request signing with `±300 s` timestamp & nonce replay cache (`P1.2` §2.1, `P1.4` §4) | Low once tested |
| **T-02** | Spoofing / Tampering | Rogue or mismatched gateway impersonates user's deployed Worker | `RORG_EXPECTED_CF_ACCOUNT_HASH` verified against Cloudflare API output + signed `/v1/admin/identity` (`P1.4` §4.2) | Low |
| **T-03** | Tampering | Agent or compromised caller attempts repository write/delete/mutation through RORG | Read-only structural design: `GET`/`HEAD` only on data plane (`405`), `GET`-only GitHub provider allowlist, no write scopes in grant schema | Low (must be fuzz-tested in Phase 9) |
| **T-04** | Tampering / Elevation | Write-capable or classic GitHub PAT saved/provisioned to RORG | Reject classic PATs (`D-RORG-02`); mandatory dual fail-closed transfer gate (`D-RORG-10`, `P1.3` §4) | **High — Open (`RIR-006`)**: GitHub offers no permission-query API; non-mutating probes require real-token tests + owner acceptance; repository scope not yet shown (`P1.3` §4.3) |
| **T-05** | Tampering | Path traversal (`../`, `%2e%2e`, `\`, prefix confusion `src` vs `src-old`) escapes `allowedPaths` | Strict decode/reject canonicalizer + segment-boundary prefix match (`P1.1` §6.3); reject encoded separators | Low once unit-tested |
| **T-06** | Tampering | Moving branch head serves unexpected code mid-task | Mandatory exact 40-hex `baseSha` pinning on every grant and read; reject mismatched SHA (`403 SHA_MISMATCH`) | Low |
| **T-07** | Information Disclosure | PAT exposed via logs, handoffs, ordinary UI, or backups | Keystore encryption at rest; no full PAT display after entry; strict audit log allowlist; zero PATs in handoffs/errors | Low–Medium (enforce via log-redaction tests) |
| **T-08** | Information Disclosure | Cloudflare KV/DB dump exposes provisioned PATs | Envelope encryption with per-credential DEK + `RORG_KEK_V1` stored strictly in Worker Secrets (never KV/D1); AAD binds `gatewayId\|credentialId\|canonicalRepoId` | Medium if KV used (prefer D1 + separate Worker Secret KEK) |
| **T-09** | Information Disclosure | Cross-repo credential swapping (`cred_A` reassigned to `repo_B`) | `canonicalRepoId` immutable; AAD fails decryption on swap; API rejects mismatch with `409 REPO_MISMATCH` | Low |
| **T-10** | Information Disclosure | Private repo read using provisioned PAT before grants exist or without grant (`RIR-009`) | Default-deny gate enforced from Phase 3 onward on **all** data-plane reads (`401 GRANT_MISSING`) | **High — Open (`RIR-009`)** until Phase 3/5/6 tests confirm |
| **T-11** | Information Disclosure | Class B `RORG-LINK` URL leaked via chat history, browser referrer, proxy logs, or README (`RIR-007`) | `D-RORG-12` / `ADD-RORG-002`: **15-min max TTL**, revoked at task end, single `baseSha` & minimal `allowedPaths`, `Referrer-Policy: no-referrer`, `Cache-Control: no-store`, banned from public READMEs, URL redacted in logs | Medium (inherent to URL-borne tokens; accepted narrow trade-off by owner under `D-RORG-12`) |
| **T-12** | Information Disclosure | Stolen `RORG-DIRECT` bearer token reused because grants have no agent identity (`D-RORG-07`) | Token is 256-bit random (hashed at rest), short-lived, narrow `allowedPaths`/`baseSha`, revocable on pause/end/manual action | Medium (accepted trade-off of `D-RORG-07`; mitigate via short TTLs) |
| **T-13** | Information Disclosure | Cross-user or cross-gateway grant replay | Independent per-user deployments; `gatewayId` bound in grant and verified on every request; unique per-gateway secrets | Low |
| **T-14** | Information Disclosure | Prompt injection inside fetched repository files manipulates agent | `X-RORG-Content-Trust: untrusted` header + `"contentTrust": "untrusted"` field + explicit agent handoff rules (`README.md` §7) | Residual risk — agent must enforce instruction hierarchy |
| **T-15** | Denial of Service | Large files, deep listings, or snapshot fan-out exhaust Workers free-tier limits (`10 ms CPU`, `50 subrequests`) | Snapshots deferred (`D-RORG-03` B, `501 SNAPSHOT_DEFERRED`); pagination cap 100; file caps (1 MiB JSON / 5 MiB raw); per-grant & per-gateway rate limits; 10 s upstream timeout | **Medium — Open (`RIR-008`)** pending Phase 3 prototype |
| **T-16** | Repudiation | Unauthorized access or credential change occurs with no audit trail | Structured zero-secret audit events for all control and data-plane operations (`P1.3` §7) | Low |
| **T-17** | Elevation of Privilege | Revoked grant or revoked PAT continues working via stale eventual consistency | Prefer strongly consistent `StateStorePort` (D1 free tier); revoke dependent grants immediately upon PAT revocation; reject expired TTL synchronously on every call | Medium if KV fallback is used |
| **T-18** | Elevation of Privilege | Over-scoped Cloudflare API token allows billing/DNS/token-admin compromise | Request minimal account-scoped Workers/D1/Settings-Read token only (`P1.4` §2.1); local revoke deletes token and guides user to Cloudflare Dashboard (`RIR-011`) | Low–Medium |

---

## 4. Explicit Security Invariants (Must Hold at Release Gate C)

1. Zero repository write operations are reachable through RORG under any method, path, header, or payload.
2. Zero underlying GitHub PATs or Cloudflare API tokens are ever returned to agents, Gitana modules outside Vault/Installation, logs, or error bodies.
3. No ungranted request can read private repository content — including immediately after Phase 5 PAT provisioning (`RIR-009`).
4. No classic GitHub PAT can pass validation (`D-RORG-02`), and no ambiguous PAT probe can pass the transfer gate (`D-RORG-10`).
5. No `RORG-LINK` token can live longer than **900 seconds (15 minutes)** or work on `/v1/repo/*` or `/v1/admin/*` (`D-RORG-12`, `ADD-RORG-002`).
6. No credential can be silently reassigned to a different `canonicalRepoId` or auto-selected across ambiguous matches.
7. Trusted Relay remains strictly separate from RORG with zero shared secrets or failure coupling.

---

## 5. Open High-Risk & Contract Items Affecting Security

| Register ID | Severity | Status | Required Action to Close |
|---|---|---|---|
| `RIR-006` | High | Open (direction A chosen) | Implement non-mutating write-permission probes & repo-scope checks; verify with real read-only & write-capable fine-grained PATs; obtain owner acceptance of probe limits |
| `RIR-007` | High | Accepted (contract accepted in Phase 1) | Implement & test 15-min TTL, revocation at task end, and log redaction in Phases 6–9 |
| `RIR-009` | High | Open | Implement default-deny grant gate in Phase 3; add integration test verifying a Phase 5 provisioned gateway refuses ungranted private reads |
| `RIR-013` | Medium | Open | Measure anonymous GitHub rate limiting from a deployed Worker and settle public-repository handling |
| `RIR-004` | Medium | Open (contract accepted in Phase 1) | Implement HMAC-signed transfer + envelope encryption (`P1.4` §5); verify ciphertext storage and replay rejection |
| `RIR-008` | Medium | Open (snapshots deferred) | Prototype v1 single-file/tree/metadata paths on Cloudflare Workers free tier (`10 ms CPU` / `50 subrequests`) |
| `RIR-011` | Medium | Accepted (contract accepted in Phase 1) | Implement minimum-scope Cloudflare token guidance + local revoke flow + test coverage in Phases 2 & 4 |

---

## 6. Required Security Test Scenarios (for Phase 9 Gate C)

- Method-override & mutation fuzzing (`POST`, `PUT`, `PATCH`, `DELETE`, `X-HTTP-Method-Override`) on all data-plane routes → `405`.
- Path traversal matrix (`../`, `a/../../b`, `%2e%2e%2f`, `%252e%252e`, `\`, null byte, `src-old` vs `src`) → `400` / `403`.
- Classic PAT rejection & ambiguous probe response (`404`, `422`, `500`, timeout) → transfer refused (`D-RORG-10`).
- Ungranted private access on freshly provisioned gateway → `401 GRANT_MISSING` (`RIR-009`).
- Cross-gateway grant replay (Gateway A grant presented to Gateway B) → `401`/`403`.
- Cross-route token confusion (`direct` on `/v1/l/*`, `link` on `/v1/repo/*`) → `403 ROUTE_MISMATCH`.
- Class B link enforcement: `ttlSeconds: 901` rejected, expiry at `t+901s` rejected, task-end revoke immediately rejected, token absent from logs/responses.
- Secret-leak scan across gateway logs, Android Logcat/audit outputs, error JSONs, and Build Branch/GitBridge handoffs.
- Rotation: after `PUT`, grants bound to the earlier `credentialVersion` are refused; `POST` with an existing `credentialId` cannot replace a token.
- Registration response with a wrong signature, nonce or timestamp is rejected.
- Token scoped to more than the intended repository → transfer refused (`ADD-RORG-001` §4).
- Envelope AAD tamper test (swap `patCiphertext` between two `canonicalRepoId` records) → decryption failure.
- HMAC replay & clock-skew tests (replayed nonce, `±301 s` timestamp, tampered body) → `401`.
- Snapshot route check: `GET /v1/repo/snapshot` and `/v1/l/{token}/snapshot` → `501 SNAPSHOT_DEFERRED`.
- Content-trust header check: `X-RORG-Content-Trust: untrusted`, `Referrer-Policy: no-referrer`, `Cache-Control: no-store`, `X-Content-Type-Options: nosniff`.
