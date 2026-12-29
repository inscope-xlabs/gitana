# Gitana Codebase Status Report

**Date:** 2026-12-29 (revised the same day after checking against the code and GitHub)  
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
- **Phase 3 (Transition Authority):** 5/5 Done. `#149` merged to `main` on 2026-12-22.
- **Phase 4 (Recovery & Concurrency):** 0/5 Done. `Authorised` is still `No` on all rows. The P4.0–P4.3 code is already on `main`; what remains is owner authorisation and review, and the device check for P4.0:
  - **P4.0 (Token Persistence):** `In review` — Keystore storage implemented; pending physical-device upgrade/restart/backup check.
  - **P4.1 (Reconciliation):** `In review` — local tests pass (`OperationReconcilerTest`, `TaskRecoveryCoordinatorTest`).
  - **P4.2 (Credential-Aware Resume):** `In review` — local tests pass, including disk-backed Room restart/redaction tests (`CredentialAwareRecoveryCoordinatorTest`, `CredentialAwareRecoveryRoomTest`).
  - **P4.3 (Per-Task Concurrency):** `In review` — global mutex replaced with per-task locks, durable file lock + operation exclusion added, shared stores made thread-safe (`274/274` targeted tests across `38` suites passed locally, including `V31ConcurrencyAndDurableLockTest`).
  - **P4.4 (WorkManager / Local Background Work):** `Not started`.
- **Phases 5–7:** All `Not started` in the register (note: parts of `P5.1`–`P5.3` were pulled forward under `D-09` workflow merge Stages 1–5, and task package import/export from `bbranch/docs/pilot/task-package-plan.md` is implemented in `bbranch` and wired in `BridgeNavHost`, `BuildBranchScreen`, and `TaskScreen`).

### Acceptance Criteria & Issues

- **Acceptance criteria:** 2 Accepted (`AC-02`, `AC-11`), 1 Accepted in part (`AC-10`), 13 Not demonstrated.
- **Issues (`PIR-`):** 36 in total: 24 Open (notable: `PIR-001`, `PIR-003`, `PIR-007`, `PIR-008`, `PIR-009`, `PIR-010`, `PIR-012`, `PIR-014`, `PIR-015`, `PIR-016`), 5 Closed, 2 Fixed in `#138` (`PIR-023`, `PIR-024`), 3 Fixed in `#149` (`PIR-028`, `PIR-029`, `PIR-033`), 1 Accepted (`PIR-022`), 1 Decided (`PIR-030`). `PIR-026` is still Open, but reading the code suggests the dropped text is fixed; it needs a test to confirm before closing.
- **New extended docs:** Two new specs were added under `bbranch/docs/pilot/extended/`:
  - `Gitana_ABBM_Unified_Plan_and_Task_Derivation_Specification_v2.md`
  - `Gitana_Distributed_Task_Coordination_DTC_v1_Specification.md`
  - (`bbranch/docs/pilot/extended/README.md` is still a `todo` placeholder.)

---

## 2. RORG (`:rorg` & `modules/rorg/gateway/`)

Source registers: `modules/rorg/docs/plan-completion-register.md`, `modules/rorg/docs/issues-register.md`, `modules/rorg/docs/change-request-register.md`.

### Phase Progress & Gates

- **Phases 1–8 (`P1.1`–`P8.4`):** All marked `Done` (M1 merged in `#160`, M2 in `#167`, M3 in `#166`). Connector-mediated access and snapshots are deferred within these.
- **Phase 9 (Security, Integration & Release Validation):** `Not started` (`P9.1`–`P9.5`).
- **Production release gates (`Gate A` Deployment, `Gate B` Functional, `Gate C` Security):** All `Not started`.

### Recent Progress (2026-12-28 to 2026-12-29)

- **Live Cloudflare test (public repo, Android 10, free plan):** Passed install, registration, ownership check, health/ungranted/out-of-scope/revoked denials, public-repo link-mode reads, paste mode SHA-256 verification, restart persistence, and CPU budget (6 ms / 10 ms limit). One anonymous read hit GitHub's rate limit (`RIR-013`).
- **`RIR-006` (read-only PAT verification):** **Closed** on owner acceptance (`CR-RORG-004`). `GitHubPatReadOnlyVerifier.kt` and `pat-verifier.mjs` are implemented in the app and gateway with unit tests, **not yet redeployed or tested live against a private repository**.
- **`RIR-029` (Phase 7 app wiring):** **Closed** (wired via `RorgTaskAccess` / `RorgAccessDialog`).

### Key Open Items

- `RIR-030`: Access dialog does not pre-check repository visibility or path existence before granting.
- `RIR-013`: Anonymous GitHub rate limit on public repos (the new verifier accepts private-repo tokens only).
- `CR-RORG-003`: Proposed API contract update for pre-authentication rate limiting and `403` on revoked-credential `PUT`. The behaviour is already in the gateway code; the decision is whether to add it to the contract.
- `RIR-009` (High): no live test yet shows a gateway holding a token refusing ungranted private access.
- `RIR-008`: free-tier limits measured for one small file only.
- The register shows 21 `RIR` issues Open, 6 Accepted, 3 Closed.
- `RIR-028`: Coding Standard 1 deviations/oversized files in Phase 4–5 Kotlin code.
- Live redeployment of the updated gateway bundle, real private-repository end-to-end verification, and full Phase 9 validation.

---

## 3. Tool Bridge (`bridge/`, `docs/x31/`)

Source register: `docs/x31/issues-register.md`.

