# RORG v1: issues / defect register

Deficiencies, ambiguities, severity, implications and resolution status for the RORG implementation plan. Record only; do not invent resolution or implementation results.

## How to use it

- IDs are `RIR-nnn`, in order, never reused.
- **Type:** `Defect`, `Deviation`, `Gap`, `Ambiguity` or `Risk`.
- **Status:** `Open`, `Accepted` (owner) or `Closed`.
- **Severity:** `High` (blocks security, architecture or correct implementation), `Medium`, `Low`.
- Close only when the closing condition is met; record date and pull request; keep the entry.

## Summary

| ID | Issue | Severity | Type | Status |
|---|---|---|---|---|
| RIR-001 | Document lacks explicit version code and revision-history section | Low | Gap | Accepted |
| RIR-002 | Numbered section headings use escaped dots (`1\.`) | Low | Ambiguity | Accepted |
| RIR-003 | Agent authentication mechanism for task grants left to Phase 1 contracts | Medium | Gap | Open |
| RIR-004 | Exact secure transfer protocol for PATs from Android to Cloudflare Worker unspecified | Medium | Gap | Open |
| RIR-005 | Class C agent definition and retrieval fallback matrix incomplete | Medium | Gap | Accepted |
| RIR-006 | Read-only PAT cannot be proven by a permission query | High | Gap | Closed |
| RIR-007 | Class B agents cannot receive a grant as the plan stands | High | Gap | Accepted |
| RIR-008 | Repository snapshots may exceed free-tier limits | Medium | Risk | Open |
| RIR-009 | Gateway holds PATs before grants exist | High | Risk | Open |
| RIR-010 | Phase 7 needs retrieval methods defined in Phase 8 | Medium | Ambiguity | Accepted |
| RIR-011 | Minimum Cloudflare token and meaning of "revoke" undefined | Medium | Gap | Accepted |
| RIR-012 | Dependency map in §4 has lost its layout | Low | Defect | Closed |
| RIR-013 | Anonymous GitHub rate limit may block public-repository access | Medium | Risk | Open |
| RIR-014 | Failed verification after registration offered only Discard, orphaning deployed gateway (M2 #1) | High | Defect | Open |
| RIR-015 | Reinstall overwrote KEK / gateway ID on existing Worker and lost 201 led to permanent 409 (M2 #2) | High | Defect | Open |
| RIR-016 | Tokens added in Vault did not appear on return to Install screen (M2 #3) | High | Defect | Open |
| RIR-017 | Installation lacked optional multi-PAT selection and step-7 provisioning (M2 #4) | High | Gap | Open |
| RIR-018 | No verifier interface path existed for PAT read-only eligibility (M2 #5) | High | Gap | Open |
| RIR-019 | Revoking or deleting a Vault PAT did not revoke it across associated gateways (M2 #6) | High | Defect | Open |
| RIR-020 | Remove gateway deleted control key without revoking credentials or deletion guidance (M2 #7) | High | Defect | Open |
| RIR-021 | `PUT` credential rotation reactivated a revoked credential (M2 #8) | Medium | Defect | Open |
| RIR-022 | Install ViewModel lacked exception handling across storage, Keystore, and network calls (M2 #9) | Medium | Defect | Open |
| RIR-023 | Install retries reused cached account/Worker targets and ignored edited config (M2 #10) | Medium | Defect | Open |
| RIR-024 | Pending revocations retried only manually, not on reconnect (M2 #11) | Medium | Gap | Open |
| RIR-025 | Worker bundle lacked pinned checksum/manifest and CF deployment metadata check (M2 #12) | Low | Gap | Open |
| RIR-026 | Admin rate limit ran before HMAC authentication, allowing unauthenticated quota exhaustion (M2 #13) | Low | Defect | Open |
| RIR-027 | Missing M2 tests for Install VM, D1 adapter, bundle packaging, shared vectors, and CF steps (M2 #14) | Low | Gap | Open |
| RIR-028 | Phase 4 & 5 Kotlin files have unmet Coding Standard 1 (Stages 2–3) requirements (M2 #15) | Low | Deviation | Open |
| RIR-029 | Phase 7 is not wired into the app | High | Gap | Closed |
| RIR-030 | Repository access accepts wrong visibility and missing paths without warning | Medium | Defect | Open |
| RIR-031 | `github-adapter.mjs` uses `redirect: 'follow'` instead of `redirect: 'manual'` | Low | Risk | Open |
| RIR-032 | Control-plane ID decoding lacks `try/catch`/`isSafeId` and `pat-verifier.mjs` lacks `HTTP 410` Issues message | Low | Defect | Open |

## Entries

### RIR-001: Missing document version code

The change-control preamble requires a version code and revision date on correction, yet the plan contains no version field or history table.

**Implication:** Future authorised corrections cannot follow the stated versioning convention without first adding a baseline version.

**Closes when:** Owner accepts a baseline version (e.g. 1.0.0) via addendum or direct authorised insertion, or records that versioning begins on first correction.

**Notes:** Not a material technical or security defect; recorded externally per change-control rules. 2026-12-25 plan review.

**Update 2026-12-25:** Accepted by the owner (option A): versioning starts at 1.0.0 on the first authorised correction.

### RIR-002: Escaped heading syntax

Several headings appear as `### 1\. Purpose`. This is valid escaped Markdown but can render inconsistently across renderers.

**Implication:** Minor readability / tooling friction; does not compromise interpretation of requirements.

**Closes when:** Owner accepts as intentional or authorises a pure-Markdown normalisation (outside direct-correction authority if treated as preference).

**Update 2026-12-25:** Accepted by the owner (option A): the escaped headings stay as they are.

### RIR-003: Task-grant authentication to agents

Phase 1 tasks include “Define authentication between Gitana and RORG” and the decision table mentions “Protected delivery of task-scoped credentials”. The concrete mechanism (signed URL, short-lived bearer, mutual TLS, connector-mediated) is not fixed.

**Implication:** Implementers of Phases 6–8 cannot proceed without the Phase 1 contract decision.

**Closes when:** Phase 1 API / authorization model specifies the mechanism and acceptance tests exist.

**Update 2026-12-25:** Mechanism specified in accepted Phase 1 contracts (`P1.2` §2, `P1.3` §5). Still `Open` until Phase 6–8 acceptance tests exist.

**Update 2026-12-26 (Phase 6):** Phase 6 Task Grant API, `TaskAuthorizationService`, and grant lifecycle implemented in `:rorg` (`com.inscopexlabs.gitana.rorg.auth.*`) with 11 new JVM tests (`:rorg:testDebugUnitTest` 114/114) and 3 new gateway tests (`node --test` 26/26). Still `Open` until Phase 7–8 acceptance tests exist.

**Update 2026-12-27 (Phase 8):** Phase 8 `RORG-DIRECT`, `RORG-LINK`, and `RORG-PASTE` delivery layer implemented in `:rorg` (`com.inscopexlabs.gitana.rorg.access.*`) with 12 new JVM tests (`:rorg:testDebugUnitTest` 128/128) and 1 new gateway parity test (`node --test` 27/27). Still `Open` until Phase 7 acceptance tests also exist and the owner closes the item.

### RIR-004: PAT transfer protocol

Phase 2 notes that Android Keystore does not secure transfer, and Phase 5 requires “secure credential transfer”. The concrete protocol (envelope encryption, one-time provisioning token, etc.) is left to Phase 1 / 5 design.

**Implication:** Security-critical path; absence of the protocol is intentional for Phase 1 but is an essential missing requirement until defined.

**Closes when:** Installation and Provisioning Contract v1 defines the transfer and storage model and tests exist.

**Update 2026-12-25:** Transfer and envelope-storage model specified in accepted Phase 1 contract (`P1.4` §5, `P1.3` §3). Still `Open` until Phase 5 tests exist.

**Update 2026-12-25 (Phase 5):** Phase 5 client transfer protocol (`GatewayProvisioningClient`, `CredentialProvisioningService`, `GatewayAssociationCodec`) and gateway `PUT` `transferId` idempotency implemented with 17 new JVM tests (`:rorg:testDebugUnitTest` 80/80) and 13/13 `gateway.test.mjs` tests passing. Kept `Open` pending PR merge and owner review; live PAT transfer remains blocked fail-closed by `RIR-006`.

### RIR-005: Class C agent fallback

Phase 8 acknowledges restricted agents and snapshot delivery, yet does not enumerate which agent classes are in scope for v1 or the exact fallback matrix when neither HTTPS nor snapshot is available.

**Implication:** Acceptance criteria for Phase 8 remain partially open until the matrix is written in the contracts.

**Closes when:** Phase 1 or Phase 8 deliverables include an explicit agent-class matrix and “no viable path” signalling.

**Update 2026-12-25:** agent classes are now defined in [classes and routes](../../../docs/agent-classes-and-routes.md) (D-RORG-11). The Phase 8 matrix still has to be written into the contracts. RIR-003 is narrowed by D-RORG-07: no agent identity is needed.

**Update 2026-12-25:** D-RORG-03 (B) defers snapshot delivery; Class C uses alternative handoff. Still open: the Class C fallback matrix and "no viable path" signalling in the contracts.

**Update 2026-12-25 (Phase 1 closeout):** `Accepted`. Explicit agent-class/route fallback matrix and `ACCESS_UNSUPPORTED` (`NO_VIABLE_PATH`) signalling are now in accepted `P1.1` §7 & §7.1. Pull-request reference pending.

**Update 2026-12-27 (Phase 8):** Implemented in `AgentRouteSelector` and `AgentAccessDeliveryService` with unit tests (`AgentRouteSelectorTest` 5/5, `AgentAccessDeliveryServiceTest` 3/3) and documented in `rorg-agent-access-guide-v1.md`. Status remains `Accepted`.

### RIR-006: Proving read-only access

GitHub offers no way to query a fine-grained PAT's permissions ([community discussion](https://github.com/orgs/community/discussions/156115)). A successful read does not show that writing is impossible.

**Proposed path (to test with real tokens):** refuse classic PATs; guide the user to create a one-repository token with Contents: read; probe write permissions of concern with deliberately invalid requests that cannot change anything, accepting only an explicit permission refusal. GitHub does not document whether permission is checked before validation. Probes cover only what is probed and may not reveal other repositories the token reaches. Alternative: GitHub App installation tokens, which state their permissions but change the PAT design.

**Closes when:** tests show read-only tokens pass and write-capable tokens fail, and the owner accepts the stated limits.

**Update 2026-12-25:** Owner chose direction A: fine-grained PATs, classic PATs refused, non-mutating write-permission probes, only an explicit permission refusal accepted. The owner reviews probe limits after real-token testing. Still open: those tests and the owner's acceptance of the limits.

**Update 2026-12-25 (draft review):** ADD-RORG-001 §4 also requires repository scope to be shown, which the drafted gate does not yet do. Real-token tests added in the credential model §4.3. The rule is unchanged and transfer stays blocked.

**Update 2026-12-29 (closed):** the owner ran the probes three times with real tokens. Every run refused the read-only token on all six probes and gave the write token a validation error on all six, with no repository change. A one-repository token listed one private repository; two-repository and all-repositories tokens listed two. The owner accepted the limits (quoted in `CR-RORG-004`). Also not detected: an all-repositories token where the owner has one private repository, and public repositories. The verifier is implemented in the app and gateway with fake-response tests; it has not yet run live.

### RIR-007: Class B grant delivery

A GET-only agent cannot send headers, so the grant must be in the URL, and Phase 8 bars it from ordinary handoff text.

**Closes when:** D-RORG-12 is decided and reflected in the access contract.

**Update 2026-12-25:** D-RORG-12 decided (A, 15-minute maximum, revoked at task end; ADD-RORG-002). Still open: reflect it in the access contract.

**Update 2026-12-25 (Phase 1 closeout):** `Accepted`. Reflected in accepted `P1.2` §3.5 and `P1.3` §5.5 (15-min max TTL, revoked at task end, never in public README, redacted from logs). Implementation tests tracked in `P1.5` §6. Pull-request reference pending.

**Update 2026-12-27 (Phase 8):** `RORG-LINK` client separation, `<= 900 s` TTL, chat-only / non-README enforcement, `SNAPSHOT_DEFERRED`, untrusted headers, and `/v1/l/<REDACTED>/` log redaction verified in `RorgDataPlaneClientTest` (4/4), `AgentAccessDeliveryServiceTest` (3/3), and `gateway.test.mjs` (27/27). Status remains `Accepted`.

### RIR-008: Snapshots on the free tier

The free plan allows [10 ms CPU and 50 subrequests per request](https://developers.cloudflare.com/workers/platform/limits/). **Proposed path:** serve single files from a manifest, build snapshots on the phone, and make gateway-built snapshots a paid opt-in (D-RORG-05).

**Closes when:** a prototype shows the chosen method within free-tier limits.

**Update 2026-12-25:** D-RORG-03 (B) defers snapshot delivery. Still open: a prototype showing the retrieval method kept in v1 is within free-tier limits, or owner acceptance that this issue waits with snapshots.

**Update 2026-12-28 (live test):** the owner ran the gateway on the Cloudflare free plan and reported 6 ms CPU (limit 10 ms) during single-file and info reads. One small file only; subrequest counts and large files were not measured. Status stays `Open` for the owner to decide.

### RIR-009: PATs before grants

PATs are provisioned in Phase 5; grants arrive in Phase 6. **Proposed path:** from Phase 3, refuse all private access without a valid grant.

**Closes when:** a test shows a provisioned gateway refuses ungranted private access.

**Update 2026-12-26 (Phase 6):** Default-deny and expired-credential rejection verified in mocked gateway tests (`gateway.test.mjs` 26/26) and `:rorg:testDebugUnitTest` (114/114). Still `Open` pending live provisioned Cloudflare deployment test.

**Update 2026-12-28 (live test):** the deployed gateway refused a request without a grant (`GRANT_MISSING`), a path outside the grant (`PATH_FORBIDDEN`) and a revoked grant (`GRANT_REVOKED`). No PAT was provisioned, so ungranted private access with a stored credential is still untested. Status stays `Open`.

### RIR-010: Phase order

**Proposed path:** settle the retrieval-method contract in Phase 1.

**Closes when:** the contract exists before Phase 7 handoffs are built.

**Update 2026-12-25 (Phase 1 closeout):** `Accepted`. Retrieval-method contract and fallback matrix accepted in `P1.1` §7 and `P1.2` §3.5 prior to Phase 7. Pull-request reference pending.

### RIR-011: Cloudflare credential

**Proposed path:** record minimum token permissions in Phase 1. "Revoke" deletes the stored copy and sends the user to Cloudflare to invalidate the token, unless a broader permission is approved.

**Closes when:** the Installation and Provisioning Contract defines both.

**Update 2026-12-25:** Owner chose direction A: "revoke" deletes Gitana's stored copy and directs the user to Cloudflare to invalidate the token. Still open: the Installation and Provisioning Contract must define this and the minimum permissions.

**Update 2026-12-25 (Phase 1 closeout):** `Accepted`. Both minimum Cloudflare token permissions and local-revoke semantics are defined in accepted `P1.4` §2. Implementation tests remain part of Phases 2 & 4. Pull-request reference pending.

### RIR-012: Dependency map layout

The §4 diagram reads as a flat list. A formatting correction is permitted by the plan's change control.

**Closes when:** the layout is restored with a version and date update.

**Update 2026-12-25:** Owner approved the layout correction (option A) in a dedicated pull request. Still open until that pull request is merged.

**Update 2026-12-25 (Phase 1 closeout):** Restored §4 diagram is present in `rorg-v1.md` v1.0.0; kept `Open` until PR merge reference is recorded.

**Closed 2026-12-25:** merged in [#158](https://github.com/inscope-xlabs/gitana/pull/158).

### RIR-013: Anonymous GitHub rate limit

The plan reads public repositories without authentication. GitHub limits unauthenticated REST requests to [60 per hour per IP address](https://docs.github.com/en/rest/using-the-rest-api/rate-limits-for-the-rest-api). Workers send requests from shared addresses, so the allowance may be used up by other traffic.

**Implication:** public-repository reads may fail with rate-limit errors. Not yet measured.

**Proposed path:** measure from a deployed Worker. If it is a problem, allow an optional user-supplied read-only token for public repositories, which the plan permits for a supported operational reason.

**Closes when:** measurements exist and the public-repository handling is settled in the contracts.

**Update 2026-12-28 (live test):** observed. One anonymous public read through the deployed gateway returned `RATE_LIMITED` (upstream GitHub limit); a later read succeeded. Frequency is unmeasured. The proposed optional read-only token depends on RIR-006. Status stays `Open`.

**Update 2026-12-29:** RIR-006 is closed, but its verifier accepts a token only for a private repository, so the optional token for public repositories is not available. Status stays `Open`.

### RIR-014: Failed verification after registration dead end (M2 #1)

After `registerGateway` succeeded, a subsequent verification failure offered only Discard, orphaning the deployed Worker.

**Closes when:** Verified in PR merge and owner review.

**Update 2026-12-26 (M2 closure):** Fixed in code (resume straight to Step 6 using saved control key, `Retry Verification` button, across restarts). Tests: `InstallationOrchestratorTest."Issue 1 - resumes directly to verification after registration and app restart"`, `RorgInstallViewModelTest."Issue 1 - canRetryDirectly is true for registered attempt pending verification"`. Status remains `Open` pending git commit/PR merge (workspace has no `.git` repo) and on-device check.

### RIR-015: Reinstall overwrote existing gateway KEK/identity and lost 201 recovery (M2 #2)

Ticking "update existing" reused D1 and overwrote `RORG_KEK_V1` before hitting `409`; a dropped `201` registration response caused a permanent `409`.

**Closes when:** Verified in PR merge and live Cloudflare test.

**Update 2026-12-26 (M2 closure):** Fixed in code (distinguishes code-only redeploy when local registration exists vs hard stop when none exists; persists pending control key before `registerGateway` and recovers lost `201` via signed identity check). Tests: `InstallationOrchestratorTest."Issue 2 - existing worker with local registration performs code-only redeploy without overwriting secrets"`, `InstallationOrchestratorTest."Issue 2 - existing worker without local registration stops even when allowUpdateExistingWorker is true"`, `InstallationOrchestratorTest."Issue 2 - recovers when registerGateway response is lost using saved control key"`. Remains `Open` pending PR merge and live CF deploy.

**Update 2026-12-28 (live test):** a first-time install deployed, registered and verified. Reinstall and lost-response recovery were not exercised live. Status unchanged.

### RIR-016: Vault tokens stale on return to Install screen (M2 #3)

Returning from "Open vault" did not reload newly saved tokens, and refreshing risked clobbering edited install config.

**Closes when:** Verified in PR merge and on-device UI check.

**Update 2026-12-26 (M2 closure):** Fixed via `ON_RESUME` refresh in `RorgInstallScreen` and `hasUserEditedConfig` guard in `RorgInstallViewModel`. Test: `RorgInstallViewModelTest."Issue 3 - refresh reloads newly added vault tokens without clobbering user edits"`. Remains `Open` pending PR merge and on-device check.

### RIR-017: Installation lacked optional multi-PAT selection (M2 #4)

Install flow had no way to select saved PATs to provision during Step 7.

**Closes when:** Verified in PR merge and owner review (`RIR-006` still gates live PAT transfer).

**Update 2026-12-26 (M2 closure):** Fixed in `InstallationConfig`, `GatewayRegistrationCodec`, `InstallationOrchestrator`, `RorgInstallViewModel`, and `RorgInstallScreen` (optional multi-PAT picker with `RIR-006` fail-closed badge and repo confirmations; gateway install still succeeds if PAT transfer is blocked). Test: `InstallationOrchestratorTest."Issue 4 - step 7 runs optional PAT provisioning and keeps gateway succeeded when blocked by RIR-006"`. Remains `Open` pending PR merge and on-device check.

### RIR-018: Missing `PatReadOnlyVerifier` path for PAT eligibility (M2 #5)

No interface existed to evaluate read-only PAT probes without hardcoding flags.

**Closes when:** Verified in PR merge (`RIR-006` remains `Open` separately until real-token probes run and owner accepts limits).

**Update 2026-12-26 (M2 closure):** Added `PatReadOnlyVerifier` + fail-closed `FailClosedPatReadOnlyVerifier` default in `CredentialRepository.verifyReadOnlyScope`. Production code never sets `rir006ProbesVerified = true` or `rir006Accepted = true`. Tests: `PatReadOnlyVerifierTest."default FailClosedPatReadOnlyVerifier keeps rir006ProbesVerified false"`, `PatReadOnlyVerifierTest."test-only verifier toggles rir006ProbesVerified strictly on Verified outcome"`. Remains `Open` pending PR merge.

### RIR-019: Vault revoke/delete skipped gateway revocation (M2 #6)

Revoking or deleting a PAT in the vault left it active on associated gateways.

**Closes when:** Verified in PR merge and live multi-gateway test.

**Update 2026-12-26 (M2 closure):** Added `CredentialProvisioningService.revokeCredentialAcrossGateways` and wired `CredentialVaultViewModel` (`revokeLocal` / `delete`) to revoke across all associated gateways first, preserving `REVOCATION_PENDING_SYNC` when unreachable. Test: `CredentialVaultViewModelTest."Issue 6 - revokeLocal and delete revoke across online and offline gateways first"`. Remains `Open` pending PR merge.

### RIR-020: Remove gateway skipped credential revocation and CF deletion guidance (M2 #7)

Removing a gateway deleted its control key without revoking provisioned credentials or explaining Cloudflare Worker/D1 cleanup.

**Closes when:** Verified in PR merge and on-device UI check.

**Update 2026-12-26 (M2 closure):** Added `CredentialProvisioningService.decommissionGateway`, explicit pending-revocation warning + optional forced local removal, and Cloudflare Dashboard Worker/D1 cleanup steps in `RorgInstallScreen`. Test: `RorgInstallViewModelTest."Issue 7 - confirmRemoveGateway enforces revoke-first and allows forced local removal"`. Remains `Open` pending PR merge and on-device check.

### RIR-021: `PUT` reactivated revoked credentials (M2 #8)

Gateway `handleReplaceCredential` accepted `PUT` on a `REVOKED` credential and reactivated it.

**Closes when:** Verified in PR merge and live gateway deployment.

**Update 2026-12-26 (M2 closure):** Reproduced failing test (`200 !== 403`), fixed in `modules/rorg/gateway/src/control-plane.mjs` to return HTTP `403` with documented `ERROR_CODES.GRANT_REVOKED`. Test: `gateway.test.mjs` `"Issue 8: refuses PUT reactivation of a revoked credential"`. Remains `Open` pending PR merge and live deploy.

### RIR-022: Missing exception handling in `RorgInstallViewModel` (M2 #9)

Storage, Keystore, and network errors could crash or leave busy flags stuck in `RorgInstallViewModel`.

**Closes when:** Verified in PR merge and on-device check.

**Update 2026-12-26 (M2 closure):** Wrapped every coroutine in `try/catch` (rethrowing `CancellationException`), resetting loading/busy flags and surfacing user-visible errors with retry where applicable. Test: `RorgInstallViewModelTest."Issue 9 - exceptions in storage do not crash and reset loading state"`. Remains `Open` pending PR merge.

### RIR-023: Install retries ignored edited Worker/D1 config (M2 #10)

Retries reused cached account/Worker targets and ignored later user edits prior to upload.

**Closes when:** Verified in PR merge and on-device check.

**Update 2026-12-26 (M2 closure):** Cleared cached targets on retry config edits before upload (rejecting account/workerName changes post-upload) and forwarded edited config from `RorgInstallViewModel`. Test: `InstallationOrchestratorTest."Issue 10 - retry before upload respects edited worker and D1 names"`. Remains `Open` pending PR merge.

### RIR-024: Pending revocations did not retry on reconnect (M2 #11)

Pending revocations required tapping a manual retry button after coming back online.

**Closes when:** Verified in PR merge and on-device connectivity test.

**Update 2026-12-26 (M2 closure):** Added `NetworkConnectivityMonitor` (`AndroidNetworkConnectivityMonitor` via `ConnectivityManager.NetworkCallback`) and guarded auto-retry via `retryAllPendingRevocations()` in `RorgInstallViewModel`. Test: `RorgInstallViewModelTest."Issue 11 - auto retries pending revocations when connectivity returns"`. Remains `Open` pending PR merge and on-device test.

### RIR-025: Missing CF deployment metadata check and pinned Worker bundle checksum (M2 #12)

Packaged Worker assets lacked a version/SHA-256 manifest, and Step 6 did not verify Cloudflare `/settings` and `/subdomain` metadata.

**Closes when:** Verified in PR merge and live CF deploy.

**Update 2026-12-26 (M2 closure):** `SyncRorgGatewayAssetsTask` now writes `rorg_gateway/bundle-manifest.json` (`bundleVersion = "1.0.0"`, per-file + aggregate SHA-256); `WorkerBundleLoader` verifies hashes fail-closed; `CloudflareDeploymentClient.getWorkerDeploymentMetadata` checks D1 binding, `compatibility_date`, and `workers.dev` enablement in Step 6. Tests: `WorkerBundlePackagingTest` (2/2), `CloudflareDeploymentClientTest."getWorkerDeploymentMetadata verifies D1 binding and workers dev route"`, `InstallationOrchestratorTest."Issue 12 - fails verification when Cloudflare deployment metadata lacks D1 binding"`. Remains `Open` pending PR merge and live deploy.

### RIR-026: Admin rate limit ran before authentication (M2 #13)

Unauthenticated callers hit the shared `admin:${gatewayId}` 30/min bucket before HMAC verification, letting floods lock out the legitimate owner.

**Closes when:** Verified in PR merge and live CF deploy.

**Update 2026-12-26 (M2 closure):** Reproduced failing test (`429 !== 200`), added `ADMIN_UNAUTH_RATE_LIMIT_PER_MIN: 20` keyed by hashed IP for `/v1/admin/register` and auth failures, and moved `admin:${gatewayId}` quota after HMAC + nonce checks. Test: `gateway.test.mjs` `"Issue 13: unauthenticated floods are rate-limited without exhausting authenticated admin quota"`. Remains `Open` pending PR merge and live deploy.

### RIR-027: M2 test suite gaps (M2 #14)

Missing automated tests for Install VM, D1 adapter, Worker bundle packaging, shared JS/Kotlin vectors, and CF migration/secret/subdomain steps.

**Closes when:** Verified in PR merge and CI run.

**Update 2026-12-26 (M2 closure):** Added `RorgInstallViewModelTest` (5), `d1-adapter.test.mjs` (5, real SQLite via `node:sqlite`), `WorkerBundlePackagingTest` (2), `shared-vectors.test.mjs` (3) + `SharedContractVectorsTest` (2), and 4 new tests in `CloudflareDeploymentClientTest` (total 9). Gateway JS suite: `23/23` pass; Kotlin `:rorg:testDebugUnitTest`: `103/103` pass; `compile_applet` succeeded. Remains `Open` pending PR merge and CI run.

### RIR-028: Unmet Coding Standard 1 (Stages 2–3) items in Phase 4 & 5 Kotlin files (M2 #15)

Audit against `docs/Coding Standards.md` Standard 1 (Stages 1–3) found remaining gaps: Hilt/Koin DI intentionally omitted (per task hard limit forbidding new DI framework), `RorgInstallUiState` is a flat `data class` rather than a sealed `Loading | Success | Error | Empty` hierarchy, `SavedStateHandle` is not wired for process-death restoration, and several files exceed 500 lines (`InstallationOrchestrator.kt` 1028L, `RorgInstallScreen.kt` 934L, `CredentialProvisioningService.kt` 850L, `RorgInstallViewModel.kt` 846L).

**Closes when:** Owner accepts deviations or schedules refactoring PRs.

### RIR-029: Phase 7 is not wired into the app

Found in review 2026-12-27. Nothing in production constructs `RorgBackedRepositoryAccessPort` or `RorgBackedReadAccessPort`, so no task requests a grant. Still to do:

1. Inject the port into `BuildBranchGraph`, and add gateway, credential and path options to task creation.
2. Pin the grant to the task branch head after the task files are committed (they are written after `baseCommitSha`, so a grant at that SHA cannot read them).
3. Add protected delivery of the direct grant token; the handoff prompt deliberately omits it.
4. Revoke and suspend grants on task end and pause (Phase 6 lifecycle has no app caller).
5. Add a GitBridge consumer for the read port.
6. State an alternative retrieval method and the unsupported case in the handoff.

**Resolution (2026-12-27, #166):** closed on the owner's instruction; the code merged in #166. (1) Ports are wired through `RorgTaskAccess`; access is granted from a button after task creation, not as task-creation options. (2) Grants pin the current branch head. (3) The token is copied separately to the sensitive clipboard. (4) Ended tasks are revoked and paused sessions suspended at the next reconciliation. (5) Bridge sessions use the read port. (6) The handoff names link mode, paste mode and the unsupported case. Verified by `RorgTaskAccessTest` in CI; not tested on a device or against a live gateway. Remaining limits are listed under "M3 limits" in the plan completion register.

### RIR-030: Grants are not checked against the repository

Found in the 2026-12-28 live test. The access dialog granted a private repository as public; it failed only at read time with `NOT_FOUND`. It also accepted the path `README md`, which does not exist. Neither exposes data.

**Proposed path:** check visibility and that each named path exists before issuing a grant.

**Closes when:** the dialog refuses or warns in both cases, with tests.

### RIR-031: `github-adapter.mjs` follows upstream redirects

Found in the 2026-12-29 Phase 9 security audit. `modules/rorg/gateway/src/github-adapter.mjs:61` uses `redirect: 'follow'` on `githubGet`, whereas `pat-verifier.mjs:47` uses `redirect: 'manual'` and `GitHubPatReadOnlyVerifier.kt:33` sets `followRedirects(false)`. While Web `fetch` strips `Authorization` on cross-origin redirects, a same-origin GitHub redirect for a renamed or transferred repository would forward `Authorization: Bearer <pat>` before `full_name` is rechecked; only `getRepo` validates `full_name`.

**Proposed path:** switch `githubGet` to `redirect: 'manual'` after verifying live GitHub raw blob responses.

**Closes when:** `githubGet` refuses unexpected redirects (or explicitly validates redirect targets), with tests.

### RIR-032: Control-plane path-ID validation and `HTTP 410` message parity

Found in the 2026-12-29 Phase 9 security audit. In `modules/rorg/gateway/src/control-plane.mjs` lines 424, 467, 589, and 598, `decodeURIComponent` is called without `try/catch` or `isSafeId(...)` validation; malformed percent-encoding throws `URIError` (returning `500` instead of `400 INVALID_REQUEST`). SQL injection is not possible because `cloudflare-d1-store.mjs` parameterizes all queries with `.bind(...)`. Separately, `pat-verifier.mjs` returns a generic `HTTP 410` `AMBIGUOUS_REFUSED` error instead of the Kotlin verifier's `"Enable Issues on the repository, then check again."` Both fail closed.

**Closes when:** malformed/unsafe IDs return `400 INVALID_REQUEST` and `pat-verifier.mjs` matches the `410` hint, with tests.

## History

| Date | Change |
|---|---|
| 2026-12-25 | Register established. Five issues recorded from plan review. No critical defects requiring direct plan correction identified. |
| 2026-12-25 | Added RIR-006 to 012; updated RIR-003 and 005. |
| 2026-12-25 | Owner accepted RIR-001 and 002; chose directions for RIR-006, 011 and 012; updated RIR-005, 007 and 008. |
| 2026-12-25 | Added RIR-013; updated RIR-006 after review of the Phase 1 drafts. |
| 2026-12-25 | Phase 1 closeout: marked contract-only items RIR-005, RIR-007, RIR-010 and RIR-011 `Accepted` (PR refs pending). Updated RIR-003, RIR-004 and RIR-012. High-severity RIR-006 and RIR-009, plus RIR-003, RIR-004, RIR-008, RIR-012 and RIR-013, remain `Open`. |
| 2026-12-25 | Closed RIR-012 (#158 merged). |
| 2026-12-25 | Phase 5 note added to RIR-004 (Android client transfer, association codec, `PUT` `transferId` idempotency, and tests implemented). RIR-004, RIR-006, RIR-008, RIR-009, and RIR-013 remain `Open` pending PR merge, live testing, and owner review. |
| 2026-12-26 | M2 closure pass: added RIR-014 through RIR-028 (Issues 1–15). Verified `node --test modules/rorg/gateway/test/*.test.mjs` (23/23), `./gradlew :rorg:testDebugUnitTest --rerun-tasks` (103/103), and `compile_applet` (succeeded). Workspace has no `.git` repository, so commits/PR SHAs could not be created; all RIR-014–028 plus RIR-004, RIR-006, RIR-008, RIR-009, and RIR-013 remain `Open`. |
| 2026-12-26 | Phase 6 update on RIR-003 and RIR-009 (`com.inscopexlabs.gitana.rorg.auth.*`, expired-credential checks in `control-plane.mjs`, `:rorg:testDebugUnitTest` 114/114, `node --test` 26/26, `compile_applet` succeeded). RIR-003, RIR-006, and RIR-009 remain `Open`. |
| 2026-12-26 | M2 close-out (#167): fixed gaps left in `98f3940` for RIR-014, 015 and 019 (secret retention on redeploy, resume after restart, lost-response recovery, D1 reuse, rejected revocation). RIR-025, 026 and 028 carry forward as M2 limits. |
| 2026-12-27 | RIR-029 recorded. |
| 2026-12-27 | Phase 8 update notes added to RIR-003, RIR-005, and RIR-007 (`com.inscopexlabs.gitana.rorg.access.*`, `rorg-agent-access-guide-v1.md`, `:rorg:testDebugUnitTest` 128/128, `node --test` 27/27, `compile_applet` succeeded). RIR-003, RIR-006, and RIR-009 remain `Open`. |
| 2026-12-27 | Closed RIR-029 with the M3 limits (#166). |
| 2026-12-28 | Recorded live Cloudflare test results for RIR-008, RIR-009, RIR-013 and RIR-015; added RIR-030. |
| 2026-12-29 | Closed RIR-006 on the owner's acceptance (CR-RORG-004). |
| 2026-12-29 | Phase 9 security audit: added RIR-031 and RIR-032. |
