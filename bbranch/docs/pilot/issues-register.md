# Build Branch unified pilot: issues register

Defects, deviations, gaps and risks for this pilot. The Tool Bridge has its own register in `docs/x31/`.

## How to use it

- IDs are `PIR-nnn`, in order, never reused.
- **Type:** `Defect`, `Deviation`, `Gap` or `Risk`. **Status:** `Open`, `Accepted` (owner) or `Closed`.
- **Severity:** `High` (loss of work, wrong target, or blocks the pilot), `Medium`, `Low`.
- Close only when the closing condition is met; record date and pull request; keep the entry.

**Basis:** found by reading the source at `4233c69`. None has been reproduced on a device or in a test. Each closing
condition therefore starts with a test that shows the problem.

## Summary

| ID | Issue | Severity | Type | Addressed by | Status |
|---|---|---|---|---|---|
| PIR-001 | The original flow keeps only one task | High | Gap | P2.2, P3.2 | Closed (2026-12-30) |
| PIR-002 | A branch is created before any record of the task | High | Defect | P1.2 | Closed |
| PIR-003 | Guided-setup progress is lost on restart | High | Defect | P3.3 | Closed (2026-12-30) |
| PIR-004 | An existing branch is adopted without checking its base | High | Defect | P1.3 | Closed |
| PIR-005 | One repository binding is shared by all v3.1 operations | High | Defect | P1.1 | Closed |
| PIR-006 | The binding is not restored after a restart | Medium | Defect | P1.1 | Closed |
| PIR-007 | One mutex for all v3.1 actions; transfer lock is in memory and unsynchronised | Medium | Gap | P4.3 | Closed (2026-12-30) |
| PIR-008 | Three contract models exist | High | Deviation | P0.4, P2.1, P2.7 | Open |
| PIR-009 | Journal entries have mixed meanings under one `.done` name | High | Risk | P0.5, P2.6 | Open |
| PIR-010 | Authenticated recovery cannot run unattended | Medium | Gap | P4.2, D-03 | Open |
| PIR-011 | Branch-scoped write enforcement is not proven live | Medium | Gap | P6.3, D-04 | Open |
| PIR-012 | Three state vocabularies coexist | Medium | Deviation | P0.2, P3.1 | Open |
| PIR-013 | Uninstall or data clear loses all task state | Low | Risk | — | Open |
| PIR-014 | A write that is not yet journalled blocks resume | Low | Gap | P4.1 | Closed (2026-12-30) |
| PIR-015 | A dossier task cannot be started or fed from the app | High | Gap | P5.2 (ADD-007) | Open |
| PIR-016 | No end-to-end device run is recorded | High | Gap | P7.3 (ADD-008) | Open |
| PIR-017 | Duplicating a task is only partly possible | Low | Gap | P5.2 (ADD-009) | Open |
| PIR-018 | The pilot did not require a verified archive before branch deletion | Medium | Risk | P6.1 (ADD-010) | Open |
| PIR-019 | No record of v3 requirement status or contract operation conditions | Medium | Gap | P2.7, P7.4 (ADD-011) | Open |
| PIR-020 | Patch delivery extension is still proposed, with approvals open | Low | Gap | Owner | Open |
| PIR-021 | A dossier contract with a checkable invariant cannot be delivered | Medium | Gap | P6.2 | Open |
| PIR-022 | Files collected or archived before P2.3 cannot be opened or verified | Medium | Defect | Owner | Accepted |
| PIR-026 | Task sheet and Git handoff drop text for required files | Medium | Defect | Owner instruction 2026-12-16 | Open |
| PIR-027 | Task branch carries no operating instructions for agents | Medium | Gap | Owner instruction 2026-12-16 | Open |
| PIR-028 | Migration imports setup drafts as `single_branch` tasks, which the home list would show a second time and keep after discard (found by reading code) | High | Defect | P3.5 | Fixed in #149 |
| PIR-029 | Room holds no objective or output file name, and newly collected files get no artifact row, so `task.txt` and `.record` writes cannot stop yet | High | Gap | P3.5 | Fixed in #149 |
| PIR-030 | Drafts and unprovisioned published contracts have no Room store, so whether cut-over stops writing them needs an owner decision | High | Gap | Owner | Decided (ADD-016) |
| PIR-031 | `BuildBranchGraphPersistenceTest` "credential unreadable failure..." failed once with a test dispatcher error and passed on rerun | Low | Defect | P3.5 | Open |
| PIR-032 | The operation journal is still file-based: the Room journal needs a task row before intent and shares IDs with the transition boundary | Medium | Gap | P4.1 | Accepted for pilot |
| PIR-033 | The boundary could not read `OWNED` or `UNVERIFIED` branch rows written by the migration | High | Defect | P3.5 | Fixed in #149 |
| PIR-034 | `createTask` of the retired no-wizard flow keeps no record after cut-over; no screen calls it | Low | Gap | P6.6 | Open |
| PIR-035 | A published contract with no draft and no provisioned record may be listed as a legacy task that the original screen cannot open (found by reading code, not reproduced) | Low | Defect | P6.6 | Open |
| PIR-036 | `GraphSessionFlowPortTest` "draftPlan maps IR-006 digested fields..." failed once on `phase-3` and passed on later runs | Low | Defect | Owner | Open |
| PIR-037 | Recovery did not run when the app started (RCV-3) | High | Defect | P4.2 | Fixed in #173 |
| PIR-038 | Recovery does not recognise most operation names the live flows record | High | Defect | P4.1 | Open |

