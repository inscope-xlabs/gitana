# Unified Build Branch Pilot Architecture Specification (v2)

**Project:** Gitana — Build Branch (`bbranch`)
**Status:** Proposed for review. Not approved, and it authorises no implementation.
**Version:** 2.0
**Date:** 2026-12-12
**Supersedes:** v1.0 of this specification
**Source baseline:** `inscope-xlabs/gitana` at commit `4233c69` (static reading of the source and documents; nothing was built, run or tested)
**Package root:** `com.inscopexlabs.gitana.bbranch`
**Gradle module:** `:bbranch`

Requirements terms: **MUST**, **MUST NOT**, **SHOULD** and **MAY**. Requirement IDs (for example `LIF-3`) are stable handles for plans, tests and reviews.

---

## 1. Purpose

Build Branch is a repository-backed, task-oriented execution facility within Gitana. The pilot unifies three existing flows into one task identity, one lifecycle, one persistence strategy, one execution boundary and one operator experience:

| Flow | Where it lives today |
|---|---|
| Original proof of concept (PoC) | `workflow/BuildBranchCoordinator`, `ui/`, `storage/TaskRecordStore` |
| Guided setup (addendum, BTC 1.1) | `setup/`, `provision/`, `delivery/` |
| v3.1 trusted workflow | `v31/` |

A task is an independently identifiable unit of work with its own contract, execution attempts, repository resources, artifacts, validation results, delivery state and history.

The pilot MUST be task-centric, repository-based, worker-agnostic, durable across app restarts, recoverable after uncertain external operations, operator-controlled, auditable and incremental.

**The pilot's core objective:** reliable, independent management of several tasks across application restarts.

## 2. Document precedence and relationship to existing specifications

This specification is an architecture overlay. It does not silently replace earlier normative documents.

| Subject | Governing source |
|---|---|
| Framework-wide task contract | `:task:contract` (`TaskContract`) and `pcsd/05-contracts-and-discipline-profiles.md` |
| Trusted workflow: dossier, response isolation, gates F, R, T, P, sign-off, transfer, delivery, retention | `docs/build-branch/poc-v3.1-remediation-addendum.md` and `docs/build-branch/v3.1/` |
| Agent ingress: navigation surface, transports, request envelope, grants | `docs/xgn/` (XGN declares itself authoritative for agent ingress) |
| Functional requirements not restated here | `docs/build-branch/build-branch-system-architecture-functional-specification-v3.md` |
| Code quality | `docs/Coding Standards.md` |
| Unification of the Build Branch flows: identity, state ownership, persistence, recovery, UI, migration | **This specification** |

- **DOC-1** A conflict between this specification and a source above MUST be raised and decided. It MUST NOT be resolved silently in code.
- **DOC-2** Section 20 lists the places where this specification deliberately changes or narrows earlier behaviour. Approving v2 approves those changes.

## 3. Scope

### 3.1 In scope

1. Unified task identity, domain model and contract mapping.
2. One lifecycle and transition authority covering both delivery profiles (§7).
3. Durable multi-task persistence and task-scoped history.
4. Write-ahead operation journal, restart recovery and reconciliation.
5. Multi-task operator UI.
6. Repository, branch, patch, validation and delivery boundaries.
7. Worker-neutral execution handoff, manual first.
8. Non-destructive migration of existing on-device Build Branch data.
9. Cancellation, completion, cleanup, archive and retention.
10. Automated tests for lifecycle, isolation, persistence, recovery and delivery.

### 3.2 Out of scope

- Hosted agent runtime; autonomous agent discovery or orchestration.
- Guaranteed background execution while the app is not running.
- Multi-device or server-side task database.
- Workflow designer or plugin ecosystem.
- New Gradle modules beyond what already exists.
- Rewrite of working Gitana or Build Branch functionality.
- Automatic resolution of ambiguous repository state.
- Pull request merging by the app.
- XGN transport implementation.

### 3.3 Pilot durability boundary

State lives in app-private storage and Android backup is disabled (`allowBackup="false"`). **Uninstalling the app or clearing its data destroys task state.** "Durable" in this specification means durable across process death, app restart, device restart and app update. It does not mean backed up.

## 4. Current-state baseline

These observations drive the requirements. Re-verify them against the revision being implemented.

| # | Observation | Location | Consequence |
|---|---|---|---|
| B1 | The PoC stores one task in `bbranch/task/task.txt`; a new task overwrites it | `storage/TaskRecordStore` | No multi-task persistence |
| B2 | The PoC creates the branch and writes files before it saves any task record | `workflow/BuildBranchCoordinator.createTask` | Process death leaves an untracked branch |
| B3 | Guided setup persists drafts and published contracts, but not the provisioned task, delivery state or attestation; these are reset when a draft is loaded | `setup/TaskSetupViewModel` | Work in progress is lost on restart |
| B4 | The operation journal records only successes (`*.done`); no intent is written first | `provision/OperationJournal` | An interrupted call cannot be told apart from one never started |
| B5 | An existing branch with the expected name is recorded as provisioned without checking its base | `provision/ContractProvisioner.createBranch` | Unverified adoption |
| B6 | One mutable `RepositoryBinding` is shared by all v3.1 GitHub adapters | `di/BuildBranchGraph`, `v31/github/RepositoryBinding` | Work on task B can redirect an operation of task A to B's repository |
| B7 | One `Mutex` serialises every v3.1 action; the transfer lock is an unsynchronised in-memory map | `v31/workflow/V31WorkflowService`, `v31/transfer/TransferLock` | Unrelated tasks serialise; locks do not survive restart |
| B8 | The GitHub token is held in memory only | `di/BuildBranchGraph` | Authenticated work cannot resume unattended after process death |
| B9 | `BuildTaskContract` does not use `TaskContract`; `:bbranch` depends on no other Gitana module | `bbranch/build.gradle.kts`, `contract/` | Two contract models exist |
| B10 | Three state vocabularies coexist: `BuildBranchLifecycle`, the three-dimension `TaskStates`, and v3.1 task/response states | `model/`, `state/`, `v31/` | No single lifecycle truth |
| B11 | v3.1 facts are kept in an append-only, hash-chained file store | `v31/records/TrustedRecordStore` | A second source of truth that must be integrated, not replaced |
| B12 | `:bbranch` uses neither Room nor WorkManager; Room is declared for `:app` only, and WorkManager is not in the version catalogue | `gradle/libs.versions.toml`, build files | Both are new work for this module; WorkManager is a new dependency |
| B13 | The push broker is implemented but, as recorded in the v3.1 addendum, not deployed. Its current status was not checked | addendum, V31-OI-03 | Branch-scoped write enforcement is not proven live |

