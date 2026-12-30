# RORG v1: plan completion register

The only place where status is recorded for the RORG implementation plan. Work is defined in [rorg-v1.md](../rorg-v1.md).

## How to use it

- **Authorised:** only the owner sets progress to Done, with the date (and a decision-register entry if conditional).
- **Status:** `Not started`, `In progress`, `In review`, `Done`, `Blocked`, `Dropped`.
- **Done** needs a merged pull request and evidence: CI run, test names, or deployment record. A claim is not evidence.
- Never delete a row. A dropped phase keeps its row and reason.
- Never invent completion evidence or implementation results.

## Summary

| Phase | Title | Status | Evidence |
|---|---|---|---|
| 1 | Architecture and Contract Definition | Done | Owner accepted 2026-12-25; P1.1–P1.5 v1.0.0 baselines (PR ref pending) |
| 2 | GitHub Credential Vault | Done | Owner closed out 2026-12-25; [#160](https://github.com/inscope-xlabs/gitana/pull/160); `:rorg:testDebugUnitTest` passed in [CI run 51872108453](https://github.com/inscope-xlabs/gitana/actions/runs/51872108453). See M1 limits below |
| 3 | RORG Gateway Core | Done | Owner closed out 2026-12-25; [#160](https://github.com/inscope-xlabs/gitana/pull/160); 12/12 gateway tests passed in [CI run 51872108547](https://github.com/inscope-xlabs/gitana/actions/runs/51872108547). See M1 limits below |
| 4 | RORG Installation Module | Done | Owner instructed close-out of M2 (2026-12-26); code from `98f3940` with fixes in [#167](https://github.com/inscope-xlabs/gitana/pull/167); Build Debug APK (all unit tests) and gateway tests passed in CI. See M2 limits below |
| 5 | Credential Provisioning and Gateway Registration | Done | Owner instructed close-out of M2 (2026-12-26); code from `98f3940` with fixes in [#167](https://github.com/inscope-xlabs/gitana/pull/167); Build Debug APK (all unit tests) and gateway tests passed in CI. See M2 limits below |
| 6 | Task-Scoped Authorization | Done | Owner instructed close-out of M3 (2026-12-27); reviewed and fixed in [#166](https://github.com/inscope-xlabs/gitana/pull/166); Build Debug APK (all unit tests) and gateway tests passed in CI. See M3 limits below |
| 7 | Build Branch and GitBridge Integration | Done | Owner instructed close-out of M3 (2026-12-27); reviewed and fixed in [#166](https://github.com/inscope-xlabs/gitana/pull/166); Build Debug APK (all unit tests) and gateway tests passed in CI. See M3 limits below |
| 8 | Agent Access and Delivery Mechanisms | Done | Owner instructed close-out of M3 (2026-12-27); reviewed and fixed in [#166](https://github.com/inscope-xlabs/gitana/pull/166); Build Debug APK (all unit tests) and gateway tests passed in CI. See M3 limits below |
| 9 | Security, Integration and Release Validation | In review | `P9.1`–`P9.5` drafted 2026-12-29; `security-phase9.test.mjs` added (`41/41` gateway, `144/144` `:rorg`, `3/3` `:bbranch` RORG, `4/4` `:app` RORG pass). Live private-repo redeploy, `RIR-009`/`RIR-008`/`RIR-030`–`032`, and owner sign-off pending |

## M1 limits (Phases 1–3)

M1 is closed. These were **not** verified or delivered, and carry forward:

| Limit | Effect | Tracked by |
|---|---|---|
| Read-only scope of a PAT cannot be shown; write probes not run with real tokens | The gateway's default verifier refuses every PAT, so a real deployment cannot yet read private repositories. Private reads are tested only with a test verifier and mocked GitHub. The Phase 2 criterion on insufficiently scoped tokens is only partly met | RIR-006 |
| No live Cloudflare deployment | Worker, D1 adapter, migrations and free-tier limits are untested in Cloudflare | RIR-008, RIR-009, RIR-013; Gate A |
| No on-device test | Keystore storage, StrongBox fallback and the vault screen are untested on a device | Gate B |
| Android holds tokens as `String` while in use | P1.3 §2.2 buffer clearing is only partly met | Gate C |
| Snapshots | Deferred; `/v1/repo/snapshot` returns `501` | D-RORG-03 |

## M2 limits (Phases 4–5)

M2 is closed on the owner's instruction. These were **not** verified or delivered, and carry forward:

| Limit | Effect | Tracked by |
|---|---|---|
| Real PAT transfer is still refused | A real installation cannot provision a PAT; public repositories only. Provisioning is tested with a test verifier | RIR-006; Gate A |
| No live Cloudflare deployment | Upload, secret retention on redeploy (`keep_bindings`), D1 queries and registration are untested in Cloudflare. The acceptance criterion on installing into the user's account is not demonstrated | RIR-008, RIR-013; Gate A |
| No on-device test | Keystore storage and install screens are untested on a device | Gate B |
| Rate limit and `PUT` refusal change the API contract | Awaiting owner decision | CR-RORG-003 |
| Bundle pin and deployment check are weak | Manifest is generated from the same sources at build time | RIR-025 |
| Rejected admin requests still cost D1 reads and HMAC work | No global cap before authentication | RIR-026 |
| Coding Standard 1 gaps | Includes no Stage 2 repository interface for the install screen | RIR-028 |

## M3 limits (Phases 6–8)

M3 is closed on the owner's instruction; the code merged in #166. These were **not** verified or delivered, and carry forward. The close-out evidence is the CI on #166; the P6–P8 evidence cells describe the runs made when the code was written.

| Limit | Effect | Tracked by |
|---|---|---|
| Private access has not run live | RIR-006 closed 2026-12-29 and the verifier is implemented; redeploying the gateway and provisioning a real token are still to do | Gate A |
| Live test covered public repositories on one phone (2026-12-28) | See the live test record below. Bridge sessions, task-end revocation, direct mode with a token and reinstall were not run | Gate A; Gate B |
| Access is granted from a "Repository access" button after task creation | Task creation has no gateway, credential or path options, and the instructions are copied separately from the stored handoff prompt | RIR-029 |
| Ended tasks and paused sessions are reconciled on navigation or app start | Revocation is not instant; offline changes are queued. Build Branch tasks have no pause. Grants also expire on their own | RIR-029 |
| No agent-class selection in the app | The owner picks direct, link or paste; `AgentRouteSelector` has no app caller, so an agent with no viable route is identified only by the handoff text | P8.4 |
| Paste mode takes named files | Folders are not expanded; binary files are refused; 256 KiB cap | P8.1 |
| Connector-mediated access and snapshots | Deferred; no live implementation | D-RORG-03; `P1.1` §7 |
| Gateway contract change | Pre-authentication rate limit and revoked-credential `PUT` refusal await owner decision | CR-RORG-003 |

## Live Cloudflare test (2026-12-28)

Run by the owner: debug APK `0.1.0-debug.35`, phone L55B, Android 10, Cloudflare free plan.

| Check | Result |
|---|---|
| Install, registration and ownership verification | Pass |
| Health; request without a grant refused | Pass |
| Link-mode grant: info and file read | Pass, after the test repository was made public |
| Path outside the grant refused | Pass |
| Revoked grant refused | Pass on retest |
| Paste mode, with matching SHA-256 | Pass |
| Still verified after app restart | Pass |
| CPU time | 6 ms (free limit 10 ms) |

One anonymous read was rate limited (RIR-013). Gate A stays open: private access has not run live. RIR-006 closed on 2026-12-29, after this test.

## Phases

### Phase 1 — Architecture and Contract Definition

| ID | Deliverable | Status | Pull request | Evidence |
|---|---|---|---|---|
| P1.1 | RORG Architecture Specification v1 | Done | `b816599`, `6a261bb` (direct to `main`) | Owner accepted 2026-12-25; [`rorg-architecture-v1.md`](rorg-architecture-v1.md) v1.0.0 |
| P1.2 | RORG API Contract v1 | Done | `b816599`, `6a261bb` (direct to `main`), [#159](https://github.com/inscope-xlabs/gitana/pull/159) | Owner accepted 2026-12-25; [`rorg-api-contract-v1.md`](rorg-api-contract-v1.md) v1.0.0 |
| P1.3 | RORG Credential and Authorization Model v1 | Done | `b816599`, `6a261bb` (direct to `main`) | Owner accepted 2026-12-25; [`rorg-credential-and-authorization-model-v1.md`](rorg-credential-and-authorization-model-v1.md) v1.0.0 |
| P1.4 | RORG Installation and Provisioning Contract v1 | Done | `b816599`, `6a261bb` (direct to `main`) | Owner accepted 2026-12-25; [`rorg-installation-and-provisioning-contract-v1.md`](rorg-installation-and-provisioning-contract-v1.md) v1.0.0 |
| P1.5 | Threat Model and Trust Boundary Specification | Done | `b816599`, `6a261bb` (direct to `main`) | Owner accepted 2026-12-25; [`rorg-threat-model-v1.md`](rorg-threat-model-v1.md) v1.0.0 |

### Phase 2 — GitHub Credential Vault

| ID | Deliverable | Status | Pull request | Evidence |
|---|---|---|---|---|
| P2.1 | GitHub Credential Vault component | Done | [#160](https://github.com/inscope-xlabs/gitana/pull/160) (code first committed in `8efd3bb`) | `CredentialRepository`, `CredentialVaultViewModel`, `CredentialVaultScreen`, `RorgVaultEntry`; opened from Setup in `BridgeNavHost.kt`. Owner closed out 2026-12-25; [CI run 51872108453](https://github.com/inscope-xlabs/gitana/actions/runs/51872108453) |
| P2.2 | Credential data model and repository association | Done | [#160](https://github.com/inscope-xlabs/gitana/pull/160) (code first committed in `8efd3bb`) | `CanonicalRepoId`, `CredentialMetadata`, `ValidationResult`, `TransferGateDecision`, `CredentialSelectionResult`; verified by `CanonicalRepoIdTest`. Owner closed out 2026-12-25; [CI run 51872108453](https://github.com/inscope-xlabs/gitana/actions/runs/51872108453) |
| P2.3 | PAT validation service | Done | [#160](https://github.com/inscope-xlabs/gitana/pull/160) (code first committed in `8efd3bb`) | `PatFormatValidator`, `GitHubRemoteProbe`, `CloudflareRemoteProbe`, `WriteProbeEvaluator` (candidate P1.3 §4.2 probes not auto-run); verified by `PatFormatValidatorTest`, `GitHubRemoteProbeTest`, `WriteProbeEvaluatorTest`. Owner closed out 2026-12-25; [CI run 51872108453](https://github.com/inscope-xlabs/gitana/actions/runs/51872108453) |
| P2.4 | Secure storage implementation | Done | [#160](https://github.com/inscope-xlabs/gitana/pull/160) (code first committed in `8efd3bb`) | `CredentialStore` (Android Keystore AES-256-GCM + `noBackupFilesDir/rorg_vault` + P1.3 §2.2 AAD + immutable `canonicalRepoId` + atomic rotation) and `CredentialIndexCodec`; verified by `CredentialIndexCodecTest` (on-device Keystore test pending). Owner closed out 2026-12-25; [CI run 51872108453](https://github.com/inscope-xlabs/gitana/actions/runs/51872108453) |
| P2.5 | Credential lifecycle tests | Done | [#160](https://github.com/inscope-xlabs/gitana/pull/160) (code first committed in `8efd3bb`) | `./gradlew :rorg:testDebugUnitTest` (42 tests; task passed): `CanonicalRepoIdTest`, `CredentialIndexCodecTest`, `PatFormatValidatorTest`, `GitHubRemoteProbeTest`, `WriteProbeEvaluatorTest`, `CredentialRepositoryTest`. Owner closed out 2026-12-25; [CI run 51872108453](https://github.com/inscope-xlabs/gitana/actions/runs/51872108453) |

### Phase 3 — RORG Gateway Core

| ID | Deliverable | Status | Pull request | Evidence |
|---|---|---|---|---|
| P3.1 | RORG Gateway v1 | Done | [#160](https://github.com/inscope-xlabs/gitana/pull/160) (code first committed in `8efd3bb`) | `modules/rorg/gateway/src/{gateway,control-plane,data-plane,crypto,validation,response,types}.mjs` (hosting-independent router, P1.2/P1.3 aligned, `501 SNAPSHOT_DEFERRED`, default-deny `RIR-009`). Owner closed out 2026-12-25; [CI run 51872108547](https://github.com/inscope-xlabs/gitana/actions/runs/51872108547) |
| P3.2 | GitHub repository provider adapter | Done | [#160](https://github.com/inscope-xlabs/gitana/pull/160) (code first committed in `8efd3bb`) | `modules/rorg/gateway/src/github-adapter.mjs` (GET-only P1.2 §7 allowlist, 10 s timeout, anonymous public reads, streamed raw downloads with `X-RORG-Blob-SHA`). Owner closed out 2026-12-25; [CI run 51872108547](https://github.com/inscope-xlabs/gitana/actions/runs/51872108547) |
| P3.3 | Cloudflare deployment package | Done | [#160](https://github.com/inscope-xlabs/gitana/pull/160) (code first committed in `8efd3bb`) | `modules/rorg/gateway/src/worker.mjs`, `src/adapters/cloudflare-d1-store.mjs`, `migrations/0001_init.sql`, `wrangler.toml` (free-tier D1 + Worker Secret bindings; live deploy pending). Owner closed out 2026-12-25; [CI run 51872108547](https://github.com/inscope-xlabs/gitana/actions/runs/51872108547) |
| P3.4 | Gateway configuration specification | Done | [#160](https://github.com/inscope-xlabs/gitana/pull/160) (code first committed in `8efd3bb`) | `modules/rorg/gateway/README.md`. Owner closed out 2026-12-25; [CI run 51872108547](https://github.com/inscope-xlabs/gitana/actions/runs/51872108547) |
| P3.5 | Automated API and security tests | Done | [#160](https://github.com/inscope-xlabs/gitana/pull/160) (code first committed in `8efd3bb`) | `modules/rorg/gateway/test/gateway.test.mjs` — 12/12 passing via `node --test modules/rorg/gateway/test/gateway.test.mjs`. Owner closed out 2026-12-25; [CI run 51872108547](https://github.com/inscope-xlabs/gitana/actions/runs/51872108547) |

### Phase 4 — RORG Installation Module

| ID | Deliverable | Status | Pull request | Evidence |
|---|---|---|---|---|
| P4.1 | RORG Installation Android module | Done | [#167](https://github.com/inscope-xlabs/gitana/pull/167) | `:rorg` (`com.inscopexlabs.gitana.rorg.install.*`), `RorgInstallEntry`, wired under Setup (`BridgeDestination.RORG_INSTALL`) in `BridgeNavHost.kt`; `syncRorgGatewayAssets` packages `modules/rorg/gateway/` ES modules + `0001_init.sql` (no `memory-store.mjs` or `test/`). `compile_applet` succeeded. Owner closed out M2 2026-12-26 with limits |
| P4.2 | Hosting account connection flow | Done | [#167](https://github.com/inscope-xlabs/gitana/pull/167) | `CloudflareDeploymentClient` (accounts, `workers.dev` subdomain, Worker existence check, D1 find-or-create, migration query, multipart ES-module upload, Worker Secrets, `workers.dev` enable, deployment metadata check) with least-privilege scope card; verified by `CloudflareDeploymentClientTest` (9/9) and `WorkerBundlePackagingTest` (2/2). Owner closed out M2 2026-12-26 with limits |
| P4.3 | Deployment orchestration | Done | [#167](https://github.com/inscope-xlabs/gitana/pull/167) | `InstallationOrchestrator` (8-step idempotent state machine, code-only redeploy vs orphan stop, control-key persistence before register + lost-`201` recovery, direct resume to Step 6, retry config edit reset, Step 6 CF metadata check, optional Step 7 PAT provisioning kept fail-closed by `RIR-006`), `InstallationSecretsGenerator`, `GatewayBootstrapClient`; verified by `InstallationOrchestratorTest` (12/12), `InstallationSecretsGeneratorTest` (4/4), `GatewayBootstrapClientTest` (4/4), `SharedContractVectorsTest` (2/2). Owner closed out M2 2026-12-26 with limits |
| P4.4 | Installation configuration model | Done | [#167](https://github.com/inscope-xlabs/gitana/pull/167) | `InstallationModels.kt`, `GatewayRegistrationCodec.kt` (zero ephemeral secrets serialized, distinct AADs, `selectedPatCredentialIds` + `confirmedPatRepos`), `GatewayRegistrationStore.kt` (isolated `rorg_gateway_store_master` Android Keystore AES-256-GCM under `noBackupFilesDir/rorg_gateways`); verified by `GatewayRegistrationCodecTest` (3/3; on-device Keystore test pending). Owner closed out M2 2026-12-26 with limits |
| P4.5 | Installation status and validation screens | Done | [#167](https://github.com/inscope-xlabs/gitana/pull/167) | `RorgInstallViewModel`, `RorgInstallScreen`, `NetworkConnectivityMonitor` (M3 wizard, `ON_RESUME` refresh preserving edits, `Retry Verification`, multi-PAT picker with `RIR-006` badge, revoke-first remove dialog with CF Worker/D1 cleanup steps, reconnect auto-retry, coroutine exception handling); verified by `RorgInstallViewModelTest` (5/5) and `compile_applet` (on-device UI check pending). Owner closed out M2 2026-12-26 with limits |

### Phase 5 — Credential Provisioning and Gateway Registration

| ID | Deliverable | Status | Pull request | Evidence |
|---|---|---|---|---|
| P5.1 | Gateway credential provisioning API | Done | [#167](https://github.com/inscope-xlabs/gitana/pull/167) | `GatewayProvisioningClient` (HTTPS-only, `P1.2` §2.1 HMAC-SHA256 signed `POST/GET/PUT /v1/admin/credentials*`, `validate`, `revoke`, contract error mapping, zero PAT leakage); `control-plane.mjs` adds `PUT` `transferId` idempotency, refuses `PUT` reactivation of `REVOKED` (`403 GRANT_REVOKED`), and isolates unauthenticated flood rate limits (`20/min` hashed IP). Verified by `GatewayProvisioningClientTest` (5/5), `gateway.test.mjs` (15/15), `d1-adapter.test.mjs` (5/5), and `shared-vectors.test.mjs` (3/3). Owner closed out M2 2026-12-26 with limits |
| P5.2 | Secure credential transfer implementation | Done | [#167](https://github.com/inscope-xlabs/gitana/pull/167) | `CredentialProvisioningService` (provision, replace, validate, revoke, `retryAllPendingRevocations`, `revokeCredentialAcrossGateways`, `decommissionGateway`, sync) + `PatReadOnlyVerifier` (fail-closed `FailClosedPatReadOnlyVerifier` default; fake verifiers strictly in tests); `CredentialVaultViewModel` revokes across gateways before local revoke/delete. Owner closed out M2 2026-12-26 with limits |
| P5.3 | Gateway registration protocol | Done | [#167](https://github.com/inscope-xlabs/gitana/pull/167) | `CredentialProvisioningService.verifyGatewayOwnership` checks `/v1/health` and signed `/v1/admin/identity` (`gatewayId`, `controlKeyId`, `cloudflareAccountHash`, `readOnly == true`, `snapshotsSupported == false`) with status transitions and fail-closed rejection; wired into `RorgInstallScreen`. Owner closed out M2 2026-12-26 with limits |
| P5.4 | Credential-to-gateway association model | Done | [#167](https://github.com/inscope-xlabs/gitana/pull/167) | `ProvisioningModels.kt` (incl. `CrossGatewayRevocationSummary`, `DecommissionOutcome`), `GatewayAssociationCodec.kt` (zero secret fields, distinct AAD `rorg_gateways. Owner closed out M2 2026-12-26 with limits |credential_associations|v1`), and `GatewayRegistrationStore` association CRUD enforcing immutable `canonicalRepoId` and cascade cleanup on gateway deletion; UI via `GatewayCredentialsSection.kt`, `ProvisionPatDialog`, `RevokeGatewayCredentialDialog` |
| P5.5 | Provisioning validation tests | Done | [#167](https://github.com/inscope-xlabs/gitana/pull/167) | `:rorg:testDebugUnitTest --rerun-tasks` passed (103/103 total: incl. `ProvisioningModelsCodecTest` 4/4, `GatewayProvisioningClientTest` 5/5, `CredentialProvisioningServiceTest` 8/8, `PatReadOnlyVerifierTest` 2/2, `CredentialVaultViewModelTest` 1/1, `RorgInstallViewModelTest` 5/5, `SharedContractVectorsTest` 2/2, `WorkerBundlePackagingTest` 2/2, `CloudflareDeploymentClientTest` 9/9, `InstallationOrchestratorTest` 12/12), `node --test modules/rorg/gateway/test/*.test.mjs` passed (23/23), `compile_applet` succeeded. Owner closed out M2 2026-12-26 with limits |

### Phase 6 — Task-Scoped Authorization

| ID | Deliverable | Status | Pull request | Evidence |
|---|---|---|---|---|
| P6.1 | Task Authorization Service | Done | [#166](https://github.com/inscope-xlabs/gitana/pull/166) | `TaskAuthorizationService` (gateway selection/ambiguity refusal, input/SHA/path/TTL/read-only validation, `D-RORG-07` no `agentIdentity`, transient control-key zeroing in `finally`); verified by `TaskAuthorizationServiceTest` (5/5). Owner closed out M3 2026-12-27 with limits |
| P6.2 | Task Grant API | Done | [#166](https://github.com/inscope-xlabs/gitana/pull/166) | `GatewayGrantClient` (signed HTTPS-only client for all 7 `P1.2` §3.4 `/v1/admin/grants*` endpoints, sorted query canonicalization, unsafe ID rejection, token redaction) + gateway credential-expiry checks on create/resume in `control-plane.mjs`; verified by `GatewayGrantClientTest` (3/3) and `gateway.test.mjs` (3 new Phase 6 tests). Owner closed out M3 2026-12-27 with limits |
| P6.3 | Credential selection and inheritance logic | Done | [#166](https://github.com/inscope-xlabs/gitana/pull/166) | `TaskAuthorizationService.resolveCredentialSelection` (public `none`, private `explicit` active/unexpired/repo-match, private `inherit` single-match only with `CREDENTIAL_AMBIGUOUS` refusal); verified by `TaskAuthorizationServiceTest` (5/5) and `gateway.test.mjs`. Owner closed out M3 2026-12-27 with limits |
| P6.4 | Grant lifecycle implementation | Done | [#166](https://github.com/inscope-xlabs/gitana/pull/166) | `TaskAuthorizationModels.kt` (no `grantToken`/`linkToken` persisted; redacted `IssuedGrantSecret.toString()`), `TaskGrantCodec.kt` (distinct AAD `rorg_gateways|task_grants|v1`, fail-closed status decode), `GatewayRegistrationStore` grant CRUD + cascade delete + `revokeLocalGrantsForCredential`, bulk task suspend/resume/revoke, offline `revocationPendingSync` + retry, and `CredentialProvisioningService` local grant sync on rotate/validate-fail/revoke; verified by `TaskGrantCodecTest` (3/3) and `TaskAuthorizationServiceTest` (5/5). Owner closed out M3 2026-12-27 with limits |
| P6.5 | Authorization test suite | Done | [#166](https://github.com/inscope-xlabs/gitana/pull/166) | `:rorg:testDebugUnitTest --rerun-tasks` passed (114/114: incl. `TaskGrantCodecTest` 3/3, `GatewayGrantClientTest` 3/3, `TaskAuthorizationServiceTest` 5/5), `node --test modules/rorg/gateway/test/*.test.mjs` passed (26/26 across 8 suites), `compile_applet` succeeded. Owner closed out M3 2026-12-27 with limits |

### Phase 7 — Build Branch and GitBridge Integration

| ID | Deliverable | Status | Pull request | Evidence |
|---|---|---|---|---|
| P7.1 | Shared Gitana RORG client | Done | [#166](https://github.com/inscope-xlabs/gitana/pull/166) | `RorgRepositoryAccessClient` + `RepositoryAccessModels`. Owner closed out M3 2026-12-27 with limits |
| P7.2 | Build Branch integration | Done | [#166](https://github.com/inscope-xlabs/gitana/pull/166) | `RepositoryAccessPort` + host adapter (MOD-3). Owner closed out M3 2026-12-27 with limits |
| P7.3 | GitBridge integration | Done | [#166](https://github.com/inscope-xlabs/gitana/pull/166) | `RorgReadAccessContract` + host adapter. Owner closed out M3 2026-12-27 with limits |
| P7.4 | Updated task and handoff models | Done | [#166](https://github.com/inscope-xlabs/gitana/pull/166) | `AgentPromptBuilder.build(task, rorgAccess?)`. Owner closed out M3 2026-12-27 with limits |
| P7.5 | Integration tests | Done | [#166](https://github.com/inscope-xlabs/gitana/pull/166) | `RorgRepositoryAccessClientTest`, `AgentPromptRorgIntegrationTest`. Owner closed out M3 2026-12-27 with limits |

### Phase 8 — Agent Access and Delivery Mechanisms

| ID | Deliverable | Status | Pull request | Evidence |
|---|---|---|---|---|
| P8.1 | Direct HTTPS retrieval interface | Done | [#166](https://github.com/inscope-xlabs/gitana/pull/166) | `RorgDataPlaneClient` (HTTPS-only GET-only client for `RORG-DIRECT` `/v1/repo/*` with `Authorization: Bearer` and `RORG-LINK` `/v1/l/{token}/*` with no `Authorization` header, path traversal checks, bounded `5 MiB` raw read, `X-RORG-Content-Trust: untrusted`, secret redaction) and `AgentAccessDeliveryService` handoffs (`D-RORG-12` <= 900 s chat-only enforcement); verified by `RorgDataPlaneClientTest` (4/4) and `AgentAccessDeliveryServiceTest` (3/3). Owner closed out M3 2026-12-27 with limits |
| P8.2 | Connector-mediated access contract | Done | [#166](https://github.com/inscope-xlabs/gitana/pull/166) | Contract **deferred** for live implementation in v1 per `P1.1` §7 and `agent-classes-and-routes.md`: documented in [`rorg-agent-access-guide-v1.md`](rorg-agent-access-guide-v1.md) §3 with Kotlin `ConnectorAccessContract` and `DeferredConnectorAccessAdapter` returning `NO_VIABLE_PATH` (`CONNECTOR_DEFERRED`); verified by `AgentRouteSelectorTest` (5/5). Owner closed out M3 2026-12-27 with limits |
| P8.3 | Snapshot delivery implementation | Done | [#166](https://github.com/inscope-xlabs/gitana/pull/166) | **Deferred** in v1 per `D-RORG-03` (B) and `ADD-RORG-002` §2: `/v1/repo/snapshot` and `/v1/l/{token}/snapshot` return `501 SNAPSHOT_DEFERRED`; `AgentRouteSelector` and `AgentAccessDeliveryService` return `ACCESS_UNSUPPORTED` (`SNAPSHOT_DEFERRED`); Class C uses file-based `RORG-PASTE` only. Verified by `AgentRouteSelectorTest`, `RorgDataPlaneClientTest`, `AgentAccessDeliveryServiceTest`, and `gateway.test.mjs`. Owner closed out M3 2026-12-27 with limits |
| P8.4 | Restricted-agent compatibility tests | Done | [#166](https://github.com/inscope-xlabs/gitana/pull/166) | `AgentRouteSelectorTest` (5/5), `RorgDataPlaneClientTest` (4/4), `AgentAccessDeliveryServiceTest` (3/3), and `gateway.test.mjs` Phase 8 parity suite (1 new test): Class A/B/C routing & downgrades, `ACCESS_UNSUPPORTED` / `NO_VIABLE_PATH`, token-free untrusted `RORG-PASTE` framing & byte caps, `D-RORG-12` link rules, and audit/error redaction. `:rorg:testDebugUnitTest --rerun-tasks` (128/128), `node --test` (27/27), `compile_applet` succeeded. Owner closed out M3 2026-12-27 with limits |

### Phase 9 — Security, Integration and Release Validation

| ID | Deliverable | Status | Pull request | Evidence |
|---|---|---|---|---|
| P9.1 | RORG Security Assessment | In review | — (no `.git` repo in container) | [`rorg-security-assessment-v1.md`](rorg-security-assessment-v1.md) — full `T-01`–`T-18` audit, 7 Gate C invariants, 15/15 §6 scenario matrix (`security-phase9.test.mjs`), audit findings `RIR-031` & `RIR-032` |
| P9.2 | End-to-End Integration Test Report | In review | — (no `.git` repo in container) | [`rorg-e2e-integration-test-report-v1.md`](rorg-e2e-integration-test-report-v1.md) — `192/192` automated tests pass (`41/41` gateway JS, `144/144` `:rorg`, `3/3` `:bbranch` RORG, `4/4` `:app` RORG); 2026-12-28 live record & untested live matrix |
| P9.3 | Deployment and Installation Guide | In review | — (no `.git` repo in container) | [`rorg-deployment-and-installation-guide-v1.md`](rorg-deployment-and-installation-guide-v1.md) — 8-step install, `pat-verifier.mjs` redeploy, secrets/D1, lifecycle, manual CF cleanup, troubleshooting |
| P9.4 | Agent Access Guide | In review | — (no `.git` repo in container) | Updated [`rorg-agent-access-guide-v1.md`](rorg-agent-access-guide-v1.md) with Phase 9 validation & post-`RIR-006`/live-test caveats |
| P9.5 | RORG v1 Release Readiness Report | In review | — (no `.git` repo in container) | [`rorg-v1-release-readiness-report.md`](rorg-v1-release-readiness-report.md) — verdict: NO-GO for unconditional release pending live private-repo deploy & owner sign-off |

## Production release gates

| Gate | Description | Status | Evidence |
|---|---|---|---|
| Gate A | Deployment readiness | In progress | First-time public install passed 2026-12-28. Pending: redeploy with `pat-verifier.mjs`, live private PAT transfer, `keep_bindings` redeploy check (`RIR-015`), larger-file CPU/subrequests (`RIR-008`) |
| Gate B | Functional readiness | In progress | Public link + paste SHA-256 + restart passed 2026-12-28. Pending: live private-repo `direct`/`link`/`paste`, bridge sessions, task-end revocation, `RIR-013`, `RIR-030` |
| Gate C | Security readiness | In progress | All 15 `rorg-threat-model-v1.md` §6 automated scenarios pass (`41/41` gateway JS + `151/151` Kotlin RORG tests). Pending: live `RIR-009` with stored PAT, `CR-RORG-003`, `RIR-031`, `RIR-032` |

## History

| Date | Change |
|---|---|
| 2026-12-25 | Register established by plan review. No phases started. Authoritative plan remains unchanged. |
| 2026-12-25 | Drafted P1.1–P1.5 Phase 1 specification documents aligned with D-RORG-01–12 and ADD-RORG-001/002. Marked `In review` awaiting owner acceptance; nothing marked `Done`. |
| 2026-12-25 | Owner closed out Phase 1. P1.1–P1.5 promoted to v1.0.0 and marked `Done` (PR refs pending; no implementation/test evidence claimed). Phases 2 and 3 are unblocked under D-RORG-01 (A); live PAT transfer stays blocked until RIR-006 closes. |
| 2026-12-25 | Executed Phase 2 in `:rorg` (`P2.1`–`P2.5` marked `In review`, PR refs pending). 41/41 JVM unit tests pass via `./gradlew :rorg:testDebugUnitTest`; full build verified via `compile_applet`. `RIR-006` remains `Open` and live PAT transfer stays fail-closed. |
| 2026-12-25 | Executed Phase 3 in `modules/rorg/gateway/` (`P3.1`–`P3.5` marked `In review`, PR refs pending). Zero-dependency Web-Standard Cloudflare Workers package + D1 schema + GitHub GET-only adapter + automated test suite passing via `node --test`. `RIR-006`, `RIR-008`, `RIR-009` (live provisioned integration test), and `RIR-013` remain `Open`. |
| 2026-12-25 | Owner instructed close-out of M1. A review of `8efd3bb` (committed straight to `main`) found defects, fixed in #160. Phases 2 and 3 (`P2.1`–`P3.5`) marked `Done` with the limits listed above; Phase 1 commit references filled in. |
| 2026-12-25 | Executed Phase 4 in `:rorg` (`P4.1`–`P4.5` marked `In review`, PR ref pending). Packaged `modules/rorg/gateway/` runtime assets via AGP 9.1 `syncRorgGatewayAssets`, added encrypted `GatewayRegistrationStore` (isolated Keystore alias), `CloudflareDeploymentClient`, HTTPS-only `GatewayBootstrapClient`, 8-step idempotent `InstallationOrchestrator`, `RorgInstallScreen` / `RorgInstallEntry` wired into `BridgeNavHost.kt`. `:rorg:testDebugUnitTest` passed (63/63 tests; 21 new Phase 4 tests) and `compile_applet` passed. Live Cloudflare deploy, on-device Keystore test, and `RIR-006`/`008`/`009`/`013` remain open. |
| 2026-12-25 | Executed Phase 5 in `:rorg` and `modules/rorg/gateway/` (`P5.1`–`P5.5` marked `In review`, PR ref pending). Added `ProvisioningModels`, `GatewayAssociationCodec`, `GatewayRegistrationStore` association storage, `GatewayProvisioningClient`, `CredentialProvisioningService`, `GatewayCredentialsSection` UI, and `PUT` `transferId` idempotency in `control-plane.mjs`. `:rorg:testDebugUnitTest` passed (80/80 tests; 17 new Phase 5 tests), `node --test` passed (13/13), and `compile_applet` passed. Live CF deploy, on-device Keystore test, and `RIR-004`/`006`/`008`/`009`/`013` remain `Open`. |
| 2026-12-26 | M2 closure pass for Issues 1–15 (`RIR-014`–`RIR-028`). Fixed gateway issues 8 & 13, bundle checksum pinning & CF metadata checks, reinstall safety & lost-`201` recovery, Step 6 resume, `ON_RESUME` refresh, optional Step 7 PAT picker, `PatReadOnlyVerifier` (fail-closed default), cross-gateway revocation & decommissioning, install VM exception handling, retry config edits, reconnect auto-retry, and added requested test suites. Verified `:rorg:testDebugUnitTest --rerun-tasks` (103/103), `node --test modules/rorg/gateway/test/*.test.mjs` (23/23), and `compile_applet` (succeeded). Workspace has no `.git` repo (no commits/SHAs created). All Phase 4 & 5 rows remain `In review`; `RIR-004`/`006`/`008`/`009`/`013`/`014`–`028` remain `Open`. |
| 2026-12-26 | Executed Phase 6 (`P6.1`–`P6.5` marked `In review`, no `.git` repo in workspace). Added `com.inscopexlabs.gitana.rorg.auth.*` (`TaskAuthorizationModels`, `TaskGrantCodec`, `GatewayGrantClient`, `TaskAuthorizationService`), encrypted grant storage + cascade cleanup + `revokeLocalGrantsForCredential` in `GatewayRegistrationStore`, local grant sync in `CredentialProvisioningService`, and expired-credential checks on grant create/resume in `control-plane.mjs`. Verified `:rorg:testDebugUnitTest --rerun-tasks` (114/114), `node --test modules/rorg/gateway/test/*.test.mjs` (26/26), and `compile_applet` (succeeded). `RIR-003`, `RIR-006`, `RIR-009` remain `Open`. |
| 2026-12-26 | Executed Phase 7 (`P7.1`–`P7.5` In review). Shared client, Build Branch port + handoff, GitBridge contract, app adapters, tests. |
| 2026-12-26 | Owner instructed close-out of M2. A review of `98f3940` found defects in secret retention, install recovery, D1 reuse and revocation retry, fixed in #167. Phases 4 and 5 (`P4.1`–`P5.5`) marked `Done` with the M2 limits. |
| 2026-12-27 | Review of Phases 6 and 7: fixed resume undoing a revoke, lost offline pause and revocation, grants surviving gateway removal, the `/v1/repo/info` handoff URL and the bearer token in the prompt (#166). Phases 6 and 7 stay `In review`; Phase 7 wiring is open (RIR-029). |
| 2026-12-27 | Executed Phase 8 (`P8.1`–`P8.4` marked `In review`, no `.git` repo in workspace; Phase 7 remains `Not started`). Added `com.inscopexlabs.gitana.rorg.access.*` (`AgentAccessModels`, `AgentRouteSelector`, `RorgDataPlaneClient`, `AgentAccessDeliveryService`, `ConnectorAccessContract` + `DeferredConnectorAccessAdapter`), `modules/rorg/docs/rorg-agent-access-guide-v1.md`, and Phase 8 gateway parity test in `gateway.test.mjs`. `P8.2` connector implementation and `P8.3` snapshots remain deferred per `P1.1` §7 and `D-RORG-03` B / `ADD-RORG-002` §2. Verified `:rorg:testDebugUnitTest --rerun-tasks` (128/128), `node --test modules/rorg/gateway/test/*.test.mjs` (27/27), and `compile_applet` (succeeded). |
| 2026-12-27 | Owner instructed close-out of M3. Phase 7 was wired into the app (RIR-029), and Phase 8 review added SHA-256 verification of pasted files and a paste mode in the app (#166). Phases 6–8 (`P6.1`–`P8.4`) marked `Done` with the M3 limits. |
| 2026-12-28 | Recorded the owner's live Cloudflare test. No phase or gate status changed. |
| 2026-12-29 | RIR-006 closed; read-only token verifier added to the app and gateway. No phase or gate status changed. |
| 2026-12-29 | Executed Phase 9 (`P9.1`–`P9.5` marked `In review`; Gates A–C `In progress`). Audited gateway & `:rorg`/`:app` sources, added `modules/rorg/gateway/test/security-phase9.test.mjs`, drafted `P9.1`–`P9.3`/`P9.5`, updated `P9.4`, and logged `RIR-031` & `RIR-032`. Verified `node --test modules/rorg/gateway/test/*.test.mjs` (`41/41`, 11 suites), `:rorg:testDebugUnitTest` (`144/144`, 27 suites), `:bbranch:testDebugUnitTest --tests "com.inscopexlabs.gitana.bbranch.rorg.*"` (`3/3`, 1 suite), and `:app:testDebugUnitTest --tests "com.inscopexlabs.gitana.gitbridge.rorg.*"` (`4/4`, 1 suite). Live private-repo redeploy & owner sign-off remain pending. |
