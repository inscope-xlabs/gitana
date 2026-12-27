# Build Branch unified pilot: implementation plan

| Field | Value |
|---|---|
| Specification | [v2](unified-build-branch-pilot-architecture-specification-v2.md) (Proposed) |
| Code baseline | `4233c69`, read statically; nothing built or run |
| Status | Phases 0 and 1 and P2.1 to P2.6 authorised; see the [completion register](plan-completion-register.md) |
| Prepared | 12 December 2026 |

Status is tracked only in the [completion register](plan-completion-register.md).

## 1. Rules

- **Paths:** `bb:` means `bbranch/src/main/kotlin/com/inscopexlabs/gitana/bbranch/`. Tests mirror it under
  `bbranch/src/test/kotlin/`. Paths marked *(new)* are proposals.
- **Coding Standards:** S1 = Standard 1 (stages 1 to 3), S2 = Standard 2 (stages 4 and 5). Complete all stages of the
  target standard unless the instruction is scoped or a required stop applies. New files start at Standard 1. Persistence, journal, transition and recovery code reaches S2 before Phase 7.
- **One work package, one pull request.** Each leaves the app buildable and existing flows usable.
- **Done** means: exit check met, tests green in CI, registers updated, owner review where stated.
- Where an addendum is `Proposed`, the work package says so. It must be decided before that package starts.

## 2. Phase order

```text
P0 decisions and designs ──► P2 ──► P3 ──► P4 ──► P6 ──► P7
P1 containment (independent) ─┘            └──► P5 ──┘
```

P1 depends only on authorisation and can run while P0 is in progress.

## 3. Phase 0: decisions and designs (documents only)

| ID | Deliverable | Depends on | Exit check | Requirements |
|---|---|---|---|---|
| P0.1 | Decisions D-01 to D-07 recorded | Owner | Each `Decided` with date | DOC-2 |
| P0.2 | `design/transition-tables.md` *(new)*: phase, attempt, delivery, repository and operation tables with actor and preconditions; mapping from `BuildBranchLifecycle`, `TaskStates` and v3.1 states | D-06 | Owner approval | DOC-1, STA-5 |
| P0.3 | `design/threat-model.md` *(new)*: device storage, shared-input intents, patch admission, grants, cleanup | — | Owner approval | SEC-1 |
| P0.4 | `design/contract-mapping.md` *(new)*: `TaskContract`, `BuildTaskContract`, `Btc12Contract`; field map, digest rules, legacy validation failures | D-02, ADD-005 | Owner approval | CON-6 |
| P0.5 | `design/migration-inventory.md` *(new)*: every on-device path, format, writer and journal entry type, confirmed against code | ADD-002 | Every store in `bb:` accounted for | MIG-4 |
| P0.6 | Proposed addenda decided | Owner | No `Proposed` entry blocks Phase 2 | DOC-1 |

## 4. Phase 1: contain current hazards

No new dependency. No schema change. Standard: complete all stages of each touched file's current standard; never regress.

### P1.1 Explicit repository per operation (PIR-005, PIR-006)

- **Change:** replace the shared `RepositoryBinding` with a repository derived from the task record and passed to each
  call. The v3.1 ports currently carry no repository, so their signatures change.
- **Files:** `bb:v31/github/` (`RepositoryBinding`, `GitHubTaskHeadReader`, `GitHubTargetBranchReader`,
  `GitHubTransferCommitter`, `GitHubDeliveryBranchCommitter`, `GitHubPullRequestClient`), the port interfaces in
  `bb:v31/transfer/` and `bb:v31/delivery/`, `bb:v31/workflow/V31WorkflowService`, `bb:di/BuildBranchGraph`,
  `bb:setup/TaskSetupViewModel`.
- **Tests:** two tasks on different repositories with interleaved transfer and delivery; operator actions work after a
  new graph is built (simulated restart); existing `v31/github` and `di/V31GraphTest` tests updated.