## 5. Architectural principles

- **PR-1 One identity.** Each task has one immutable `taskId`, retained across contracts, attempts, branches, artifacts, records, operations, navigation and migration. A duplicated task gets a new ID and a recorded relationship.
- **PR-2 One contract.** `TaskContract` is the only task contract in the framework. Build Branch extends it; it MUST NOT define a parallel task model.
- **PR-3 One transition authority.** Only the application transition boundary changes lifecycle state. UI, ViewModels, workers and adapters request; they never persist state of their own.
- **PR-4 Orthogonal state.** Task phase, attempt state, delivery state, repository state and operation state are separate. They MUST NOT be collapsed into one field (functional spec v3 §7.1).
- **PR-5 Named authorities.** Each fact has one authority (§9.1). Anything else is a cache or projection.
- **PR-6 Intent before effect.** No external side effect happens without a durable intent record.
- **PR-7 Explicit uncertainty.** An unconfirmed outcome is neither success nor failure.
- **PR-8 Fail closed.** Missing or ambiguous evidence fails the gate.
- **PR-9 Enforcement outside the worker.** Agent instructions are not a security boundary. A control the app cannot enforce MUST be labelled as detection, not prevention.
- **PR-10 Isolation by default.** Everything is scoped by `taskId`; locks cover only truly shared resources.
- **PR-11 Reuse first.** Proven code is moved behind the new boundaries, not rewritten.

## 6. Architecture, modules and task model

### 6.1 Layers

```text
 UI (dashboard, task workspace)        Scheduling (workers)
              │                                 │
              └──────────────┬──────────────────┘
                             ▼
 Application (use cases, transition authority, recovery, policy checks)
                             │ uses
                             ▼
 Domain (task, attempt, branch, delivery, operation; invariants; ports)
                             ▲
                             │ implement ports
 Data (database, record store, artifact store, journal)
 Integration (GitHub, patch, validation, handoff, sharing)
```

Dependencies point **toward the domain**. The domain has no Android, Room, WorkManager, GitHub or agent SDK types. Data and integration implement ports that the domain or application declares; the domain does not call them directly by type.

### 6.2 Module and source layout

The repository's established layout is:

| Module | Path | Note |
|---|---|---|
| `:app` | `app/` | Host: Activity, navigation, composition |
| `:bbranch` | `bbranch/` | Android library; all Build Branch code |
| `:bridge:*` | `bridge/` | Tool Bridge modules (`com.inscopexlabs.gitana.gitbridge`), not Build Branch code |
| `:task:contract` | `task/contract/` | Pure Kotlin/JVM framework contract |

- **MOD-1** Build Branch code MUST stay in `:bbranch`, under `bbranch/src/main/kotlin/com/inscopexlabs/gitana/bbranch/`. The pilot moves no modules.
- **MOD-2** `:bbranch` MUST NOT declare an Activity, Application class or launcher entry. `:app` owns navigation into it.
- **MOD-3** `:bbranch` gains exactly one Gitana dependency, `:task:contract`. This amends the module's current "depends on no other Gitana module" rule. Its isolation from bridge relay, session, approval and credential flows is unchanged.
- **MOD-4** New packages (for example `domain/`, `application/`, `data/`, `scheduling/`) are added when first needed. Existing packages (`contract`, `delivery`, `github`, `provision`, `setup`, `state`, `storage`, `ui`, `v31`, `workflow`) are consolidated incrementally.

### 6.3 Contract mapping

`BuildTaskContract` (BTC 1.1, and 1.2 for v3.1) carries published canonical JSON bytes and digests. Both properties matter: one contract model, and no broken digests.

- **CON-1** Build Branch MUST define a `TaskContract` subtype (proposed `typeId = "gitana.build"`) holding the common fields in `TaskCore` and BTC-specific data in the extension fields, with a registered factory.
- **CON-2** BTC canonical JSON remains the serialised, hashed form. The mapping MUST round-trip: decode then encode yields identical bytes and digest.
- **CON-3** Already published or frozen bytes are stored verbatim and never re-serialised to compute their digest.
- **CON-4** New tasks MUST pass both `TaskContract.validate()` and BTC validation before freeze.
- **CON-5** A legacy contract that cannot satisfy `TaskContract.validate()` is imported read-only and flagged. Missing fields MUST NOT be invented. Continuing it requires an operator-confirmed new revision.
- **CON-6** `TaskContract` is extended only as its own rules allow. A change to `TaskCore` that the mapping needs is a framework change and is reviewed as one.
- **CON-7** Before freeze, a task has an editable draft. Freeze creates an immutable revision. A change after freeze creates a new revision; for the dossier profile it creates a new task with explicit lineage (addendum §3.2).
- **CON-8** Each attempt records the exact revision and digest it was issued under.

