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
| 2 | GitHub Credential Vault | In review | `:rorg` implemented; 41 JVM unit tests passing (`./gradlew :rorg:testDebugUnitTest`), awaiting owner review & PR merge (`RIR-006` stays Open) |
| 3 | RORG Gateway Core | In review | `modules/rorg/gateway/` implemented; 9/9 test cases passing (`node --test`), awaiting owner review, PR merge, and live Cloudflare deployment checks (`RIR-006`/`008`/`009`/`013` remain Open) |
| 4 | RORG Installation Module | Not started | — |
| 5 | Credential Provisioning and Gateway Registration | Not started | — |
| 6 | Task-Scoped Authorization | Not started | — |
| 7 | Build Branch and GitBridge Integration | Not started | — |
| 8 | Agent Access and Delivery Mechanisms | Not started | — |
| 9 | Security, Integration and Release Validation | Not started | — |

## Phases

### Phase 1 — Architecture and Contract Definition

| ID | Deliverable | Status | Pull request | Evidence |
|---|---|---|---|---|
| P1.1 | RORG Architecture Specification v1 | Done | — (PR ref pending) | Owner accepted 2026-12-25; [`rorg-architecture-v1.md`](rorg-architecture-v1.md) v1.0.0 |
| P1.2 | RORG API Contract v1 | Done | — (PR ref pending) | Owner accepted 2026-12-25; [`rorg-api-contract-v1.md`](rorg-api-contract-v1.md) v1.0.0 |
| P1.3 | RORG Credential and Authorization Model v1 | Done | — (PR ref pending) | Owner accepted 2026-12-25; [`rorg-credential-and-authorization-model-v1.md`](rorg-credential-and-authorization-model-v1.md) v1.0.0 |
| P1.4 | RORG Installation and Provisioning Contract v1 | Done | — (PR ref pending) | Owner accepted 2026-12-25; [`rorg-installation-and-provisioning-contract-v1.md`](rorg-installation-and-provisioning-contract-v1.md) v1.0.0 |
| P1.5 | Threat Model and Trust Boundary Specification | Done | — (PR ref pending) | Owner accepted 2026-12-25; [`rorg-threat-model-v1.md`](rorg-threat-model-v1.md) v1.0.0 |

### Phase 2 — GitHub Credential Vault

| ID | Deliverable | Status | Pull request | Evidence |
|---|---|---|---|---|
| P2.1 | GitHub Credential Vault component | In review | — (PR ref pending) | `CredentialRepository`, `CredentialVaultViewModel`, `CredentialVaultScreen`, `RorgVaultEntry` (unwired in `BridgeNavHost.kt` until integration) |
| P2.2 | Credential data model and repository association | In review | — (PR ref pending) | `CanonicalRepoId`, `CredentialMetadata`, `ValidationResult`, `TransferGateDecision`, `CredentialSelectionResult`; verified by `CanonicalRepoIdTest` |
| P2.3 | PAT validation service | In review | — (PR ref pending) | `PatFormatValidator`, `GitHubRemoteProbe`, `CloudflareRemoteProbe`, `WriteProbeEvaluator` (candidate P1.3 §4.2 probes not auto-run); verified by `PatFormatValidatorTest`, `GitHubRemoteProbeTest`, `WriteProbeEvaluatorTest` |
| P2.4 | Secure storage implementation | In review | — (PR ref pending) | `CredentialStore` (Android Keystore AES-256-GCM + `noBackupFilesDir/rorg_vault` + P1.3 §2.2 AAD + immutable `canonicalRepoId` + atomic rotation) and `CredentialIndexCodec`; verified by `CredentialIndexCodecTest` (on-device Keystore test pending) |
| P2.5 | Credential lifecycle tests | In review | — (PR ref pending) | `./gradlew :rorg:testDebugUnitTest` (41 tests passing): `CanonicalRepoIdTest`, `CredentialIndexCodecTest`, `PatFormatValidatorTest`, `GitHubRemoteProbeTest`, `WriteProbeEvaluatorTest`, `CredentialRepositoryTest` |

### Phase 3 — RORG Gateway Core

| ID | Deliverable | Status | Pull request | Evidence |
|---|---|---|---|---|
| P3.1 | RORG Gateway v1 | In review | — (PR ref pending) | `modules/rorg/gateway/src/{gateway,control-plane,data-plane,crypto,validation,response,types}.mjs` (hosting-independent router, P1.2/P1.3 aligned, `501 SNAPSHOT_DEFERRED`, default-deny `RIR-009`) |
| P3.2 | GitHub repository provider adapter | In review | — (PR ref pending) | `modules/rorg/gateway/src/github-adapter.mjs` (GET-only P1.2 §7 allowlist, 10 s timeout, anonymous public reads, streamed raw downloads with `X-RORG-Blob-SHA`) |
| P3.3 | Cloudflare deployment package | In review | — (PR ref pending) | `modules/rorg/gateway/src/worker.mjs`, `src/adapters/cloudflare-d1-store.mjs`, `migrations/0001_init.sql`, `wrangler.toml` (free-tier D1 + Worker Secret bindings; live deploy pending) |
| P3.4 | Gateway configuration specification | In review | — (PR ref pending) | `modules/rorg/gateway/README.md` |
| P3.5 | Automated API and security tests | In review | — (PR ref pending) | `modules/rorg/gateway/test/gateway.test.mjs` — 9/9 passing via `node --test modules/rorg/gateway/test/gateway.test.mjs` |