- **14 tracked `IR-` issues:**
  - **3 Closed:** `IR-006`, `IR-009`, `IR-013`
  - **1 Accepted:** `IR-001`
  - **10 Open:** `IR-002`–`IR-005`, `IR-007`, `IR-008` (fix merged, awaiting deployed-relay check), `IR-010`–`IR-012`, `IR-014` (F3 G5 device Keystore check)

### Tool Bridge plan (`docs/x31/merged-plan.md`)

End-to-end verification has not started: `G1` to `G5` are all `NOT_STARTED`. Open items `O7` and `O8` block `G5`. The specification's [exit tasks](remote_repository_tool_bridge_v2_draft_exit_tasks.md) stand at 32 ticked and 15 open.

---

## 4. RORG fixes recorded in M2 but still marked Open

`RIR-014` to `RIR-027` each record a fix, merged in `#167`. Each closing condition was compared with the evidence on file. Only the owner closes issues; none was changed.

| Issue | Closing condition still needs | Ready for the owner to close? |
|---|---|---|
| `RIR-014`, `RIR-017` | Owner review | Yes |
| `RIR-018` | Merge only (`RIR-006` is now closed) | Yes |
| `RIR-025` | Live Cloudflare deployment: the 2026-12-28 install passed verification | Yes |
| `RIR-027` | CI run: passed | Yes |
| `RIR-015` | Live reinstall and lost-response recovery | No |
| `RIR-019` | Live test with more than one gateway | No |
| `RIR-016`, `RIR-020`, `RIR-022`, `RIR-023` | On-device checks | No |
| `RIR-024` | On-device connectivity test | No |
| `RIR-021`, `RIR-026` | Code is in the deployed gateway, but neither behaviour was exercised live | Owner's call |

---

## 5. Outstanding plans

| Plan | Where | State |
|---|---|---|
| RORG v1 | `modules/rorg/` | Phases 1–8 Done; Phase 9 and Gates A–C not started |
| Build Branch unified pilot | `bbranch/docs/pilot/` | Phase 4 in review; Phases 5–7 and `P0.3` not started |
| Tool Bridge v2 | `docs/x31/merged-plan.md` | `G1`–`G5` not started; 10 `IR` issues open |
| Service entrance protocol addendum | PR `#150` | Open, unmerged |
| Proposed specifications | `bbranch/docs/pilot/extended/` | Execution roles v1.1, DTC v1, ABBM v2 and the remediation programme; not adopted as plans in any completion register |
| Composed GET Surface Link v3 | `bbranch/docs/pilot/extended/Composed_GET_Surface_Link_v3_Specification.md` | Uploaded 2026-12-29 after the first version of this report. Proposed for owner review; no `/gitana/s3/` route in the code |
| Product roadmap | `pcsd/07-roadmap-traceability-and-decisions.md` | Long-range; not tracked in a completion register |
| XGN follow-ups | `docs/x31/xgn-followups.md` | 5 items, set aside for a later pass |

The earlier Build Branch plans were closed by decision `D-08`.

---

## 6. Critical tasks

- **Guard `main`** (step 1 below).
- **Prove private access is refused without a grant** (step 3 below, `RIR-009`).
- **Run one Build Branch task end to end on a phone now**, without waiting for Phase 7: `PIR-016` is rated High and no run is recorded.
- **Keep registers current.** The Phase 3 entry was a week out of date and led to a wrong recommendation in the first version of this report.

---

## 7. Recommended order of work

The order finishes what is closest to done, and puts anything that protects later work first.

| # | Work | Why here | Done when |
|---|---|---|---|
| 1 | Protect `main` and run CI on pushes to it | `main` is unprotected and the build and gateway test workflows run only on pull requests or by hand | Direct pushes are blocked or tested |
| 2 | Owner decisions: `CR-RORG-003`; close the ready `RIR` issues; authorise or reject `P4.0`–`P4.3`; PR `#150` | No new code needed; clears the registers | Each decision is recorded |
| 3 | RORG private-repository live test | The code is merged and has never run live; it addresses `RIR-009` and Gate A | Gateway redeployed; granted read works and ungranted read is refused |
| 4 | Fix `RIR-030` | Wrong visibility or path is accepted without warning | Grant refused with a clear reason; tests pass |
| 5 | One phone session: `P4.0` upgrade/restart/backup check, `IR-014` Keystore check, RORG install screen checks | One sitting unblocks several issues | Results recorded against each item |
| 6 | RORG Phase 9 (`P9.1`–`P9.5`) and Gates A–C | RORG is the plan nearest release | Release readiness report accepted |
| 7 | Finish Build Branch Phase 4 (`P4.4`) and `P0.3` | Phases 5–7 depend on them; `P7.2` needs the threat model | Phase 4 Done; threat model signed off |
| 8 | Tool Bridge: `IR-005`, `IR-010`, `IR-002`, then `G1`–`G5` | Fix the access and write checks before proving the flow | `G5` recorded; `IR-008` checked on the deployed relay |
| 9 | Build Branch Phases 5–7 | Includes the end-to-end device run (`PIR-016`) | Acceptance record (`P7.4`) |
| 10 | Proposed specifications | They overlap and none is scheduled | One is chosen and given a plan, or deferred on record |

**Composed GET v3:** its build (Phases 1–3) belongs with step 10, because the specification calls the component a last resort. Its Phase 0 check, whether the target chat apps can open links they compose, is small and can be done with step 5. If they cannot, the full read, edit and submit sequence will not work there.

Step 5 can run alongside steps 3 and 4.
