# RORG End-to-End Integration Test Report v1

**Deliverable:** P9.2 ([`plan-completion-register.md`](plan-completion-register.md))  
**Status:** In review (automated suites pass; live private-repo and full device matrix still pending)  
**Version:** 1.0.0 · **Date:** 2026-12-29  
**Authoritative plan:** [`modules/rorg/rorg-v1.md`](../rorg-v1.md) (Phase 9)

> **Environment note:** Local verification ran in the build container (Node.js built-in test runner + Gradle JVM unit tests). The container has no `.git` repository, no Android emulator/ADB, and no live Cloudflare or GitHub credentials. Live results below come strictly from the owner's recorded **2026-12-28** test run in [`plan-completion-register.md`](plan-completion-register.md).

---

## 1. Automated Test Execution Summary (2026-12-29)

| Test Suite | Command | Suites | Tests | Pass | Fail | Skip |
|---|---|---:|---:|---:|---:|---:|
| RORG Gateway JS (incl. D1 SQLite, PAT verifier, Phase 9 Gate C, shared vectors) | `node --test modules/rorg/gateway/test/*.test.mjs` | 11 | 41 | 41 | 0 | 0 |
| `:rorg` Android Library Unit Tests | `./gradlew :rorg:testDebugUnitTest` | 27 | 144 | 144 | 0 | 0 |
| `:bbranch` RORG Integration Tests | `./gradlew :bbranch:testDebugUnitTest --tests "com.inscopexlabs.gitana.bbranch.rorg.*"` | 1 | 3 | 3 | 0 | 0 |
| `:app` GitBridge / Host RORG Integration Tests | `./gradlew :app:testDebugUnitTest --tests "com.inscopexlabs.gitana.gitbridge.rorg.*"` | 1 | 4 | 4 | 0 | 0 |
| **Total (RORG-scoped)** | | **40** | **192** | **192** | **0** | **0** |

### 1.1 Gateway JS Suites (`41/41`)
- `d1-adapter.test.mjs` (5): singleton `gateway_meta`, nonce uniqueness & expiry, credential/transfer/grant revocation queries, rate-window reset, structured audit events (real SQLite via `node:sqlite` + `migrations/0001_init.sql`).
- `gateway.test.mjs` (20): transport & `/v1/health` (1), registration & HMAC control plane (2), provisioning/`RIR-006`/`RIR-009` (2), grants/data plane/security invariants (4), M1 close-out regressions (6), Phase 6 task-scoped auth (4), Phase 8 agent access parity (1).
- `pat-verifier.test.mjs` (3): single-repo read-only token accepted after 6 probes; extra private repo/public/unlisted target refused with 0 probes; stops at first `422` (`FAILED_WRITE_CAPABLE`) or `404` (`AMBIGUOUS_REFUSED`).
- `security-phase9.test.mjs` (10): HTTP mutation & `X-HTTP-Method-Override` matrix across all 6 direct + link routes; 11-vector HTTP traversal matrix; security & untrusted headers on JSON/raw/error/link; post-PAT `RIR-009` refusal across all 6 routes; cross-gateway grant replay (including copied DB row); `-301 s` skew, tampered signed body, and registration signature tampering; cross-repo `patCiphertext` swap; zero-secret audit/error leak scan; PAT verifier `500`/`429`/`410`/timeout refusal; `201` write-capable early stop.
- `shared-vectors.test.mjs` (3): JS/Kotlin parity for SHA-256 hex, base64url, canonical control request signing, registration response signing, and provisioning payload allowlist.

### 1.2 `:rorg` JVM Suites (`144/144`)
- Access & Delivery: `AgentAccessDeliveryServiceTest` (4), `AgentRouteSelectorTest` (5), `RorgDataPlaneClientTest` (4).
- Task Authorization: `TaskAuthorizationServiceTest` (8), `GatewayGrantClientTest` (3), `TaskGrantCodecTest` (3).
- Shared Host Client: `RorgRepositoryAccessClientTest` (7).
- Installation & Bootstrap: `InstallationOrchestratorTest` (14), `GatewayBootstrapClientTest` (4), `CloudflareDeploymentClientTest` (9), `WorkerBundlePackagingTest` (2), `InstallationSecretsGeneratorTest` (4), `SharedContractVectorsTest` (2), `GatewayRegistrationCodecTest` (3), `RorgInstallViewModelTest` (5).
- Provisioning & Vault: `CanonicalRepoIdTest` (3), `CredentialProvisioningServiceTest` (8), `GatewayProvisioningClientTest` (5), `ProvisioningModelsCodecTest` (4), `CredentialRepositoryTest` (12), `CredentialIndexCodecTest` (3), `CredentialVaultViewModelTest` (1).
- PAT Validation: `GitHubPatReadOnlyVerifierTest` (5), `GitHubRemoteProbeTest` (7), `PatFormatValidatorTest` (11), `PatReadOnlyVerifierTest` (2), `WriteProbeEvaluatorTest` (6).

### 1.3 Host & Build Branch Integration Suites (`7/7`)
- `com.inscopexlabs.gitana.bbranch.rorg.AgentPromptRorgIntegrationTest` (3): `AgentPromptBuilder` RORG handoff block integration and secret omission.
- `com.inscopexlabs.gitana.gitbridge.rorg.RorgTaskAccessTest` (4): Build Branch and GitBridge session grants, link/paste modes, revocation, and lifecycle reconciliation.

---

## 2. Phase 9 Task Coverage Matrix (`rorg-v1.md` lines 758–788)