## Entries

### PIR-001: One task only
`FileTaskRecordStore` writes `bbranch/task/task.txt`; `loadTask()` returns one task.
**Closes when:** ten tasks persist across a restart.
**Progress (2026-12-21):** P3.2 routed `BuildBranchCoordinator` through `RoomTaskTransitionBoundary` (`BuildBranchGraph`) and surfaced boundary-persisted `single_branch` tasks in `BuildBranchViewModel.homeTasks`. Verified locally by `OriginalFlowMultiTaskPersistenceTest` (10 tasks persist independently across disk-backed Room DB and ViewModel restart with intact `audit_ledger` chains). Remains `Open` until P3.2 is merged with green CI and P3.5 stops writing legacy `task.txt`.

### PIR-002: Branch before record
`BuildBranchCoordinator.createTask` calls `createBranch` and three `writeFile`s, and saves the task only after
verification. Process death in between leaves a branch the app does not know.
**Closes when:** P1.2 tests pass.
**Verification note (2026-12-12):** Verified locally in P1.2 by `OperationJournalTest`, `BuildBranchCoordinatorTest` (failures on and after `createBranch` retain a durable `.intent` record in `FileOperationJournal` without overwriting `task.txt`), `ContractProvisionerTest`, `GitDataCommitterTest`, and `ResponseIsolationTest`. Closed 2026-12-12: `6d2afb6` on `main`, CI Build Debug APK #170 passed; no pull request.

### PIR-003: Guided setup loses progress
Drafts and published contracts persist. The provisioned task, task state, delivery outcome, attestation and commit SHA
live in `TaskSetupUiState`, and loading a draft sets them to empty.
**Closes when:** each survives a restart. Could be pulled into Phase 1 if the owner wants it sooner.
**Progress (2026-12-16):** Workflow merge Stage 1 implemented Room schema v2 (`MIGRATION_1_2`, `record_version`, `provisioned_tasks`), `ProvisionedTaskRepository` (sole writer with optimistic concurrency), `BuildBranchGraph` database wiring, and `TaskSetupViewModel` persistence + reload re-validation. Workflow merge Stage 2 separated provisioned tasks onto `TaskScreen` / `TaskViewModel` backed solely by persisted repository records and frozen BTC 1.3 JSON, and cleaned Step 5 to a single **Provision task** action. Remains `Open` pending Stage 3, owner build, and physical-device restart verification.
**Progress (2026-12-21):** P3.3 routed guided setup (`TaskSetupViewModel`, `TaskViewModel`, `RoomProvisionedTaskRepository`, `BuildBranchGraph`) through `TaskTransitionBoundary` via `GuidedSetupTransitionAdapter`, removed direct lifecycle DAO writes from `RoomProvisionedTaskRepository`, persisted attention records before clearing `busy`, and fixed `RoomAuditLedger` secret redaction, transactional append, and `ledgerSeq` verification. Verified locally by `GuidedSetupRestartPersistenceTest` (4 tests across draft, provision failure, full delivery/archive/branch-delete lifecycle, and contract update restarts with disk-backed Room DB, zero secret leaks, and intact hash chains) and `ProvisionedTaskRepositoryTest` (4 tests). Remains `Open` until P3.3 is merged with green CI and verified on a device.

