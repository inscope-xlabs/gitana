# RORG M2 Closure Exit Report (Phases 4 and 5)

**Date:** 2026-12-26  
**Scope:** RORG milestone M2 (Phases 4 and 5) — Issues 1–15 (`RIR-014`–`RIR-028`)  
**Repository:** `inscope-xlabs/gitana`  
**Git status note:** This workspace container is not a git repository (no `.git` directory), so no commits, pushes, or commit SHAs could be produced.

All 15 M2 closure items have been implemented or audited, and the registers have been updated (`RIR-014`–`RIR-028` added; `RIR-004`, `RIR-006`, `RIR-008`, `RIR-009`, `RIR-013` remain `Open`; all Phase 4 and 5 rows remain `In review`).

---

## 1. Per-issue status (1–15)

All commit SHAs are **unavailable (no `.git` repo in workspace)**.

| # | Register ID | Issue | Status | Verification tests |
|---|---|---|---|---|
| 1 | `RIR-014` | Failed verification dead end | Fixed (in workspace) | `InstallationOrchestratorTest."Issue 1 - resumes directly to verification after registration and app restart"`, `RorgInstallViewModelTest."Issue 1 - canRetryDirectly is true for registered attempt pending verification"` |
| 2 | `RIR-015` | Reinstall breaks existing gateway / lost `201` | Fixed (in workspace) | `InstallationOrchestratorTest."Issue 2 - existing worker with local registration performs code-only redeploy without overwriting secrets"`, `InstallationOrchestratorTest."Issue 2 - existing worker without local registration stops even when allowUpdateExistingWorker is true"`, `InstallationOrchestratorTest."Issue 2 - recovers when registerGateway response is lost using saved control key"` |
| 3 | `RIR-016` | Vault tokens missing on return | Fixed (in workspace) | `RorgInstallViewModelTest."Issue 3 - refresh reloads newly added vault tokens without clobbering user edits"` |
| 4 | `RIR-017` | No PAT selection during install | Fixed (in workspace) | `InstallationOrchestratorTest."Issue 4 - step 7 runs optional PAT provisioning and keeps gateway succeeded when blocked by RIR-006"` |
| 5 | `RIR-018` | No path to mark a PAT eligible | Fixed (in workspace; `RIR-006` stays `Open` and fail-closed in production) | `PatReadOnlyVerifierTest."default FailClosedPatReadOnlyVerifier keeps rir006ProbesVerified false"`, `PatReadOnlyVerifierTest."test-only verifier toggles rir006ProbesVerified strictly on Verified outcome"` |
| 6 | `RIR-019` | Vault revoke/delete skips gateways | Fixed (in workspace) | `CredentialVaultViewModelTest."Issue 6 - revokeLocal and delete revoke across online and offline gateways first"` |
| 7 | `RIR-020` | Remove gateway skips revocation & CF deletion guidance | Fixed (in workspace) | `RorgInstallViewModelTest."Issue 7 - confirmRemoveGateway enforces revoke-first and allows forced local removal"` |
| 8 | `RIR-021` | `PUT` reactivates revoked credential | Fixed (in workspace; returns `403 GRANT_REVOKED`) | `gateway.test.mjs` `"Issue 8: refuses PUT reactivation of a revoked credential"` |
| 9 | `RIR-022` | Install ViewModel lacks exception handling | Fixed (in workspace) | `RorgInstallViewModelTest."Issue 9 - exceptions in storage do not crash and reset loading state"` |
| 10 | `RIR-023` | Retries reuse cached targets and ignore edits | Fixed (in workspace) | `InstallationOrchestratorTest."Issue 10 - retry before upload respects edited worker and D1 names"` |
| 11 | `RIR-024` | Pending revocations retry only by button | Fixed (in workspace) | `RorgInstallViewModelTest."Issue 11 - auto retries pending revocations when connectivity returns"` |
| 12 | `RIR-025` | CF deployment metadata check & pinned Worker bundle checksum | Fixed (in workspace) | `WorkerBundlePackagingTest` (2/2), `CloudflareDeploymentClientTest."getWorkerDeploymentMetadata verifies D1 binding and workers dev route"`, `InstallationOrchestratorTest."Issue 12 - fails verification when Cloudflare deployment metadata lacks D1 binding"` |
| 13 | `RIR-026` | Admin rate limit runs before authentication | Fixed (in workspace; split hashed-IP flood bucket) | `gateway.test.mjs` `"Issue 13: unauthenticated floods are rate-limited without exhausting authenticated admin quota"` |
| 14 | `RIR-027` | Missing M2 tests | Fixed (in workspace) | Added `RorgInstallViewModelTest` (5), `d1-adapter.test.mjs` (5 via `node:sqlite`), `WorkerBundlePackagingTest` (2), `shared-vectors.test.mjs` (3) + `SharedContractVectorsTest` (2), and 4 Cloudflare tests (`CloudflareDeploymentClientTest` now 9/9) |
| 15 | `RIR-028` | Standard 1 Stages 1–3 audit | Audited (gaps listed in Section 4) | See Section 4 |