| Phase 9 Task | Automated | Live / Device | Reference |
|---|---|---|---|
| Full API security assessment | Done | Partial | [`rorg-security-assessment-v1.md`](rorg-security-assessment-v1.md) |
| Credential encryption and transfer | Pass (mocked) | Not yet run live | `gateway.test.mjs`, `security-phase9.test.mjs`, `CredentialProvisioningServiceTest` |
| Gateway ownership and registration | Pass | Pass (2026-12-28) | `GatewayBootstrapClientTest`, `InstallationOrchestratorTest`, live test |
| Cross-user and cross-task isolation | Pass (mocked) | Not yet run live | `security-phase9.test.mjs`, `TaskAuthorizationServiceTest` |
| Repository and path restrictions | Pass | Public path deny pass (2026-12-28) | `security-phase9.test.mjs`, `gateway.test.mjs`, live test |
| Read-only enforcement & bypass attempts | Pass | Not fuzz-tested live | `security-phase9.test.mjs`, `gateway.test.mjs` |
| Expired, revoked, insufficiently privileged PATs | Pass (mocked + owner 3× real probes for `RIR-006`) | Gateway redeploy pending | `pat-verifier.test.mjs`, `GitHubPatReadOnlyVerifierTest`, `CR-RORG-004` |
| Public and private repository access | Pass (mocked) | Public pass (2026-12-28; 1 `RATE_LIMITED`); private **not run live** | `gateway.test.mjs`, `RIR-013`, `RIR-009` |
| Immutable `baseSha` retrieval | Pass (mocked) | Not verified across moving branch live | `gateway.test.mjs`, `RorgTaskAccessTest` |
| Grant expiry, suspension, and revocation | Pass (mocked) | Revoked grant denied on retest (2026-12-28) | `gateway.test.mjs`, `TaskAuthorizationServiceTest` |
| Snapshot integrity and resource limits | Deferred (`501 SNAPSHOT_DEFERRED`); free-tier caps unit-tested | `6 ms` CPU for 1 small file (2026-12-28); subrequests & large files unmeasured | `D-RORG-03` B, `RIR-008` |
| Gateway deployment failure and recovery | Pass (mocked) | First-time install pass; reinstall & lost-`201` **not run live** | `InstallationOrchestratorTest`, `RIR-014`, `RIR-015` |
| Build Branch and GitBridge integration | Pass (unit) | Bridge sessions & task-end revocation **not run live** | `AgentPromptRorgIntegrationTest`, `RorgTaskAccessTest` |
| Restricted Class C agent workflows (`RORG-PASTE`) | Pass | Paste mode SHA-256 pass (2026-12-28) | `AgentAccessDeliveryServiceTest`, live test |
| Credential rotation and gateway redeployment | Pass (mocked) | **Not run live** | `gateway.test.mjs`, `InstallationOrchestratorTest`, `RIR-015` |
| Documentation & operational readiness review | In review | Pending owner review | `P9.1`–`P9.5` |

---

## 3. Recorded Live Cloudflare Test (2026-12-28)

Recorded in [`plan-completion-register.md`](plan-completion-register.md) by the owner using debug APK `0.1.0-debug.35`, phone L55B (Android 10), Cloudflare free plan:

| Check | Result | Notes |
|---|---|---|
| Install, registration, and ownership verification | Pass | First-time install |
| Health check & request without grant refused | Pass | `GRANT_MISSING` |
| Link-mode grant: info and file read | Pass | After test repo was made public |
| Path outside grant refused | Pass | `PATH_FORBIDDEN` |
| Revoked grant refused | Pass | Passed on retest |
| Paste mode with matching SHA-256 | Pass | Public test repo |
| Verified state persisted across app restart | Pass | — |
| Worker CPU time | `6 ms` | Within `10 ms` free-tier limit (single small file) |
| Anonymous GitHub rate limit | Observed | 1 read returned `RATE_LIMITED`; later read succeeded (`RIR-013`) |
| Dialog pre-grant checks | Defect found | Wrong visibility and nonexistent path `README md` accepted (`RIR-030`) |

---

## 4. Untested Live / Device Scenarios Required Before Closing Gates A & B

1. **Redeploy gateway with `pat-verifier.mjs`**, provision a real fine-grained read-only single-private-repo GitHub PAT, and verify:
   - Unprivileged / extra-repo / write-capable PATs are refused live.
   - Ungranted private read with a stored PAT returns `401 GRANT_MISSING` (`RIR-009`).
   - Private repo `RORG-DIRECT` (with Bearer header), `RORG-LINK` (`<= 900 s`), and `RORG-PASTE` succeed end to end.
   - Credential rotation (`PUT`) immediately invalidates prior grants.
   - Credential revocation (`POST .../revoke`) wipes ciphertext and blocks reads immediately.
2. **Code-only redeploy** (`keep_bindings` secret retention) and **lost-`201` registration recovery** on a live Cloudflare Worker (`RIR-015`).
3. **Bridge sessions and automatic task-end revocation** (reconciliation on navigation/app start and offline retry on reconnect, `RIR-024`).
4. **Larger files & directory listings** measuring both CPU (`10 ms` limit) and subrequests (`50` limit) on Cloudflare free tier (`RIR-008`).
5. **Android Keystore StrongBox/TEE behavior**, `ON_RESUME` vault refresh (`RIR-016`), and revoke-first gateway removal (`RIR-020`) on target devices.
6. **Public-repository rate-limit frequency** (`RIR-013`) under repeated Worker reads.