### PIR-004: Name-only adoption
`ContractProvisioner.createBranch`: if the branch exists, it records the step as done, then writes onto it.
**Closes when:** P1.3 tests pass.
**Verification note & committer audit (2026-12-12):** Verified locally in P1.3 by `ContractProvisionerTest`, `OperationJournalTest`, and `GitDataCommitterTest`. Audited `GitDataCommitter` and v3.1 committers: `GitHubDeliveryBranchCommitter` checks `head == null || head == baseSha` and `GitDataCommitter` (`createBranchIfMissing = true`) now also rejects any existing head != `parentSha`; `GitHubTransferCommitter` and `ResponseIntake` require `readBranchHead` to match `parentSha`/`permittedBranch` before committing; `ResponseBranchProvisioner` refuses any already-existing response branch; `DossierProvisioner` passes `createBranchIfMissing = false` (never creates/adopts a branch by name, relying on non-forced `updateRef` to match git history). Closed 2026-12-12: `504dd5f` on `main`, CI Build Debug APK #171 passed; no pull request.

### PIR-005: Shared repository binding
`BuildBranchGraph` creates one `RepositoryBinding` used by the v3.1 readers, committers and pull request client.
`TaskSetupViewModel` rebinds it whenever a connection check succeeds. Checking repository B can therefore redirect a
later operation of a task in repository A.
**Closes when:** P1.1 tests with two repositories pass.
**Verification note (2026-12-12):** `RepositoryBinding` removed in P1.1; interleaved multi-repository transfer and delivery without cross-repository redirection verified locally by `V31GraphTest` and per-adapter tests (`GitHub*Test`). Closed 2026-12-12: `09a0b17` on `main`, CI Build Debug APK #169 passed; no pull request.

### PIR-006: Binding after restart
The only `bind` call is that connection check. After process death the operator screen can be restored while nothing is
bound, so the adapters refuse.
**Closes when:** operator actions work on a freshly built graph.
**Verification note (2026-12-12):** Verified locally in P1.1 by `V31GraphTest` (`operator actions work on a freshly built graph after simulated restart`) with `RepositoryBinding` removed. Closed 2026-12-12: `09a0b17` on `main`, CI Build Debug APK #169 passed; no pull request.

### PIR-007: Global serialisation
`V31WorkflowService.actions` is a single `Mutex`; `InMemoryTransferLock` is a plain mutable map.
**Closes when:** different tasks run concurrently and a second transfer of one task is refused after restart.
**Progress (2026-12-22):** P4.3 replaced `V31WorkflowService.actions` with per-task `Mutex` serialization plus a separate `operatorAdminMutex`, synchronized `InMemoryTransferLock`, added durable atomic `FileTransferLock` (wired by default in `V31Graph`, unique per-attempt holder), enforced durable `STARTED`/`OUTCOME_UNKNOWN` `transfer_response` and `deliver` exclusion in `V31TransitionAdapter` across restarts, and made `FileTrustedRecordStore`, `InMemoryTrustedRecordStore`, and `FileOperatorDirectory` thread-safe with fsync/atomic writes. Verified locally by `V31ConcurrencyAndDurableLockTest` (6/6) and 274/274 tests across 38 suites (`compile_applet` succeeded). Remains `Open` until P4.3 is merged with green CI.

