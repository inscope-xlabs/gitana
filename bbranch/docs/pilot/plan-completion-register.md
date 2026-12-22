# Build Branch unified pilot: plan completion register

The only place where status is recorded. Work packages are defined in the [implementation plan](implementation-plan.md).

## How to use it

- **Authorised:** only the owner sets `Yes`, with the date (and a decision register entry if conditional).
- **Status:** `Not started`, `In progress`, `In review`, `Done`, `Blocked`, `Dropped`.
- **Done** needs a merged pull request and evidence: CI run, test names, or a device record. A claim is not evidence.
- Never delete a row. A dropped package keeps its row and reason.

## Summary

| Phase | Packages | Done | State |
|---|---|---|---|
| 0 Decisions and designs | 6 | 5 | In progress (P0.2 Done via #140; P0.3 not started) |
| 1 Containment | 3 | 3 | Done |
| 2 Contract, persistence, migration | 7 | 7 | Done (P2.7 Done via #139) |
| 3 Transition authority | 5 | 0 | P3.1–P3.4 In review (local tests pass); P3.5 not started |
| 4 Recovery and concurrency | 5 | 0 | P4.0 in review (pending physical-device WP-3 verification); P4.1–P4.4 not started |
| 5 Operator interface | 3 | 0 | Not started |
| 6 Boundaries and legacy removal | 6 | 0 | Not started |
| 7 Verification | 4 | 0 | Not started |

## Work packages

### Phase 0

| ID | Work package | Depends on | Authorised | Status | Pull request | Evidence |
|---|---|---|---|---|---|---|
| P0.1 | Decisions D-01 to D-07 | Owner | Yes (2026-12-12) | Done | #104 | Owner answers recorded 2026-12-12 |
| P0.2 | Transition tables | D-06 | Yes (AUTH-1, 2026-12-12) | Done | #140 | `design/transition-tables.md`. Owner confirmed #140 merged (closeout Q10 A); register synced 2026-12-21 |
| P0.3 | Threat model | — | Yes (AUTH-1, 2026-12-12) | Not started | — | — |
| P0.4 | Contract mapping design | D-02, ADD-005 | Yes (AUTH-1, 2026-12-12) | Done | #106 | `design/contract-mapping.md`, `design/btc-1.3.schema.json`; owner approval recorded by merging |
| P0.5 | Migration inventory | ADD-002 | Yes (AUTH-1, 2026-12-12) | Done | none (direct to `main`, `11e1270`, `a1a1330`); refreshed in #114 | `design/migration-inventory.md`, checked against `bb:` at `0737a0b`; merging #114 records the owner's acceptance |
| P0.6 | Decide proposed addenda | Owner | Yes (2026-12-12) | Done | #104, #106 | ADD-002, ADD-004, ADD-005 approved; ADD-003 N/A; ADD-001 superseded by ADD-005 |

### Phase 1

| ID | Work package | Depends on | Authorised | Status | Pull request | Evidence |
|---|---|---|---|---|---|---|
| P1.1 | Explicit repository per operation | — | Yes (AUTH-2, 2026-12-12) | Done | none (direct to `main`, `09a0b17`) | `./gradlew :bbranch:testDebugUnitTest :task:contract:test :app:assembleDebug`, `./gradlew :app:testDebugUnitTest` (pass); `V31GraphTest` (multi-repo interleaved + simulated restart), `V31WorkflowServiceTest`, `GitHub*Test`, `TransferTest`, `DeliveryTest`; CI: Build Debug APK #169 on `09a0b17` (success) |
| P1.2 | Intent before branch creation | — | Yes (AUTH-2, 2026-12-12) | Done | none (direct to `main`, `6d2afb6`) | `./gradlew :bbranch:testDebugUnitTest :task:contract:test :app:assembleDebug`, `./gradlew :app:testDebugUnitTest` (pass); `OperationJournalTest` (file `.intent` persistence across restart, `.done` isolation, legacy `.done` readability), `BuildBranchCoordinatorTest` (failure before & after `createBranch` leaves durable `.intent` without overwriting `task.txt`), `ContractProvisionerTest`, `GitDataCommitterTest`, `ResponseIsolationTest`; CI: Build Debug APK #170 on `6d2afb6` (success) |
| P1.3 | Verify before adopting a branch | P1.2 | Yes (AUTH-2, 2026-12-12) | Done | none (direct to `main`, `504dd5f`) | `./gradlew :bbranch:testDebugUnitTest :task:contract:test :app:assembleDebug :app:testDebugUnitTest` (pass); `ContractProvisionerTest` (matching base adopted, foreign branch refused untouched, partial provisioning resumed across restart, unrecorded commit refused), `OperationJournalTest` (`detailsWithPrefix`), `GitDataCommitterTest` (`createBranchIfMissing` refuses foreign head & adopts matching `parentSha`); committer audit recorded in `issues-register.md` (`PIR-004`); CI: Build Debug APK #171 on `504dd5f` (success) |

### Phase 2

| ID | Work package | Depends on | Authorised | Status | Pull request | Evidence |
|---|---|---|---|---|---|---|
| P2.1 | TaskContract mapping | P0.4, D-02, ADD-005 | Yes (AUTH-3, 2026-12-13) | Done | #107, fix #108 | `BuildBranchContractTest` (1.3 round-trip in both profiles, registry restore, projection, legacy digests, invalid refused); CI: Build Debug APK #176 (#175 on #107 failed to compile; fixed by #108) |
| P2.2 | Room database | D-05 | Yes (AUTH-3, 2026-12-13) | Done | #110; schema in #114 | `BuildBranchDatabaseTest` (keys, task-scoped queries, cascade, open version 1, missing migration fails closed); exported `bbranch/schemas/`; CI: Build Debug APK #184 |
| P2.3 | Artifact store | P2.2 | Yes (AUTH-3, 2026-12-13) | Done | #111 | `ArtifactStoreTest` (interrupted write, attempts do not overwrite), `VerifiedArchiveTest`; CI: Build Debug APK #186 |
| P2.4 | Durable journal and events | P2.2, P1.2 | Yes (AUTH-3, 2026-12-13) | Done | #112, #113 | `RoomOperationJournalTest`, `OperationJournalTest` (each state, restart to `OUTCOME_UNKNOWN`, retry); CI: Build Debug APK #188, #189 |
| P2.5 | Trusted record projection | P2.2 | Yes (AUTH-3, 2026-12-14) | Done | CI green (owner confirmed 2026-12-14) | `gradle :bbranch:testDebugUnitTest :task:contract:test :app:assembleDebug`, `gradle :app:testDebugUnitTest` (pass); `TrustedRecordStoreTest` (truncated trailing line preserved + append refused, corrupt intermediate line detected); `TrustedRecordProjectionTest` (idempotent lifecycle re-projection + delta append, broken chain fail-closed per affected task & index 0, truncated tail preserved/blocked + unattributed store-wide fail-closed, corrupt intermediate line stop, `PER-3` gate isolation) |
| P2.6 | Migration | P0.5, P2.1 to P2.5 | Yes (AUTH-3, 2026-12-14) | Done | On `main` as `c32b440`, `cd7f322`; PIR-023 and PIR-024 fixed in #138 (merged); CI green on #138 (`test`, `export-schema`, `build-debug-apk` on `e269360`). PIR-022 accepted as a loss (D-11) | `gradle :bbranch:testDebugUnitTest :task:contract:test :app:assembleDebug`, `gradle :app:testDebugUnitTest` (pass; `:app:lintDebug` not run); `OperationJournalClassifierTest` (5 tests: `CANDIDATE:`-only -> `OUTCOME_UNKNOWN`, `COMMITTED:`, provisioner/committer/response strings, `FAILED:`, `OUTCOME_UNKNOWN`, pending `.intent`, unrecognised/empty `.done` & corrupt `.intent` flagged/preserved); `LegacyStorageMigratorTest` (5 tests: full non-destructive migration + legacy SHA-256 unchanged `MIG-5` + BTC 1.1 verbatim `CON-5`, pre-P2.3 flat artifact/archive verification, repeat & interrupted idempotency `MIG-3`, corrupt/mismatched/unreferenced preservation `MIG-4`, `CLEANUP_PENDING`/`FAILED` mapping & `MIG-1` collision); #138 adds tests for no attempt on a waiting task, `SUBMITTED` instead of `SIGNED_OFF`, `UNVERIFIED` branches, marker held back, repair and re-run, ledger findings without duplicates. Nothing calls `migrate` yet; P3.5 will |
| P2.7 | Move producers and consumers to BTC 1.3 | P2.1 | Yes (AUTH-3, 2026-12-15) | Done | #116, #117, #118, #139 | Slice a: `Btc13Mapper`. Slice b: guided setup freezes 1.3 with a verified operator. Slice c: dossier flow validates and freezes 1.3 only; 1.2 and 1.1 open read-only and cannot be frozen. Old classes stay until P6.6 (Q5 A, ADD-005 amended); PLN-4 sections and prompt-builder check merged in #139 (owner confirmed 2026-12-21) |

### Phase 3

| ID | Work package | Depends on | Authorised | Status | Pull request | Evidence |
|---|---|---|---|---|---|---|
| P3.1 | Transition boundary | Phase 2, P0.2 | Yes (AUTH-3, 2026-12-20) | In review | — | Additive, S2: `bb:domain/` (`LifecycleModels`, `TransitionRules`, `LegacyStateMapping`), `bb:ledger/LedgerRedactor`, `RoomAuditLedger.appendStrict`, `PilotTaskPhase.DELIVERING`, `bb:application/` (`TransitionCommands`, `TaskTransitionBoundary` / `RoomTaskTransitionBoundary` writing state + `task_events` + redacted hash-chained `audit_ledger` in one Room transaction per LIF-6 / Q14 A). Existing flows unchanged (P3.2–P3.4). `./gradlew :bbranch:testDebugUnitTest --tests "com.inscopexlabs.gitana.bbranch.domain.*" --tests "com.inscopexlabs.gitana.bbranch.ledger.*" --tests "com.inscopexlabs.gitana.bbranch.application.*" --tests "com.inscopexlabs.gitana.bbranch.data.database.*"` passed (50/50: `TransitionRulesTest` 8, `AuditLedgerTest` 8, `LedgerRedactorTest` 5, `RoomAuditLedgerTest` 9, `ProvisionedTaskRepositoryTest` 4, `TaskTransitionBoundaryTest` 6, `BuildBranchDatabaseTest` 10). Pending owner review/merge and CI for `Done`. |
| P3.2 | Original flow | P3.1 | Yes (AUTH-3, 2026-12-20) | In review | — | Owner instructed executing P3.2 while P3.1 remains `In review`. S1: added `TaskLifecycleReader`/`TaskLifecycleSnapshot` and `InMemoryTaskTransitionBoundary` (`bb:application/`), `OriginalFlowTransitionAdapter` (`bb:workflow/`), routed `BuildBranchCoordinator` (`createTask`, `discoverOutputs`, `collectOutput`, `deleteTaskBranch`, `resumeTask`) through `TaskTransitionBoundary` (keeping `FileTaskRecordStore` read/write compat until P3.5 cut-over), wired `RoomTaskTransitionBoundary` with live token redaction in `BuildBranchGraph`, and surfaced extra `single_branch` tasks in `BuildBranchViewModel.homeTasks` without duplicating legacy/provisioned items. `./gradlew :bbranch:testDebugUnitTest --tests "com.inscopexlabs.gitana.bbranch.workflow.*" --tests "com.inscopexlabs.gitana.bbranch.ui.BuildBranchViewModelTest" --tests "com.inscopexlabs.gitana.bbranch.ui.BuildBranchScreenTest" --tests "com.inscopexlabs.gitana.bbranch.application.*" --tests "com.inscopexlabs.gitana.bbranch.di.*"` passed (82/82: `ProvisionedTaskRepositoryTest` 4, `TaskTransitionBoundaryTest` 6, `BuildBranchGraphPersistenceTest` 5, `V31GraphTest` 7, `BuildBranchScreenTest` 8, `BuildBranchViewModelTest` 20, `BuildBranchCoordinatorTest` 26, `BuildBranchRecoveryTest` 4, `OriginalFlowMultiTaskPersistenceTest` 2 — 10-task Room disk restart & live token redaction for `PIR-001`). `compile_applet` succeeded. Pending owner review/merge and CI for `Done`. |
| P3.3 | Guided setup | P3.1 | Yes (AUTH-3, 2026-12-20) | In review | — | Owner instructed executing P3.3 while P3.1 & P3.2 remain `In review`. Added `RecordStepCommand` / `recordStep` and `attempts` on `TaskLifecycleSnapshot` (`TaskTransitionBoundary`, `InMemoryTaskTransitionBoundary`), zero-DAO `GuidedSetupTransitionAdapter` (`bb:application/`), removed all direct lifecycle DAO writes from `RoomProvisionedTaskRepository` (now owns only `provisioned_tasks` and `contract_revisions`), wired `transitionBoundary` into `BuildBranchGraph`, `TaskSetupViewModel`, and `TaskViewModel` (clearing `busy` only after recording failure/attention state), and fixed `RoomAuditLedger` (`record()` routed through `appendStrict()` with transaction serialization + live secret redaction, `verify(taskId)` ordered by `ledgerSeq` while preserving `unchained` count). `./gradlew :bbranch:testDebugUnitTest --tests "com.inscopexlabs.gitana.bbranch.setup.*" --tests "com.inscopexlabs.gitana.bbranch.ui.task.*" --tests "com.inscopexlabs.gitana.bbranch.application.*" --tests "com.inscopexlabs.gitana.bbranch.di.*" --tests "com.inscopexlabs.gitana.bbranch.delivery.*" --tests "com.inscopexlabs.gitana.bbranch.provision.*" --tests "com.inscopexlabs.gitana.bbranch.workflow.*" --tests "com.inscopexlabs.gitana.bbranch.ledger.*"` passed (326/326 across 35 suites, including `GuidedSetupRestartPersistenceTest` 4, `ProvisionedTaskRepositoryTest` 4, `RoomAuditLedgerTest` 9, `AuditLedgerTest` 8). `compile_applet` succeeded. Pending owner review/merge and CI for `Done`. |
| P3.4 | v3.1 flow | P3.1, P1.1 | Yes (AUTH-3, 2026-12-20) | In review | — | Owner instructed executing P3.4 while P3.1–P3.3 remain `In review`. S1: added zero-DAO `V31TransitionAdapter` (`bb:v31/workflow/`), routed `V31WorkflowService` (`freeze`, `issueResponse`, `submitResponse`, `validate`, `signOff`, `transfer`, `deliver`, `authorizeRebuild`) through `TaskTransitionBoundary` with `DOSSIER` profile checks (`DEL-1`, `ATT-3`), stale-base delivery pause/rebuild flow (`STA-4`), and exception handling on `dossierProvisioner.provision` so failures transition `provision_dossier` to `OUTCOME_UNKNOWN` (`RESTART`) with `DOSSIER_PROVISION_FAILED` attention (`LIF-4`); wired optional `transitionBoundary` into `V31Graph` and `BuildBranchGraph`. Note: operator `REJECT` on a `VALIDATED` attempt maps to `AttemptState.CANCELLED` in `TaskTransitionBoundary` (keeping `ResponseState.REJECTED` in `V31Ledger`) to honor approved P0.2 §2 (`VALIDATED -> SIGNED_OFF`, `any open -> CANCELLED`, `SUBMITTED -> REJECTED`) and `ATT-2` immutability without altering `TransitionRules.kt`. `./gradlew :bbranch:testDebugUnitTest --tests "com.inscopexlabs.gitana.bbranch.v31.*" --tests "com.inscopexlabs.gitana.bbranch.di.*" --tests "com.inscopexlabs.gitana.bbranch.domain.*" --tests "com.inscopexlabs.gitana.bbranch.application.*" --tests "com.inscopexlabs.gitana.bbranch.ledger.*"` passed (276/276 across 37 suites, including `V31TransitionBoundaryTest` 6/6). `compile_applet` succeeded. Pending owner review/merge and CI for `Done`. |
| P3.5 | Cut-over | P3.2 to P3.4 | Yes (AUTH-3, 2026-12-20) | Not started | — | — |

### Phase 4

| ID | Work package | Depends on | Authorised | Status | Pull request | Evidence |
|---|---|---|---|---|---|---|
| P4.0 | Token persistence and security review (ADD-004) | P0.3 | No | In review | — | `FileSecureTokenStore` + `AndroidKeyStoreTokenKeyProvider` (AES-256-GCM, `noBackupFilesDir/bbranch/credentials/github_token.enc`), `PersistentGitHubTokenSource`, UI Save/Replace/Remove + CR-04 dialog, WP-1 versioned atomic history; `design/threat-model.md`, `06-guided-setup.md`, `design/migration-inventory.md`; `./gradlew :bbranch:testDebugUnitTest --tests "com.inscopexlabs.gitana.bbranch.setup.*" --tests "com.inscopexlabs.gitana.bbranch.github.*"` (98 tests passed), `./gradlew :bbranch:testDebugUnitTest --tests "com.inscopexlabs.gitana.bbranch.ui.*" --tests "com.inscopexlabs.gitana.bbranch.di.*" --tests "com.inscopexlabs.gitana.bbranch.workflow.*"` (58 tests passed), `./gradlew :task:contract:test :app:assembleDebug` (pass), `./gradlew :app:testDebugUnitTest --tests "com.inscopexlabs.gitana.gitbridge.ui.navigation.BridgeNavHostLaunchTest"` (pass). Pending WP-3 physical-device upgrade/restart/backup check before `Done`. |
| P4.1 | Reconciliation | Phase 3 | No | Not started | — | — |
| P4.2 | Credential-aware resume | P4.0, P4.1, D-03 | No | Not started | — | — |
| P4.3 | Per-task concurrency | Phase 3 | No | Not started | — | — |
| P4.4 | Local background work | D-05 | No | Not started | — | — |

### Phase 5

| ID | Work package | Depends on | Authorised | Status | Pull request | Evidence |
|---|---|---|---|---|---|---|
| P5.1 | Dashboard | Phase 3 | No | Not started | — | — |
| P5.2 | Task workspace | P5.1 | No | Not started | — | — |
| P5.3 | Host navigation and share target | P5.2 | No | Not started | — | — |

### Phase 6

| ID | Work package | Depends on | Authorised | Status | Pull request | Evidence |
|---|---|---|---|---|---|---|
| P6.1 | Repository port and registry | Phase 4 | No | Not started | — | — |
| P6.2 | Admission and validation | Phase 4 | No | Not started | — | — |
| P6.3 | Handoff and assurance level | Phase 4, D-04 | No | Not started | — | — |
| P6.4 | Cancellation and expiry | Phase 4 | No | Not started | — | — |
| P6.5 | Retention and deletion | Phase 4, D-07 | No | Not started | — | — |
| P6.6 | Legacy removal | P6.1 to P6.5, Phase 5 | No | Not started | — | — |

### Phase 7

| ID | Work package | Depends on | Authorised | Status | Pull request | Evidence |
|---|---|---|---|---|---|---|
| P7.1 | Test matrix | Phase 6 | No | Not started | — | — |
| P7.2 | Security review | Phase 6, P0.3 | No | Not started | — | — |
| P7.3 | Device run | P7.1 | No | Not started | — | — |
| P7.4 | Acceptance record | P7.1 to P7.3 | No | Not started | — | — |

## Acceptance criteria (specification §17.2)

| ID | Outcome | Status | Evidence | Accepted by owner |
|---|---|---|---|---|
| AC-01 | Independent tasks in both profiles | Not demonstrated | — | — |
| AC-02 | Stable task ID | Accepted | P2.1, P2.2, P2.6: `BuildBranchContractTest`, `BuildBranchDatabaseTest`, `LegacyStorageMigratorTest` (legacy IDs kept) | Owner, Q9 A, 2026-12-20 |
| AC-03 | Survives restart, all three flows | Not demonstrated | — | — |
| AC-04 | UI reconstructs each workspace | Not demonstrated | — | — |
| AC-05 | Interrupted operations reconciled | Not demonstrated | — | — |
| AC-06 | Mismatch not adopted or deleted | Not demonstrated | — | — |
| AC-07 | No cross-repository redirection | Not demonstrated | — | — |
| AC-08 | Manual handoff, agent-neutral | Not demonstrated | — | — |
| AC-09 | Task-scoped, auditable validation and delivery | Not demonstrated | — | — |
| AC-10 | One contract model, digests unchanged | Accepted in part | Digests unchanged: `BuildBranchContractTest` (legacy digests), `LegacyStorageMigratorTest` (`MIG-5`). "One model" is not met: the old classes stay until P6.6 (ADD-005 amended) | Owner, Q9 A, 2026-12-20 (part) |
| AC-11 | Non-destructive migration | Accepted | `LegacyStorageMigratorTest` (legacy files untouched, repeat run, preserved sources); #138. Not yet run on a device or by the app; P3.5 runs it and has its own upgrade-test gate | Owner, Q9 A, 2026-12-20 |
| AC-12 | No global in-memory dependence | Not demonstrated | — | — |
| AC-13 | True assurance level shown | Not demonstrated | — | — |
| AC-14 | Required tests pass in CI | Not demonstrated | — | — |
| AC-15 | Each delivery path demonstrated on a device (ADD-008) | Not demonstrated | — | — |
| AC-16 | v3 requirement status recorded (ADD-011) | Not demonstrated | — | — |

## History

| Date | Change |
|---|---|
| 2026-12-12 | Register created. Nothing authorised or started. |
| 2026-12-12 | P0.1 and P0.6 recorded Done from owner answers. AUTH-1, AUTH-4, AUTH-6 = YES; AUTH-5 = NO. D-01..D-07 decided. ADD-001, ADD-002, ADD-004 approved; ADD-003 N/A. P4.0 added for token persistence (D-03 B / ADD-004). |
| 2026-12-12 | AUTH-2 updated for P1.1 authorisation (`P1.1: YES; P1.2, P1.3 not authorised`). P1.1 implemented (`RepositoryBinding` removed; explicit `RepositoryRef` per operation across ports, adapters, `TransferExecutor`, `DeliveryManager`, `V31WorkflowService`, and `BuildBranchGraph`) and moved to `In review` after `:bbranch:testDebugUnitTest`, `:task:contract:test`, `:app:testDebugUnitTest`, and `:app:assembleDebug` passed. |
| 2026-12-12 | AUTH-2 updated for P1.2 authorisation (`P1.1, P1.2: YES (P1.3 not authorised)`). P1.2 implemented (`OperationIntent`/`recordIntent` using separate `.intent` files in `OperationJournal`, recorded before every `createBranch` in `BuildBranchCoordinator`, `ContractProvisioner`, `GitDataCommitter`, and `ResponseBranchProvisioner`, without touching single-slot `task.txt`) and moved to `In review` after `:bbranch:testDebugUnitTest`, `:task:contract:test`, `:app:testDebugUnitTest`, and `:app:assembleDebug` passed. |
| 2026-12-12 | AUTH-2 updated for P1.3 authorisation (`P1.1, P1.2, P1.3: YES`). P1.3 implemented (`ContractProvisioner` records resulting head SHA after each `writeFile`, verifies `head == base` or journal-recorded commit chain before adopting an existing branch, refuses foreign/unrecorded branches cleanly; `GitDataCommitter` `createBranchIfMissing` refuses existing heads != `parentSha`; committer audit recorded under `PIR-004`) and moved to `In review` after `:bbranch:testDebugUnitTest`, `:task:contract:test`, `:app:testDebugUnitTest`, and `:app:assembleDebug` passed. |
| 2026-12-12 | P1.1, P1.2, P1.3 marked Done after verification: CI runs #169, #170, #171 passed on their commits. No pull request exists (commits went directly to `main`); Merging this change records the owner's acceptance of those commits and CI runs in place of a merged pull request per package. Summary counts for Phases 0 and 4 corrected. |
| 2026-12-13 | P0.4 Done: contract mapping design and BTC 1.3 schema (#106). ADD-005 approved; ADD-001 superseded. P2.1 authorised (AUTH-3) and re-scoped as additive; it no longer waits for P0.5. P2.7 added, not authorised. |
| 2026-12-13 | P2.1 implemented (additive BuildBranchContract + tests); status In review. |
| 2026-12-13 | P0.5 completed under AUTH-1 (`ADD-002` approved). Created `bbranch/docs/pilot/design/migration-inventory.md` confirming every on-device path, format, writer/reader, non-disk boundary, and `ADD-002` journal classification against `bb:` sources (including P2.1 additions); `P0.5` recorded `In review` (re-synced after PR #106 / P2.1 register merge) and `PIR-009` updated. |
| 2026-12-13 | Earlier Build Branch plans closed (D-08) and open items raised as ADD-006 to ADD-012 (`Proposed`), mapped to P2.7, P5.2, P6.1, P6.2, P7.3 and P7.4. No authorisation or status changed. |
| 2026-12-13 | Owner approved ADD-006 to ADD-012. No work package was authorised and no status changed. |
| 2026-12-13 | Owner authorised P2.2 to P2.4 ("authorise P2.2 to P2.4", AUTH-3); their rows cited AUTH-1, which covers Phase 0 documents only. P2.5 to P2.7 remain not authorised. No status changed; P2.2 to P2.4 still wait for P0.5 (implementation plan §5). |
| 2026-12-14 | P2.2 implemented (Room database v1); status In review. |
| 2026-12-14 | P2.3 implemented (artifact store ART-1/ART-2); status In review. |
| 2026-12-14 | P2.4 implemented (durable journal); status In review. |
| 2026-12-14 | Owner authorised P2.5 and P2.6 ("Clear all blocking issues / tasks / decisions for the immediate execution of phase 2.5 & 2.6", AUTH-3). P0.5 and P2.1 to P2.4 marked Done on their CI evidence; P0.5 inventory updated for P2.3 and P2.4; P2.2 schema export committed. Merging #114 confirms both. |
| 2026-12-14 | P2.5 implemented (`TrustedRecordStore.inspectChain` + `CorruptRecordLine`/`TruncatedTrailingLine` in `bb:v31/records/`; `TrustedRecordProjector`, `TrustedRecordProjectionRepository`, `TrustedRecordEntityProjectionApplier`, `TrustedRecordDeliveryProjectionApplier`, and `TrustedRecordProjectionModels` in `bb:data/repository/`). `TrustedRecordStore.kt` advanced to S1 Stage 3; new `bb:data/repository/*` files written at S1 Stage 3. Status `In review` after `gradle :bbranch:testDebugUnitTest :task:contract:test :app:assembleDebug` and `gradle :app:testDebugUnitTest` passed. `P2.6` continues to wait for `P2.5` `Done`. |
| 2026-12-14 | Owner confirmed P2.5 CI is green ("Good. CI is green. Go ahead and record phase 2.5 as done; then start phase 2.6"); P2.5 marked Done and P2.6 started (`AUTH-3`, all dependencies `P0.5`, `P2.1`–`P2.5` Done). |
| 2026-12-14 | P2.6 implemented under `bb:data/migration/` (`LegacyMigrationModels`, `OperationJournalClassifier`, `LegacySourceParsers`, `LegacyTaskAndContractImporter`, `LegacyArtifactAndOperationImporter`, `LegacyStorageMigrator` at S1 Stage 3). Reads all legacy on-device stores non-destructively, classifies journal entries per `ADD-002`/`PIR-009` (`CANDIDATE:` -> `OUTCOME_UNKNOWN`), preserves BTC 1.1–1.2 contracts verbatim (`CON-5`), projects `v31/trusted-records.jsonl` via `TrustedRecordProjector`, and writes `migration/migration-v1.done` atomically after Room commit without mutating or deleting legacy files (`MIG-1`..`MIG-5`). Status moved to `In review` after `gradle :bbranch:testDebugUnitTest :task:contract:test :app:assembleDebug` and `gradle :app:testDebugUnitTest` passed (`:app:lintDebug` not run). |
| 2026-12-15 | P2.5 and P2.6 found on `main` (`c32b440`, `cd7f322`, pushed without a PR); Build Debug APK green on both and the unit tests ran. P2.5 stays Done: every plan test is present. P2.6 stays In review: code reading found three gaps against spec §14 (PIR-023 to PIR-025), none reproduced on a device. Owner authorised P2.7 ("clear phase 2.7 for immediate execution", AUTH-3); its only dependency, P2.1, is Done. Merging this pull request confirms it. |
| 2026-12-15 | Implemented Screen 1 repository history hardening (WP-1: explicit `RepositoryHistoryLoad` states, schema `version = 1`, atomic `.tmp` + `fd.sync()` + rename writes, non-destructive `.corrupt-*`/`.unsupported-*` preservation, case-insensitive deduplication, UI warning & Retry recovery) and `ADD-004` / `P4.0` Keystore-backed GitHub token persistence (WP-2: `AndroidKeyStoreTokenKeyProvider` + `FileSecureTokenStore` in `noBackupFilesDir`, `PersistentGitHubTokenSource` shared across `BuildBranchGraph`, HTTP 401 `REJECTED_BY_GITHUB`, explicit Save/Replace/Remove + CR-04 dialog, threat-model delta in `design/threat-model.md`). Targeted `:bbranch` (`setup.*`, `github.*`, `ui.*`, `di.*`, `workflow.*`), `:task:contract:test`, `:app:assembleDebug`, and `BridgeNavHostLaunchTest` passed; `P4.0` moved to `In review` pending physical-device WP-3 check (`Authorised` remains `No`). |
| 2026-12-15 | P2.7 started in slices (#116). Slice a adds the 1.3 writer and the `created_by` gate and changes no behaviour. P2.7 is In progress, not Done. |
| 2026-12-15 | P2.7 slice b (#117): guided setup freezes contracts as BTC 1.3 with a verified operator; PIR-025 resolved for guided setup. New rule: at least one success criterion before freeze (BTC 1.3 requires it). P2.7 stays In progress. |
| 2026-12-15 | P2.7 slice c (#118): dossier flow on BTC 1.3, legacy read-only, operations documented in part. P2.7 moved to In review with the gaps listed on its row. Not marked Done. |
| 2026-12-16 | Workflow merge Stage 1 (`pre-phase-workflow-merge-plan.md`, `D-09` pulling parts of `P3.3`, `P5.1`, `P5.2`, `P5.3` forward): wired `BuildBranchDatabase` v2 (`MIGRATION_1_2`, `record_version`, `provisioned_tasks`, schema exported to `bbranch/schemas/`) into `BuildBranchGraph`, added `application/ProvisionedTaskRepository` as sole writer with optimistic concurrency and pilot phase/label derivation, and wired `TaskSetupViewModel` save-after-action and reload re-validation (`PIR-003`). Pending owner build and device check before Stage 2. |
| 2026-12-16 | Workflow merge Stage 2 (`pre-phase-workflow-merge-plan.md`): cleaned wizard Step 5 (`ReviewStep.kt`, `TaskSetupScreen.kt`, `TaskSetupViewModel.kt`) to a single **Provision task** action (freeze BTC 1.3 then provision, clearing `publishedDigest` on any subsequent draft edit); added `ui/task/TaskViewModel.kt` and `ui/task/TaskScreen.kt` (header with status label + single primary action + Close, and Handoff / Delivery / Details tabs with confirmed branch deletion) reading stored frozen contract per `taskId`; wired `BuildBranchGraph.buildTaskViewModel`, `BridgeNavHost` `BBRANCH_TASK`, and task-picker shared-text routing (`docs/integration/17-workflow-merge.md`). Pending owner build and device check before Stage 3. |
| 2026-12-16 | Workflow merge Stage 3 (`pre-phase-workflow-merge-plan.md`): replaced home screen (`BuildBranchScreen.kt`, `BuildBranchViewModel.kt`, `BuildBranchGraph.kt`) with newest-first `LazyColumn` of drafts and provisioned tasks (published unprovisioned drafts shown as `Draft`, deduplicated by `taskId` when provisioned) and pinned **Create task** bottom CTA; routed draft taps to `TaskSetupScreen` and provisioned task taps to `TaskScreen` in `BridgeNavHost.kt`; added **Close** on all five wizard steps (`closeAndKeepDraft`) and confirmed local-only **Discard draft** (`discardDraft` / `discardDraftAndClose`). Pending owner build and device check before Stage 4. |
| 2026-12-17 | Workflow merge Stage 4 (`pre-phase-workflow-merge-plan.md`): added **Edit task** on `TaskScreen`, read-only repository copy-of-frozen edit mode in `TaskSetupScreen`/`TaskSetupViewModel` (Step 5 **Update task**, Close without mutation), immutable BTC 1.3 `contract_revisions` versioning (`1 -> 2 -> ...`) in `ProvisionedTaskRepository`, atomic Git Data `ContractProvisioner.update(...)` on the same branch, voiding handoff prompts in `AgentHandoffPromptBuilder`, update refusal guards (`DELIVERY_COMMITTED`, `UNFINISHED_OPERATION`, `BRANCH_HEAD_MISMATCH`, `BRANCH_MISSING`, `PROVIDER_UNREACHABLE`) with **Copy as new task**, and `BridgeNavHost` reload wiring. Pending owner verification before Stage 5. |
| 2026-12-17 | Workflow merge Stage 5 (`pre-phase-workflow-merge-plan.md`): retired the no-wizard create form (`BuildBranchInputSection` and `bbranch_legacy_form_toggle`) from `BuildBranchScreen.kt` and removed its unused string resources, kept `workflow/` (`BuildBranchCoordinator`) intact, exposed any saved old-form task (`HomeTaskKind.LEGACY`) in `BuildBranchViewModel.homeTasks` so it appears in the home list, opens into the legacy task view (`bbranch_legacy_task_screen`), and can still be collected and have its branch deleted while staying listed (`Committed`), and verified `TaskTemplates.SINGLE_DOCUMENT` covers the single-output use. |
| 2026-12-20 | Owner answered the Phase 2 closeout questionnaire ([phase-2-closeout-decisions.md](phase-2-closeout-decisions.md)): Q1 to Q3 A, Q4 B, Q5 to Q15 A, Q16 NO, Q17 A, P3.1 to P3.5 YES. Recorded as D-11 and D-12; AUTH-3 names P3.1 to P3.5 with their gates; ADD-005 amended (old classes live until P6.6). AUTH-4, AUTH-5 and AUTH-6 unchanged. |
| 2026-12-20 | PIR-023 and PIR-024 fixed in #138 (merged, CI green). PIR-022 accepted as a loss. PIR-025 closed with #117, #119 and `Build Debug APK #209` on `0fcc6a2`. P2.6 marked Done on that evidence. AC-02 and AC-11 accepted, AC-10 accepted in part (digests unchanged; one model waits for P6.6). |
| 2026-12-20 | #139 (PLN-4 sections, `AgentPromptBuilder` check) and #140 (P0.2 transition tables) opened. P2.7 is Done when #139 is merged; P0.2 is Done when #140 is merged. Phase 3 stays Not started: P3.1 waits for P0.2. |
| 2026-12-21 | Owner confirmed #139 and #140 were already merged; P0.2 and P2.7 marked Done and `design/transition-tables.md` header synced. |
| 2026-12-21 | P3.1 implemented (additive, switched off per D-12, Standard 2): added pure Kotlin `bb:domain/` models, exhaustive transition tables (P0.2 §1–§5) and `LegacyStateMapping` (§6); `bb:ledger/LedgerRedactor` and `RoomAuditLedger.appendStrict` (Q14 A); `PilotTaskPhase.DELIVERING`; `bb:application/TransitionCommands` and `RoomTaskTransitionBoundary` (single Room transaction for state, `task_events`, and redacted hash-chained `audit_ledger`). Targeted `:bbranch:testDebugUnitTest` passed (50/50). Moved to `In review` pending owner review/merge and CI before starting P3.2–P3.4. |
| 2026-12-21 | P3.2 implemented on explicit owner instruction while P3.1 remains `In review` (S1): added `TaskLifecycleReader`/`TaskLifecycleSnapshot`, `InMemoryTaskTransitionBoundary`, and `OriginalFlowTransitionAdapter`; routed `BuildBranchCoordinator` through `TaskTransitionBoundary` (keeping legacy `FileTaskRecordStore` until P3.5); wired `RoomTaskTransitionBoundary` with active-token redaction in `BuildBranchGraph`; surfaced extra `single_branch` tasks in `BuildBranchViewModel.homeTasks` with deduplication. Targeted `:bbranch:testDebugUnitTest` passed (82/82, including 10-task Room restart `PIR-001` and live token redaction) and `compile_applet` succeeded. Moved to `In review`. |
| 2026-12-21 | P3.3 implemented on explicit owner instruction while P3.1 & P3.2 remain `In review`: added `RecordStepCommand`/`recordStep` and snapshot `attempts`; added zero-DAO `GuidedSetupTransitionAdapter` and removed direct lifecycle DAO writes from `RoomProvisionedTaskRepository` (leaving only `provisioned_tasks` and `contract_revisions`); wired `transitionBoundary` in `BuildBranchGraph`, `TaskSetupViewModel`, and `TaskViewModel` (clearing `busy` after attention/failure persistence); fixed `RoomAuditLedger` (`record()` delegates to transactional redacted `appendStrict()`, `verify()` sorts chained rows by `ledgerSeq` while preserving `unchained`). Targeted `:bbranch:testDebugUnitTest` passed (326/326 across 35 suites, including `GuidedSetupRestartPersistenceTest` across wizard/provision-failure/delivery/archive/branch-delete/contract-update restarts with secret-redaction and hash-chain checks) and `compile_applet` succeeded. Moved to `In review`. |
| 2026-12-21 | P3.4 implemented on explicit owner instruction while P3.1–P3.3 remain `In review` (S1): added zero-DAO `V31TransitionAdapter` and routed `V31WorkflowService` through `TaskTransitionBoundary` (wired via `V31Graph` and `BuildBranchGraph`), enforcing `DOSSIER` profile gates (`DEL-1`, `ATT-3`), stale-base pause/rebuild (`STA-4`), and exception-safe `onFreezeFailed` (`OUTCOME_UNKNOWN`/`RESTART`, `LIF-4`). Operator `REJECT` on a `VALIDATED` attempt maps to `AttemptState.CANCELLED` in the boundary to match approved P0.2 §2 (`V31Ledger` preserves `ResponseState.REJECTED`). Targeted `:bbranch:testDebugUnitTest` passed (276/276 across 37 suites, including `V31TransitionBoundaryTest` 6/6) and `compile_applet` succeeded. Moved to `In review`. |