### 6.4 Core records

| Record | Purpose |
|---|---|
| `Task` | Identity, profile, title, repository, `base_sha`, phase, archive flag, timestamps |
| `ContractRevision` | Canonical bytes, digest, revision, frozen flag, provenance |
| `ExecutionAttempt` | One handoff to one worker; maps to a v3.1 *response* |
| `TaskBranch` | Registered branch, role, repository, base SHA, observed head, ownership state |
| `Artifact` | Patch, report, output or log reference with digest and provenance |
| `ValidationRecord` | Gate or validator, inputs, result, evidence |
| `SignOff` | Operator decision bound to commit, contract, dossier and validation |
| `TransferRecord` | Accepted work moved into the task branch (dossier profile) |
| `DeliveryRecord` | Delivery mode, target, `delivery_base_sha`, commit or PR, state, evidence |
| `TaskOperation` | Intent and outcome of one external or long-running operation |
| `TaskEvent` | Append-only history of material changes |
| `TaskRelationship` | duplicated-from, derived-from, supersedes, requires |

- **REC-1** Every child record carries `taskId`. Child queries MUST be filtered by it.
- **REC-2** `repository_id` and `base_sha` are immutable after freeze. `issue_base_sha` (per attempt) and `delivery_base_sha` (per delivery) are recorded separately and never overwrite `base_sha`.
- **REC-3** `requires` is the only dependency relationship that gates progress, with the rules of V31-OI-11. Dependencies cannot change after freeze.

### 6.5 Branch registry and namespaces

| Profile | Task files | Branches |
|---|---|---|
| Single-branch (existing BTC 1.1) | `.bbranch/tasks/<taskId>/` | `bbranch/<taskId>` |
| Dossier (v3.1) | `.build-branch/` | `task/<taskId>`, `response/<taskId>/<responseId>`, `delivery/<taskId>` |

- **BR-1** Existing namespaces are kept as they are. Branches and repository paths MUST NOT be renamed by migration.
- **BR-2** The registry, not the branch name, establishes ownership.
- **BR-3** A registry entry records repository identity, role, full name, base SHA, last observed head and when it was observed.
- **BR-4** The mandatory denied path prefixes of each contract version remain in force (v3.1: `.git/`, `.github/workflows/`, `.bbranch/`, `.build-branch/`, apart from the response roots the profile grants).

### 6.6 Artifacts

Each artifact records ID, `taskId`, optional attempt ID, type, media type, managed storage reference or repository path, content digest, time, provenance, admission status and retention state.

- **ART-1** Artifact paths on device MUST include `taskId` and attempt ID, so that attempts do not overwrite one another's files.
- **ART-2** Files are written to a temporary name, verified, then renamed. A database reference is committed only after the file is verified.
- **ART-3** Content is never stored in event rows.

## 7. Lifecycle and transition governance

### 7.1 Delivery profiles

There is one lifecycle. A task's **profile** is fixed at freeze and selects which gates apply.

| Profile | Delivery modes | Required gates |
|---|---|---|
| `single_branch` | `outputs_only`, `structured_text_v1`, `unified_diff_v1` | Contract validation, delivery validation, operator confirmation |
| `dossier` | `pull_request` with `unified_diff_v1` | Gates F, R, sign-off, T, P as defined by the v3.1 addendum |

A task MUST NOT change profile. A profile MUST NOT skip a gate that the other source specification requires of it.

### 7.2 Task phase

Names follow the v3.1 addendum §11.1 to avoid a fourth vocabulary.

| Phase | Meaning |
|---|---|
| `DRAFT` | Contract being prepared |
| `FROZEN` | Contract revision frozen; workspace being provisioned and verified |
| `ACTIVE` | Workspace verified; attempts may be issued |
| `COLLECTING` | At least one result submitted; review, validation, transfer |
| `DELIVERING` | Accepted work being published and verified |
| `COMPLETE` | Delivery confirmed (terminal) |
| `ABORTED` | Cancelled or abandoned, with reason (terminal) |

Permitted transitions. Anything not listed is rejected.

| From | To | Actor | Preconditions |
|---|---|---|---|
| (new) | `DRAFT` | Operator | — |
| `DRAFT` | `FROZEN` | Operator | Contract validates (CON-4); gate F for dossier profile |
| `FROZEN` | `ACTIVE` | System | Workspace created and read back; content verified |
| `ACTIVE` | `COLLECTING` | System | A submission is recorded |
| `COLLECTING` | `ACTIVE` | System or operator | No submission is awaiting action and nothing is accepted for delivery |
| `COLLECTING` | `DELIVERING` | Operator | Accepted work exists; dependencies satisfied; delivery authorised |
| `DELIVERING` | `COMPLETE` | System | Delivery confirmed from the authoritative source |
| `DELIVERING` | `COLLECTING` | System or operator | Delivery confirmed **not** to have happened, or gate P failed, or operator withdraws before publication |
| `DRAFT`, `FROZEN`, `ACTIVE`, `COLLECTING` | `ABORTED` | Operator | Reason recorded |
| `DELIVERING` | `ABORTED` | Operator | No delivery operation is `STARTED` or `OUTCOME_UNKNOWN` |