### PIR-008: Three contract models
`task/contract/TaskContract`, `bbranch/contract/BuildTaskContract` (1.1) and `bbranch/v31/contract/Btc12Contract` (1.2).
`:bbranch` does not depend on `:task:contract`. V31-OI-01 recorded 1.2 as an extension of `BuildTaskContract`, but the
code has a separate class. Specification §4 and §6.3 say otherwise; see ADD-005.
**Closes when:** `BuildBranchContract` is the only contract model that producers and consumers use (P2.7), and legacy
digests are unchanged.

### PIR-009: Journal entry meanings
`FileOperationJournal` stores any detail as `<id>.done`. `PatchApplicationService` records `candidate` **before**
updating the ref and `committed` after verification. Importing every `.done` file as success would report unfinished
patches as delivered. See ADD-002.
**Closes when:** migration classifies each entry type, with a test for a candidate-only entry.
**Inventory note (2026-12-13):** Completed in `P0.5` (`design/migration-inventory.md` §4): all `.done` detail formats (including `CANDIDATE:<sha>`, `COMMITTED:<sha>`, `COMMITTED: created branch ...`, `ContractProvisioner`, `GitDataCommitter`, and `ResponseBranchProvisioner`) and P1.2 `.intent` files are catalogued and mapped to `ADD-002` classifications. Remains `Open` until `P2.6` implements and tests migration.
**Verification note (2026-12-14):** Verified locally in `P2.6` by `OperationJournalClassifierTest` and `LegacyStorageMigratorTest` (including `CANDIDATE:`-only `.done` entries classifying as `OUTCOME_UNKNOWN`, never `SUCCEEDED`). Remains `Open` until the `P2.6` change is merged with green CI.

### PIR-010: Token and recovery
The token is held in memory only, so work needing GitHub waits for the operator.
**Closes when:** pending operations are shown as awaiting a credential and resume correctly.
**Verification note (2026-12-15):** Keystore-backed credential persistence (`P4.0` / `ADD-004`: `FileSecureTokenStore` + `PersistentGitHubTokenSource`) implemented and verified in unit/Robolectric tests (`PersistentGitHubTokenSourceTest`, `BuildBranchGraphPersistenceTest`, `BuildBranchViewModelTest`, `TaskSetupViewModelTest`). Remains `Open` until `P4.2` implements credential-aware task parking/resume across restarts and `P4.0` physical-device checks complete.
**Progress (2026-12-22):** P4.2 added `CredentialAwareRecoveryCoordinator` (`bb:application/recovery/`) and wired it into `BuildBranchGraph`, `BuildBranchViewModel` (`credentialResumeReport` + auto-resume on `saveToken()`), and `TaskSetupViewModel` (auto-resume on `saveToken()`), awaiting async Keystore load, parking tasks with `AWAITING_CREDENTIAL` (deduplicating consecutive identical notices per session) when no token is present or unreadable (`PLANNED` preserved, `STARTED -> OUTCOME_UNKNOWN`/`RESTART`), verifying target repository read/write access per unique repo before resuming (`CRD-3`), marking HTTP 401 rejected without leaking tokens, keeping `OFFLINE` failures unresolved without rejecting the token, and resuming reconciled work via a fail-closed snapshot target resolver once a valid token is supplied. Verified locally by `CredentialAwareRecoveryCoordinatorTest` (6/6) and disk-backed `CredentialAwareRecoveryRoomTest` (3/3, intact `audit_ledger` hash chains and zero secret leaks). Remains `Open` until P4.0/P4.2 are merged with green CI and verified on a device.

### PIR-011: Broker not proven
The v3.1 addendum records (V31-OI-03, 8 December 2026) that the broker is not deployed. Current state not checked.
**Closes when:** assurance levels are shown truthfully, or the live adversarial tests pass.

