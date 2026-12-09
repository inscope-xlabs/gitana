# Gitana Tool Bridge: Merged Deficiency Plan

Merges the two plans in this directory (`info-6a.txt`, an ordered task list, and `info-6b.txt`, a phased plan with
decisions first) into one. Source references are given as `6a#n` / `6b#n`.

**Goal:** make the sample task run end to end on `example-org/sandbox`: the operator approves a Session Plan for a
task; Gitana creates the task branch and task directory; only then does a session exist and agent access open; the
agent runs `read_file`, `write_file` and `create_pull_request` on Path A (local loopback) and Path B (trusted relay,
session surface map URL); the operator approves each mutation; the session closes. Failure paths are covered by tests.

Known issues, deviations and unfinished work across all phases are recorded in the
[Issues Register](issues-register.md).

### End-to-end flow

| # | Step | Actor | Exit condition | Tasks |
|---|---|---|---|---|
| 1 | Create the task (`TaskContract`) | Operator | `validate()` returns no issues | S1 |
| 2 | Review and approve the Session Plan | Operator, on device | Approval recorded against the exact plan | S2, F5 |
| 3 | Create the task branch and task directory | Gitana | Both read back from GitHub | S3 |
| 4 | Create the session and grant; issue the session URL (B) or session bearer (A) to the operator | Gitana | Session `LOCKED` | S4 |
| 5 | Hand over the URL or bearer; confirm pairing | Operator | Session `ACTIVE` | S4, E6 |
| 6 | Open the surface map and read | Agent | Replies stay inside the grant | S5, E5 to E7 |
| 7 | Compose, preview, commit | Agent | Request enters the v2 lifecycle at `RECEIVED` | E7 |
| 8 | Evaluate policy, approve, dispatch | Phone, operator | Terminal state or `OUTCOME_UNKNOWN` | B1 to B9, C1 |
| 9 | Read the result; repeat 7 and 8 for the next step | Agent | Pull request from task branch to base | E7 |
| 10 | Complete, expire or revoke the session | Gitana, operator | No link or bearer works; audit records exist | S6, F2 |

**No agent access exists before step 4 succeeds, on any transport.**

## Owner decisions and clearance (28 November 2026)

The signed answers are in [`owner-decisions-2026-11-28.md`](owner-decisions-2026-11-28.md) (baseline `3b413f1`).
The owner approved the defaults for open items O1 to O6 on 29 November 2026
([`owner-decisions-2026-11-29.md`](owner-decisions-2026-11-29.md)).

**Clearance: A, CLEARED**, on the form's terms: for the work authorized, once every blocking question is answered and
recorded. A task with an open item below is not cleared.

On 30 November 2026 the owner changed every authorisation to YES
([`owner-decisions-2026-11-30.md`](owner-decisions-2026-11-30.md)).

| Authorisation | Answer |
|---|---|
| AUTH-1 Record the decisions and open a pull request | YES |
| AUTH-2 Implement Phases B, C, D, S, E, F and G1 to G4 | YES |
| AUTH-3 Add the approved dependencies and test tooling | YES |
| AUTH-4 Merge without separate approval | YES |
| AUTH-5 Live GitHub or device operations by Claude | YES |
| AUTH-6 Cloudflare deployment or credentials | YES |

**Implementation is authorized**, within the plan's dependencies, stage gates and open items.

### Open items

O5 (`nav_command` and `nav_reply` payload fields) and O6 (per-message MAC) were approved on 29 November 2026 and are closed; both sides implement the drafts in [`proposals-o5-o6.md`](proposals-o5-o6.md).

| ID | Open item | Blocks | Proposed default (not decided) |
|---|---|---|---|
| O7 | CI deployment trigger and account topology (Q27) | G5 | Manual dispatch only, protected environment, dedicated account. **Set up 8 December 2026:** the owner created the dedicated account and stored `CLOUDFLARE_API_TOKEN` and `CLOUDFLARE_ACCOUNT_ID` as GitHub secrets; deployment is the manual workflow [`relay-deploy.yml`](../../.github/workflows/relay-deploy.yml) ([runbook](relay-deployment.md)). Awaiting the first run. |
| O8 | Test repository, phone, chat apps, account owner and hostname (Q40, Q27) | G5 | Owner provides before the G5 run. **Provided 8 December 2026:** account owner and hostname (`gitana-relay.gitana.workers.dev`). Still open: test repository, phone, chat apps. |

### Defaults adopted before Phase F (1 December 2026)

The owner asked for defaults on these points ("the default"). They are recorded here, not signed in an owner-decisions
form, and the owner may veto any of them. A default that differs from the code today is marked **code change**.

| # | Point | Default |
|---|---|---|
| P1 | Task forbids `write_file` or `create_branch` | Fail closed: S2 refuses the plan and says why; bootstrap does not run. The operator edits the task. **Code change** (bootstrap currently runs regardless). |
| P2 | `tasks/<slug>/` already exists on the base branch | Bootstrap stops, no session, no URL, nothing is overwritten. F5 offers "edit the task (new slug)" or "abandon". |
| P3 | Base branch moves after bootstrap | The task branch is treated as foreign and bootstrap stops. The operator makes a new plan. No automatic resume. |
| P4 | S2 defaults (default branch, local channel) | As implemented in S2: the base is the repository's default branch read at plan time and fixed in the plan digest. |
| P5 | S5 rules | Declined and expired requests count toward the 20 mutations; `owner:branch` PR heads are refused; `accept` needs a supplied scope. All as implemented. |
| P6 | Repository allow-list (F5) | Edited only on the setup screen, never during plan approval, so approving a plan cannot widen it. |
| P7 | Duplicate-detection retention (B8, F4) | `retentionWindowMillis` equals the 24 hour window (`DV-RTB-DUPLICATE-WINDOW-S`). |
| P8 | Audit retention (F2, RTB-56) | 30 days, with an operator "clear audit" action available at any time. The period is a proposal; the spec states none. |
| P9 | GitHub credential (F3) | A fine-grained personal access token limited to the test repository, stored in the Keystore-backed vault. |
| P10 | Foreground service type (F5) | `specialUse`, justified as keeping the loopback and relay listeners alive while a session is active. Final wording is written with F5. |

## Work order and gates (`Q37` to `Q39`)

Implementation order: B0 fixes; Standard 2 for Phases B, then C, then D (including the D rework); Phase S;
Phase E; Phase F; G1 to G4. Stage gates in [`Coding Standards.md`](../Coding%20Standards.md) apply: one stage per pass,
none skipped. New files start at Standard 1. **Phase S Standard 2 priority (owner, 4 December 2026): S5, S2, S4, S6, S1, S3.** S5, E2 and E8 reach Standard 2 before G1 or G2. S5 is not security-complete without S2 approval-integrity guarantees. Technical and security
review, with named reviewers and recorded outcomes, is required before the specifications leave draft or any production
use, not for the proof of concept on a private sandbox repository.

## Ground rules

1. Work only in `inscope-xlabs/gitana`. This plan is governed by v2 only: the v2 specification, the Cloudflare relay
   specification, the Navigation Transport Specification (used here as a v2 companion), the schemas and the
   exit-tasks document. Do not invent behaviour beyond them and the decisions in A9 to A12.
2. **Decisions before code.** A code task whose decision is not yet recorded must not start on a guess. Record the
   decision in the spec and schema first (Phase A).
3. Edit the existing files named below. Do not create files at guessed paths.
4. Fail closed. Stubs that currently deny everything stay that way until their task is complete and tested.
5. A task is done only when its acceptance check passes and, where relevant, the exit-tasks checkbox is ticked.
6. **XGN.** `docs/xgn/` does not govern this plan. Two exceptions: the session rule above (plan, branch and directory
   before access), and Phase E, which follows XGN as closely as possible and records each departure in the Phase E
   deviation table. XGN states it is authoritative for agent ingress (XGN-00 §1), and the Navigation Transport
   Specification is marked as XGN predecessor material; this plan departs from both statements by owner decision.

**Path convention.** `<m>:Name.kt` means
`bridge/<m>/src/main/kotlin/com/inscopexlabs/gitana/gitbridge/<m>/…/Name.kt` for bridge modules, and `app:Name.kt`
means `app/src/main/kotlin/com/inscopexlabs/gitana/gitbridge/…/Name.kt` for the `app` module (the subpackage is
shown where it matters). Tests mirror this under `src/test/kotlin`. Schemas live in
`bridge/contracts/src/main/resources/schemas/`, OpenAPI in `bridge/contracts/src/main/resources/openapi/`.

## Corrections to the source plans

The plans were written without sight of the current repository. Reconciled here:

| Issue | Resolution |
|---|---|
| 6b uses `bridge/contracts/schemas/…`, which does not exist | Schemas are in `bridge/contracts/src/main/resources/schemas/` |
| 6b puts the error catalog in `common.v1.json` | The error enum is in `error.v1.json` (`ErrorCode.kt` is its Kotlin twin) |
| 6a and 6b describe PR #8 as pending | #7, #8 and #9 are merged. The `::1` conflict is now spec §5.1 saying "MAY" while RTB-03 says "MUST where supported" |
| 6a uses `…` for paths; 6b said exact paths were unknown | All files named below exist on `main` (verified) |
| 6b task 6 forbids `MANUAL_REVIEW` and `CANCELLED` edges, but 6b task 15 maps to `MANUAL_REVIEW`, and 6a task 7 requires a cancel route | Decide those edges in A3, then implement them consistently |
| 6b task 16 lists four GitHub operations, 6a task 6 lists all six | All six stubs throw `TODO`. Implement all six |
| 6b task 27 says to locate the audit sink | It is `storage:audit/RoomAuditSink.kt` |
| 6b's ordering note refers to task ranges ("Tasks 6–15", "16–17") that do not match its own phases | Replaced by the dependency table at the end |
| Neither plan mentions `ConfirmationRules.kt`, `GitHubApiVersion.kt`, `Base64Content.kt`, `RequestStorePort` or `PolicyDataStore` | Covered in B5, C1 and B11 |
| 6a task 10 (inconsistency cleanup) has no counterpart in 6b | Kept as A8 |

---

## Phase A: Close the open decisions (blocking)

> **Status: COMPLETED & CLOSED (26 November 2026).** All Phase A decisions (`A1`–`A8`) are recorded in `remote_repository_tool_bridge_v2_specification.md` (`RTB-D10`–`RTB-D17`), `cloudflare_relay_specification.md`, `bridge/contracts/SCHEMAS.md`, `bridge/contracts/src/main/resources/schemas/*.json` (including `path-normalization-test-vectors.v1.json`), `bridge/contracts/src/main/resources/openapi/bridge.v1.yaml`, and synced Kotlin contract twins (`RequestState.kt`, `ErrorCode.kt`, `ToolResult.kt`). Phases B–D are unblocked. **A9–A12 were decided on 28 and 29 November 2026** (`RTB-D19` to `RTB-D24`); open item O7 remains (O5 and O6 were approved on 29 November 2026 per [`owner-decisions-2026-11-29.md`](owner-decisions-2026-11-29.md)). A11 amends A4 and A7.

No code dependencies. A1 to A7 may run in parallel. Each ends with the spec, schema, OpenAPI, `SCHEMAS.md` and
exit-tasks checkboxes updated together.