- **Exit:** `RepositoryBinding` no longer exists.
- **Requirements:** REP-1, PR-10.

### P1.2 Intent before branch creation (PIR-002)

- **Change:** `BuildBranchCoordinator.createTask` records an intent (task ID, repository, branch, base SHA) in the
  operation journal before `createBranch`, and completion afterwards. Do **not** save the intent into the single
  `task.txt` slot, which would overwrite the previous task. Intent entries need their own type so that they are never
  read as success.
- **Files:** `bb:workflow/BuildBranchCoordinator`, `bb:provision/OperationJournal`, `bb:di/BuildBranchGraph`
  (the coordinator needs the journal).
- **Tests:** failure before and after `createBranch` leaves a discoverable intent; existing journal entries still read
  correctly.
- **Exit:** no path creates a branch without a prior durable entry.
- **Requirements:** PR-6 (interim; completed by P2.4).

### P1.3 Verify before adopting a branch (PIR-004)

- **Change:** `ContractProvisioner` adopts an existing branch only if its head equals the base SHA, or every commit
  above base is recorded by the journal (so record the resulting head after each write). Otherwise it refuses with a
  clear reason.
- **Files:** `bb:provision/ContractProvisioner`, `bb:provision/OperationJournal`.
- **Tests:** matching branch adopted; foreign branch refused and left untouched; partial provisioning resumes.
- **Exit:** no name-only adoption remains. Check `GitDataCommitter` and the v3.1 committers for the same pattern and
  record findings.
- **Requirements:** RCV-2.

## 5. Phase 2: contract, persistence and migration

The new store is built and exercised here but is **not** yet authoritative (PLN-2). Target S1, then S2.

| ID | Work | Main files | Tests | Requirements |
|---|---|---|---|---|
| P2.1 | `:bbranch` depends on `:task:contract`; `gitana.buildbranch` subtype and factory; BTC 1.3 schema and codec; 1.1 and 1.2 wrapped unchanged (ADD-005) | `bbranch/build.gradle.kts`, `bb:contract/`, `bbranch/src/main/resources/` | 1.3 round-trip, both profiles; registry restore; projection; legacy digests unchanged; invalid contracts refused | PR-2, CON-1, CON-2, CON-3, CON-4, CON-5, CON-7, CON-8, MOD-1, MOD-2, MOD-3 |
| P2.2 | Room database, entities, DAOs, exported schema | `gradle/libs.versions.toml`, `bbranch/build.gradle.kts`, `bb:data/database/` *(new)* | Keys, indexes, task-scoped queries, migration test harness | PR-1, PR-4, PR-5, REC-1, REC-2, REC-3, PER-1, MOD-4 |
| P2.3 | Artifact store with task and attempt paths, verify then rename | `bb:storage/ArtifactStore`, `bb:delivery/VerifiedArchive` | Interrupted write; no cross-attempt overwrite | ART-1, ART-2, ART-3 |
| P2.4 | Durable journal and event tables behind the existing `OperationJournal` port, extended with intent and outcome | `bb:provision/OperationJournal`, `bb:data/journal/` *(new)* | Each state; restart turns `STARTED` into `OUTCOME_UNKNOWN` | PR-6, PR-7, OP-1, STA-1 |
| P2.5 | Projection of trusted records into the database; chain damage handling | `bb:v31/records/`, `bb:data/repository/` *(new)* | Re-projection is idempotent; broken and truncated chain | PER-2, PER-3, PER-4, PER-5, PER-6 |
| P2.6 | Non-destructive migration (spec §14, ADD-002) | `bb:data/migration/` *(new)* | Each source; repeat; interrupted; corrupt; source bytes unchanged | MIG-1, MIG-2, MIG-3, MIG-4, MIG-5 |
| P2.7 | Move producers and consumers to BTC 1.3 (design §7); document each contract operation (ADD-011) | `bb:task/`, `bb:setup/`, `bb:provision/`, `bb:v31/` | Existing flow tests on 1.3; legacy task opens read-only; no `created_by`, no freeze | PR-2, CON-4, CON-5, PLN-4 |