### PIR-012: State vocabularies
`BuildBranchLifecycle`, `TaskStates` and the v3.1 task and response states.
**Closes when:** one transition authority exists and the others are removed or are legacy import inputs only.
**Progress (2026-12-21):** P3.1 added the canonical `bb:domain/` enums, transition tables (`TaskPhase`, `AttemptState`, `BranchState`, `DeliveryLifecycleState`, `OperationState`), `LegacyStateMapping`, and `RoomTaskTransitionBoundary` (`bb:application/`). P3.2 routed the original single-branch flow (`BuildBranchCoordinator` / `OriginalFlowTransitionAdapter`) through `TaskTransitionBoundary` and wired it in `BuildBranchGraph` and `BuildBranchViewModel`. P3.3 routed guided setup (`GuidedSetupTransitionAdapter` / `RoomProvisionedTaskRepository` / `TaskSetupViewModel` / `TaskViewModel`) through `TaskTransitionBoundary` and fixed `RoomAuditLedger` redaction, transactional hash-chain append, and `ledgerSeq` verification. P3.4 routed the v3.1 `dossier` flow (`V31TransitionAdapter` / `V31WorkflowService` / `V31Graph` / `BuildBranchGraph`) through `TaskTransitionBoundary` with profile gates (`DEL-1`, `ATT-3`), stale-base pause/rebuild (`STA-4`), and exception-safe `OUTCOME_UNKNOWN`/`RESTART` handling on freeze failure (`LIF-4`); all three flows now route through the single boundary. Remains `Open` until P3.5 cut-over and P6.6 removes replaced vocabularies.

### PIR-013: No backup
`allowBackup="false"`; accepted for the pilot by specification §3.3 if the owner approves v2.
**Closes when:** the owner marks it `Accepted` or an export is added.

### PIR-014: Unjournalled write blocks resume
`ContractProvisioner.writeFile` writes the file and then records the resulting commit. If the process dies in between,
the branch head is not in the journal, so adoption refuses the branch. `GitDataCommitter` with
`createBranchIfMissing = true` likewise refuses a retry after `updateRef` succeeded but before the record. Both fail
safely. Found by reading the code at `504dd5f`; not reproduced.
**Closes when:** a test interrupts between the write and the record, and reconciliation resumes the task.
**Progress (2026-12-22):** P4.1 added read-only per-operation reconciliation (`OperationReconciler`) and `TaskRecoveryCoordinator` (`bb:application/recovery/`) covering `STARTED -> OUTCOME_UNKNOWN` (`RESTART`), keeping `PLANNED` untouched, reconciling `create_branch`, `write_files`/`commit`, `transfer_response`, `open_pull_request` (with `PUBLISHED_UNVERIFIED -> DELIVERED` confirmation), and `delete_branch` (including terminal tasks with unfinished ops per `RCV-3`), blocking mismatches (`BRANCH_STATE.MISMATCH` + attention), reporting lost work (`RCV-4`), preserving `OUTCOME_UNKNOWN` when offline, enforcing audited operator resolution (`RCV-5`), and guarding `GitHubTransferCommitter`/`GitHubDeliveryBranchCommitter` cached-SHA reuse with `journal.isDone`. Verified locally by `OperationReconcilerTest` (8/8) and `TaskRecoveryCoordinatorTest` (5/5). Remains `Open` until P4.1 is merged with green CI and mid-write interruption/resume is verified on device/CI.

PIR-015 to PIR-021 were recorded on 2026-12-13 while closing the earlier plans, from the documents and the source at
`bfef18f`.

### PIR-015: Dossier entry points have no screen
`V31ViewModel.freeze`, `issueResponse` and `submitResponse` have no caller. `BridgeNavHost` opens the operator screen
only with a task ID passed up from the original flow's screen.
**Closes when:** a dossier task is created, frozen, issued and submitted to from the app.
**Progress (2026-12-30):** P5.2 added the **New dossier** entry on `BuildBranchScreen`, `DossierCreateFreezeCard` / `DossierIssueResponseCard` / `DossierSubmitResponseSection` (without an `agentVerified` control per `UI-3`) on `V31OperatorScreen`, `V31ViewModel.freeze(...)`, and `BridgeNavHost` `operatorCreateMode` / `onTaskFrozen` routing. Verified locally by `WorkspaceSwitchingAndDossierTest.dossierEndToEndFreezeIssueAndSubmitCarriesIdsAndNeverSetsAgentVerified` and `BridgeNavHostLaunchTest` (`13/13`). Remains open pending PR merge, CI, and Phase 5 phone check (Q23 A).