### Phase 4 — RORG Installation Module

| ID | Deliverable | Status | Pull request | Evidence |
|---|---|---|---|---|
| P4.1 | RORG Installation Android module | Not started | — | — |
| P4.2 | Hosting account connection flow | Not started | — | — |
| P4.3 | Deployment orchestration | Not started | — | — |
| P4.4 | Installation configuration model | Not started | — | — |
| P4.5 | Installation status and validation screens | Not started | — | — |

### Phase 5 — Credential Provisioning and Gateway Registration

| ID | Deliverable | Status | Pull request | Evidence |
|---|---|---|---|---|
| P5.1 | Gateway credential provisioning API | Not started | — | — |
| P5.2 | Secure credential transfer implementation | Not started | — | — |
| P5.3 | Gateway registration protocol | Not started | — | — |
| P5.4 | Credential-to-gateway association model | Not started | — | — |
| P5.5 | Provisioning validation tests | Not started | — | — |

### Phase 6 — Task-Scoped Authorization

| ID | Deliverable | Status | Pull request | Evidence |
|---|---|---|---|---|
| P6.1 | Task Authorization Service | Not started | — | — |
| P6.2 | Task Grant API | Not started | — | — |
| P6.3 | Credential selection and inheritance logic | Not started | — | — |
| P6.4 | Grant lifecycle implementation | Not started | — | — |
| P6.5 | Authorization test suite | Not started | — | — |

### Phase 7 — Build Branch and GitBridge Integration

| ID | Deliverable | Status | Pull request | Evidence |
|---|---|---|---|---|
| P7.1 | Shared Gitana RORG client | Not started | — | — |
| P7.2 | Build Branch integration | Not started | — | — |
| P7.3 | GitBridge integration | Not started | — | — |
| P7.4 | Updated task and handoff models | Not started | — | — |
| P7.5 | Integration tests | Not started | — | — |

### Phase 8 — Agent Access and Delivery Mechanisms

| ID | Deliverable | Status | Pull request | Evidence |
|---|---|---|---|---|
| P8.1 | Direct HTTPS retrieval interface | Not started | — | — |
| P8.2 | Connector-mediated access contract | Not started | — | — |
| P8.3 | Snapshot delivery implementation | Not started | — | — |
| P8.4 | Restricted-agent compatibility tests | Not started | — | — |

### Phase 9 — Security, Integration and Release Validation

| ID | Deliverable | Status | Pull request | Evidence |
|---|---|---|---|---|
| P9.1 | RORG Security Assessment | Not started | — | — |
| P9.2 | End-to-End Integration Test Report | Not started | — | — |
| P9.3 | Deployment and Installation Guide | Not started | — | — |
| P9.4 | Agent Access Guide | Not started | — | — |
| P9.5 | RORG v1 Release Readiness Report | Not started | — | — |

## Production release gates

| Gate | Description | Status | Evidence |
|---|---|---|---|
| Gate A | Deployment readiness | Not started | — |
| Gate B | Functional readiness | Not started | — |
| Gate C | Security readiness | Not started | — |

## History

| Date | Change |
|---|---|
| 2026-12-25 | Register established by plan review. No phases started. Authoritative plan remains unchanged. |
| 2026-12-25 | Drafted P1.1–P1.5 Phase 1 specification documents aligned with D-RORG-01–12 and ADD-RORG-001/002. Marked `In review` awaiting owner acceptance; nothing marked `Done`. |
| 2026-12-25 | Owner closed out Phase 1. P1.1–P1.5 promoted to v1.0.0 and marked `Done` (PR refs pending; no implementation/test evidence claimed). Phases 2 and 3 are unblocked under D-RORG-01 (A); live PAT transfer stays blocked until RIR-006 closes. |
| 2026-12-25 | Executed Phase 2 in `:rorg` (`P2.1`–`P2.5` marked `In review`, PR refs pending). 41/41 JVM unit tests pass via `./gradlew :rorg:testDebugUnitTest`; full build verified via `compile_applet`. `RIR-006` remains `Open` and live PAT transfer stays fail-closed. |
| 2026-12-25 | Executed Phase 3 in `modules/rorg/gateway/` (`P3.1`–`P3.5` marked `In review`, PR refs pending). Zero-dependency Web-Standard Cloudflare Workers package + D1 schema + GitHub GET-only adapter + automated test suite passing via `node --test`. `RIR-006`, `RIR-008`, `RIR-009` (live provisioned integration test), and `RIR-013` remain `Open`. |