---

## 2. Test and build results (exact)

- **`node --test modules/rorg/gateway/test/*.test.mjs`** → **exit 0**  
  `tests 23, suites 7, pass 23, fail 0, cancelled 0, skipped 0, todo 0`  
  (`d1-adapter.test.mjs` 5/5, `gateway.test.mjs` 15/15, `shared-vectors.test.mjs` 3/3; Node emitted `ExperimentalWarning` for `node:sqlite`).
- **`./gradlew :rorg:testDebugUnitTest --rerun-tasks`** → **exit 0** (`BUILD SUCCESSFUL`)  
  **TOTAL: 103 tests, 0 failures, 0 errors, 0 skipped.**
  - `InstallationOrchestratorTest`: 12
  - `GatewayBootstrapClientTest`: 4
  - `CloudflareDeploymentClientTest`: 9
  - `WorkerBundlePackagingTest`: 2
  - `InstallationSecretsGeneratorTest`: 4
  - `SharedContractVectorsTest`: 2
  - `GatewayRegistrationCodecTest`: 3
  - `RorgInstallViewModelTest`: 5
  - `CanonicalRepoIdTest`: 3
  - `CredentialProvisioningServiceTest`: 8
  - `GatewayProvisioningClientTest`: 5
  - `ProvisioningModelsCodecTest`: 4
  - `CredentialRepositoryTest`: 12
  - `CredentialIndexCodecTest`: 3
  - `CredentialVaultViewModelTest`: 1
  - `GitHubRemoteProbeTest`: 7
  - `PatFormatValidatorTest`: 11
  - `PatReadOnlyVerifierTest`: 2
  - `WriteProbeEvaluatorTest`: 6
- **`compile_applet`** → `Build succeeded - the applet is compiled`
- **Generated `rorg_gateway/bundle-manifest.json`** → verified present (`bundleVersion: "1.0.0"`, `checksumSha256: "fa0ff699b9e6b1e7d579b3a94a99eceb102ca859a2470372fa1cc3c68e27b2ed"`).

---

## 3. Remaining owner actions

- **Commit/push from a git checkout:** Apply or export these workspace changes into `inscope-xlabs/gitana` to produce one commit per issue/PR and run GitHub CI.
- **Live Cloudflare deployment:** Deploy the Worker and D1 schema, verify `/settings` D1 binding, `workers.dev` enablement, code-only redeploy, lost-`201` recovery, and unauthenticated flood rate limiting against live Cloudflare (covers `RIR-008`, `RIR-009`, `RIR-013`, Gate A).
- **On-device Android verification:** Test Keystore/StrongBox storage, `ON_RESUME` Vault-to-Install refresh, `ConnectivityManager` reconnect auto-retry, multi-PAT picker, revoke-first remove dialog, and error/retry UI states on a real device (Gate B).
- **Real-token `RIR-006` probes & owner acceptance:** Run `modules/rorg/probes/` with real fine-grained PATs and decide whether to accept the documented limits. Real PAT transfer remains fail-closed until then.

---

## 4. Standard 1 (Stages 1–3) audit of Phase 4 and 5 Kotlin files (Issue 15)

All 19 production Kotlin files under `RorgInstallEntry.kt`, `RorgVaultEntry.kt`, `validator/PatReadOnlyVerifier.kt`, `install/**`, and `provision/**` have KDoc, zero `GlobalScope`/`runBlocking`/`TODO()`, `collectAsStateWithLifecycle` in `RorgInstallScreen.kt`, sealed result types across clients/services/orchestrator, and `try/catch` error handling in `RorgInstallViewModel.kt`.

### Unmet requirements still open

- **Stage 2 — DI framework (intentional hard-limit deviation):** Uses manual constructor injection in `RorgInstallEntry.kt` / `RorgVaultEntry.kt`; Hilt/Koin was not added per task constraints.
- **Stage 2 — Sealed UI state type:** `RorgInstallViewModel.kt` exposes `StateFlow<RorgInstallUiState>` as a flat `data class` rather than a `sealed` `Loading | Success | Error | Empty` hierarchy.
- **Stage 3 — Process death (`SavedStateHandle`):** `RorgInstallViewModel.kt` does not use `SavedStateHandle` to preserve form edits/selection across OS process death (only persisted install attempts survive restart via `GatewayRegistrationStore`).
- **Additional modularity/hardening notes (non-blocking for Stages 1–3; noted for Stages 5–6):**
  - Four files exceed 500 lines: `InstallationOrchestrator.kt` (1028L), `RorgInstallScreen.kt` (934L), `CredentialProvisioningService.kt` (850L), and `RorgInstallViewModel.kt` (846L).
  - Dispatchers are not injected across `install/**` and `provision/**` (Stage 5).
  - `@Suppress` annotations in `RorgInstallEntry.kt` (L91), `RorgVaultEntry.kt` (L47), `WorkerBundleLoader.kt` (L160), and `GatewayRegistrationStore.kt` (L35) lack inline justification comments (Stage 6).
