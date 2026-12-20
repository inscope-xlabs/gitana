# Transition tables (P0.2)

**Status:** For owner approval. The owner's merge of this file is the approval (closeout Q10 A). P3.1 code may not start before it is merged (STA-5, AUTH-3).  
**Authority:** Spec v2 §7 (phase, attempt, delivery, repository, operation), LIF-1 to LIF-6, ATT-1 to ATT-5, STA-1 to STA-4, PR-4, D-06 (both profiles).  
**Rule:** these tables say what is permitted. Anything not listed is rejected. Section 7 records, for each place where `main` differs, what the code does today, so P3.1 knows what it must change. Nothing here changes code.

## 1. Task phase

Seven phases, common to both profiles (a task's profile is fixed at freeze and cannot change, §7.1).

| From | To | Actor | Preconditions | Evidence recorded |
|---|---|---|---|---|
| (new) | `DRAFT` | Operator | none | task id, profile, creator |
| `DRAFT` | `FROZEN` | Operator | Contract validates (CON-4). Dossier profile: gate F1 passes and the verified operator is the contract creator | contract revision and digest, operator subject |
| `FROZEN` | `ACTIVE` | System | The workspace exists and every file is read back and matches | the provisioning operations and the head commit |
| `ACTIVE` | `COLLECTING` | System | A submission is recorded for an open attempt | submission id |
| `COLLECTING` | `ACTIVE` | System or operator | No submission awaits action and nothing is accepted for delivery | reason |
| `COLLECTING` | `DELIVERING` | Operator | Accepted work exists, dependencies are satisfied, delivery is authorised | authorisation record |
| `DELIVERING` | `COMPLETE` | System | Delivery is confirmed from the authoritative source (§4) | the delivery record |
| `DELIVERING` | `COLLECTING` | System or operator | Delivery confirmed not to have happened, or gate P failed, or the operator withdraws before publication | reason |
| `DRAFT`, `FROZEN`, `ACTIVE`, `COLLECTING` | `ABORTED` | Operator | A reason is recorded | reason |
| `DELIVERING` | `ABORTED` | Operator | No delivery operation is `STARTED` or `OUTCOME_UNKNOWN` | reason |

Invariants:
- `COMPLETE` and `ABORTED` are terminal (LIF-1). Further work is a new task linked to the old one.
- Archive is a flag on a terminal task, not a phase (LIF-2). Branch cleanup is a separate operator-authorised operation and is not a condition of `COMPLETE` (LIF-3).
- A failed operation does not change the phase. The task stays where it was and shows an attention condition (LIF-4, STA-3).
- A transition names the expected phase and the record version. A mismatch is a conflict (LIF-5). The state change and its event are committed in one transaction (LIF-6, closeout Q14 A).
- The `single_branch` profile passes through `DELIVERING` when delivery is a commit to the task branch. For `outputs_only` the delivery is an archive on the device (§4) and the task may pass through `DELIVERING` for the shortest possible time. It must still be recorded as a transition, not skipped, so that the history is the same for both profiles.

## 2. Attempt state

Forward path: `ISSUED → IN_PROGRESS → SUBMITTED → VALIDATED → SIGNED_OFF → QUEUED → TRANSFERRED`.

| From | To | Actor | Preconditions |
|---|---|---|---|
| (new) | `ISSUED` | System | The task is `ACTIVE`; a handoff is **evidenced** (the prompt was produced and the branch carries the task files). An attempt without a handoff record is not created (spec §14.2) |
| `ISSUED` | `IN_PROGRESS` | System | An agent report of progress exists. Optional (ATT-1) |
| `ISSUED`, `IN_PROGRESS` | `SUBMITTED` | System | A submission is recorded. `ISSUED → SUBMITTED` is valid (ATT-1) |
| `SUBMITTED` | `VALIDATED` | System | The app's own validation passed. An agent's completion report is evidence only and never yields `VALIDATED` (ATT-5) |
| `SUBMITTED` | `REJECTED` | System or operator | Validation failed or the operator refused, with a reason |
| `VALIDATED` | `SIGNED_OFF` | Operator | Authenticated operator confirmation bound to the exact submitted SHA (gate T1). `single_branch`: the confirmation of the delivery (ATT-3) |
| `SIGNED_OFF` | `QUEUED` | System | Dossier profile only (ATT-3) |
| `QUEUED` | `TRANSFERRED` | System | Dossier profile only; gate T passes |
| `QUEUED` | `CONFLICT` | System | The transfer could not apply |
| any non-terminal | `EXPIRED`, `REVOKED`, `CANCELLED`, `FAILED`, `SUPERSEDED` | System or operator | A reason is recorded |

Invariants: an ended attempt (`REJECTED`, `CONFLICT`, `EXPIRED`, `REVOKED`, `CANCELLED`, `FAILED`, `SUPERSEDED`, `TRANSFERRED`) is never reopened or overwritten, and a retry is always a new attempt (ATT-2). A resubmission inside an open attempt is a new immutable submission record, not a state change (ATT-4). `QUEUED` and `TRANSFERRED` are not used by `single_branch` (ATT-3).

## 3. Repository state (per branch)

| From | To | Actor | Preconditions |
|---|---|---|---|
| `ABSENT` | `PRESENT` | System | The branch was created, or an existing branch was adopted under RCV-2, and read back from the provider |
| `PRESENT` | `DELETED` | Operator | Cleanup is authorised and the absence of the branch was verified (LIF-3) |
| `ABSENT`, `PRESENT`, `DELETED` | `MISMATCH` | System | The provider shows a head or a branch the records do not explain |
| any | `UNKNOWN` | System | The provider could not be read (attention, not a failure of the task) |
| `MISMATCH`, `UNKNOWN` | `PRESENT`, `ABSENT`, `DELETED` | System | Reconciliation read the provider and the result is explained, or the operator resolved it |

The provider is the authority for this dimension; the app mirrors it. A repository error does not by itself change the phase (LIF-4).

## 4. Delivery state

| From | To | Actor | Preconditions |
|---|---|---|---|
| `NOT_STARTED` | `AUTHORIZED` | Operator | Accepted work exists; dependencies are satisfied |
| `AUTHORIZED` | `PUBLISHING` | System | The intent is journalled first (PR-6) |
| `PUBLISHING` | `PUBLISHED_UNVERIFIED` | System | The provider call returned; the result is not yet read back |
| `PUBLISHED_UNVERIFIED` | `DELIVERED` | System | The result is confirmed from the authoritative source |
| `PUBLISHING`, `PUBLISHED_UNVERIFIED` | `FAILED` | System | Confirmed failure, with a reason |
| `AUTHORIZED`, `PUBLISHING` | `PAUSED_STALE_BASE` | System | The target branch moved; delivery waits for explicit operator authorisation to rebuild (STA-4) |
| `PAUSED_STALE_BASE` | `AUTHORIZED` | Operator | Rebuild authorised |
| `FAILED` | `AUTHORIZED` | Operator | A new delivery is authorised |

`DELIVERED` is defined per mode:

| Mode | Delivered when |
|---|---|
| `outputs_only` | All required outputs are archived on the device and their digests are verified |
| `structured_text_v1`, `unified_diff_v1` (single branch) | The commit is on the task branch, read back, and the required deliverables are verified |
| `pull_request` with `unified_diff_v1` (dossier) | As defined by the v3.1 addendum (gates T and P) |

## 5. Operation state

| From | To | Actor | Preconditions |
|---|---|---|---|
| (new) | `PLANNED` | System | The step is known and not yet started |
| `PLANNED` | `STARTED` | System | The **intent** is recorded in the journal before the external effect (PR-6) |
| `STARTED` | `SUCCEEDED` | System | The effect is confirmed |
| `STARTED` | `FAILED` | System | Confirmed failure |
| `STARTED` | `OUTCOME_UNKNOWN` | System | The app restarted, or the call ended without a confirmable result (PR-7) |
| `OUTCOME_UNKNOWN` | `SUCCEEDED`, `FAILED`, `ABANDONED` | System or operator | Reconciliation read the provider; "cannot determine" has a defined next step, which is operator resolution (STA-2) |
| `PLANNED`, `STARTED`, `OUTCOME_UNKNOWN` | `ABANDONED` | Operator | A reason is recorded |

How an operation was resolved (`observed`, `adopted`, `operator_resolved`, `restart`) is stored as a disposition beside the state, not as a state (STA-1). Operation types today are `create_branch`, `write_file` and `commit`.

## 6. Mapping from the states in the code

### 6.1 `BuildBranchLifecycle` (proof of concept, legacy input)

| `BuildBranchLifecycle` | Phase | Attempt | Notes |
|---|---|---|---|
| `DRAFT` | `DRAFT` | none | |
| `CREATING` | `FROZEN` | none | Provisioning in flight; the branch may be `ABSENT` |
| `READY_FOR_AGENT` | `ACTIVE` | none | No handoff is evidenced yet |
| `WAITING_FOR_AGENT` | `ACTIVE` | none | The prompt was copied, but no handoff record exists; migration creates no attempt (#138) |
| `OUTPUT_AVAILABLE`, `COLLECTED`, `CLEANUP_PENDING` | `COLLECTING` | `SUBMITTED` | No validation or sign-off record, so never `VALIDATED` or `SIGNED_OFF` |
| `COMPLETE` | `COMPLETE` | `SUBMITTED` | Same; the legacy store has no sign-off record |
| `FAILED` | stays where it was (LIF-4) | `FAILED` | The reason is kept as attention |

### 6.2 `TaskStates` (single-branch execution, legacy input)

| `ExecutionState` | Phase | Attempt |
|---|---|---|
| `PENDING` | `DRAFT` | none |
| `PROVISIONING` | `FROZEN` | none |
| `READY` | `ACTIVE` | none |
| `SUBMITTED`, `ACCEPTED` | `ACTIVE` | `ISSUED` only if a handoff is evidenced |
| `RUNNING` | `ACTIVE` | `IN_PROGRESS` |
| `COMPLETION_REPORTED`, `VALIDATING` | `COLLECTING` | `SUBMITTED` |
| `COMPLETED` | `COMPLETE` | `SIGNED_OFF` only if the confirmation is evidenced; otherwise `SUBMITTED` |
| `FAILED`, `TIMED_OUT` | unchanged | `FAILED` |
| `CANCEL_REQUESTED` | unchanged | unchanged (pending) |
| `CANCELLED` | `ABORTED` | `CANCELLED` |
| `RECOVERY_REQUIRED` | unchanged | unchanged; attention "outcome unknown" |

| Old `DeliveryState` | New delivery state |
|---|---|
| `NOT_REQUIRED`, `PENDING` | `NOT_STARTED` |
| `PREPARING` | `PUBLISHING` |
| `SUBMITTED`, `CHECKS_PASSED` | attempt `SUBMITTED` or `VALIDATED` (these are attempt facts, not delivery facts) |
| `CHECKS_FAILED`, `REJECTED` | attempt `REJECTED` |
| `DELIVERED` | `DELIVERED` |
| `FAILED` | `FAILED` |

| Old `RepositoryState` | New |
|---|---|
| `ABSENT` | `ABSENT` |
| `BRANCH_CREATED`, `BRANCH_UPDATED` | `PRESENT` (verified) or `UNKNOWN` (not verified, MIG-2) |
| `BRANCH_DELETED` | `DELETED` |
| `REPOSITORY_ERROR` | `UNKNOWN` plus an attention condition |

`PatchDeliveryStatus` maps to submission and delivery facts: `PATCH_RECEIVED` and `PATCH_ADMISSION` are a submission under review; `PATCH_REJECTED` is attempt `REJECTED`; `PATCH_READY_FOR_REVIEW` is attempt `VALIDATED`; `PATCH_AUTHORIZED` is delivery `AUTHORIZED`; `PATCH_APPLYING` is `PUBLISHING`; `PATCH_COMMITTED` is `PUBLISHED_UNVERIFIED`; `ARTIFACTS_VERIFIED` is `DELIVERED`.

### 6.3 v3.1 (dossier, the common vocabulary)

| v3.1 `ResponseState` | Attempt state |
|---|---|
| `ISSUED`, `IN_PROGRESS`, `SUBMITTED`, `VALIDATED`, `REJECTED`, `SIGNED_OFF`, `QUEUED`, `TRANSFERRED` | the same name |

| v3.1 `TransferStatus` and `DeliveryStatus` | New |
|---|---|
| `TRANSFERRED` | attempt `TRANSFERRED` |
| `CONFLICT` | attempt `CONFLICT` |
| `REFUSED` | the gate refused; attempt unchanged, attention recorded |
| `FAILED` | operation `FAILED`; attempt unchanged |
| `DELIVERED` | delivery `DELIVERED` |
| `PAUSED_STALE_MAIN` | delivery `PAUSED_STALE_BASE` |

`DependencyState` (`MISSING`, `IN_PROGRESS`, `COMPLETE`, `FAILED`, `ABORTED`, `REJECTED`) is a precondition of gate T2 and is not a phase.

## 7. Where `main` differs today (input for P3.1)

1. **No `DELIVERING` phase.** `PilotTaskPhase` has `DRAFT`, `FROZEN`, `ACTIVE`, `COLLECTING`, `COMPLETE` and `ABORTED`. The spec adds `DELIVERING`. P3.1 adds it.
2. **Phase is derived from evidence, not transitioned.** `derivePilotPhase` computes the phase from the task state, a commit SHA and the delivery text. It never returns `FROZEN`. P3.1 replaces this with the transition boundary of §1, and the derivation remains only as the migration mapping.
3. **Orthogonal enums disagree with the spec values.** `ExecutionState`, `DeliveryState` and `RepositoryState` in `state/TaskStates.kt` (and a second `RepositoryState` and `DeliveryState` in `model/`) use different names and allow some transitions the spec does not list (for example `RUNNING → TIMED_OUT`, and no path from `FAILED` back). `TaskStateTransitions` covers execution, delivery and repository only; it has no phase, attempt or operation table.
4. **Two `RepositoryState` and two `DeliveryState` types exist** (`model/` and `state/`), with different members. One vocabulary replaces both.
5. **Operation `PLANNED` and `ABANDONED` do not exist** in `OperationOutcomeState`; it has `STARTED`, `SUCCEEDED`, `FAILED` and `OUTCOME_UNKNOWN`.
6. **Attempt state on the dossier side exists** (`ResponseState`), but not the end states `EXPIRED`, `REVOKED`, `CANCELLED`, `FAILED` and `SUPERSEDED`.
7. **Optimistic concurrency** exists in `ProvisionedTaskRepository` (`StaleRecordVersionException`) and is the model for LIF-5.

## 8. Proposed input, not part of this approval

ADD-015 (Proposed) adds role stages and quality gates, with these facts that would need rows here if the owner accepts it: a stage gate state (`PENDING`, `PASSED`, `REJECTED`), a contract revision that resets every role, and an envelope that may stand in for operator sign-off. They are **not** in the tables above. Approving this file does not approve ADD-015. If ADD-015 is accepted, a follow-up edit adds the stage tables.

## 9. Open points for the owner

- **T-1.** Section 1 keeps `DELIVERING` for `outputs_only` as a recorded, brief transition. The alternative is `COLLECTING → COMPLETE` directly for that mode. The default here keeps one history for both profiles.
- **T-2.** `MISMATCH` and `UNKNOWN` can be entered from any repository state (§3). This is the widest reading of the spec; narrower is possible.
- **T-3.** Legacy `COMPLETED` becomes attempt `SIGNED_OFF` only when a confirmation is evidenced (§6.2). The default is the cautious reading of §14.2.

Approval means the owner merges this file as it stands, or merges it after changes the owner names in review.