**A1. RTB-49 canonical path algorithm** (6a#3, 6b#1)
- Write the actual algorithm steps into the RTB-49 row and §7.2 (the row currently ends at "the following
  deterministic algorithm" with no steps). Cover dot segments, `..`, empty segments, leading and trailing `/`,
  backslashes, percent-encoding, NFC, case sensitivity and canonicalize-then-verify-containment-then-operate on the
  same resolved target.
- Add `schemas/path-normalization-test-vectors.v1.json`: each vector has `input`, then `canonical` or `reject`.
  Include the RTB-T10 cases (`src/./main`, `src/lib/../main`, `../../outside`, NFC vs decomposed, `Readme` vs
  `README`, raw `%2e%2e/secret` not decoded, symlink escape, invalid percent-encoding in URI-derived paths).
- Acceptance: no vector is ambiguous; every vector is justified by a step of the algorithm.

**A2. Local Transport Contract and Appendix A** (6a#1, 6b#2)
- Decide synchronous 200 versus 202-plus-poll (per operation; see A3), header set, and the error envelope for
  transport-level failures.
- Fix §5.1 so `::1` matches RTB-03 (MUST where supported, non-fatal on failure).
- Remove "illustrative" from Appendix A and make it validate against `tool-contract.v1.json`.
- Update `local-transport.v1.json`, `bridge.v1.yaml`, `SCHEMAS.md`.
- Acceptance: spec, schema and OpenAPI agree; Appendix A passes the schema.

**A3. Delivery guarantee and lifecycle edges** (6b#3, resolves the 6b conflict)
- Table for all six operations: guarantee (at-most-once, at-least-once or reconcilable), sync-or-poll model,
  reconciliation entry point (RTB-41, RTB-43, RTB-44).
- Decide the transitions for `MANUAL_REVIEW` and `CANCELLED`, and whether the cancel route exists. Mirror into
  `RequestState.kt` and `lifecycle.v1.json`.
- Acceptance: every `OUTCOME_UNKNOWN` has a named reconciliation path; no operation is undecided.

**A4. Error catalog and retry bounds** (6a#1, 6b#4, 6b#17)
- Extend `error.v1.json` and `ErrorCode.kt`; full mapping of code to `category`, `http_status`, `retryable` and
  `execution_state`; update the §11.1 table.
- Decide backoff bounds from `DV-RTB-BACKOFF` (RTB-46).
- Acceptance: every code emitted by Phases B to F exists; `OUTCOME_UNKNOWN` stays `retryable: false`.

**A5. `create_pull_request` rules** (6a#3, 6b#5)
- State the accepted `head` syntax (`branch` or `owner:branch`) and behaviour when an equivalent PR exists (error or
  idempotent return). Update the §7 row and `tool-contract.v1.json` (`CreatePullRequestArgs.head`).

**A6. Default protected lists and allow-list canonicalization** (6a#3, 6b#11)
- Default protected branches and paths (at least `main` and `.github/workflows/**`); policy and config paths denied
  unless enabled.
- Decide repository-name handling: normalize case and follow renames, or reject non-canonical forms.

**A7. Relay Transport Contract** (6a#2)
- Specify device identity, session binding, `seq` window, correlation, expiry, replay detection, acknowledgements and
  principal-assertion format. Trusted-relay profile only; E2E stays deferred.
- Update `cloudflare_relay_specification.md`, `relay-envelope.v1.json`, spec §4.3 and §5.2, exit-tasks.

**A8. Documentation inconsistencies** (6a#10)
- Reconcile lifecycle naming between §4.3 prose and `RequestState`, or add a mapping table.
- State that the Navigation Transport is a separate plane and the sample task does not inherit its session rules
  (cross-reference only).
- Clean the status header and §15 wording.

---

### Added decisions (recorded; see open items)

**A9. Session Plan and bootstrap.** *(Recorded: v2 §8.5, `RTB-D19`.)*
- The Session Plan is a record separate from `TaskContract` that refers to `taskId` and `revision`. A task is all that
  is needed to start; the plan is derived from it and the operator approves it.
- Fields: repository, base branch, task branch (default `agent/<task-id>`), task directory (default
  `tasks/<task-id>/`), allowed operations, readable paths, ordered steps, limits, lifetime, channel. In both names
  `<task-id>` is the slug: the lowercased task ID, runs outside `a-z0-9` replaced by `-`, leading and trailing `-`
  removed; rejected if empty, over 64 characters or colliding.
- The task directory is the session's only **write** scope. Reads are limited to the paths listed in the plan. Git stores no empty directories, so bootstrap commits
  `<task-dir>/TASK.md` (task ID, revision, title, objective; no credentials). It must not sit under a protected path.
  It stays in the pull request.
- Plan approval authorizes exactly the two bootstrap writes. It is bound to a SHA-256 digest of the plan; any plan or
  task revision change voids it.
- Code location: the `session` package in `bridge/core` (`core:session/`).

**A10. Session and grant.** *(Recorded: v2 §8.5, `RTB-D20`. 2 hours, extensions up to 2 hours, 8 hour maximum; one
active session; 20 mutations; per-session bearer.)* Session states (Navigation Transport §5), grant contents, grant immutability, lifetime
(2 hours, operator-extendable), operator revocation, and the credential per path: a capability URL on Path B, a
per-session bearer on Path A replacing the long-lived local-client bearer (amends RTB-22, RTB-23 and D2). Amend the
v2 "Navigation Transport boundary" note, which says the sample task does not inherit Navigation Transport session
rules (recorded under A8): under this plan the sample task requires a Session Plan and an active session on both
paths. Session,
draft and capability state stays in memory (RTB-07); a restart ends the session.

**A11. Navigation surface over the relay.** *(Recorded: `RTB-D21` to `RTB-D23`; O5 and O6 approved on 29 November 2026 per [`owner-decisions-2026-11-29.md`](owner-decisions-2026-11-29.md).)* Record the Phase E rules: pairing, capability format, commands, relay frame
types, routes under `/gitana/`, capability routing, limits and the added error codes. Update both relay documents,
`relay-envelope.v1.json`, `error.v1.json`, `ErrorCode.kt` and `SCHEMAS.md`.

**A12. Relay service location.** *(Recorded: `RTB-D24`; O7 open.)* `relay/worker/`, TypeScript, Wrangler, tests on the
local Workers runtime with a CI test job. Deployment from CI using a secret the owner stores in GitHub. The repository
has no Worker code yet.

---

## Phase B: Core (`bridge/core`, plus storage)

> **Phase B status:** Initial scaffolds exist for B1–B11. Scaffold presence does not establish Standard 1 compliance: items with placeholders, disconnected adapters, in-memory substitutes for required persistence, contract mismatches, or unimplemented acceptance behaviour remain `STANDARD_1_IN_PROGRESS` until Stages 1–3, module tests, and contract traceability are evidenced. **B0** (`BridgeService.kt`, `RequestPipeline.kt`, `BridgeServiceB0Test.kt`), **B2** (`PathNormalizer.kt`, `PathNormalizerTest.kt`, `PathNormalizationVectorsTest.kt`), **B3** (`ProtectedPaths.kt`, `BranchRules.kt`, `ProtectedPathsAndBranchRulesTest.kt`), **B5** (`PolicyEngine.kt`, `ConfirmationRules.kt`, `PolicyEngineTest.kt`), and **B6** (`ApprovalGate.kt`, `ApprovalCoordinator.kt`, `ApprovalNotificationReceiver.kt`, `AndroidApprovalNotifier.kt`, `ApprovalBroadcastReceiver.kt`, `ApprovalsViewModel.kt`, `ApprovalsScreen.kt`, `ApprovalGateTest.kt`, `ApprovalCoordinatorB6Test.kt`) are `STANDARD_1_COMPLETE` (reproduced with failing tests first, then verified green across `:app`, `:bridge:contracts`, `:bridge:core`, `:bridge:github`, `:bridge:local`, and `:bridge:storage`).
>
> **Phase B Standard 2 (1 December 2026): B1 to B6 brought to Standard 2, Stages 4 and 5.** The Gradle build
> and the unit tests passed on pull request #30. Every file of B1 to B6 was re-classified against
> [`docs/Coding Standards.md`](../Coding%20Standards.md), stage by stage, and the gaps were closed rather than
> asserted. **Stage 4:** the approvals UI now collects
> its state with `collectAsStateWithLifecycle`, the approvals `ViewModel` is obtained through `viewModel()`
> so it survives a configuration change instead of being rebuilt with the composition, and `BridgeNavHost`
> no longer creates a coordinator of its own — it takes the process-wide one, so the badge counts the
> requests that are really pending. No coroutine scope was introduced anywhere: B1 to B6 launch nothing of
> their own and every operation runs in the caller's scope. **Stage 5:** the clock is injected through
> `ClockPort` everywhere it was read from `System::currentTimeMillis` (`BridgeService`, `RequestPipeline`,
> `ApprovalCoordinator`, `AndroidApprovalNotifier`), so no wall clock is hidden in a default argument; the
> approvals `ViewModel` depends on the new `ApprovalDecider` interface and is therefore testable with a
> fake; `NoOpApprovalNotifier` is a class rather than a shared singleton; and the B1 to B6 tests now use
> `runTest` with `UnconfinedTestDispatcher` instead of `runBlocking`. Two tests were added:
> `ApprovalsViewModelTest` (ViewModel state transitions against a fake) and `ApprovalsScreenTest` (a Compose
> UI test of the operator approve and decline flow, run on the JVM through Robolectric, so it runs in CI).
> B4 also loses its competing duplicate: the unreferenced `storage` `gitbridge.policy` `PolicyConfig` and
> `PolicyDataStore` models are removed, leaving the single authoritative `core.policy.PolicyConfig`.
>
> **Recorded deviations.** (a) The approval wait is a deadline inside a live request, not deferrable work, so
> it is not moved to `WorkManager`; the pending set is in-process and does not survive process death, which
> remains B11/F4 work. (b) `ApprovalBroadcastReceiver` is declared in the manifest and is therefore
> instantiated by the framework, so it reaches the receiver through the application object; the lookup is
> injectable and the logic is tested in isolation. (c) B1 to B6 start no dispatcher of their own, so the
> injected-dispatcher requirement has nothing to bind. The acceptance criteria of B1 to B6 are covered by
> the suites named above and were green on that run; B1 remains open for B11 storage, and B7 to B11 keep their
> own Standard 2 passes.

**B0. Review defects** *(STANDARD_1_COMPLETE — 29 November 2026)* (before any Phase S bootstrap work). Each fix started with a failing test in `BridgeServiceB0Test.kt`: coroutine `CancellationException` propagates after `NonCancellable` cleanup (releasing `WriteCoordinator` / approval waiters and mapping mid-dispatch mutating cancellation to `OUTCOME_UNKNOWN`), late approval after `CANCELLED` or expiry never dispatches, `EXPIRED` requests enter `RequestState.EXPIRED`, lost upstream acknowledgement / mutating transport or post-dispatch audit failures map to `OUTCOME_UNKNOWN` rather than `FAILED`, and terminal states cannot be overwritten.

**B1. Request pipeline** *(STANDARD_2_COMPLETE for the core path — 1 December 2026; the storage placeholder in `RequestPipeline.kt` stays open for B11)* (6a#5, 6b#6). `core:application/BridgeService.kt`, `RequestPipeline.kt`, `RequestLifecycle.kt`.
Order: validate envelope, expiry check, path canonicalize, `PolicyEngine`, `ApprovalGate` if required, GitHub
dispatch, audit, terminal state. Edges must match `RequestState.kt` and `lifecycle.v1.json` after A3.
Acceptance: unit tests for each edge, including lost acknowledgement to `OUTCOME_UNKNOWN`.

**B2. Path normalizer** *(STANDARD_2_COMPLETE — 1 December 2026; Standard 1 complete 30 November 2026)* (6a#3, 6b#8) `core:policy/PathNormalizer.kt`, `PathNormalizerTest.kt`, `PathNormalizationVectorsTest.kt`. Aligned with A1 (`RTB-49` 8-step rules and all 26 vectors in `path-normalization-test-vectors.v1.json`: C0/DEL control & backslash rejection, raw non-decoding vs single-pass RFC 3986 URI decode preserving `+`, Unicode NFC, case sensitivity, leading-`/` rejection, in-bounds `..` vs root escape, separate case-sensitive symlink containment, and `RequestPipeline` integration).

**B3. Protected paths and branch rules** *(STANDARD_2_COMPLETE — 1 December 2026; Standard 1 complete 30 November 2026)* (6b#9, 6b#10) `ProtectedPaths.kt`, `BranchRules.kt`, `ProtectedPathsAndBranchRulesTest.kt`. Monotonic deterministic priority (`BLOCKED` > `REQUIRES_APPROVAL` > `ALLOWED`) invariant to rule permutation, segment-aware glob matching, `PathNormalizer` and git-ref normalization with fail-closed defaults, `RTB-D15` defaults (`.git/**`, `.gitana/**`, `.github/workflows/**`, `.github/actions/**`, `CODEOWNERS`; `main`, `master`, `release/*`, `hotfix/*`), and verified pre-GitHub gating (`docs/hello.md` unprotected, `.github/workflows/*` protected, `docs/hello` writable, `main` gated/denied with zero GitHub calls).

**B4. Allow-list and policy config** *(STANDARD_2_COMPLETE — 3 December 2026; core canonicalization/validation/CAS complete 30 November 2026, 1 December Standard 2 pass applied to the core, durable DataStore + BridgeGraph wiring confirmed 3 December 2026)* (6b#11) `RepositoryAllowList.kt`, `core:policy/PolicyConfig.kt`, `storage:policy/PolicyDataStore.kt`, `RepositoryAllowListAndPolicyConfigTest.kt`, `PolicyDataStoreTest.kt`, `AndroidPolicyDataStoreTest.kt`. Removed competing duplicate `storage` `PolicyConfig` model; enforced `RTB-D13` / `RepositoryFullName` lowercase canonicalization (`Example-Org/Sandbox` == `example-org/sandbox`), `VALIDATION_FAILED` on malformed/wildcard/ambiguous identifiers, fail-closed `POLICY_DENIED` on empty/unknown allow-lists, config validation, and CAS version-conflict semantics (`PolicyConfigSource` / `PolicyDataStore`). Durable `AndroidPolicySnapshotStore` (DataStore Preferences) and `BridgeGraph` binding are present and covered by unit + Robolectric tests. Stage 4/5: pure evaluation, constructor injection, `runTest`/`UnconfinedTestDispatcher`, no owned scopes, fail-closed corruption handling.

**B5. Policy engine and confirmation rules** *(STANDARD_2_COMPLETE — 1 December 2026; Standard 1 complete 30 November 2026)* (6a#4, 6b#7) `PolicyEngine.kt`, `ConfirmationRules.kt`, `PolicyConfig.kt`, `RequestPipeline.kt`, `PolicyEngineTest.kt`. Reconciled `ConfirmationRules.DEFAULT_RULES` exclusively with canonical `ToolOperation.wireName` values (`list_branches`, `create_branch`, `read_file`, `write_file`, `delete_file`, `create_pull_request`), removed non-contract ghost rules, changed default `unknownOperationLevel` and unknown/blank handling to fail-closed `Blocked`, enforced the exact 6-step B5 evaluation order (allow-list, path normalization when required, protected branch, protected path when applicable, operation permission, confirmation requirement including active-session mutation approval), modeled pathless vs path-dependent operations cleanly, validated operation/argument pairing, enabled all previously ignored `PolicyEngineTest.kt` cases, and verified zero `GitHubAdapter`/`ApprovalGate` calls on policy denials.

**B6. Approval gating** *(STANDARD_2_COMPLETE — 1 December 2026)* (6a#9, 6b#12) `core:approval/ApprovalGate.kt` (`ApprovalDeadlines`, `ApprovalResult.EXPIRED`/`DUPLICATE_CONFLICT`), `core:application/BridgeService.kt` (`isAwaitingApproval`), `core:application/RequestPipeline.kt`, `app:approval/ApprovalCoordinator.kt`, `ApprovalSummary.kt`, `ApprovalNotificationReceiver.kt`, `AndroidApprovalNotifier.kt`, `ApprovalBroadcastReceiver.kt`, `ui/approvals/ApprovalsViewModel.kt`, `ApprovalsScreen.kt`, `ApprovalGateTest.kt`, `ApprovalCoordinatorB6Test.kt`. Enforces platform-independent `ApprovalGate` contract, `300s` relay (`RTB-D17`) and `600s` local (`RTB-D21`) bounded waits capped by request/session deadlines, `putIfAbsent` duplicate-ID rejection (`DUPLICATE_CONFLICT`), `AtomicBoolean` single-winner decision resolution, eligibility & expiry checks blocking late/stale/unknown notification tokens, Android notification channel + non-exported broadcast actions + `POST_NOTIFICATIONS` UI fallback, credential-free notification payloads, and zero GitHub calls on decline, timeout, cancellation, duplicate conflict, or expiry.

**B7. Write serialization** *(STANDARD_1_COMPLETE — 3 December 2026)* (6b#13) `WriteCoordinator.kt`, `InMemoryWriteCoordinator`, `WriteCoordinatorTest.kt`, `WriteSerializationB7Test.kt`. Per-repo, per-path serialization (RTB-48). Wired into `RequestPipeline` (write_file, delete_file, create_branch under the lock after path/repo canonicalization; approval wait is outside the lock) and `BridgeGraph`. Acceptance: concurrent writes to the same repo+path execute in submission order; different paths/repos may run concurrently; lock is released on throw and cancellation; blank repo/path refused; lock map does not grow without bound. Covered by `WriteCoordinatorTest` and `WriteSerializationB7Test` (canonical keys, no lock while awaiting approval, reads not blocked by writes).

**B8. Duplicate detection** *(STANDARD_1_COMPLETE — 3 December 2026)* (6b#14) `DuplicateDetector.kt`, `DuplicateRecordStore` / `InMemoryDuplicateRecordStore`, `DuplicateDetectionB8Test.kt`. `request_id` plus operation fingerprint (RTB-45) within 24 hours (`DV-RTB-DUPLICATE-WINDOW-S`, owner default P7). Process-memory only (`Q33`: stored results never touch disk). Wired into `RequestPipeline` / `BridgeService` / `BridgeGraph` (B11). Acceptance: replay after `SUCCEEDED` returns the stored result with no second GitHub call; same `requestId` with a different fingerprint yields `REPLAY_DETECTED`; `OUTCOME_UNKNOWN` is never blindly replayed or pruned; capacity exceeded and storage failures fail closed before approval or dispatch; blank `requestId` refused. Covered by `DuplicateDetectionB8Test` (fingerprint stability, concurrent claim, retention/clock-rollback, BridgeService integration).

**B9. Outcome reconciliation** *(STANDARD_1_COMPLETE — audited 3 December 2026; Standard 2 pass pending)* (6b#15) `core:ports/GitHubReadBackPort.kt`, `github:GitHubReadBackAdapter.kt`, `core:application/OutcomeReconciler.kt`, `core:application/BridgeService.kt`, `core:application/DuplicateDetector.kt`, `core:audit/AuditEmitter.kt`, `storage:reconciliation/OutcomeReconciler.kt`, `app:di/BridgeGraph.kt`, `GitHubReadBackAdapterTest.kt`, `OutcomeReconciliationB9Test.kt`, `OutcomeReconcilerStorageB9Test.kt`, `OutcomeReconcilerTest.kt`, `BridgeGraphReconciliationB9Test.kt`. Strictly read-only C1 read-back checks (`create_branch` tip vs resolved base SHA including GitHub prefix-match JSON array responses, `write_file` blob SHA-1 digest and `priorBlobSha` disambiguation, `delete_file` 404 absence on verified branch vs existing tip, `create_pull_request` open PR lookup checking `state`/`baseRef`/`title` and multi-PR conflict) storing hashes/metadata only (`RTB-07`). Enforces A3 CAS transitions (`OUTCOME_UNKNOWN -> RECONCILING -> SUCCEEDED|FAILED|MANUAL_REVIEW`, `MANUAL_REVIEW -> SUCCEEDED|FAILED`, `NonCancellable` fallback to `MANUAL_REVIEW` on cancellation), B1 post-dispatch routing from `OUTCOME_UNKNOWN` (including `rememberTarget` on mid-dispatch cancellation), B8 duplicate cache release only on confirmed `FAILED`, deferred `BridgeService.reconcile(requestId)` audit recording + principal cleanup, fail-closed `ManualReview` on storage errors in both core and storage reconcilers, and no blind replay (`RTB-43`, `RTB-44`). Left open: Standard 2 pass pending across B9 files; per `RTB-07`, post-restart reconciliation without in-memory `pendingTargets` cannot verify `create_pull_request` or existing `write_file`/`create_branch` hashes and fails closed to `MANUAL_REVIEW`.
>
> **B9 wiring completed (3 December 2026).** `BridgeService` holds the reconciler and calls it:
> an `OUTCOME_UNKNOWN` outcome is resolved by read-back instead of being replayed, the resolved
> outcome is written to the audit trail, and the duplicate cache follows it (a resolved
> success is cached for replay, a confirmed failure releases it). `BridgeService.reconcile(requestId)`
> resolves a request later (recording the resolved audit event and releasing the in-memory principal)
> for an operator who retries once the upstream is reachable. The reconciler is built in
> `BridgeGraph` over the read-only `GitHubReadBackAdapter` and the Room request store. The two
> storage tests disagreed on a differing hash; the rule is now one rule, the one the core reconciler
> and the room-backed test already used: a differing hash is `MANUAL_REVIEW`, because it does not
> prove that the mutation failed, and `FAILED` would release the duplicate record and allow a blind
> replay.

**B10. Resource limits** *(STANDARD_1_COMPLETE — 3 December 2026; Standard 2 pass pending)* (6a#9) `core:limits/ResourceLimits.kt`, `core:policy/PolicyConfig.kt`, `core:approval/ApprovalGate.kt`, `core:application/RequestPipeline.kt`, `core:application/BridgeService.kt`, `github:client/GitHubHttpClient.kt`, `github:client/RateLimitHandler.kt`, `github:GitHubAdapter.kt`, `local:limits/LocalLimits.kt`, `local:LocalServer.kt`, `relay:FrameLimits.kt`, `relay:RelayConfig.kt`, `relay:RelayClient.kt`, `relay:RelayConnectionManager.kt`, `relay:ReplayGuard.kt`, `storage:policy/PolicyDataStore.kt`, `app:di/BridgeGraph.kt`, `ResourceLimitsB10Test.kt`, `GitHubResourceLimitsB10Test.kt`, `LocalLimitsB10Test.kt`, `RelayFrameLimitsB10Test.kt`, `PolicyDataStoreTest.kt`. Enforces authoritative Appendix D bounds from one `ResourceLimits`/`DefaultResourceLimits` model (duplicate placeholder removed from `PolicyConfig`; all 18 limit fields round-trip and fail closed in `PolicyDataStore`): 2 MiB request, 4 MiB response, 1 MiB WebSocket frame checked before parsing/buffering/dispatch (including chunked HTTP requests without `Content-Length`), CAS-guarded `maxInFlight = 2` vs `maxLocalHttpConcurrency = 8`, 30 req/min local rate limit (`429` + `Retry-After`), 15s/45s/60s (`504` `TIMEOUT`)/300s/600s/120s/420s/720s timeouts and deadlines across the full request lifecycle (approval wait consumes E2E window and caps execution and retry backoff; `RelayClient` default `ReplayGuard` uses `relayApprovalWindowMillis` and handshake timeout honors `connectTimeoutMillis`; `RateLimitHandler.fitsDeadline` is overflow-safe), and distinct `PAYLOAD_TOO_LARGE` / `RATE_LIMITED` / `TIMEOUT` / `CancellationException` / `OUTCOME_UNKNOWN` outcomes. Left open from sibling phases: `BridgeGraph.resourceLimits` is read once at construction before persisted policy loads (B11), and local rate limiting uses a global bucket until per-principal keying is wired (D1/D2).

> **B11 Standard 2 (3 December 2026).** Classified before the pass: Standard 1 complete. Standard 2, Stages 4 and 5 of
> [`docs/Coding Standards.md`](../Coding%20Standards.md), one commit each.
> - **Stage 4.** `RequestStorePort` suspends. `RoomRequestStore` runs every transaction on an injected IO dispatcher. A
>   storage step that has started completes and returns its result (`atomicStorageStep`); the cancellation lands at the
>   next suspension, `BridgeService` stops before dispatch, and a pipeline or read-back result is persisted even if the
>   caller has gone. `BridgeService.isAwaitingApproval` answers from process memory, so approving on the main thread no
>   longer reads the database. `AndroidPolicySnapshotStore` takes an injected dispatcher; its `close` and
>   `BridgeGraph.close` suspend instead of using `runBlocking`, and the graph waits for its scope before closing the
>   stores. Policy load and save are serialized, and a started save also activates.
> - **Defects fixed on the way.** Room kept an earlier terminal error on a record later resolved without one; an error with
>   no HTTP status could be written but not read back; the in-memory store accepted blank IDs and illegal `updateState`
>   edges that Room refused.
> - **Stage 5.** `RequestStoreContractB11Test` (both stores, one behaviour), `RoomRequestStoreStage4B11Test`,
>   `PolicyDataStoreStage5B11Test`, `BridgeGraphLifecycleB11Test`, `BridgeServiceStorageB11Test`,
>   `AtomicStorageStepB11Test` and one case in `OutcomeReconciliationB9Test`. B11 has no screen, so no UI test applies;
>   it has no deferrable work, navigation argument or text input, so `WorkManager`, `SavedStateHandle` and debounce do
>   not apply.
> - **Left open.** `allowMainThreadQueries()` stays for the blocking audit DAO (F2/F4). `BridgeError.correlationId` has
>   no column, so it does not survive persistence; adding one needs a schema migration. `BridgeGraph.resourceLimits` is
>   still read once, before the persisted policy loads.

**B11. Persistence wiring** *(STANDARD_2_COMPLETE once CI is green — 3 December 2026; Standard 1 complete 3 December 2026; storage half evidenced by the F4 pass of 2 December 2026; owner-scoped cancellation, corrupt-row fail-closed, and schema minimization covered by `RoomRequestStoreTest` + `BridgeGraphPersistenceB11Test` on 3 December 2026)* (gap in both plans) `storage:request/RequestRecordDao.kt`, `storage:request/RequestRecordEntity.kt`, `storage:request/RoomRequestStore.kt`, `storage:policy/PolicyDataStore.kt`, `core:ports/RequestStorePort.kt`. Room-backed `RequestStorePort` over `RequestRecordDao` and DataStore-backed `PolicyDataStore` that backs `core.policy.PolicyConfig`, both bound in `BridgeGraph`. Competing `storage` port removed; `core:ports/RequestStorePort` is the single persistence contract. B4 durable policy wiring is complete. B8 duplicate cache remains process-memory only (`Q33`: stored results never touch disk). B9 reconciliation is wired through `BridgeService` and uses the durable request store. Persist bounded metadata only (`RTB-D26`); never tool input, file content, response bodies or stored results (RTB-07). Acceptance: metadata survives process restart; duplicate `requestId` is rejected; corrupt rows and closed storage raise `RequestStorageException`; `cancelOwnedInStates` cancels only legal non-terminal records for the named owner.

---

## Phase C: GitHub adapter (`bridge/github`)

> **Status (26 November 2026): Standard 1 implemented; acceptance still pending.** C1 and C2 are implemented to
> Standard 1, Stages 1–3 of [`docs/Coding Standards.md`](../Coding%20Standards.md): all six operations, the
> GitHub transport, the Base64 codec (per `RTB-D18`), the rate-limit handler and the upstream error mapper. The
> C1 acceptance criterion — mocked-REST contract tests for success, 409 and 429 for each operation — is Standard
> 2, Stage 5 work and is **not** delivered by this pass, so C1 is not yet closed. `bridge/github` now depends on
> `kotlinx-coroutines-core` and `kotlinx-serialization-json`.
>
> **C1 CLOSED (30 November 2026): Standard 2 (Stages 4 and 5) met.** The Gradle build and unit tests passed on
> pull request #20, which is merged. Done on 29 November at the owner's direct request, while AUTH-2 was `NO`; the Phase B before C order in
> [Work order and gates](#work-order-and-gates-q37-to-q39) was not followed. The mocked-REST contract tests for success,
> 409 and 429 are in `bridge/github/src/test`. `GitHubAdapter` implements `GitHostPort`, while `RequestPipeline` calls
> `core.application.GitHubAdapter`; joining them remains F1 work. C2 is tracked below.
>
> Fixed in the same pass: a failed pre-read was reported as `OUTCOME_UNKNOWN`; a write answered with 5xx and
> `Retry-After` was replayed; cancellation during connect did not stop a write; a directory path was reported as an
> unreadable response. **Open for B1/F1:** cancelling a mutating call surfaces only as cancellation, so the caller
> must record the outcome as unknown and reconcile (RTB-43). Cancellation on an Android device is unverified (G5).
>
> **C2 CLOSED (30 November 2026): Standard 2 (Stages 4 and 5) met.** The Gradle build and unit tests passed on
> pull request #21. Requested directly by the owner. Fixed: a very large `Retry-After` overflowed
> to no delay; a retry could be sent at or after the request expiry (RTB-47). An unmapped upstream status stays
> `INTERNAL` (non-retryable): the catalogue's only upstream code, `UPSTREAM_UNAVAILABLE`, is retryable.
> `x-ratelimit-reset` is not honoured; the spec requires only `Retry-After`.

**C1. Six operations** *(STANDARD_2_COMPLETE — 30 November 2026; joining the adapter to the pipeline is F1)* (6a#6, 6b#16). `ops/ReadFile.kt`, `WriteFile.kt`, `CreateBranch.kt`, `DeleteFile.kt`,
`ListBranches.kt`, `CreatePullRequest.kt`, plus `GitHubAdapter.kt`, `client/GitHubHttpClient.kt`,
`codec/Base64Content.kt`. The phone resolves file SHA and base commit SHA itself (RTB-15). Handle empty repos,
non-text and oversized files, Base64 edge cases (using native `java.util.Base64` per `RTB-D08`/`RTB-D18`, with `minSdk = 26` and `targetSdk = 36` reconciled across Gradle and spec). Pin the API version in `GitHubApiVersion.kt` (RTB-58). Never log
bodies or the PAT. Depends on A5.
Acceptance: mocked-REST contract tests for success, 409 conflict and 429 for each operation.

**C2. Rate limits and upstream errors** *(STANDARD_2_COMPLETE — 30 November 2026)* (6b#17) `client/RateLimitHandler.kt`, `client/UpstreamErrorMapper.kt`.
403/429 with rate-limit headers to a retryable typed error honouring `Retry-After` within the A4 bounds; 409/422 to
conflict with no auto-retry; unmapped to a non-retryable upstream error. Depends on A4.

---

## Phase D: Local transport (`bridge/local`, `app`)

> **Phase D status (D1–D3: Standard 1 complete, audited 3 December 2026):** **D1, D2 and D3** meet **Standard 1**
> (Stages 1 to 3 of [`docs/Coding Standards.md`](../Coding%20Standards.md)). Dependency approved: Ktor **3.6.1** with
> the CIO engine (`RTB-D25`). Standard 2 for Phase D is not started ([IR-003](issues-register.md)).
>
> The audit checked the code against `local-transport.v1.json`, `tool-contract.v1.json`, `common.v1.json` and
> `openapi/bridge.v1.yaml`. It changed nothing in D1 and closed these Stage 3 gaps:
> - **D3, wrong JSON types:** a wrongly typed envelope field was an unhandled `JSONException` (500). Every field is now
>   type-checked without coercion and answers `400 VALIDATION_FAILED`.
> - **D3, lenient parsing:** the body must be valid UTF-8 and exactly one strict JSON object, with no repeated keys and
>   bounded nesting (`mapping/StrictJson.kt`).
> - **D3, schema bounds:** repository, branch, head, ref and path formats, string lengths and page ranges are enforced at
>   the boundary (`mapping/ArgumentRules.kt`). Path normalization and policy still decide what is allowed.
> - **D3, `Content-Type`:** tool requests must declare `application/json` (`400` otherwise).
> - **D3, storage failure:** status and cancel answered `404` when storage failed; they now answer `500 INTERNAL`.
> - **D2, encoded query names:** a percent-encoded token parameter name is now refused like a plain one.
>
> Recorded deviations, still open: TCP connections are uncapped (CIO offers no limit; `RTB-D25`;
> [IR-001](issues-register.md)), and the local rate limit is one global bucket although `local-transport.v1.json`
> describes it as per principal ([IR-002](issues-register.md)).

> **Rework done (A10, S5, 1 December 2026):** D2 uses the per-session bearer, D1 to D3 routes pass the session access gate, D1 caps
> concurrent HTTP requests at 8 (TCP connections stay uncapped, a recorded deviation), and D3 returns `202` on acceptance
> with processing continuing in the service scope.

**D1. Server, binding, guards and limits** *(STANDARD_1_COMPLETE — Stages 1–3 of `docs/Coding Standards.md`; reworked by S5 on 1 December 2026)* (6a#7, 6b#18) `LocalServer.kt`, `LoopbackBinding.kt`,
`HostHeaderGuard.kt`, `limits/LocalLimits.kt`; add the HTTP server dependency in `bridge/local/build.gradle.kts` (a version
decision is needed; none exists yet). Bind `127.0.0.1:18765` (mandatory) and `::1` when supported; IPv6 failure is
logged and non-fatal; IPv4 failure prevents start; refuse non-loopback. Appendix D limits. Extend
`LoopbackBindingTest.kt`. Depends on A2.

**D2. Authentication** *(STANDARD_1_COMPLETE — Stages 1–3 of `docs/Coding Standards.md`; audited 3 December 2026)*
(6b#19) `LocalAuthPlugin.kt`, wired into `KtorListenerFactory` in `LocalServer.kt`; tests `LocalAuthPluginTest.kt` and
`LoopbackBindingTest.kt`.
Local-client bearer (43 characters) from the `Authorization` header only, on every route except health. Missing or
malformed gives 401; a token in the query string gives 400; never logged (RTB-22, RTB-23, RTB-04).

**D3. Routes and envelope mapping** (6a#7, 6b#20, 6b#21) `routes/ToolRoute.kt`, `HealthRoute.kt`,
`CapabilitiesRoute.kt`, `RequestStatusRoute.kt` (and cancel if A3 keeps it), `mapping/LocalEnvelopeMapper.kt`,
`mapping/StrictJson.kt`, `mapping/ArgumentRules.kt` *(STANDARD_1_COMPLETE — Stages 1–3 of `docs/Coding Standards.md`;
audited 3 December 2026)*; wired via `LocalRoutes` in `LocalServer.kt`, `BridgeService` in `bridge/core` and
`BridgeGraph.kt`; tests `LocalEnvelopeMapperTest.kt`, `LocalServerRoutesTest.kt`, `BridgeServiceCancelTest.kt` and
`BridgeServiceStatusStorageD3Test.kt`. Path operation must equal the envelope's
`operation`; only the six operations are routable; unknown fields rejected; RFC 3339 converted to epoch millis; oversize
body rejected before parsing; `SUCCEEDED` with an error is rejected.

---

## Phase S: Task, Session Plan, bootstrap and grant

New code in the `session` package of `bridge/core` (`core:session/`); screens stay in `app` and ports in `bridge/core`.

### Owner formal acceptance (4 December 2026)

The project owner formally **ACCEPTS** all six Phase S stages (S1–S6): their intended architecture, responsibilities, security boundaries, operational behaviours and design direction. This acceptance is recorded here and does **not** waive coding standards, implementation requirements, security requirements, or subsequent acceptance testing.

**Immediate requirement (owner directive, 4 December 2026):** verify Standard 1 compliance for S1–S6 against `docs/Coding Standards.md` and this plan before further implementation work. Do not treat plan prose alone as compliance evidence.

**Standard 2 implementation priority (owner directive, 4 December 2026):**

1. **S5** — Access Gate and Grant Enforcement (authorization, least privilege, mutation approval, transport-independent enforcement, rejection of unauthorized/expired/revoked access)
2. **S2** — Session Plan and Operator Approval (deterministic plan generation, cryptographic integrity, approval binding, revision invalidation, stale/reused approval protection)
3. **S4** — Session and Execution Grant
4. **S6** — Session Termination and Cleanup
5. **S1** — Task Intake and Validation
6. **S3** — Repository Bootstrap

**Safeguards:** S5 is not security-complete without S2 approval-integrity guarantees. Local and relay transports must enforce equivalent authorization. Revocation must prevent subsequent unauthorized operations. Already-dispatched operations are reconciled, never recalled. Standard 2 acceptance requires objective, repeatable verification evidence. G1/G2 must respect Phase S security and compliance dependencies. Existing acceptance gates must not be bypassed.

### Standard 1 compliance audit (4 December 2026)

Audit against Coding Standards Stages 1–3 (functional correctness). Unit/integration test suites for Phase S remain **Standard 2, Stage 5** work per prior plan notes; this audit inspected implementation and wiring, not Stage 5 test completeness.

| Stage | Status | Deliverables inspected | Requirements verified | Deficiencies | Corrections | Outstanding |
| --- | --- | --- | --- | --- | --- | --- |
| S1 | **STANDARD_1_COMPLETE** | `TaskIntake.kt`, `ValidatedTask.kt`, `TaskRepository.kt`, `InMemoryTaskRepository`, BridgeGraph wiring, `:task:contract` | Only validated contracts accepted; sealed fail-closed results (Invalid, Stale, RevisionConflict, NotFound, Unavailable); store exceptions do not leak task content | None material for Stages 1–3 | None required | Stage 5 unit tests deferred to Standard 2 (priority 5) |
| S2 | **STANDARD_1_COMPLETE** | `SessionPlan.kt`, `SessionPlanBuilder.kt`, `SessionPlanRepository.kt`, `SessionPlanService.kt`, `RepositoryInfoPort`, `GitHubRepositoryInfoReader`, BridgeGraph | Plan built only from `ValidatedTask`; forbiddenOperations win; unapproved/public/protected branch or directory rejected; plan digest for approval binding | On-device review UI is F5; credential store gaps limit live plan production | None required for S1 code path | Approval-integrity tests added by the Standard 2 pass (see S2 below); IR-005, IR-006 |
| S3 | **STANDARD_1_COMPLETE** | `SessionBootstrapper.kt`, `BootstrapPolicy.kt`, `BootstrapResult.kt`, `TaskFile.kt`, `BootstrapReadPort`, `GitHubBootstrapReader`, BridgeGraph | Branch + `tasks/<slug>/` + `TASK.md` only after approved plan; fail closed if directory exists or base moved (P2/P3); uses shared dispatch/audit/serialization | None material for Stages 1–3 | None required | Stage 5 bootstrap tests → Standard 2 priority 6 |
| S4 | **STANDARD_1_COMPLETE** | `Session.kt`, `SessionService.kt`, `SessionRepository.kt`, credential issuers (`LocalBearerIssuer`, `RelaySessionCredentialIssuer`), BridgeGraph | Locked session after bootstrap; credential issued once; pairing → ACTIVE; one open session; expiry and unknown credentials refuse | Resume semantics are implementation-defined pair of pause | None required | Stage 5 session lifecycle tests → Standard 2 priority 3 |
| S5 | **STANDARD_1_COMPLETE** | `SessionAccessGate.kt`, `GrantRules.kt`, `SessionGuard`, local route session bearer rework (D1–D3), BridgeGraph | Credential resolves session; grant enforces repo, ops, readable paths, task-directory writes, TASK.md read-only, PR head/base, no create_branch/delete_file for agent; every mutation requires approval; transport mismatch refused | Comprehensive dual-path Stage 5 tests still required by plan acceptance | None required for Stages 1–3 implementation (the Standard 2 pass later found and fixed a request-ownership gap; see S5 below) | **Standard 2 priority 1** — gate tests added for both channels; end-to-end transport evidence is IR-004 |
| S6 | **STANDARD_1_COMPLETE** | `SessionService` end paths, `SessionEndListener.kt`, `DraftDropListener`, `CapabilityRevokeListener`, `UndispatchedRequestCanceller`, BridgeGraph | complete/revoke/pause/resume/expireDue; credential hash erased on terminal end; listeners after durable state change; cancel only undispatched states; dispatched left for reconciliation | Timer-driven `expireDue` is F5 responsibility | None required | Stage 5 end/revoke-during-EXECUTING tests → Standard 2 priority 4 |

**Audit method:** source inspection of `core:session/*`, related ports/adapters, and `BridgeGraph` composition; cross-check against Coding Standards Stages 1–3 and plan acceptance criteria. No silent weakening of security requirements.

**S1. Task intake.** *(STANDARD_1_COMPLETE — verified 4 December 2026; owner accepted 4 December 2026; formal acceptance testing still pending)* Wire `:task:contract` into the bridge. Only a `TaskContract` that passes `validate()` can produce a plan. Acceptance: an invalid task produces no plan. Standard 2 Stage 5 tests remain (priority 5).

**S2. Session Plan and approval.** *(STANDARD_2_COMPLETE once CI is green — 4 December 2026, core and GitHub reader; Standard 1 verified and owner accepted 4 December 2026; formal acceptance testing still pending; see [IR-005](issues-register.md#ir-005-a-live-session-outlives-a-voided-plan-approval) and [IR-006](issues-register.md#ir-006-the-plan-review-screen-omits-fields-the-approval-covers))* Build the plan from the task. Operations are a subset of `TaskAuthority.effectiveOperations`; `forbiddenOperations` always wins. List the readable files or folders: pre-fill the task directory (removable) and refuse protected paths. Reject an unapproved repository, a public repository, a protected task branch or a protected task directory. The operator approves on the device; record a digest of the plan. Acceptance: a changed plan or task revision cannot use an earlier approval (**priority 2**).

> **S2 Standard 2 pass (4 December 2026).** One stage per commit:
>
> - **Digest integrity (Standard 1, Stage 3):** a base branch containing an unpaired surrogate was digested as a
>   replacement character, so two different plans could share a digest and an approval. It is now refused.
> - **Cancellation (Stage 4):** drafting and approval now check that the caller is still active after the repository
>   read, so a read that returns after cancellation changes nothing.
> - **Tests (Stage 5):** `SessionPlanBuilderS2Test` (rules and digest), `SessionPlanApprovalS2Test` (approval binding,
>   revision invalidation, interference and cancellation during the read, failing collaborators) and
>   `GitHubRepositoryInfoReaderS2Test`. The repository read and transport are faked. `BridgeGraph` wiring and the
>   review screen are not part of these tests.

**S3. Repository bootstrap.** *(STANDARD_1_COMPLETE — verified 4 December 2026; owner accepted 4 December 2026; formal acceptance testing still pending)* After plan approval, create the task branch from the plan base and the `tasks/<slug>/` directory with `TASK.md`. Fail closed if the directory already exists or the base moved (P2, P3). Standard 2 Stage 5 tests remain (priority 6).

**S4. Session and execution grant.** *(STANDARD_1_COMPLETE — verified 4 December 2026; owner accepted 4 December 2026; formal acceptance testing still pending)* Create the session (LOCKED), issue the path credential, confirm pairing (ACTIVE). One open session; process restart ends sessions (Q10). Standard 2 Stage 5 tests remain (priority 3).

**S5. Access gate and grant enforcement.** *(STANDARD_2_COMPLETE once CI is green — 4 December 2026, on the gate and bridge service for both channels; Standard 1 verified and owner accepted 4 December 2026; not security-complete without S2; formal acceptance testing still pending; see [IR-004](issues-register.md#ir-004-s5-is-not-yet-tested-through-either-transport-end-to-end))* Session-scoped guard: repository, operations, readable paths, task-directory writes, TASK.md read-only, PR head/base, deny agent `create_branch`/`delete_file`, every mutation requires operator approval, transport-independent. Apply the same gate to Phase D local routes. Acceptance: one test per rule on both paths remains Standard 2 (**priority 1**). Because this gate runs first, it can refuse a request before B5 rules are reached; B3–B5 keep direct tests of allow-list, protected branch and protected path rules.

> **S5 Standard 2 pass (4 December 2026).** Three gaps were closed, one stage per commit:
>
> - **Request ownership (Standard 1, Stage 3):** another session reusing a request ID could learn that request's state
>   or error. Every state now answers another owner with `FORBIDDEN` and nothing else.
> - **Read in flight (Stage 4):** a read still returned its content when the session was revoked, paused or expired
>   while GitHub was answering. The guard is now asked again before a read is released. A change already sent is
>   reported, never recalled.
> - **Tests (Stage 5):** `SessionGrantRulesS5Test` has one test per rule and `SessionAccessLifecycleS5Test` covers
>   refusal, revocation, expiry, the change budget and ownership. Each test runs on the local and relay channels
>   against the real S1, S2, S4 and S5 classes, bridge service, pipeline and policy engine. GitHub, the relay
>   credential issuer and the operator's approval are faked, and the bootstrap receipt (S3) is constructed directly.

**S6. Session end.** *(STANDARD_1_COMPLETE — verified 4 December 2026; owner accepted 4 December 2026; formal acceptance testing still pending)* Completion, expiry, suspension and revocation take effect immediately: links and bearer stop working, drafts are dropped, undispatched requests are cancelled. A dispatched request is reconciled, never recalled. The branch and pull request remain. Acceptance: tests for each, including revocation during `EXECUTING`, remain Standard 2 (priority 4).


---

## Phase E: Relay and session surface map

> **Status (29 November 2026): E1 to E3 implemented to Standard 1; acceptance still pending.** The relay service
> (E1) is a new TypeScript Worker project in `relay/worker/`, with one Durable Object per device, the three declared
> routes and form-only checks. Capability routing (E2) covers both sides: the phone issues the capability and
> registers only its hash, the device and the expiry, and the relay routes by the hash and refuses an unknown
> capability without contacting a device. The phone-side client (E3) is `bridge/relay`. **The O5 payload fields and
> the O6 per-message MAC were approved on 29 November 2026 ([owner decision](owner-decisions-2026-11-29.md)) and are
> closed;** both sides implement the approved contracts in [`proposals-o5-o6.md`](proposals-o5-o6.md). The acceptance
> checks for E1 to E3 are Standard 2, Stage 5 work and are not
> delivered by this pass. E2 must reach Standard 2 before G1 or G2.
>
> **E2 Standard 2 (4 December 2026): Capability routing brought to Standard 2, Stages 4 and 5.**
> Relay-side registry tests (`registry-binding`, `registry-lifecycle`, `registry-no-device-contact`,
> `registry-rate-limit`, `registry-kv-failure`, `registry-auth`) pass (70 tests). Phone-side
> `CapabilityRegistry` gains constructor-injected clock/random and pure-JVM unit coverage in
> `CapabilityRegistryTest` (issue, accept, bare-read, exact-retry window, expiry, binding mismatch,
> revoke, fail-closed validation). No owned scopes; `TestClock` advances wall time deterministically.
>
> **E4 update (30 November 2026): Standard 1 implemented; acceptance still pending.** `RelayEnvelopeMapper.kt` and
> `ReplayGuard.kt` are implemented to **Standard 1**, Stages 1–3 of [`docs/Coding Standards.md`](../Coding%20Standards.md):
> the mapper is the only place a relay envelope is read, and it enforces `relay-envelope.v1.json` field by field —
> required fields, forbidden fields, the device, the session, the sequence number, the timestamps and the correlation
> identifier — plus the approved O5 navigation payload rules (29 November 2026, [`owner-decisions-2026-11-29.md`](owner-decisions-2026-11-29.md)). The guard owns the `seq` window (64) and the 300 second expiry:
> a duplicate (`seq` equal to the last accepted number) and an expired frame are **dropped**, a frame that replays an
> older number, a frame outside the window and a frame claiming more than the maximum lifetime are **refused**. Both
> are wired into `RelayClient.kt`, which no longer reads envelopes itself: the per-message MAC is verified first, then
> the envelope is parsed, then the replay rules apply, so a malformed frame never reaches the adapter. A dropped
> duplicate is reported as the new non-fatal `RelayFailure.DuplicateFrame`. Requested directly by the owner for E4
> only; AUTH-2 otherwise stands, as for C1. **O5 and O6 were approved on 29 November 2026
> ([owner decision](owner-decisions-2026-11-29.md));** this pass implements the approved contracts in
> [`proposals-o5-o6.md`](proposals-o5-o6.md). The acceptance checks for E4 are
> Standard 2, Stage 5 work and are **not** delivered by this pass.
>
> **E5 update (1 December 2026): Standard 1 implemented; acceptance still pending.** `RelayPrincipalMapper.kt` is
> implemented to **Standard 1**, Stages 1–3 of [`docs/Coding Standards.md`](../Coding%20Standards.md): the mapper is the
> only place a relay `principal_assertion` or a session-derived identity becomes a canonical `Principal`. An assertion
> maps to `relay-agent:<agent_id>` with transport `RELAY`; scopes are returned as advisory only and never authorize.
> Navigation frames must not carry an assertion — the phone supplies the principal from its own session record
> (RTB-32, RTB-D22, 6b#24). Missing or malformed assertions, untrusted `asserted_by`, forbidden navigation assertions
> and missing session principals are refused. Requested as Phase E work under AUTH-2. The acceptance checks for E5 are
> Standard 2, Stage 5 work and are **not** delivered by this pass.

Path B is end to end only when all three parts exist: the relay service, the phone's relay client and the phone's
navigation adapter. XGN module references show the source of each rule.

```
Agent --HTTPS GET--> Worker --> Durable Object (device) <--outbound WSS-- Phone: navigation adapter --> BridgeService
```

**E1. Relay service** *(STANDARD_1_IMPLEMENTED — 29 November 2026; acceptance pending)* (A12) (XGN-20). Worker plus one Durable Object per device. Routes:
`GET /gitana/device/v1/connect`, `GET /gitana/health` and
`GET /gitana/nav/v1/s`. It checks form only (route, method, parameter names and order, sizes, rate) and never judges
operations, paths or branches. It persists no content, arguments or replies and logs no query string. One delivery in
flight per session. Code lives in `relay/worker/`; the device authenticates in the `Authorization` header; ping 30 s,
timeout 90 s. No queueing: an unreachable phone returns `DEVICE_OFFLINE`. Responses are `no-store`.

**E2. Capability routing** *(STANDARD_2_COMPLETE — 4 December 2026)* (XGN-20, XGN-29). The phone issues `cap_` plus 22 base64url characters and registers only
its hash, device and expiry with the relay. The relay uses the hash to route; the phone's record is authoritative. An
unknown capability is refused without contacting a device.

**E3. Client and connection** *(STANDARD_1_IMPLEMENTED — 29 November 2026; acceptance pending)* (6a#8, 6b#22) `RelayClient.kt`, `RelayConnectionManager.kt`, `RelayConfig.kt`,
`FrameLimits.kt`; add OkHttp for the WebSocket, latest stable at implementation time, pinned (`RTB-D25`); pinned at **5.4.0**, because 5.5 needs compileSdk 37 ([owner decision, 30 November](owner-decisions-2026-11-30.md)). Add the per-message MAC (approved O6, 29 November 2026, [`owner-decisions-2026-11-29.md`](owner-decisions-2026-11-29.md)). Outbound WSS only, no inbound listener,
reconnect with backoff, relay-device credential only. Relay failure does not affect local operation (RTB-29, RTB-53).

**E4. Frames and replay guard** *(STANDARD_1_IMPLEMENTED — 30 November 2026; acceptance pending)* (6b#23, 6b#25) `RelayEnvelopeMapper.kt`, `ReplayGuard.kt`. Add `nav_command` and `nav_reply`
frames that carry no principal assertion (payload fields: approved O5, 29 November 2026, [`owner-decisions-2026-11-29.md`](owner-decisions-2026-11-29.md)). Keep the device frame `seq` window (64) and 300 second expiry;
duplicates and expired frames are dropped. Verify the per-message MAC (approved O6, 29 November 2026, [`owner-decisions-2026-11-29.md`](owner-decisions-2026-11-29.md)) and review it before production. Malformed frames never reach the adapter. Depends on A11.

**E5. Principal** *(STANDARD_1_IMPLEMENTED — 1 December 2026; acceptance pending)* (6b#24) `RelayPrincipalMapper.kt` (XGN-02 §4.2). On the navigation path the phone derives principal,
session, `request_id` and timestamps from its own session record. The agent and relay supply none of them.

> **E6 update (1 December 2026): Standard 1 implemented; acceptance still pending.** Phone-side surface map and pairing are implemented to **Standard 1**, Stages 1–3 of [`docs/Coding Standards.md`](../Coding%20Standards.md):
> - `SessionRecord` holds a six-digit `pairingChallenge` generated with `SecureRandom` at credential issue; it is cleared on `confirmPairing` and is never placed on an agent-facing surface.
> - `SessionService.pairingChallengeForOperator` exposes the challenge only for the operator UI while the session is `AWAITING_PIN`.
> - `NavigationPanelBuilder` produces the five-block panel (STATE, TASK, DRAFT, LAST, COMMANDS) required by XGN-14. The first open (LOCKED) returns onboarding, the grant capabilities, “pairing pending”, and a status link; mutation commands are withheld until pairing is confirmed on the device. Labels are generated only by Gitana; repository content is never used as a label.
> Acceptance checks for E6 are Standard 2, Stage 5 work and are **not** delivered by this pass.
>
**E6. Surface map and pairing** *(STANDARD_1_IMPLEMENTED — 1 December 2026; acceptance pending)* (XGN-03, XGN-05, XGN-14). Phone-side. The first open returns onboarding, the
capabilities for this grant, "pairing pending", and a status link. A six-digit challenge shows on the device only and
is never sent to the agent; the operator confirms there. Panels have five blocks (state, task, draft, last result,
commands), are generated by Gitana, and mark repository content as data. This replaces the chat PIN in Navigation
Transport §7.

> **E7 update (1 December 2026): Standard 1 implemented; acceptance still pending.** Phone-side commands and drafts are implemented to **Standard 1**, Stages 1–3 of [`docs/Coding Standards.md`](../Coding%20Standards.md):
> - `SessionDraft` holds the mutable composition object (operation, scalar fields, ordered parts, digest, preview head/path). States follow XGN-07 (`OPEN` → `COMPLETE` → `PREVIEWED` → `COMMITTED` / `CANCELLED` / `EXPIRED`). Limits: 64 KB draft, 64 parts per field, 2 KB per command.
> - `DraftCommandService` handles `new`, `set`, `append`, `replace`, `unset`, `preview`, `show`, `commit`, `cancel`, `status`. Per-session `seq` advances only on accepted commands; refusals leave `seq` unchanged. One draft and one unresolved request per session. `preview` records digest, path and branch head; `commit` requires that digest. Agent-written content is gated by a per-session opt-in. No command cancels a committed request.
> Acceptance checks for E7 are Standard 2, Stage 5 work and are **not** delivered by this pass.
>
**E7. Commands and drafts** *(STANDARD_1_IMPLEMENTED — 1 December 2026; acceptance pending)* (XGN-07, XGN-28). Agent-written content is off by default and opted in per session, only
for chat apps that pass E9; the sample task session opts in. Phone-side: `new`, `set`, `append`, `replace`, `unset`, `preview`,
`show`, `commit`, `cancel`, `status`. One draft and one unresolved request per session; 64 KB draft, 2 KB data per
command, 900 character URL, 512 commands per session. A per-session command `seq` advances only on accepted commands.
`preview` returns sizes, normalized path and digest, and records the current file and branch head. `commit` needs that
digest; the approved content is the dispatched content, and a moved head or file fails the write. Reads are links
within the grant. No command cancels a committed request.

> **E8 update (1 December 2026): Standard 1 implemented; acceptance still pending.** Phone-side link security is implemented to **Standard 1**, Stages 1–3 of [`docs/Coding Standards.md`](../Coding%20Standards.md):
> - `CapabilityRegistry` issues single-use rolling capabilities (`cap_` + 22 base64url, 128-bit entropy) with a 10-minute lifetime and a binding tuple (session, grant digest, node, expected seq, permitted commands).
> - Fresh presentation is accepted only when the binding matches; the capability is then consumed and the reply is cached on the phone.
> - A byte-identical retry within 90 seconds returns the cached reply from the phone (never from the relay).
> - Any other reuse returns `LINK_REUSE` with `suspendSession = true` so the session is suspended and the operator is alerted.
> - Opening the bare current link (no `cmd`) consumes nothing.
> Acceptance checks for E8 are Standard 2, Stage 5 work and are **not** delivered by this pass.
>
**E8. Link security** *(STANDARD_2_COMPLETE — 7 December 2026; Standard 1 implemented 1 December 2026)* (XGN-29). Single-use rolling capabilities, 10 minute lifetime. A byte-identical retry within 90
seconds returns the reply cached on the phone, never on the relay. Any other reuse suspends the session and alerts the
operator. Opening the bare current link consumes nothing.

> **E8 Standard 2 (7 December 2026): Link security brought to Standard 2, Stages 4 and 5.** The Worker tests and the
> Gradle unit tests passed in CI on pull request #76, which is merged (`Relay Worker Tests`, run 47899168229, and
> `Build Debug APK`, run 47899168199, both on `b95e0fb`). The owner reviewed the
> [approval pack](remediation/E8-standard-2-approval-pack.md) and approved decisions D1 to D5, questions Q-E8-1 to
> Q-E8-6 and acceptance statements AS-E8-1 to AS-E8-9 on 7 December 2026. **IR-008 stays open** until a retry is shown
> through a deployed relay; the deployment (Q-E8-6) is approved and waits for the owner's account and secret (O7).
> E8 is no longer a gate before G1 or G2; S5 and E2 were already at Standard 2. What follows records how the blockers
> were cleared.
> - **IR-008:** the Worker keeps a replaced capability routable for 90 seconds (never past its own expiry), one replaced
>   link at a time, and drops both on session end or revoke. `relay/worker/test/registry-lifecycle.test.ts` is updated and
>   extended. The register entry stays open until a retry is shown through a deployed relay.
> - **Two places issue links:** recorded as reconciled by the 5 December adapter. The capability registry is the single
>   authority; the issuer's first link is adopted against the session's stored credential.
> - **S5 dependency:** satisfied for the relay channel by S5 Standard 2 and the adapter tests on the real access gate.
>   IR-004 (local HTTP routes) is not an E8 input. E6 at Standard 1 suffices.
> - **Stage 5 acceptance checks:** the seven focused suites of
>   [`E8-test-suite-discovery.md`](remediation/E8-test-suite-discovery.md) and `CapabilityRegistryCompositionS2Test` are on
>   `main` and mapped to the acceptance statements.
> - **Run:** the session that wrote the change could not run the tests (no network); CI ran them on the pull request and
>   passed. Nothing has run on a device or a deployed relay.

> **E9 update (2 December 2026): Standard 1 implemented; acceptance still pending.** Phone-side verification and channel qualification are implemented to **Standard 1**, Stages 1–3 of [`docs/Coding Standards.md`](../Coding%20Standards.md):
> - `ChannelQualificationService` records probe outcomes PRB-01…PRB-28, applies the XGN-30 §4 decision matrix, and grants channel tier A / B / C.
> - Agent-written content is enabled only when the application reaches tier C **and** the implementation probes qualify.
> - By construction this component stores and logs neither content nor query strings (notes are sanitized; capability values and query-like segments are redacted).
> - Offline → fail-fast: every probe is recorded `INCONCLUSIVE` and agent content stays off; concurrent-delivery claims are rejected.
> - Two concurrent deliveries of the same capability forward exactly one (`claimDelivery` / `releaseDelivery`).
> Acceptance checks for E9 are Standard 2, Stage 5 work and are **not** delivered by this pass.
>
> **Navigation adapter (5 December 2026): Standard 1 implemented; acceptance pending.** `RelayNavigationPump` and
> `RelayNavigationAdapter` carry a `nav_command` to the E6, E7 and E8 parts and the request pipeline, and return the
> `nav_reply`. The operator can start a relay session in the app. See the [design note](relay-adapter-design.md).
>
> **E9 partial verification update (7 December 2026):** Local verification, operator UI/binding (`IR-009`), and
> local runtime probes (`PRB-13`..`PRB-28` local subset) have been executed and verified; live chat-application fetch-tool
> probes (`PRB-01`..`PRB-12`) cannot run without external chat apps and a deployed relay (`G5`) and remain `INCONCLUSIVE`.
> Evidence: `ChannelQualificationVerificationTest` (privacy redaction, offline fail-fast, 16-thread `claimDelivery`, full
> `XGN-30 §4` decision matrix `A1`–`A6` and `B1`–`B5`, exact tuple scoping), `E9ImplementationProbesVerificationTest`,
> `SetupChannelQualificationTest`, and `E9ChannelQualificationAndBindingTest`, recorded in
> [`remediation/E9-partial-verification.md`](remediation/E9-partial-verification.md).
>
**E9. Verification** *(PARTIAL_VERIFICATION — 7 December 2026; live PRB-01..PRB-12 probes open for G5)* (XGN-20 §12, XGN-30). Prove no content or query strings are stored or logged, offline fails fast,
and two concurrent deliveries forward exactly one. Probe each target chat app's fetch tool for composed query strings
before enabling agent-written content for it.

### Phase E departures from XGN

| Area | This plan (v2) | XGN | Reason |
|---|---|---|---|
| Contracts and lifecycle | v2 envelope and `RequestState` | XGN envelope and states | Shared core is v2 |
| Errors | v2 catalog plus navigation codes | XGN-23 catalog | Same |
| Integrity | Draft and content digest, plus head and file check | Canonical envelope digest and signature (XGN-31) | Not in the v2 core |
| Bootstrap | Gitana creates the branch after plan approval | Agent's first step is `create_branch` (XGN-DEC-047, 048) | Owner decision |
| Steps and gates | Ordered steps; per-commit approval; pause and revoke | Configurable turn gates | Deferred |
| `batch` | Not provided | XGN-28 | Deferred |
| Existing pull request | v2 idempotent success (RTB-D12) | `CONFLICT` | Core behaviour |
| Request expiry | At most 300 seconds on the relay (RTB-D17), including approval wait; local approval 600 seconds (RTB-D21) | 1 hour; approval 10 minutes | v2 limit |
| Audit retention | v2 values | 400 days | v2 limit |
| v2 relay agent POST routes | Deferred; not needed for the sample task. If enabled, they pass S5 | No equivalent route | Predates XGN |

---

## Phase F: Wiring and audit

> **F1 status (2 December 2026): Standard 1 implemented; acceptance still pending.**
> `app:di/BridgeGraph.kt` now composes the pieces that earlier phases left as placeholders, and
> `core:application/GitHostDispatcher.kt` joins the pipeline's `GitHubAdapter` to the GitHub REST adapter
> (`GitHostPort`). The dispatcher sends the **canonical** path to GitHub, so the path that policy checked is the path
> that is operated on, and refuses a path operation that has none. Pipeline and bootstrap use this one dispatcher.
> `DraftCommandService` and `CapabilityRegistry` are composed, and `DraftDropListener` and `CapabilityRevokeListener`
> are registered (S6). The relay client, connection manager and the `RELAY` session issuer are composed with the relay
> **off** (`RelayConfig` disabled) and a credential source that reports none, so a relay session is refused and the
> relay never starts (RTB-29). `TransportBinding` holds what one transport is built from; `localBinding` and
> `relayBinding` come from the same bridge, access gate, policy engine and policy source, and the local listener is
> built from `localBinding`.
>
> **Update 5 December 2026:** the navigation adapter now exists and is wired into `BridgeGraph`
> ([design note](relay-adapter-design.md)); it also reconciles the two places that issue relay links. The two points
> below that say otherwise describe the state on 2 December. Open points are IR-008 to IR-012 in the
> [Issues Register](issues-register.md). It has not run against a deployed relay or a device.
>
> Not done, and why:
> - **F3 and F4 were listed as not started here; both are now Standard 1.** F3 binds the Keystore-backed vault as
>   `CredentialStorePort` (GitHub calls use `withGitHubToken`). F4 binds the Room audit sink. Remaining F3/F4 work is
>   Standard 2 Stage 5 acceptance, not functional scaffolding.
> - **No code consumes a relay frame.** `RelayClient`, the mapper, `DraftCommandService` and `NavigationPanelBuilder`
>   exist, but nothing carries a `nav_command` to them and the reply back (the "navigation adapter" in Phase E's
>   diagram). `relayBinding` therefore names the objects that adapter must use; it is not yet consumed. This is the
>   largest gap between F1 and G2.
> - Two places issue relay links: `RelayClient.registerCapability` (used by the `RELAY` issuer, as that class documents)
>   and `CapabilityRegistry` (E8). They need reconciling when the adapter is written.
> - **Not built or run.** The build could not run in the session that wrote this (no network for Gradle), so the new
>   tests, `GitHostDispatcherF1Test` and `BridgeGraphTransportsF1Test`, are unrun. `app/build.gradle.kts` gains
>   `implementation(libs.okhttp)` (already pinned) so the app can construct the relay client; CI must confirm it.
> Tests are Standard 2, Stage 5 work.

**F1. Compose the app** *(STANDARD_1_IMPLEMENTED — 2 December 2026; acceptance pending)* (6a#9, 6b#26) `app/…/di/BridgeGraph.kt` (`app:di/BridgeGraph.kt`). Both transports build the same
`BridgeService` with the same policy objects. Acceptance: one test asserts the two transports share one policy graph
(`BridgeGraphTransportsF1Test`, written, not yet run).

> **F2 status (2 December 2026): Standard 1 implemented; acceptance still pending.**
> Stacked on F1 (it edits `BridgeGraph`). The Room sink, DAO and entity already existed from earlier scaffolding; F2 adds
> the emission and the checks around it.
> - `core:audit/AuditEmitter.kt` builds one metadata-only `AuditEvent` per accepted request outcome: who, transport,
>   repository, operation, branch, canonical path, decision (`allowed`, `denied`, `declined`, `timed_out`, `expired`, `cancelled`), outcome,
>   upstream status category (`2xx`, `4xx`, ... only for a GitHub answer, never for a refusal made before dispatch), commit SHA and pull request number. It reads no file content, body or message.
> - One audit path. `PipelineAuditSink` binds the pipeline's `AuditSink` port to the same `AuditEmitter` (validating sink over
>   the Room sink) that `BridgeService` and `SessionBootstrapper` use. The pipeline writes the event of a successful dispatch;
>   `BridgeService` and the bootstrapper write every other outcome (rejection, approval decline or timeout, expiry,
>   cancellation, failure, `OUTCOME_UNKNOWN`) where they wrote the terminal state, so each request is recorded once and an
>   idempotent replay is not recorded again. Events are built from the request's authenticated principal and the canonical path.
> - Audit-failure semantics (a design decision: the spec is silent). Before dispatch, a mutating request is refused with
>   `INTERNAL`, `NOT_STARTED`, retryable, when `AuditSink.ensureAvailable()` fails, so nothing is sent while its record is
>   known to be impossible. After a mutating dispatch, a failed audit write returns `OUTCOME_UNKNOWN` and the request is not
>   replayed. A failure for any other outcome is counted and does not change the outcome.
> - `core:audit/ValidatingAuditSink.kt` and `AuditEventValidator.kt` refuse an event whose fields break
>   `audit-event.v1.json` or look like a credential, and a free-text `decision` or `outcome`. The refusal names fields,
>   never values. `AuditEventWire.kt` maps the event to the schema's property names; a test compares them with the schema.
> - Failures are counted in `AuditEmitter.failureCount`. Nothing yet shows that count to the operator.
> - **Correction (5 December 2026).** A credential-shaped repository, branch, path or request id made the whole event
>   be refused, so a successful write could leave no record; an ordinary name such as
>   `handicap_calculation_service_v2.kt` matched the capability pattern. The pattern now needs `cap_` and exactly 22
>   characters standing alone, the emitter leaves such a field (or an unusable commit SHA) out, and such a request id
>   is stored as a digest. The validator at the sink still refuses credential-shaped values.
> - Retention is 30 days (P8): `BridgeGraph` prunes expired events when it is built, and `BridgeGraph.clearAudit()` removes
>   all events. The setup-screen "clear audit" button belongs to the UI phase and is not built.
>
> Not done, and why:
> - **Not built or run.** Gradle could not resolve plugins in the session that wrote this, so the new tests are unrun:
>   `AuditEventValidatorF2Test`, `AuditEmitterF2Test`, `BridgeServiceAuditF2Test`, `RequestPipelineAuditF2Test` (core), `BridgeGraphAuditF2Test` (app, the graph's real Room sink) and `RoomAuditSinkF2Test` (storage, the emitter over the real Room sink; retention, clear and bounds are in `RoomAuditSinkTest`).
> - Pruning runs at start only, not on a timer, so a service that runs for more than a day keeps expired events until restart.
> - A cancellation whose sender is no longer in memory (after a restart) cannot be attributed, so it is counted as an audit
>   failure instead of being recorded with a guessed principal.
> - Rejections made before a request is claimed (a failed access gate, a malformed envelope) are not accepted requests and are
>   not recorded here.
> - The audit table is unchanged, so no Room migration is needed.

**F2. Audit emission** *(STANDARD_1_IMPLEMENTED — 2 December 2026; acceptance pending)* (6a#9, 6b#27) `storage:audit/RoomAuditSink.kt`, `AuditDao.kt`, `AuditEntity.kt`,
`core:ports/AuditSinkPort.kt`. An event is written for every accepted request, metadata only. Validate against
`audit-event.v1.json`; a test attempting to attach content, a token or a body must fail; `WriteFileArgs.toString()`
masks content in pipeline logs (RTB-09, RTB-54). Include audit retention and clear (RTB-56). Tests: `AuditEventValidatorF2Test` (content, token and body are refused), `AuditEmitterF2Test`, `BridgeServiceAuditF2Test`, `RequestPipelineAuditF2Test`, `BridgeGraphAuditF2Test`, `RoomAuditSinkF2Test`; written, not yet run.

**F3. Credential vault** *(STANDARD_1_IMPLEMENTED — 5 December 2026; device check and acceptance pending)* (`bridge/vault`). Keystore-backed GitHub token, relay-device
credential and session secrets. Acceptance: no secret in logs or plain storage.

> **F3 status (4 December 2026): Standard 1 implemented; acceptance still pending.** The entry below said every file in
> `bridge/vault` was a scaffold. That was stale: the module already implements Keystore-backed AES-256-GCM storage
> (RTB-30, RTB-31), per-class credentials (RTB-04), and sanitized fail-closed errors. This pass audited the module
> against [`docs/Coding Standards.md`](../Coding%20Standards.md) and closed the remaining Stage 1–3 gaps rather than
> rebuilding it.
>
> - **Stage 1 (happy path).** `KeystoreCredentialVault` stores / generates / verifies / revokes per `CredentialClass`;
>   the GitHub PAT is decrypted only inside `withGitHubToken`'s block. `LocalClientCredentialManager` issues an
>   in-memory per-session bearer (RTB-07, RTB-23). `RelayDeviceCredentialManager` provisions and rotates the
>   relay-device credential. `SecretBuffer` wipes on `use` / close.
> - **Stage 2 (wired).** Ciphertext is delegated to `CipherBlobStore` in `noBackupFilesDir` with a
>   `VaultKeyProvider` (`KeystoreKeyProvider` on device; injectable for tests). `BridgeGraph` binds the real vault
>   as `CredentialStorePort` and hands it to `GitHubHttpClient` and the relay credential source.
> - **Stage 3 (fail closed).** Missing, tampered or unusable credentials raise a sanitized `BridgeException`
>   (`AUTH_FAILED`); verification is class-scoped and constant-time; revoked classes verify false; `toString` never
>   exposes a secret (RTB-54). `isProvisioned` checks ciphertext presence only and never decrypts. Tampered blobs
>   are deleted and reported as `VaultBlobCorruptedException`.
>
> - **Correction (5 December 2026).** Storing a credential would have failed on a device: the Keystore key requires
>   randomized encryption, so Android refuses an IV supplied by the caller, and `CipherBlobStore` supplied one. The
>   cipher now generates the IV. `CipherBlobStoreTest` reproduces the refusal with a substitute JCA provider. **Not
>   yet confirmed on a device or emulator**; that check stays open (G5).
>
> Acceptance checks for F3 are Standard 2, Stage 5 work and are **not** fully closed by this pass beyond the unit
> tests already present (`KeystoreCredentialVaultTest`, `CipherBlobStoreTest`, `SecretBufferTest`,
> `LocalClientCredentialManagerTest`, `RelayDeviceCredentialManagerTest`).

> **F4 status (2 December 2026): Standard 1 implemented; acceptance still pending.** The entry below said every file in
> `bridge/storage` was a scaffold. That was stale: the B11 pass (29 November 2026) and the S6 pass (2 December 2026)
> already implemented the Room database, the DAOs, the audit sink, the request store and the DataStore-backed policy
> store, and `BridgeGraph` binds them. This pass audited the module against
> [`docs/Coding Standards.md`](../Coding%20Standards.md) and closed the gaps rather than rebuilding it.
>
> - **Stage 3 (failure modes).** `RoomAuditSink` now checks every field against the bound declared in
>   `audit-event.v1.json` and `common.v1.json` before it writes, so file content, a token or a body cannot reach an
>   audit row through a metadata field; a storage failure, an unknown transport value or a closed database fails closed
>   with the new typed `AuditStorageException` instead of a raw SQLite error. `RoomRequestStore` already failed closed
>   on a corrupt row (`RequestStorageException`).
> - **Stage 2 (state and data wired).** The audit and request records are real Room tables and the policy configuration
>   is a real DataStore file; `BridgeGraph` opens the database and the snapshot store and hands the same objects to the
>   request pipeline and the policy engine.
> - **Retention and clear (`RTB-56`, owner default P8).** The audit retention window is 30 days by default and
>   configurable on the sink; `pruneExpired()` prunes and `clearAll()` empties the history at any time. The operator
>   action and the scheduling of the prune stay with F2 and F5.
> - **Pinned dependencies.** Room `2.8.5` and DataStore `1.3.0` were checked against the Google Maven metadata on
>   2 December 2026 and are the latest stable releases, so the pin is unchanged.
> - **One authoritative persistence contract.** The competing `storage` port (`storage.request.RequestStorePort` with
>   `RequestMetadata` and `RequestStatus`) is removed: it duplicated `core.ports.RequestStorePort`, and its `save()`
>   rewrote the canonical row with empty fields. The B9 pre-scaffold `OutcomeReconciler` now reads through the core
>   port.
> - **Evidence.** `RoomAuditSinkTest` (Robolectric) covers the round trip across a close and reopen, the metadata bounds,
>   the retention prune, the clear, the bounded listing, a corrupt transport value, a closed database and the
>   metadata-only schema; `OutcomeReconcilerTest` covers the three reconciliation outcomes.
> - **Gaps.** The F4 acceptance check is Standard 2, Stage 5 work and is not delivered by this pass. The Room DAOs are
>   still blocking calls behind `allowMainThreadQueries()`; moving them to `suspend` with an injected dispatcher is
>   Stage 4 work and would change the core port contract. A durable duplicate-record store (owner default P7, the 24 h
>   window `DV-RTB-DUPLICATE-WINDOW-S`) needs a schema version bump and a regenerated Room schema export, so it is
>   left to B8.

**F4. Storage** *(STANDARD_1_IMPLEMENTED — 2 December 2026; acceptance pending)* (`bridge/storage`). Room for metadata-only audit and request records and
DataStore for policy configuration, latest stable at implementation time, pinned (Room `2.8.5` and DataStore `1.3.0`,
both verified as the latest stable release on 2 December 2026). B11 follows `RTB-D26`.

**F5. Operator app** *(STANDARD_2_COMPLETE — 9 December 2026; Stages 4 and 5 of `docs/Coding Standards.md`; device/live hardware checks stay in G5)* (`app:ui`, `app:service`, `app:approval`, `app:di`). Credential and repository setup, task entry, plan
review and approval, bootstrap status, copy URL or bearer, pairing confirmation, request approval with diff,
pause, revoke, audit view, and the foreground service that keeps both paths alive. Declare the service type `specialUse` with a written justification. Depends on S2, S4, S6.
>
> **F5 build status (3 December 2026).** The build on `main` was red from the F5 pass onward, in three
> places, and all three are fixed. The vault: `SecretBuffer.use` handed the caller the buffer's own
> array, so the wipe emptied the plaintext the caller was still holding, and `verify` returned the
> comparison against the dummy secret, so a class with no credential verified a zero-filled array
> of the dummy's length. The test key provider now holds one stable key, as the device's Keystore
> key does, so a blob written by one instance is readable by another. B9: `BridgeService` did not yet
> hold the reconciler, so `OutcomeReconciliationB9Test` did not compile and the unknown outcome was
> never resolved. See the B9 note above.
>
> **F5 launch status (3 December 2026).** Every operator screen the plan lists is now reachable from the launch
> shell, in five tabs: Workspace (service health, start and stop of the `specialUse` foreground service, which
> nothing started before), Session (task entry, plan review and approval, bootstrap status, the handover to copy
> through the sensitive clipboard, pairing confirmation, pause, resume, revoke), Approvals (request approval with
> diff), Audit (history, retention notice, clear) and Setup (credentials, repository allow-list, relay, self-test).
> `GraphSetupPort`, `GraphAuditPort` and `GraphSessionFlowPort` bind the screens to the one `BridgeGraph`.
>
> **F5 correction (5 December 2026).** The Approvals screen did not show any change preview, although the entry above
> says "request approval with diff". Each card now shows the operation, target, line and byte counts, digest, overwrite
> note and the agent's content (over 4096 bytes only after expansion, A-17 and A-18). A session that outlived its
> screen is now shown again when the Session tab is next created, so it can be paused or revoked; its handover is not
> shown twice.
>
> **F5 Standard 2 completion (9 December 2026).** All open F5 gaps are closed and verified on the JVM against
> [`docs/Coding Standards.md`](../Coding%20Standards.md) Stages 4 and 5:
> - **Features & defaults completed:** (1) **`IR-006` closed:** `PlanView` and `SessionFlowScreen` display every
>   digested field (`taskRevision`, ordered `steps`, and resource limits `maxMutations`, `maxCommands`,
>   `maxDraftBytes`). (2) **`IR-014` F5 line diff completed:** `BranchFileDiff.kt` (`BranchFileBaseline`,
>   `BranchFileBaselineReader`, `LineDiffBuilder`) computes unified line diffs against the target branch baseline in
>   `ApprovalCoordinator` / `ApprovalChangePreview` (wired read-only in `BridgeGraph`, 5s bounded lookup, fail-open to
>   degraded preview without blocking approval), rendered with semantic M3 diff highlighting in `ApprovalsScreen`.
>   (3) **Task entry & P2 collision recovery:** `TaskEntry`, `GraphSessionFlowPort`, and `SessionFlowScreen` support
>   optional base branch, readable paths, selectable agent operations, deliverable title, and session lifetime
>   (5–120m), plus "Edit task" collision recovery (`editTaskAfterCollision`) preserving the draft without retyping.
>   (4) **Lifecycle polling & pairing:** `SessionFlowScreen` polls active non-terminal sessions under
>   `repeatOnLifecycle(STARTED)`, supports optional agent pairing code confirmation via `SessionService.confirmPairing`,
>   and `BridgeServiceController` invokes `expireSessionsDue()` and `pruneExpiredAudit()` on a 15s supervisor ticker.
> - **Stage 4 hardening:** `CancellationException` is explicitly rethrown across `ApprovalCoordinator`,
>   `BridgeGraph`, `SessionFlowViewModel`, `AuditViewModel`, `SetupViewModel`, and `GraphSessionFlowPort`; non-secret UI
>   state (`destination`, `setupDraftId`, `selectedTab`, `showClearDialog`, non-secret `CredentialsScreen` inputs,
>   advanced toggle, pairing code input) uses `rememberSaveable` while PAT/relay secrets and handovers never enter saved
>   state; `StatusScreen` surfaces local, relay, and network health in structured M3 cards with a manual restart note.
> - **Stage 5 coverage:** All F5 coordinators, ports, ViewModels, and screens use constructor-injected fakes/dispatchers
>   and are covered by `ApprovalCoordinatorB6Test`, `ApprovalsScreenTest`, `BridgeServiceControllerTest`,
>   `StatusViewModelTest`, `StatusScreenTest`, `SessionFlowViewModelTest`, `SessionFlowScreenTest`,
>   `GraphSessionFlowPortTest`, `AuditViewModelTest`, `AuditScreenTest`, `SetupViewModelTest`, and `SetupScreenTest`.
> - **Boundaries preserved:** Hardware device verification (Keystore, `specialUse` foreground service, Doze, on-device
>   loopback reachability) remains under **G5**; `allowMainThreadQueries()` suspending-DAO refactor remains under
>   **F4**; `BridgeGraph.resourceLimits` timing (`IR-013`) remains under **F1**.

---

## Phase G: Verification and close-out

**G1. Path A end-to-end** *(NOT_STARTED)* (6a#11, 6b#28). Against a mocked GitHub server: create the sample task, approve the plan,
bootstrap, pair (the plan lists `TASK.md` among its readable paths), then with the session bearer `read_file` on `TASK.md`, `write_file` on
`tasks/<task-id>/hello.md` and `create_pull_request`, approving both mutations; complete the session. All reach
`SUCCEEDED`; audit records exist; no content, token, capability or body in logs.

**G2. Path B end-to-end** *(NOT_STARTED)* (6a#11, 6b#29). The same flow using only HTTPS GET from the session URL, through the real
Worker run locally and the phone navigation adapter. A test client follows only links and command templates it was
given. Nothing in a delivery can widen the grant.

**G3. Failure paths** *(NOT_STARTED)* (6a#11, 6b#29), on both paths where applicable: unapproved plan yields no session; bootstrap
failure yields no URL; request before pairing; unapproved repository; path or branch outside the grant; write to a
protected branch; expired request (including after reconnect); operator declines; revoked or expired session; lost
acknowledgement on `write_file` (`OUTCOME_UNKNOWN`, `RECONCILING`, then `SUCCEEDED` or `FAILED`); replay of a finished
`request_id`. Relay only: duplicate frame `seq`, reused link, command `seq` gap, device offline.

**G4. Close out** *(NOT_STARTED)* (6a#12). Tick every exit-task the work closes; add a note to `docs/…exit_tasks.md` and
`bridge/README.md` that the sample task is executable on both paths once a device is provisioned. Remove the
"scaffold state" claims in the README that are no longer true. Leave only pure device validation (foreground
service type, Keystore, Doze, loopback reachability, `androidTest` suites) as open.

**G5. Device and live check.** *(NOT_STARTED)* On a provisioned phone, with a private test repository and a deployed relay, run G2 once
with a real chat app that passed E9. Record the evidence. Use a new private test-only repository, a fine-grained token
limited to it (contents and pull requests read/write) entered only on the device, and the owner's test phone (O8).

---

## Dependencies and parallelism

| Blocked task | Needs |
|---|---|
| B2 | A1 |
| B3, B4 | A6 (B3 also B2) |
| B1, B6, B9 | A3 |
| S3 and later bootstrap work | B0 |
| B5 | B2, B3, B4 |
| B8 | A3, B11 |
| B9 | C1, B11 |
| C1 | A5 |
| C2 | A4 |
| D1, D3 | A2 |
| S1, S2 | A9 |
| S3 | S2, B1, B9, C1, F3 |
| S4, S6 | A10, S3 |
| S5 | S4, B5 |
| E1, E2 | A11, A12 |
| E3, E4 | A11 |
| E5, E6 | S4, E4 |
| E7, E8 | E6, S5 |
| E9 | E1 to E8 |
| D1 to D3, E5 to E8, C1, C2 | B1 (all call `BridgeService.submit`) |
| F1 | B1 to B11, C1, D1 to D3, S1 to S6, E1 to E8, F3, F4 |
| F5 | S2, S4, S6 |
| G1 | F1, F2, F5 |
| G2, G3 | G1, E9 |
| G4 | G2, G3 |
| G5 | G4, deployed relay, provisioned phone |

Safe to parallelize once A1 to A12 and B1 are done: Phase C, Phase D, S1 to S2 and E1 to E4. A8 and the spec-only parts of A1 to A7
can start immediately.

## Open decisions that need the owner (not code)

The earlier list is closed: `RTB-D10` to `RTB-D13` and `RTB-D19` to `RTB-D26`. Remaining open items are O7 and O8 in
[Open items](#open-items) (O5 and O6 were approved on 29 November 2026 per [`owner-decisions-2026-11-29.md`](owner-decisions-2026-11-29.md)). Differences found inside the XGN documents are listed in
[`xgn-followups.md`](xgn-followups.md) for a separate pass.