- **LIF-1** `COMPLETE` and `ABORTED` are terminal. Further work is a new task linked to the old one.
- **LIF-2** Archive is a flag on a terminal task, not a phase. It hides; it deletes nothing.
- **LIF-3** Branch cleanup is a separate operator-authorised operation. It is not a condition of `COMPLETE`.
- **LIF-4** A failed operation does not by itself change the phase. The task stays where it was and shows an attention condition.
- **LIF-5** A transition names the expected current phase and record version. A mismatch returns a conflict (optimistic concurrency).
- **LIF-6** The state change and its event are committed in one transaction.

### 7.3 Attempt state

`ISSUED → IN_PROGRESS → SUBMITTED → VALIDATED → SIGNED_OFF → QUEUED → TRANSFERRED`

| Also | Meaning |
|---|---|
| `REJECTED` | Failed validation or refused by the operator |
| `CONFLICT` | Transfer could not apply |
| `EXPIRED`, `REVOKED`, `CANCELLED`, `FAILED`, `SUPERSEDED` | Ended without acceptance |

- **ATT-1** `IN_PROGRESS` is optional; `ISSUED → SUBMITTED` is valid because manual workers report no progress.
- **ATT-2** Retry always creates a new attempt. An ended attempt is never reopened or overwritten.
- **ATT-3** In `single_branch`, `SIGNED_OFF` is the operator's confirmation of the delivery, and `QUEUED`/`TRANSFERRED` are not used.
- **ATT-4** A resubmission inside an open attempt is a new immutable submission record.
- **ATT-5** An agent's completion report is evidence only. It never yields `VALIDATED`.

### 7.4 Delivery, repository and operation state

| Dimension | Values |
|---|---|
| Delivery | `NOT_STARTED`, `AUTHORIZED`, `PUBLISHING`, `PUBLISHED_UNVERIFIED`, `DELIVERED`, `FAILED`, `PAUSED_STALE_BASE` |
| Repository (per branch) | `ABSENT`, `PRESENT`, `DELETED`, `MISMATCH`, `UNKNOWN` |
| Operation | `PLANNED`, `STARTED`, `SUCCEEDED`, `FAILED`, `OUTCOME_UNKNOWN`, `ABANDONED` |

**`DELIVERED` is defined per mode:**

| Mode | Delivered when |
|---|---|
| `outputs_only` | All required outputs are archived on the device and their digests verified |
| `structured_text_v1`, `unified_diff_v1` (single branch) | The commit is on the task branch and read back, and required deliverables verified |
| `pull_request` | The pull request exists with the expected head, base and repository, and gate P passed. **Merge is not part of delivery.** |

- **STA-1** How an operation was resolved (observed, adopted, operator-resolved) is stored as a disposition beside its state, not as a state.
- **STA-2** Reconciliation may end in success, confirmed failure, or "cannot determine". All three MUST have a defined next step.
- **STA-3** **Attention** (needs operator, awaiting credential, outcome unknown, mismatch, stale base) is derived from the records. It is not a phase.
- **STA-4** A stale target branch pauses delivery and needs explicit operator authorisation to rebuild (V31-OI-12).
- **STA-5** The full attempt and delivery transition tables, with actor and preconditions per row, are a Phase 0 deliverable and MUST be approved before Phase 3.

### 7.5 Cancellation, timeout and expiry

- **CXL-1** Cancelling stops new operations, ends open attempts as `CANCELLED` and revokes grants where a grant exists.
- **CXL-2** It does not claim to stop an external worker.
- **CXL-3** An in-flight operation is reconciled before the task's resources are cleaned up.
- **CXL-4** Submissions arriving for an ended attempt are recorded as late and are not admitted.
- **CXL-5** Contract time limits are reported. They are enforced only where a grant expiry enforces them.

## 8. Operations, idempotency and recovery

### 8.1 Operation journal

Each record holds: operation ID, `taskId`, attempt ID where relevant, type, deterministic key, target identity (repository, ref, path or PR), expected precondition (for example expected head SHA), intended postcondition (for example content digest or tree SHA), state, disposition, attempt count, bounded diagnostics, observed result and timestamps.

- **OP-1** The key MUST include `taskId`, operation type, target and a digest of the intended content, so that a changed request is not mistaken for a completed one.
- **OP-2** GitHub offers no general idempotency key. Safety comes from preconditions and verified postconditions.
- **OP-3** Ref updates MUST be non-forced and conditional on the expected head.
- **OP-4** A multi-step action (create branch, write files, verify) records each step.

### 8.2 Protocol

1. Check phase, authorisation, contract and target.
2. Commit intent as `PLANNED`.
3. Commit `STARTED`, then make the external call.
4. Read back the postcondition.
5. Commit the outcome, the state change and the event together.

On restart, `STARTED` becomes `OUTCOME_UNKNOWN`. `PLANNED` was never sent and MAY be executed after preconditions are re-checked.

### 8.3 Reconciliation rules

| Operation | Verify before adopting or retrying |
|---|---|
| Create branch | Ref exists; points at the base SHA, or every commit above base is one the journal records |
| Write files / commit | Expected blob digests or tree at the branch head; parent is the expected head |
| Transfer | Task head, tree and transfer record agree; no partial acceptance |
| Open pull request | Search by repository, head and base across open and closed; check head SHA |
| Delete branch | Ref absent; if present, head still equals the recorded head before retrying |