**Blocked by:** P2.1: P0.4, D-02. P2.2 to P2.6: P0.4, P0.5, D-02, D-05. P2.7: P2.1. **Exit:** AC-02, AC-10, AC-11.

## 6. Phase 3: one transition authority (cut-over)

| ID | Work | Main files | Tests | Requirements |
|---|---|---|---|---|
| P3.1 | Domain lifecycle and transition boundary | `bb:domain/`, `bb:application/` *(new)* | Every listed transition; every unlisted pair rejected; version conflict; one transaction for state and event | PR-3, PR-8, LIF-1, LIF-2, LIF-4, LIF-5, LIF-6, ATT-1, ATT-2, ATT-3, ATT-4, ATT-5, STA-3 |
| P3.2 | Route the original flow through it | `bb:workflow/`, `bb:ui/BuildBranchViewModel` | Existing coordinator tests; multi-task creation | PR-11 |
| P3.3 | Route guided setup through it; persist provisioned task and delivery state (PIR-003) | `bb:setup/`, `bb:provision/`, `bb:delivery/` | Restart at each wizard and delivery step | PR-11 |
| P3.4 | Route v3.1 through it; profile gates | `bb:v31/workflow/` | Gates cannot be skipped; stale base pauses delivery; existing v3.1 tests | DEL-1, STA-4 |
| P3.5 | Cut-over: run final migration, stop writing legacy stores, release note | `bb:di/BuildBranchGraph`, `bb:storage/TaskRecordStore` | Upgrade from a populated old install | MIG-6 |

P3.2 to P3.4 switch readers and writers together in one release through P3.5, so there is no dual writing.
**Exit:** no other writer of lifecycle state; AC-03.

## 7. Phase 4: recovery and concurrency

| ID | Work | Main files | Tests | Requirements |
|---|---|---|---|---|
| P4.0 | Token persistence and security review (ADD-004); needs P0.3 | `bb:github/`, `design/threat-model.md` | Storage, rotation and revocation | CRD-1 |
| P4.1 | Reconciliation per operation type | `bb:application/recovery/` *(new)*, `bb:workflow/BuildBranchRecovery`, `bb:v31/github/`, `bb:delivery/` | Death before intent, after intent, during call, before commit; matching and mismatched resources | STA-2, OP-2, OP-3, OP-4, RCV-1, RCV-3, RCV-4, RCV-5, DEL-2 |
| P4.2 | Credential-aware parking and resume | `bb:github/`, `bb:application/` | No token; wrong-repository token; offline | CRD-1, CRD-2, CRD-3 |
| P4.3 | Per-task serialisation; durable transfer and delivery exclusion (PIR-007) | `bb:v31/workflow/V31WorkflowService`, `bb:v31/transfer/TransferLock`, `bb:v31/records/` | Concurrent tasks; second transfer refused after restart; thread safety | CNC-1, CNC-2, CNC-3, CNC-4, CNC-5 |
| P4.4 | WorkManager for local work, or app-start equivalent (D-05) | `bb:scheduling/` *(new)*, catalogue | Unique names per task; duplicate scheduling | — (spec §8.5) |

**Exit:** AC-05, AC-06, AC-07, AC-12.

## 8. Phase 5: operator interface

| ID | Work | Main files | Tests | Requirements |
|---|---|---|---|---|
| P5.1 | Dashboard with filters, search and sort | `bb:ui/dashboard/` *(new)* | Each filter predicate with fixtures | §10.2 |
| P5.2 | Task workspace keyed by `taskId`; dossier create, freeze, issue, submit; duplicate task (ADD-007, ADD-009) | `bb:ui/workspace/` *(new)*, existing screens | A → B → C → A; restart; commands carry ID and version; dossier entry to submission; duplicate | UI-1, UI-2, UI-3, UI-4, UI-5, UI-7, UI-8, UI-9 |
| P5.3 | Host navigation carries `taskId`; shared input needs an explicit target | `app/.../ui/navigation/BridgeNavHost.kt`, `MainActivity.kt`, `bbranch/docs/integration/` | Navigation and share-intent tests | UI-6 |