### PIR-016: No device run
`bbranch/docs/manual-test-record.md` is an empty template. Unit tests do not show the flows work on a device. P7.3 is
last in the plan; an earlier run on the current build would find faults sooner, if the owner wants it.
**Closes when:** AC-15 is recorded.

### PIR-017: Duplicate is partial
The wizard can copy another guided-setup draft (`copyFromDraft`), without its execution limits, transport or policy
paths. No action creates a draft from an original-flow or dossier task.
**Closes when:** UI-9 has a test.
**Progress (2026-12-30):** P5.2 added `TaskDuplicator` covering `fromDraft` (preserving execution limits, transport overrides, and approved/denied policy paths with fresh IDs), `fromProvisionedRecord`, `fromDossierContract` (BTC 1.2/1.3 with `Json.parse` fallback in `TaskSetupViewModel.copyDossierTask`), and `fromLegacyTask`, plus **Duplicate task** actions in `TaskScreen` and `V31OperatorScreen` wired through `BridgeNavHost`. Verified locally by `TaskDuplicatorTest` (`5/5`). Remains open pending PR merge, CI, and Phase 5 phone check (Q23 A).

### PIR-018: Archive before deletion
The guided setup enables deletion after archive verification today. The pilot's rewrite of cleanup (P6.1) had no
requirement to keep that.
**Closes when:** BR-5 is tested, including a failed archive.

### PIR-019: v3 conformance record
No document states which v3 requirements are implemented, and contract operations have no documented failure modes.
**Closes when:** AC-16 and PLN-4 are met.

### PIR-020: Patch extension approvals
`build-branch-v3-specification-extension-git-patch-delivery.md` is `Proposed` and lists ten items in §18 for the
schema owner. Some may be settled by ADD-005 and the P0.4 design; that has not been checked item by item. The code
implements `unified_diff_v1`.
**Closes when:** the owner approves or amends the extension.

### PIR-021: Invariants block delivery
`StructuralAcceptanceRunner` verifies no invariant, and `DeliveryGate` refuses a declared invariant that is not
verified. The freeze gate accepts such a contract, so the block appears only at delivery. This fails safely.
**Closes when:** such a contract is refused at freeze, or a runner verifies invariants.

### PIR-022: Pre-P2.3 files
P2.3 reads only `<taskId>/<attemptId>/`. Files collected or archived by an earlier build are still on the device but
`readCollected` returns nothing and `verify` reports no manifest. Found by reading the code at `771eb74`; not
reproduced on a device. `P2.6` imports them into the database but does not change what the current screens read.
**Closes when:** an upgrade test opens a file and verifies an archive written in the old layout, or the owner accepts
the loss.
**Disposition (2026-12-20):** accepted as a loss (closeout Q4 B, D-11). Not fixed. The files stay on the device untouched.

### PIR-023: Migration claims more than the evidence proves
Found by reading `LegacyTaskAndContractImporter` at `cd7f322`; not reproduced. Spec §14.2 says an imported task must
not be more advanced than its evidence. The importer maps `WAITING_FOR_AGENT` to attempt `ISSUED` without a handoff
record, maps a verified archive to attempt `SIGNED_OFF` without a sign-off record, and gives every published guided
contract a branch row `OWNED` without a journal entry that created it. MIG-2 also asks that records stay marked
unverified; no such marker is set.
**Closes when:** each state is derived only from evidence, or recorded as unknown with attention, and a test asserts it.
**Fixed (2026-12-20):** #138. No attempt without a handoff record; `SUBMITTED` instead of `SIGNED_OFF`; branches `OWNED` only with evidence, else `UNVERIFIED` with a warning. Tests in `LegacyStorageMigratorTest`; Build Debug APK green.