- **RCV-1** A match is adopted with disposition `ADOPTED`. A mismatch sets `MISMATCH`, blocks dependent steps and asks the operator.
- **RCV-2** An ambiguous resource is never adopted, deleted or overwritten automatically.
- **RCV-3** Recovery runs on app start for all non-terminal tasks, and on terminal tasks with unfinished operations.
- **RCV-4** A lost branch with uncollected work is reported as loss, not success.
- **RCV-5** Operator resolution is recorded with identity, reason and the observation it was based on.

### 8.4 Credentials and background work

- **CRD-1** For the pilot the GitHub token stays in memory only (D-03).
- **CRD-2** Authenticated operations therefore run only while a token is present. Otherwise they are `PLANNED` or `OUTCOME_UNKNOWN` with the attention condition *awaiting credential*, and resume when the operator supplies one.
- **CRD-3** A supplied token is checked for access to the target repository before any pending operation resumes.

### 8.5 WorkManager

WorkManager schedules; it does not hold truth. In the pilot it is used only for work that needs no token: artifact verification, temporary-file cleanup and retention. Unique work names are `bbranch:<taskId>:<kind>`. Adding WorkManager is a new dependency that needs owner approval; if it is refused, the same work runs on app start and no other requirement changes.

## 9. Persistence, history and retention

### 9.1 Authorities

| Fact | Authority |
|---|---|
| Frozen contract | Stored canonical bytes and digest |
| Branch, commit, pull request state | GitHub |
| Baseline, issuance, validation, sign-off, transfer, delivery evidence (dossier profile) | Trusted record store (hash chain) |
| Task index, phase, attempts, operations, UI queries (all profiles) | Room database |
| Artifact bytes | Artifact store, verified by digest |

- **PER-1** Room is authoritative for orchestration state. It does not replace the trusted record store.
- **PER-2** There is no transaction spanning both stores. A trusted fact is appended to the record store **first**, then projected into Room. On start, projection is re-run idempotently by record ID.
- **PER-3** A gate reads the trusted record store, never the projection.
- **PER-4** A broken hash chain fails closed for the affected tasks and is shown to the operator. A truncated final line after a crash is detected and handled explicitly, never silently discarded.
- **PER-5** The chain detects accidental damage and naive edits. It is not proof against someone who controls the device storage and MUST NOT be described as such.
- **PER-6** V31-OI-07 expects trusted records to move behind the push broker. Until that is built and deployed they stay on device, and the record store is accessed through a port so it can move.

### 9.2 Database requirements

Stable keys, foreign keys, indexes for dashboard and child queries, exported schemas, tested migrations. **No destructive fallback migration.** DAOs are not exposed to UI code. No secrets are stored.

### 9.3 Events

Events are append-only and cover creation and import, contract changes, provisioning, attempts, submissions, validation, sign-off, transfer, delivery, cleanup, operator decisions, recovery and migration. Corrections are new events. Events hold references and digests, not content or secrets.

### 9.4 Retention and deletion

- **RET-1** Retention periods are those of V31-OI-13 and addendum §10.4. They apply to the dossier profile.
- **RET-2** For `single_branch` tasks, data is kept until the operator deletes it (D-07).
- **RET-3** Deleting a task removes local content only after it is terminal, has no unfinished operation, and the operator confirms. Records still inside a retention period are kept.
- **RET-4** Deleting a branch never deletes audit records.

## 10. Multi-task operator UI

### 10.1 Structure

1. **Task dashboard:** create, find, filter and monitor all tasks, including drafts and imported tasks.
2. **Task workspace:** operate on one task, by stable ID.

The host currently switches destinations with an enum and saved variables. The pilot MUST make the Build Branch destination carry a `taskId` (a conceptual route is `build-branch/tasks/{taskId}/{section}`). Adopting a navigation library is not required.

### 10.2 Dashboard filters

Filters are defined from real state:

| Filter | Predicate |
|---|---|
| All | Not archived |
| Drafts | `DRAFT` |
| Active | `FROZEN`, `ACTIVE`, `COLLECTING`, `DELIVERING` |
| Awaiting worker | An attempt is `ISSUED` or `IN_PROGRESS` |
| Awaiting review | An attempt is `SUBMITTED` or `VALIDATED` |
| Needs attention | Any derived attention condition |
| Completed | `COMPLETE` |
| Aborted | `ABORTED` |
| Archived | Archive flag |

Rows show title, repository, profile, phase, last activity and attention. Search and sort are required.

### 10.3 Workspace

Sections: Overview, Contract, Execution, Branches, Artifacts, Validation, Delivery, History, Actions. Sections that do not apply to a profile are hidden.

- **UI-1** State holders are keyed by `taskId`. No screen acts on "the current task" held in memory.
- **UI-2** Every command carries `taskId`, the expected version and, where relevant, the attempt ID.
- **UI-3** The UI never claims success before the authoritative result.
- **UI-4** Automatic, operator, worker and recovery actions are visually distinct.
- **UI-5** Destructive actions state their scope and require confirmation.
- **UI-6** Shared or pasted input is assigned to a task and attempt **explicitly**. It is never applied to whichever task was last open.
- **UI-7** When a token is needed, the UI says so and which tasks are waiting.

## 11. Repository, patch, validation and delivery