**Exit:** AC-01, AC-04.

## 9. Phase 6: boundaries and legacy removal

| ID | Work | Main files | Tests | Requirements |
|---|---|---|---|---|
| P6.1 | Repository port and branch registry for create, adopt, update, delete | `bb:github/`, `bb:application/branch/` *(new)* | Cleanup refused on mismatch; failed archive blocks deletion | BR-1, BR-2, BR-3, BR-4, REP-2, REP-3, LIF-3, BR-5 |
| P6.2 | Patch admission and validation records under one path; settle invariant handling (PIR-021) | `bb:delivery/patch/`, `bb:v31/response/`, `bb:v31/patch/` | Traversal, denied prefix, dossier alteration, secret, binary | PR-9, PAT-1, PAT-2, PAT-3, VAL-1, VAL-2 |
| P6.3 | Handoff port; manual adapter; assurance level recorded and shown | `bb:domain/`, `bb:provision/`, `bb:v31/credential/` | Level correct per attempt; W3 labelled | AEI-1, AEI-2, AEI-3, AEI-4, AEI-5, AEI-6 |
| P6.4 | Cancellation, expiry, late submissions | `bb:application/` | Each rule | CXL-1, CXL-2, CXL-3, CXL-4, CXL-5 |
| P6.5 | Retention and deletion | `bb:v31/records/RetentionPolicy`, `bb:application/` | Retained records survive deletion | RET-1, RET-2, RET-3, RET-4 |
| P6.6 | Remove replaced coordinators, stores and state enums | as found | Full suite | PLN-1 |

**Exit:** AC-08, AC-09, AC-13.

## 10. Phase 7: verification

| ID | Work | Exit check | Requirements |
|---|---|---|---|
| P7.1 | Run the spec §17.1 matrix; fill gaps | All green in CI | PLN-3 |
| P7.2 | Security review against the threat model | Findings recorded and triaged | SEC-1 |
| P7.3 | Device run with the owner: upgrade migration, process death, offline, two repositories, and each delivery path of AC-15 (ADD-008) | Recorded in `bbranch/docs/manual-test-record.md` | — |
| P7.4 | Acceptance record for AC-01 to AC-16, with the v3 requirement status record (ADD-011) | Owner accepts | DOC-2 |

## 11. Acceptance coverage

| Criterion | Delivered by | Criterion | Delivered by |
|---|---|---|---|
| AC-01 | P3.2 to P3.4, P5.1 | AC-08 | P6.3 |
| AC-02 | P2.1, P2.2, P2.6 | AC-09 | P6.2 |
| AC-03 | P3.3, P3.5 | AC-10 | P2.1, P2.7 |
| AC-04 | P5.2 | AC-11 | P2.6, P3.5 |
| AC-05 | P4.1, P4.2 | AC-12 | P1.1, P4.3 |
| AC-06 | P1.3, P4.1 | AC-13 | P6.3 |
| AC-07 | P1.1, P4.3 | AC-14 | P7.1 |
| AC-15 | P7.3 | AC-16 | P7.4 |

## 12. Agent execution prompt

Replace `<ID>` and give this to the implementing agent:

```text
Execute work package <ID> of the Build Branch unified pilot in inscope-xlabs/gitana.
First read bbranch/docs/pilot/AGENTS.md and follow it. Confirm that <ID> is Authorised in
plan-completion-register.md and that its dependencies and decisions are complete; if not, stop and say why.
Implement only <ID> as described in implementation-plan.md, completing all stages of the stated Coding Standard
unless this instruction is scoped or a required stop applies.
Add the listed tests. Update the registers in the same pull request. Report what you ran, what you
could not run, and what remains.
```