### PIR-024: Completion marker hides repairable failures
`LegacyStorageMigrator.migrate` writes the completion marker even when a source was corrupt or a chain was broken, and
later runs then return early, so a repaired source is never imported. Issues from non-task sources are returned in the
report but not stored. Found by reading at `cd7f322`; not reproduced. Touches MIG-3 and MIG-4.
**Closes when:** the marker is written only when nothing is left unresolved (or is per source), and issues persist.
**Fixed (2026-12-20):** #138. The marker is held back while a source is preserved or an ID collides; findings that name no task are kept in the ledger under `migration`. Repair and re-run is tested.

### PIR-025: Source of `created_by` for BTC 1.3
Design §7 requires `created_by` to be the authenticated operator subject and refuses freeze without one. The dossier
flow has `GitHubOperatorIdentityVerifier`; `bb:setup/` and `bb:provision/` have no equivalent. Without it P2.7 cannot
write a 1.3 contract from the original flow or guided setup.
**Viable path:** pass the verifier into the setup and provision paths and refuse freeze when it returns none.
**Closes when:** every 1.3 writer sets `created_by` from the verified identity and a test shows freeze refused without it.
**Progress (2026-12-15):** guided setup done in #117 (`OPERATOR_NOT_VERIFIED` test). The dossier flow now checks it too (#119): `V31Workflow.freeze` takes the operator token, verifies it, and refuses unless `contract.created_by` equals the verified subject. Closes when #119 is merged.
**Closed (2026-12-20):** #117 and #119 merged; `Build Debug APK #209` and `Relay Worker Tests #163` succeeded on #119's head `0fcc6a2`. The merge commit `6023f28` has no check runs of its own.

### PIR-026: Task sheet and Git handoff drop text for required files
An `if … else … + …` without parentheses in `TaskFileRenderer.renderTaskMarkdown` and
`AgentHandoffPromptBuilder.buildForGitAgent` cut the table row (or the description) of every required file. Seen in
`task-jqek3yqwyq`. `TASK.md` also left out the task description.
**Closes when:** tests show the complete row and description, and pass in CI.

### PIR-027: Task branch carries no operating instructions for agents
In the test run of `task-jqek3yqwyq` the worker had no instructions on how to retrieve the base or build a patch.
Provisioning now writes `.bbranch/tasks/<task-id>/AGENTS.md`, and each handoff links it. Still open: the handoff names
inputs but does not carry their content or the base text, so a worker with no way to fetch can read neither.
**Closes when:** a repeat run admits a patch from a restricted worker, or the owner accepts the gap.

### PIR-037: No recovery at app start
`resumePendingWork()` was called only when a token was saved, so a restart with a stored token recovered nothing.
Found by reading the code. #173 runs it when the graph is built. Not yet checked on a phone.

### PIR-038: Recovery does not recognise the live operation types
`CredentialAwareRecoveryCoordinator.resolveTargetFromSnapshot` handles `create_branch`, `delete_branch` and
`open_pull_request`. The transition adapters also record `provision_branch`, `provision_dossier`, `transfer_response`
and `deliver`, which it cannot resolve, so those are not reconciled at start-up. Found by reading the code.
**Closes when:** each recorded operation type is reconciled after an interruption, shown by a test per type.

## Progress 2026-12-30 (D-13)

- **PIR-001:** closed on `OriginalFlowMultiTaskPersistenceTest` (ten tasks across restart).
- **PIR-003:** closed on `GuidedSetupRestartPersistenceTest` and phone check C3.
- **PIR-007:** closed with P4.3 (`V31ConcurrencyAndDurableLockTest`).
- **PIR-014:** closed. `ContractProvisionerTest` and `GitDataCommitterTest` interrupt between the write and the record, and a retry adopts the write.
- **PIR-010:** stays open. Phone check C7 must be rerun on a build with #173.
- **PIR-031, PIR-036:** stay open. Their causes have not been identified.
- **PIR-032:** accepted for the pilot; revisit in P6.6.
