# Gitana Codebase Status Report

**Date:** 2026-12-29  
**Source:** Static inspection of modules, completion registers, issue registers, and documentation on disk.

---

## Repository Layout

Active Gradle modules (`settings.gradle.kts`): `:app`, `:bridge:{contracts,core,github,vault,storage,local,relay}`, `:task:contract`, `:bbranch`, `:gitclient`, and `:rorg` (plus the Cloudflare Worker gateway under `modules/rorg/gateway/`).

---

## 1. Build Branch Unified Pilot (`:bbranch`)

Source registers: `bbranch/docs/pilot/plan-completion-register.md`, `bbranch/docs/pilot/issues-register.md`.

### Phase Progress

- **Phase 0 (Decisions & Designs):** 5/6 Done (`P0.3` Threat model is still listed `Not started` in the register, though `design/threat-model.md` was drafted as part of `P4.0`).
- **Phase 1 (Containment):** 3/3 Done.
- **Phase 2 (Contract, Persistence, Migration):** 7/7 Done.
- **Phase 3 (Transition Authority):** 5/5 Done on `phase-3`, pending merge of draft PR `#149` to `main`.
- **Phase 4 (Recovery & Concurrency):** 0/5 Done (`Authorised` still `No` on all rows; owner approval/merge/CI pending):
  - **P4.0 (Token Persistence):** `In review` — Keystore storage implemented; pending physical-device upgrade/restart/backup check.
  - **P4.1 (Reconciliation):** `In review` — local tests pass (`OperationReconcilerTest`, `TaskRecoveryCoordinatorTest`).
  - **P4.2 (Credential-Aware Resume):** `In review` — local tests pass, including disk-backed Room restart/redaction tests (`CredentialAwareRecoveryCoordinatorTest`, `CredentialAwareRecoveryRoomTest`).
  - **P4.3 (Per-Task Concurrency):** `In review` — global mutex replaced with per-task locks, durable file lock + operation exclusion added, shared stores made thread-safe (`274/274` targeted tests across `38` suites passed locally, including `V31ConcurrencyAndDurableLockTest`).
  - **P4.4 (WorkManager / Local Background Work):** `Not started`.
- **Phases 5–7:** All `Not started` in the register (note: parts of `P5.1`–`P5.3` were pulled forward under `D-09` workflow merge Stages 1–5, and task package import/export from `bbranch/docs/pilot/task-package-plan.md` is implemented in `bbranch` and wired in `BridgeNavHost`, `BuildBranchScreen`, and `TaskScreen`).

### Acceptance Criteria & Issues

- **Acceptance criteria:** 2 Accepted (`AC-02`, `AC-11`), 1 Accepted in part (`AC-10`), 13 Not demonstrated.
- **Issues (`PIR-`):** 23 Open (notable: `PIR-001`, `PIR-003`, `PIR-007`, `PIR-008`, `PIR-009`, `PIR-010`, `PIR-012`, `PIR-014`, `PIR-015`, `PIR-016`), 5 Closed, 3 Fixed in `#149` (`PIR-028`, `PIR-029`, `PIR-033`), 1 Accepted (`PIR-022`), 1 Decided (`PIR-030`).
- **New extended docs:** Two new specs were added under `bbranch/docs/pilot/extended/`:
  - `Gitana_ABBM_Unified_Plan_and_Task_Derivation_Specification_v2.md`
  - `Gitana_Distributed_Task_Coordination_DTC_v1_Specification.md`
  - (`bbranch/docs/pilot/extended/README.md` is still a `todo` placeholder.)

---

## 2. RORG (`:rorg` & `modules/rorg/gateway/`)

Source registers: `modules/rorg/docs/plan-completion-register.md`, `modules/rorg/docs/issues-register.md`, `modules/rorg/docs/change-request-register.md`.

### Phase Progress & Gates

- **Phases 1–8 (`P1.1`–`P8.4`):** All marked `Done` (M1 merged in `#160`, M2 in `#167`, M3 in `#166`).
- **Phase 9 (Security, Integration & Release Validation):** `Not started` (`P9.1`–`P9.5`).
- **Production release gates (`Gate A` Deployment, `Gate B` Functional, `Gate C` Security):** All `Not started`.

### Recent Progress (2026-12-28 to 2026-12-29)

- **Live Cloudflare test (public repo, Android 10, free plan):** Passed install, registration, ownership check, health/ungranted/out-of-scope/revoked denials, public-repo link-mode reads, paste mode SHA-256 verification, restart persistence, and CPU budget (6 ms / 10 ms limit). One anonymous read hit GitHub's rate limit (`RIR-013`).
- **`RIR-006` (read-only PAT verification):** **Closed** on owner acceptance (`CR-RORG-004`). `GitHubPatReadOnlyVerifier.kt` and `pat-verifier.mjs` are implemented in the app and gateway with unit tests, **not yet redeployed or tested live against a private repository**.
- **`RIR-029` (Phase 7 app wiring):** **Closed** (wired via `RorgTaskAccess` / `RorgAccessDialog`).

### Key Open Items

- `RIR-030`: Access dialog does not pre-check repository visibility or path existence before granting.
- `RIR-013`: Anonymous GitHub rate limit on public repos (the new verifier accepts private-repo tokens only).
- `CR-RORG-003`: Proposed API contract update for pre-authentication rate limiting and `403` on revoked-credential `PUT`.
- `RIR-028`: Coding Standard 1 deviations/oversized files in Phase 4–5 Kotlin code.
- Live redeployment of the updated gateway bundle, real private-repository end-to-end verification, and full Phase 9 validation.

---

## 3. Tool Bridge (`bridge/`, `docs/x31/`)

Source register: `docs/x31/issues-register.md`.

- **14 tracked `IR-` issues:**
  - **3 Closed:** `IR-006`, `IR-009`, `IR-013`
  - **1 Accepted:** `IR-001`
  - **10 Open:** `IR-002`–`IR-005`, `IR-007`, `IR-008` (fix merged, awaiting deployed-relay check), `IR-010`–`IR-012`, `IR-014` (F3 G5 device Keystore check)

---

## Recommended Next Actions

1. **Merge & authorize Build Branch:** Merge `#149` (Phase 3), formally review/merge `P4.0`–`P4.3`, and decide whether to proceed with `P4.4` (WorkManager) or `P0.3` sign-off.
2. **Complete live RORG private-repo check:** Redeploy the updated gateway bundle (including `pat-verifier.mjs`), test a real private repository end to end, and fix `RIR-030` (pre-grant visibility/path validation) before starting Phase 9.
3. **Close small governance items:** Decide `CR-RORG-003` and verify `IR-008` / `IR-014` on deployed relay and device.