- **REP-1** Every provider call takes the repository as a parameter derived from the task record. Shared mutable repository binding MUST be removed (B6).
- **REP-2** Branch create, adopt, update and delete go through the repository port, the registry and the journal.
- **REP-3** Cleanup needs a registry entry, a matching observed head and operator confirmation.
- **PAT-1** All worker output is untrusted. Admission checks repository, base, attempt, path policy, format, limits, secret scan and contract constraints.
- **PAT-2** Patch limits, refusal of binaries, symlinks and submodules, and scanner requirements follow V31-OI-06 and V31-OI-08 for the dossier profile, and the contract's limits for `single_branch`.
- **PAT-3** Preview, validation, authorisation and application are separate recorded steps. Authorisation binds to the digest of what was previewed.
- **VAL-1** Agent-claimed test results are never verified facts. In-app validation is not a substitute for protected CI.
- **VAL-2** A validation record names its inputs by digest. Changed inputs need a new validation.
- **DEL-1** Delivery verifies repository, branch and commit identity, contract, validation, dependencies, sign-off where required, and target base.
- **DEL-2** An unconfirmed delivery result is reconciled, never blindly repeated.

## 12. Worker-neutral execution boundary

The boundary (the functional spec's Agent Execution Interface) provides: prepare a handoff package; present or export it; record the handoff; import or observe a result; bind output to a task and attempt; and declare which of status, cancellation and progress it supports. Unsupported capabilities are reported as unsupported.

- **AEI-1** Manual copy and paste is the first adapter and remains a fallback.
- **AEI-2** Any adapter through which an agent reaches Gitana over a network or tool channel MUST conform to XGN. This specification defines no competing request envelope, grant or surface map.
- **AEI-3** `Verification` of who produced a result is recorded per submission; pasted input is recorded as not agent-verified.

### 12.1 Write assurance levels

A device app cannot enforce limits on a push that an agent makes with its own credentials. Each attempt records its level, and the UI shows it.

| Level | Who writes to the repository | Guarantee |
|---|---|---|
| **W1 Gitana-written** | Gitana, from pasted or shared input; the worker has no write access from Gitana | Policy checked before the write |
| **W2 Brokered** | A deployed push broker, under a per-attempt grant | Branch and path scope enforced server-side |
| **W3 Unbrokered** | The worker with its own credentials | **Detection only**, at intake |

- **AEI-4** The dossier profile MUST NOT present W3 as isolated. It uses W1 until the broker is deployed and its adversarial tests (addendum A1 to A4) pass live.
- **AEI-5** The existing single-branch flow where an agent commits outputs itself is W3 and MUST be labelled so.
- **AEI-6** Repository-wide write access MUST NOT be handed out as a silent fallback.

## 13. Security and privacy

1. Least privilege per operation.
2. No credentials in contracts, descriptions, patches, logs, artifacts, events, drafts or database rows.
3. Treat agent output, patches, remote metadata and imported records as untrusted.
4. Canonical path validation before any write, including device file paths built from IDs.
5. Operator sign-off requires a provider-verified identity present in the operator directory (V31-OI-10). The logged-in user is not added automatically.
6. Separate preparation, execution, validation and delivery authority.
7. Verified ownership and confirmation for destructive actions.
8. Redact tokens and sensitive request data from logs.
9. Secret scanning fails closed where the addendum requires it.
10. One task's failure or malicious output MUST NOT change or authorise anything in another.

**SEC-1** A written threat model covering device storage, shared-input intents, patch admission, grants and cleanup is a Phase 0 deliverable.

## 14. Migration

### 14.1 Inventory (under `filesDir/bbranch/`)

| Source | Treatment |
|---|---|
| `task/task.txt` | Import as one `single_branch` task |
| `artifacts/<taskId>/*.record` and `<taskId>/` files | Import; verify size and digest; flag mismatches |
| Guided setup `drafts/*.json` | Unpublished: `DRAFT`. Published: see §14.2 |
| Published contract store | Import bytes verbatim |
| `operations/*.done` | Import as historical `SUCCEEDED` evidence; no intent is fabricated |
| Delivery archive | Index and verify |
| `v31/` trusted record store | **Not rewritten.** Project into Room |
| `v31/operators.json` | Left in place |
| Templates, repository history | Left in place |

Phase 0 MUST confirm every path against the code; this table is a starting list.

### 14.2 State mapping

Imported tasks MUST NOT be given a state more advanced than the evidence proves.

| Legacy `BuildBranchLifecycle` | Phase | Note |
|---|---|---|
| `DRAFT` | `DRAFT` | |
| `CREATING` | `FROZEN` | Needs reconciliation |
| `READY_FOR_AGENT`, `WAITING_FOR_AGENT` | `ACTIVE` | Attempt `ISSUED` only if a handoff is evidenced |
| `OUTPUT_AVAILABLE` | `COLLECTING` | Attempt `SUBMITTED` |
| `COLLECTED`, `CLEANUP_PENDING`, `COMPLETE` | `COMPLETE` | Only if the archive verifies; else `COLLECTING` with attention. Pending cleanup becomes an operation |
| `FAILED` | Phase proven by repository evidence | Attention condition; never silently `ABORTED` |

A published guided-setup draft has no durable provisioned-task record (B3). Derive it from the journal and the provider: a verified branch gives `ACTIVE`; no branch and no journal entry gives `FROZEN`; anything else is `FROZEN` with attention. Delivery state that cannot be proven is left unknown.

### 14.3 Rules

- **MIG-1** Keep task IDs, branch names and digests. Resolve an ID collision by operator decision.
- **MIG-2** Migration works offline first; provider verification follows when a token exists, and records stay marked unverified until then.
- **MIG-3** Migration is idempotent and resumable.
- **MIG-4** A source that cannot be parsed is reported and preserved; it does not block the others.
- **MIG-5** Legacy files are not modified or deleted during the pilot. A completion marker prevents repeat import.
- **MIG-6** From cut-over, legacy stores are not written. Rolling back to an older app will not show newer tasks, and this MUST be stated in release notes.

## 15. Concurrency and isolation

- **CNC-1** Commands on one task are serialised or version-checked. Different tasks run concurrently.
- **CNC-2** The global v3.1 mutex is replaced by per-task serialisation (B7).
- **CNC-3** Durable state, not an in-memory lock, prevents a second transfer or delivery: an unfinished operation for the same target blocks a new one, including after restart.
- **CNC-4** Shared files (the record store, operator directory) have their own narrow, thread-safe access.
- **CNC-5** Tasks on the same repository may run concurrently. Each delivery checks the current target base; a task's `base_sha` never changes.

## 16. Observability

For each task the operator can see: phase, profile, contract revision and digest, attempts and their assurance level, branches, artifacts, validations, sign-offs, deliveries, unfinished or unknown operations, and what needs attention and why. Diagnostics use stable task, attempt, operation and record IDs. History is the durable account; logs are supplementary.

## 17. Testing and acceptance

### 17.1 Required tests

**Lifecycle:** every listed transition; every unlisted pair rejected; version conflicts; terminal states; profile gates cannot be skipped.

**Contract:** `TaskContract` mapping round-trips bytes and digests for BTC 1.1 and 1.2 fixtures; frozen revisions cannot change.

**Persistence:** at least ten tasks across restart; schema migrations; record-store-to-database re-projection; broken and truncated chain.

**Migration:** each inventory source and legacy lifecycle value; repeat and interrupted migration; corrupt source; source files unchanged.

**Recovery:** process death before intent, after intent, during the call and before the outcome commit, for each operation type; matching and mismatched existing branch; duplicate scheduling; missing token; offline; delivery succeeded remotely but unconfirmed locally.

**Isolation:** two tasks on different repositories with interleaved actions; two tasks on one repository; no cross-task rows, files, branches or grants; transfer concurrency.

**UI:** A → B → C → A shows the correct content; restart restores all; every command carries the right ID; shared input requires a target.

**Security:** path traversal, denied prefixes, dossier alteration, out-of-scope write, secret in submission, sign-off by an unlisted identity.

Existing `bbranch` tests MUST stay green or be replaced with a stated reason.

### 17.2 Pilot acceptance gate

| ID | Demonstrated outcome |
|---|---|
| AC-01 | Several tasks, in both profiles, are created and managed independently |
| AC-02 | `taskId` is stable through the whole lifecycle and migration |
| AC-03 | Phase, attempts and history survive restart, for tasks from all three flows |
| AC-04 | The UI switches tasks and reconstructs each workspace |
| AC-05 | An interrupted operation of each type is reconciled without duplicate effect |
| AC-06 | A mismatched remote resource is neither adopted nor deleted |
| AC-07 | A concurrent action on another repository cannot redirect an operation |
| AC-08 | Manual handoff works with no agent-specific domain code |
| AC-09 | Validation, sign-off and delivery are task-scoped and auditable |
| AC-10 | One contract model; published digests unchanged |
| AC-11 | Migration is verified and non-destructive |
| AC-12 | Correctness depends on no global in-memory state or lock |
| AC-13 | Every attempt shows its true write assurance level |
| AC-14 | The tests of §17.1 pass in CI |

Live broker (W2) proof is **not** part of this gate unless D-04 says otherwise.

## 18. Implementation phases

| Phase | Focus | Exit condition |
|---|---|---|
| 0 | Decisions (§19), transition tables, threat model, contract mapping design, verified migration inventory | Owner approval recorded |
| 1 | Contain current hazards: explicit repository parameter (B6); intent record before branch creation (B2); verify before adopting (B5) | Regression tests for B2, B5, B6 |
| 2 | `TaskContract` mapping, database, journal, record-store projection, migration | AC-02, AC-10, AC-11 |
| 3 | Transition authority and application use cases; all three flows call it | No other writer of lifecycle state |
| 4 | Recovery and reconciliation; per-task concurrency | AC-05, AC-06, AC-07, AC-12 |
| 5 | Dashboard and task workspace | AC-01, AC-04 |
| 6 | Repository, delivery and handoff adapters consolidated; legacy paths removed | AC-08, AC-09, AC-13 |
| 7 | End-to-end verification and hardening | AC-01 to AC-14 |

- **PLN-1** Each phase is independently reviewable, leaves the app buildable and keeps existing flows usable until replaced.
- **PLN-2** Migration is exercised from Phase 2 but cut-over happens only once Phase 3 reads and writes the new store, so there is never dual writing.
- **PLN-3** Each file delivered states its Coding Standards target. The proposed phase gate is Standard 1 (stages 1 to 3), with Standard 2 (stages 4 and 5) for transition, persistence, journal and recovery code before Phase 7.

## 19. Decisions for the owner

Defaults are proposals, not approvals.

| ID | Question | Proposed default | Viable alternative | Blocks |
|---|---|---|---|---|
| D-01 | Where does Build Branch code live? v1 required `app/src` with `bridge` under `app/`; the repository does neither | Keep `:bbranch` and `bridge/` as they are | Restructure the repository first, as a separate approved change | Phase 0 |
| D-02 | How do BTC and `TaskContract` become one? | `TaskContract` subtype with BTC canonical bytes preserved (§6.3) | BTC stays a serialisation profile with a two-way adapter | Phase 2 |
| D-03 | Persist the GitHub token? | No (memory only) | Keystore-backed storage, enabling background reconciliation, with its own review | Phase 4 |
| D-04 | Is live broker enforcement needed for the pilot? | No; use W1 and label W3 | Deploy the broker and add its adversarial tests to the gate | Phase 6 |
| D-05 | Add Room to `:bbranch`, its compiler and test dependencies, and WorkManager? | Yes to Room; yes to WorkManager for local work | Room only; run local work on app start | Phase 2 |
| D-06 | Are both delivery profiles in the pilot? | Yes; both exist and hold data | Ship `single_branch` first; dossier tasks visible read-only | Phase 0 |
| D-07 | Retention for `single_branch` tasks? | Until the operator deletes | Apply V31-OI-13 periods | Phase 6 |

## 20. Changes from v1

### 20.1 Findings and resolutions

**Critical**

| # | v1 problem | v2 |
|---|---|---|
| C1 | Stated that code is under `app/src` and `bridge` under `app/`; prohibited moving them there. The repository has `:bbranch` and `bridge/` at the root | §6.2, D-01 |
| C2 | Defined a new `TaskContract` record and ignored the framework `TaskContract` and BTC | PR-2, §6.3 |
| C3 | Omitted the implemented v3.1 model: dossier freeze, gates, sign-off, transfer, operator directory, trusted records | §2, §6, §7, §9 |
| C4 | One linear state chain could not express concurrent attempts, and conflicted with the rule against a single status field | §7 |
| C5 | "Room is authoritative" conflicted with the hash-chained trusted record store | §9.1 |
| C6 | Assumed background recovery could call GitHub, although the token is memory only | §8.4, §8.5 |
| C7 | Claimed enforcement by Build Branch without saying it cannot constrain an agent's own pushes | §12.1 |
| C8 | Did not identify existing hazards (B2, B3, B5, B6) | §4, Phase 1 |

**Lifecycle and consistency errors**

| # | v1 problem | v2 |
|---|---|---|
| L1 | Reconciliation led only to success (`PREPARED` or `DELIVERED`) | STA-2, §7.2 |
| L2 | `REJECTED / NEEDS_REVISION` had no exit | Attempt-level `REJECTED`; retry is a new attempt |
| L3 | `CANCELLED`, `FAILED`, `BLOCKED` had no transitions, though all transitions had to be tested | Transition table |
| L4 | Contract freeze was absent from the lifecycle | `FROZEN` |
| L5 | Only delivered tasks could be archived | Archive flag |
| L6 | Dashboard filters referred to states that did not exist | §10.2 |
| L7 | `reconciled` was listed as an operation outcome | STA-1 |
| L8 | Diagram showed the domain depending on persistence, against its own dependency rules | §6.1 |
| L9 | "Delivered" was undefined across modes | §7.4 |

**Missing coverage**

| # | Gap | v2 |
|---|---|---|
| M1 | `outputs_only` collection and branch cleanup | §7.1, §7.4, LIF-3 |
| M2 | `issue_base_sha`, `delivery_base_sha`, stale target | REC-2, STA-4 |
| M3 | Cancellation, expiry, late submissions | §7.5 |
| M4 | Retention and deletion | §9.4 |
| M5 | Dependencies between tasks | REC-3 |
| M6 | XGN authority over agent ingress | §2, AEI-2 |
| M7 | Concrete migration sources and state mapping | §14 |
| M8 | Data loss on uninstall | §3.3 |
| M9 | Precedence among specifications | §2 |

### 20.2 Deliberate changes to earlier behaviour

1. Completion no longer requires branch deletion (LIF-3).
2. `:bbranch` may depend on `:task:contract` (MOD-3).
3. v1's `bbranch/{taskId}` "may be mapped" wording is replaced by "kept unchanged" (BR-1).
4. v3.1 task phase names become the common phase vocabulary; `BuildBranchLifecycle` and the single-branch execution states become legacy inputs. Functional spec v3 §7 values not listed in §7 (for example paused) are deferred.

## 21. Risks

| Risk | Mitigation |
|---|---|
| Two stores drift apart | Append-first and idempotent projection (PER-2) |
| Contract mapping changes digests | Verbatim bytes and fixture tests (CON-2, CON-3) |
| Unification stalls the working v3.1 flow | Phased cut-over (PLN-1), D-06 |
| Migration overstates progress | Evidence-bounded mapping (§14.2) |
| Users read W3 as isolation | Level recorded and shown (AEI-4, AEI-5) |
| Token re-entry frustrates recovery | UI-7; revisit D-03 |
| Scope grows before the pilot works | Phase exit conditions; §3.2 |

## 22. Definition of done for this specification

Ready for implementation planning when reviewers have: decided D-01 to D-07; accepted §2 precedence and §20.2 changes; and accepted the lifecycle, authorities, recovery rules, migration mapping and acceptance gate. The next deliverable is a phased implementation plan with file-level deliverables, dependencies, tests and Coding Standards targets per phase.

## Appendix — Terminology

| Term | Meaning |
|---|---|
| Task | Independently identified unit of repository-based work |
| Contract | The task's `TaskContract` revision; for Build Branch, serialised as BTC |
| Profile | `single_branch` or `dossier`; fixes the gates that apply |
| Attempt | One issuance of work to one worker; a v3.1 *response* |
| Operation journal | Durable intent and outcome of external operations |
| Trusted record store | Append-only, hash-chained facts that gates decide on |
| Projection | Queryable copy rebuilt from an authority |
| Reconciliation | Comparing intent with external state to learn what happened |
| Delivery | Publication of accepted output as defined per mode in §7.4 |
| Baseline | `base_sha`, the immutable commit the task is based on |
