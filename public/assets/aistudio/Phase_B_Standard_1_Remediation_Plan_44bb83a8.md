# Phase B — Standard 1 Remediation Plan

**Repository:** `inscope-xlabs/gitana`  
**Baseline:** `main` branch, as reviewed on 29 November 2026  
**Scope:** Phase B0–B11 (`bridge/core`, related `bridge/storage`, and Android approval integration under `app`)  
**Target:** Demonstrate Standard 1 compliance for every in-scope implementation before advancing affected work to Standard 2.

---

## 1. Purpose

This plan converts the Phase B Standard 1 deficiency audit into an actionable, test-led remediation programme.

The objective is not merely to remove placeholders or make the project compile. Each Phase B work item must satisfy all three Standard 1 stages defined by `docs/Coding Standards.md`:

1. **Stage 1 — Happy-Path Logic:** The required behaviour is implemented and produces the expected result for valid inputs.
2. **Stage 2 — State and Data Wired:** The implementation uses its real contracts, dependencies, state and data sources; no fake or disconnected path is presented as operational.
3. **Stage 3 — Error and Edge-Case Handling:** Invalid input, failures, cancellation, concurrency, timeouts, retries, and boundary conditions are handled deliberately and tested.

Phase-specific acceptance criteria in `docs/x31/merged-plan.md` remain mandatory. Passing the three Standard 1 stages does not automatically close a phase if its additional acceptance criteria or dependencies remain unmet.

## 2. Governing rules

### 2.1 Test-first remediation

For each confirmed defect:

1. Identify the governing contract, decision record, schema, or coding-standard requirement.
2. Add a focused test that reproduces the defect and fails against the current implementation.
3. Implement the smallest coherent correction.
4. Run the focused test and relevant module test suite.
5. Add regression coverage for adjacent edge cases.
6. Record the evidence and update the phase status.

Do not modify implementation first and then write a test that merely confirms the new behaviour.

### 2.2 Contract authority

Where implementation details conflict, use this order of authority:

1. Approved owner decisions and recorded decision references.
2. Versioned shared contracts and schemas.
3. The approved phase specification and merged plan.
4. Coding Standards.
5. Existing implementation.

Do not invent a new wire value, state transition, error code, timeout, resource limit, or policy default to make a test pass. Resolve ambiguity against the authoritative source and record an owner decision where one is required.

### 2.3 Scope boundaries

- Keep Android application code under `app/`.
- Keep bridge modules and their contracts within the established `bridge/` module structure.
- Keep core logic independent of Android framework classes.
- Communicate across component boundaries through shared contracts and ports, not direct references to another component's internal implementation.
- Do not introduce relay credentials, agent credentials, or unrelated transport concerns into the Phase B core.
- Persist only the bounded metadata permitted by the recorded decisions. Never persist tool input, file content, response bodies, credentials, or stored operation results where prohibited.

### 2.4 No premature status promotion

Use these status definitions consistently:

| Status | Meaning |
|---|---|
| `SCAFFOLDED` | Types, interfaces, placeholders, or initial structure exist. |
| `STANDARD_1_IN_PROGRESS` | At least one Standard 1 stage remains incomplete or unproven. |
| `STANDARD_1_COMPLETE` | Stages 1–3 are implemented and evidenced by tests/review. |
| `PHASE_ACCEPTANCE_PENDING` | Standard 1 is complete, but phase-specific acceptance or dependencies remain. |
| `PHASE_CLOSED` | Standard 1, phase acceptance, required integration, and required verification are complete. |

A scaffold, TODO-free file, successful compilation, or isolated happy-path test is not evidence of Standard 1 completion.

---

## 3. Executive remediation register

The order below is a recommended execution sequence. Dependency constraints and contract authority take precedence if they require a change.

| Sequence | Work item | Priority | Primary remediation outcome | Exit condition |
|---:|---|---|---|---|
| 1 | B0 — Review defects | Critical | Cancellation and request outcome integrity | Regression tests pass; cancellation is preserved; unknown outcomes remain unknown |
| 2 | B2 — Path normalizer | Critical | Exact A1 / RTB-49 path semantics | Every canonicalization vector passes |
| 3 | B3 — Protected paths and branch rules | Critical | Correct, monotonic protection decisions | Overlapping rules cannot weaken a block; required branch/path cases pass |
| 4 | B4 — Allow-list and policy config | High | Canonical repository identity and reliable config semantics | Case/canonicalization tests and configuration tests pass |
| 5 | B5 — Policy engine and confirmation rules | Critical | Correct operation-aware policy evaluation | Required ordering, typed denials, pathless operations, and unknown-operation denial pass |
| 6 | B6 — Approval gating | Critical | Bounded, race-safe approval lifecycle | Approval, decline, timeout, cancellation, expiry and duplicate-ID cases pass |
| 7 | B1 — Request pipeline | Critical | Contract-aligned orchestration of the complete request lifecycle | All state edges and failure paths pass, including unknown acknowledgement |
| 8 | B7 — Write serialization | High | Per-repository/per-path mutation ordering | Concurrent ordering and failure-release tests pass |
| 9 | B11 — Persistence wiring | Critical | Metadata-only durable request and policy storage | Real Room/DataStore-backed implementations pass persistence tests |
| 10 | B8 — Duplicate detection | High | Safe idempotent replay handling | Successful replay returns recorded outcome without a second upstream mutation |
| 11 | B9 — Outcome reconciliation | Critical | Read-back resolution of uncertain mutations | Read-back outcomes map correctly; no blind replay |
| 12 | B10 — Resource limits | High | One authoritative, enforced limits model | Appendix D values and end-to-end deadlines are enforced and tested |

**Important dependency note:** B9 depends on C1's `GitHubReadBackPort` capability. Do not fabricate a local substitute or close B9 until the C1 contract and adapter integration are available. B11 is a prerequisite for the intended durable B8/B9 behaviour. B1 integration should be completed only after its dependent policy, approval, serialization, persistence, duplicate-detection, reconciliation and limits contracts are stable.

---

## 4. Detailed remediation work packages

## B0 — Review defects: cancellation and outcome integrity

**Priority:** Critical  
**Primary files:** `BridgeService.kt`, `RequestPipeline.kt`, request lifecycle/state implementation and their tests.

### Deficiencies to address

- Coroutine cancellation must not be swallowed by broad exception handling.
- Cancellation must not be translated into an ordinary `FAILED` result.
- A request whose upstream mutation may have occurred but whose acknowledgement was lost must not be reported as definitely failed.
- A cancelled or expired request must not be dispatched merely because an approval decision arrives later.
- Unknown outcomes must remain distinguishable from known failures.

### Required implementation

1. Audit every broad exception handler in the submit, pipeline, approval and dispatch paths.
2. Re-throw `CancellationException` before handling ordinary failures.
3. Define and enforce the dispatch eligibility check immediately before the irreversible upstream dispatch.
4. Make the transition from approval to dispatch atomic with respect to cancellation, expiry and terminal-state changes, using the authoritative lifecycle/state contract.
5. Preserve an explicit `OUTCOME_UNKNOWN` path whenever dispatch may have reached the upstream system but confirmation is unavailable.
6. Ensure terminal states cannot be overwritten by late approval, late acknowledgement, or duplicate completion.
7. Ensure cancellation cleanup releases waiters and in-memory coordination resources without falsely asserting that an upstream mutation did not occur.

### Required tests

- Cancellation before validation completes.
- Cancellation while waiting for approval.
- Cancellation immediately before dispatch.
- Cancellation while awaiting the upstream response.
- Approval arriving after cancellation.
- Approval arriving after request expiry.
- Lost upstream acknowledgement after a mutation may have been accepted.
- A known upstream rejection remains a known failure.
- A terminal state cannot be overwritten by a late callback.
- `CancellationException` propagates to the caller and is not mapped to `FAILED`.

### Exit criteria

- All tests pass.
- State transitions match `RequestState.kt` and `lifecycle.v1.json`.
- No broad catch converts cancellation into an ordinary request result.
- No uncertain mutation is blindly retried or represented as a definite failure.

---

## B2 — Path normalizer: exact A1 / RTB-49 alignment

**Priority:** Critical  
**Primary files:** `PathNormalizer.kt`, `PathNormalizerTest.kt`, `path-normalization-test-vectors.v1.json`, and the applicable A1 decision/specification.

### Deficiencies to address

The implementation must not rely on generic URL-decoding or simplistic substring rejection where the approved algorithm specifies different behaviour. The audit identified potential mismatches involving Unicode NFC, percent-encoded dot segments, `+` handling, and complete vector coverage.

### Required implementation

1. Treat the approved RTB-49 algorithm and versioned vector file as authoritative.
2. Implement the exact ordered normalization steps; do not reorder or omit steps.
3. Apply Unicode NFC normalization at the specified point.
4. Do not decode percent-encoded sequences unless the approved algorithm explicitly requires it. In particular, preserve the specified behaviour for raw `%2e%2e/secret`.
5. Do not interpret `+` as a space in ordinary repository paths unless the contract explicitly says so.
6. Apply separator, segment, traversal, absolute-path, empty-path and invalid-character rules exactly as specified.
7. Ensure rejection is limited to vectors marked as reject. Do not over-reject valid filenames merely because they contain a character sequence that resembles a traversal token.
8. Keep filesystem/symlink containment checks separate from lexical normalization where the contract requires them. Do not claim symlink safety from string normalization alone.
9. Ensure callers use the canonical result and do not independently re-normalize paths with different semantics.

### Required tests

- Parameterized test for every vector in `path-normalization-test-vectors.v1.json`.
- Valid filenames containing `..` as a substring.
- Encoded traversal-looking input, including the specified `%2e%2e` case.
- Literal plus signs.
- Unicode composed/decomposed equivalents.
- Repeated separators and separator variants.
- Leading/trailing separators and whitespace cases, as specified by the contract.
- Empty, dot, dot-dot, absolute and otherwise invalid paths.
- Idempotence of normalization where the contract requires it.
- No unlisted rejection beyond the authoritative vector rules.

### Exit criteria

- Every vector passes.
- Test coverage demonstrates that valid vectors are accepted and reject vectors are rejected.
- `RequestPipeline` and policy callers consume the same canonical path semantics.
- Any filesystem containment guarantee is separately evidenced rather than inferred.

---

## B3 — Protected paths and branch rules

**Priority:** Critical  
**Primary files:** `ProtectedPaths.kt`, `BranchRules.kt`, tests and A6 policy defaults.

### Deficiencies to address

The audit identified a rule-priority defect: a matching `REQUIRES_APPROVAL` rule must never downgrade a matching `BLOCKED` rule. Protected-path and branch defaults must also match the approved A6 decision.

### Required implementation

1. Implement deterministic rule evaluation.
2. Enforce monotonic priority: `BLOCKED` outranks `REQUIRES_APPROVAL`, which outranks `ALLOWED`.
3. Ensure rule iteration order cannot change the final decision.
4. Apply the specified glob semantics consistently, including path segment boundaries.
5. Keep branch protection separate from path protection while returning the contract-defined policy result.
6. Ensure branch and path checks happen before any GitHub call.
7. Do not add broader protected defaults without an approved decision.

### Required tests

- `docs/hello.md` is not protected.
- `.github/workflows/*` is protected as specified.
- `docs/hello` is writable.
- `main` is denied or gated before any GitHub call, as specified.
- Overlapping `BLOCKED` and `REQUIRES_APPROVAL` rules resolve to `BLOCKED`.
- Overlapping `BLOCKED` and `ALLOWED` rules resolve to `BLOCKED`.
- Overlapping `REQUIRES_APPROVAL` and `ALLOWED` rules resolve to `REQUIRES_APPROVAL`.
- Rule-order permutations produce identical outcomes.
- Glob edge cases: exact match, nested path, sibling path, and similarly prefixed path.

### Exit criteria

- Priority is monotonic and deterministic.
- All A6 defaults and acceptance examples pass.
- Denied/gated operations make no GitHub request.

---

## B4 — Repository allow-list and policy configuration

**Priority:** High  
**Primary files:** `RepositoryAllowList.kt`, core `PolicyConfig.kt`, storage policy configuration types and tests.

### Deficiencies to address

The allow-list needs to use the approved canonical repository identity consistently. Policy configuration must have one coherent model and must ultimately be backed by the storage implementation rather than a disconnected in-memory placeholder.

### Required implementation

1. Implement repository owner/name canonicalization exactly as approved by A6.
2. Ensure case-equivalent repository identifiers behave consistently.
3. Reject malformed or ambiguous repository identifiers rather than silently coercing them into another repository.
4. Define one authoritative policy configuration model and avoid duplicate competing definitions.
5. Preserve fail-closed defaults.
6. Define configuration validation, versioning and update semantics from the approved contract.
7. Keep the core dependent on a port/interface, not Android DataStore or Room implementation classes.
8. Wire the storage adapter in the composition root when B11 is ready.

### Required tests

- `Example-Org/Sandbox` and `example-org/sandbox` behave consistently.
- Invalid owner/name forms are rejected.
- Empty or absent allow-list fails closed.
- Unknown repositories are denied.
- Default configuration is safe.
- Invalid configuration cannot be persisted or activated.
- Configuration update/version conflict behaves as specified.
- Configuration survives a storage reload after B11 integration.

### Exit criteria

- Canonicalization acceptance passes.
- One authoritative configuration contract remains.
- Fail-closed behaviour is tested.
- Storage integration is tested as part of B11, not simulated by a fake and described as durable.

---

## B5 — Policy engine and confirmation rules

**Priority:** Critical  
**Primary files:** `PolicyEngine.kt`, `ConfirmationRules.kt`, `PolicyEngineTest.kt`, operation contract/types and `RequestPipeline.kt`.

### Deficiencies to address

- Pathless operations must not be rejected merely because they have no repository path.
- Unknown operations must be denied explicitly.
- Confirmation operation names must match actual `ToolOperation` wire names.
- The evaluation sequence must match the B5 specification.

### Required implementation

1. Implement the required evaluation order:
   - repository allow-list;
   - path normalization when the operation requires a path;
   - protected branch;
   - protected path when applicable;
   - operation permission;
   - confirmation requirement.
2. Model path requirements per operation. Do not invent a placeholder path for pathless operations.
3. Explicitly deny unknown operation values and unsupported combinations.
4. Reconcile every confirmation rule with the exact wire operation name.
5. Apply session-specific approval requirements where the approved session rules require every agent mutation to be approved.
6. Return only the contract-defined outcomes: `Allow`, typed `Deny(code, reason)`, or `RequireApproval`.
7. Ensure denial is fail-closed and does not invoke GitHub.
8. Keep policy evaluation deterministic and free of side effects.

### Required tests

- Every supported operation has an explicit policy test.
- Pathless operations such as `list_branches` are evaluated without a fabricated path.
- Every path-dependent operation rejects a missing or invalid path.
- Unknown operation denies.
- Unknown repository denies.
- Protected branch/path decisions precede dispatch.
- Confirmation defaults for `delete_file` and `create_pull_request`.
- `write_file` and `create_branch` follow the configured policy.
- Session mutation approval requirement is enforced.
- Confirmation names exactly match wire operation names.
- All allow and typed-deny cases in the policy test suite pass.

### Exit criteria

- Evaluation order matches the specification.
- No unknown operation is allowed or merely sent for approval.
- Pathless and path-dependent operations are handled distinctly.
- Every deny is demonstrably upstream-call-free.

---

## B6 — Approval gating and Android integration

**Priority:** Critical  
**Primary files:** `ApprovalGate.kt` in core; `ApprovalCoordinator.kt` and `ApprovalNotificationReceiver.kt` under `app`; notification/UI and timeout tests.

### Deficiencies to address

- Approval waiting must be bounded.
- Pending approval registration must not silently overwrite an existing request with the same identifier.
- Timeout, expiry, cancellation and late decisions need deterministic outcomes.
- Android notification and user-interaction integration remains an acceptance requirement.

### Required implementation

1. Keep the core approval contract platform-independent.
2. Implement the specified approval windows: relay approval within 300 seconds and local approval within 600 seconds from acceptance, subject to the applicable contract and request/session deadline.
3. Use a bounded wait and ensure timeout cleanup.
4. Reject or safely handle duplicate pending request IDs; do not replace a live waiter silently.
5. Make approve/decline/timeout/cancel/expire terminal decisions race-safe.
6. Ensure decline transitions to `REJECTED` and never dispatches to GitHub.
7. Ensure approval transitions to `EXECUTING` only if the request is still eligible for dispatch.
8. Ensure late approval cannot revive a terminal or expired request.
9. Implement Android notification delivery and user action handling under `app/`.
10. Validate notification actions against the pending request identity and current state; do not treat a stale notification action as authorization.
11. Keep sensitive credentials and unrelated component credentials out of notification payloads.

### Required tests

- Approve before timeout.
- Decline before timeout.
- Timeout with no decision.
- Cancellation while waiting.
- Request expiry while waiting.
- Duplicate request ID registration.
- Simultaneous approve and decline.
- Late approval after timeout, cancellation or terminal state.
- Notification action for unknown/stale request.
- Notification permission unavailable or notification delivery failure.
- No GitHub call on decline, timeout, cancellation or expiry.
- Android UI/receiver path reaches the same core decision contract.

### Exit criteria

- All approval outcomes are bounded and race-safe.
- No duplicate registration overwrites a live request.
- Android notification/UI/timeout integration is exercised.
- Core remains free of Android dependencies.

---

## B1 — Request pipeline and service lifecycle

**Priority:** Critical  
**Primary files:** `BridgeService.kt`, `RequestPipeline.kt`, `RequestLifecycle.kt`, pipeline tests and composition root.

### Deficiencies to address

- The pipeline must use B2's canonical path normalizer rather than an independent simplified implementation.
- Pathless operations must be supported according to B5.
- B6 approval, B7 serialization, B8 duplicate detection, B9 reconciliation, B10 limits and B11 persistence must be connected through their contracts.
- All state edges must match `RequestState.kt` and `lifecycle.v1.json`.
- Lost acknowledgement must produce `OUTCOME_UNKNOWN` and enter reconciliation, not blind replay.

### Required implementation

1. Enforce the specified processing order: envelope validation, expiry, path normalization where applicable, policy evaluation, approval if required, serialization where required, duplicate check at the contract-defined point, dispatch, audit/state update, and terminal handling.
2. Resolve ordering of duplicate detection versus approval and serialization from the approved B8/B1 contract; document it and test it. Do not assume a convenient order.
3. Use the shared path-normalization and policy components.
4. Route all mutations through the write coordinator using the correct repository/path key.
5. Apply resource limits and the correct relay/local deadline.
6. Use the request-store port for request metadata and state transitions.
7. Route uncertain outcomes to reconciliation.
8. Preserve cancellation semantics from B0.
9. Ensure every state transition is legal and atomic where required.
10. Ensure status reads reflect the authoritative persisted state once B11 is integrated.
11. Ensure audit metadata contains only permitted metadata and no prohibited request or response content.

### Required tests

- Every legal state transition.
- Every illegal state transition is rejected.
- Expired request is not dispatched.
- Invalid envelope is not dispatched.
- Policy denial is not dispatched.
- Declined/expired approval is not dispatched.
- Pathless read operation follows the valid path.
- Concurrent mutations serialize by repository/path.
- Duplicate request does not cause a second mutation.
- Lost acknowledgement enters `OUTCOME_UNKNOWN` and reconciliation.
- Cancellation at every lifecycle boundary.
- Resource-limit rejection occurs before expensive or irreversible work.
- Persisted status is returned after service reconstruction/restart, subject to the approved persistence semantics.

### Exit criteria

- All lifecycle edges and negative paths are covered.
- No independent path canonicalizer remains in the pipeline.
- All integrated collaborators are injected through their intended ports/contracts.
- No placeholder implementation is represented as an operational path.

---

## B7 — Write serialization

**Priority:** High  
**Primary files:** `WriteCoordinator.kt`, `WriteCoordinatorTest.kt`.

### Verification and remediation

The audit did not identify a confirmed core defect in the inspected keyed-mutex approach, and the merged plan reports the existing test as passing. B7 must nevertheless retain explicit evidence for the complete contract.

### Required implementation/verification

1. Confirm the lock key is exactly the contract-defined repository/path identity.
2. Confirm different repository/path keys can proceed independently.
3. Confirm same-key mutations execute in order.
4. Confirm exceptions and cancellation release the lock.
5. Confirm lock bookkeeping does not grow without bound if the implementation maintains a key-to-lock registry.
6. Confirm no lock is held while waiting for unrelated user approval unless explicitly required by the contract.

### Required tests

- Two concurrent writes to the same repository/path execute in order.
- Writes to different paths can proceed independently.
- Writes to the same path in different repositories do not block each other.
- A failed first write does not deadlock the next write.
- Cancellation releases the coordination resource.
- Repeated distinct keys do not create unbounded retained lock state.

### Exit criteria

- Concurrency tests pass reliably and do not depend on arbitrary sleeps.
- Serialization key semantics match RTB-48.
- B7 remains regression-protected during B1 integration.

---

## B11 — Metadata-only persistence wiring

**Priority:** Critical  
**Primary files:** `RequestStorePort.kt`, `RequestRecordDao.kt`, `PolicyDataStore.kt`, storage `PolicyConfig.kt`, Room/DataStore implementations and composition root.

### Deficiencies to address

- `PolicyDataStore` is not yet a working persistence implementation.
- The request service still uses in-memory storage.
- Room-backed request metadata and DataStore-backed policy configuration are not fully connected.
- B8 and B9 require durable metadata and state to function as intended.

### Required implementation

1. Define the request-store port in the appropriate core-facing contract location.
2. Implement the port using Room-backed metadata records.
3. Persist only the approved bounded metadata fields.
4. Explicitly exclude tool input, file contents, response bodies, credentials, and stored operation results.
5. Implement policy configuration persistence using DataStore.
6. Enforce configuration validation and compare-and-set/version semantics as specified.
7. Wire implementations in the app composition root; keep core independent of Room, DataStore and Android types.
8. Define behaviour for database errors, corrupt records, migration failure and unavailable storage.
9. Ensure storage failure fails closed where policy or authorization state cannot be trusted.
10. Ensure retention and cleanup are bounded and comply with the approved retention decision.
11. Ensure process restart semantics match the recorded decisions; do not accidentally persist in-memory session, draft or capability state if the contract says restart ends the session.

### Required tests

- Request metadata can be saved, loaded and updated.
- State compare-and-set rejects stale transitions.
- Duplicate request IDs are handled according to the contract.
- Only approved metadata fields are persisted.
- Prohibited content is absent from persisted entities and serialized database records.
- Policy configuration survives process/service reconstruction.
- Policy configuration compare-and-set/version conflict works.
- Corrupt or unavailable policy storage fails closed.
- Database migration and schema upgrade tests pass.
- Retention cleanup removes eligible metadata without deleting active records.
- Core module has no Android/Room/DataStore dependency.

### Exit criteria

- Real Room and DataStore implementations are wired.
- Persistence tests run against the actual storage adapters.
- Metadata minimization is demonstrated by schema/entity review and tests.
- B8/B9 can consume the durable ports without reaching into storage internals.

---

## B8 — Duplicate detection and idempotent replay

**Priority:** High  
**Primary files:** `DuplicateDetector.kt`, duplicate-store implementation, pipeline/service integration and tests.

### Deficiencies to address

- Duplicate detection is not yet integrated into the actual request lifecycle.
- The retention-window owner decision remains outstanding.
- Durable duplicate records depend on B11.
- Replay must not reissue an already successful mutation.

### Required implementation

1. Resolve and record the owner decision for `retentionWindowMillis` against the 24-hour `DV-RTB-DUPLICATE-WINDOW-S` requirement.
2. Define the operation fingerprint using only the approved canonical metadata inputs.
3. Bind duplicate identity to `request_id` and operation fingerprint as specified by RTB-45.
4. Reject reuse of the same request identifier with a different fingerprint according to the contract-defined error/outcome.
5. Return the stored permitted outcome for a successful replay without a second GitHub call.
6. Define safe handling for in-progress, failed, rejected, expired and `OUTCOME_UNKNOWN` records. Never infer that an unknown mutation is safe to repeat.
7. Persist only permitted metadata through B11.
8. Make concurrent duplicate submissions race-safe so two callers cannot both pass the check and dispatch.
9. Ensure expiration/retention cleanup does not remove records still needed for active reconciliation.

### Required tests

- Replay after `SUCCEEDED` returns the original permitted result and makes no second GitHub call.
- Same request ID with a different fingerprint is rejected.
- Concurrent identical requests produce at most one upstream mutation.
- In-progress duplicate follows the specified response.
- `OUTCOME_UNKNOWN` is reconciled rather than blindly replayed.
- Expired duplicate record follows the approved retention semantics.
- Storage failure does not silently disable duplicate protection for a mutation.
- Restart preserves duplicate metadata where required.

### Exit criteria

- Owner decision recorded.
- B8 is integrated into B1 and backed by B11.
- Replay and concurrency tests prove no duplicate upstream mutation.

---

## B9 — Outcome reconciliation

**Priority:** Critical  
**Primary files:** storage reconciliation implementation, core application reconciliation integration, `GitHubReadBackPort`, C1 adapter integration and tests.

### Deficiencies to address

- Core reconciliation contains an unfinished placeholder.
- C1 read-back capability and pipeline integration remain dependencies.
- Unknown outcomes must not be blindly replayed.

### Required implementation

1. Implement the `GitHubReadBackPort` contract through the approved C1 adapter boundary.
2. Define a reconciliation target for each supported mutation type (branch, file or pull request) using contract-approved identifiers and expected metadata.
3. Read back upstream state without storing file content or response bodies.
4. Compare expected and observed state using the approved hash/metadata comparison.
5. Map observations to `SUCCEEDED`, `FAILED` or `MANUAL_REVIEW` exactly as A3 specifies.
6. Treat inconclusive, conflicting or unavailable read-back as a non-success requiring the contract-defined retry/manual-review path.
7. Never blindly replay a mutation merely because read-back failed.
8. Persist only permitted reconciliation metadata.
9. Integrate reconciliation with B1's `OUTCOME_UNKNOWN` path.
10. Make repeated reconciliation safe and idempotent.

### Required tests

- Expected branch exists and matches.
- Expected file state/hash matches.
- Expected pull request exists and matches.
- Target is absent and the contract-defined failure condition is met.
- Target exists but differs.
- Read-back is unavailable or rate-limited.
- Read-back response is incomplete or ambiguous.
- Reconciliation is repeated.
- No file content or response body is persisted.
- No mutation is replayed automatically after an inconclusive read-back.
- State transitions match A3.

### Exit criteria

- C1 read-back port is available and connected through the proper adapter boundary.
- Placeholder is removed and functional tests pass.
- All three reconciliation outcomes are evidenced.
- B1 routes uncertain mutations to reconciliation.

---

## B10 — Resource limits and deadline enforcement

**Priority:** High  
**Primary files:** `ResourceLimits.kt`, policy configuration model, `BridgeService.kt`, pipeline/transport boundaries and tests.

### Deficiencies to address

The audit observed implementation values that differ from the merged-plan Appendix D targets, and the resource-limit contract is not consistently enforced. The older resource-limit definition in policy configuration must be reconciled with the dedicated model.

### Required implementation

1. Treat Appendix D and its approved numeric decisions as authoritative.
2. Establish one authoritative `ResourceLimits` model.
3. Align at minimum the plan-listed limits:
   - request payload: 2 MiB;
   - response payload: 4 MiB;
   - protocol frame: 1 MiB;
   - in-flight operations: 2;
   - specified timeouts and backoff;
   - end-to-end deadline: 420 seconds on relay path and 720 seconds locally, including the specified approval allowance.
4. Verify every value and unit against Appendix D before implementation; do not copy a number if the current approved appendix differs.
5. Enforce limits at the earliest safe boundary, before excessive allocation or irreversible work.
6. Enforce in-flight limits with concurrency-safe admission control.
7. Enforce deadlines across the complete lifecycle, not merely as a timeout around one network call.
8. Ensure approval waiting consumes the applicable deadline/window as specified.
9. Distinguish resource exhaustion, timeout, cancellation and upstream uncertainty using the approved error/state contracts.
10. Ensure all retry/backoff behaviour respects the remaining end-to-end deadline.

### Required tests

- Request exactly at limit and one byte above.
- Response exactly at limit and one byte above.
- Frame exactly at limit and one byte above.
- In-flight limit at capacity and one request above capacity.
- Relay deadline boundary.
- Local deadline boundary.
- Approval consumes deadline correctly.
- Backoff cannot exceed remaining deadline.
- Cancellation is not mapped to timeout.
- Resource rejection occurs before expensive buffering or GitHub dispatch.
- No duplicated or contradictory limits remain in configuration.

### Exit criteria

- Appendix D values are reconciled and documented.
- One authoritative model is used.
- Every relevant boundary enforces the limits.
- Boundary tests pass.

---

## 5. Cross-cutting requirements

The following checks apply to every Phase B work package.

### 5.1 Contract and dependency discipline

- No direct dependency from core to Android implementation classes.
- No direct dependency from core to GitHub adapter internals.
- Use the approved ports and shared contracts for component communication.
- Keep app-specific wiring in the app composition root.
- Avoid duplicate definitions of state, operation names, errors, limits or policy configuration.

### 5.2 Failure semantics

- Cancellation remains cancellation.
- A known rejection remains a known failure.
- A potentially accepted but unacknowledged mutation remains `OUTCOME_UNKNOWN`.
- Unknown operations and unknown policy inputs fail closed.
- An unavailable policy store must not silently permit a mutation.
- No blind replay of uncertain mutations.

### 5.3 Data minimization

- Persist only approved bounded metadata.
- Do not persist credentials, tool input, file contents, response bodies or operation results where prohibited.
- Do not put credentials or sensitive request data in logs, notifications, exception messages or test fixtures.
- Test persisted entities and serialization boundaries, not only in-memory objects.

### 5.4 Determinism and concurrency

- State transitions must be legal and race-safe.
- Approval, cancellation, expiry and dispatch must not produce contradictory outcomes.
- Duplicate submissions must not produce duplicate mutations.
- Same-key writes must serialize.
- Test concurrency with synchronization primitives/latches rather than arbitrary sleeps.

### 5.5 Observability without data leakage

- Record only approved audit metadata.
- Distinguish denied, rejected, timed out, cancelled, failed and unknown outcomes.
- Do not log raw tool payloads, file content, credentials or response bodies.
- Ensure operational diagnostics do not change request outcomes.

---

## 6. Required delivery evidence

Each work package must deliver the following evidence before it can be marked Standard 1 complete:

| Evidence | Minimum requirement |
|---|---|
| Contract traceability | Each behaviour maps to a specification, decision, schema or coding-standard clause |
| Defect reproduction | A regression test fails before the fix, or an equivalent test demonstrates the missing behaviour |
| Happy-path tests | Valid inputs and expected state/result |
| Wiring tests | Real ports/adapters/state sources are connected; no placeholder is used as a working implementation |
| Edge-case tests | Invalid inputs, failures, boundaries, cancellation, timeout and concurrency as applicable |
| Module verification | Relevant Gradle module tests pass |
| Dependency review | No prohibited cross-module or platform dependency |
| Data review | Persisted/logged data respects minimization requirements |
| Status update | Merged plan records actual evidence and remaining acceptance work |

A green test run is necessary but not sufficient: test coverage must address the work package's actual acceptance criteria.

---

## 7. Execution gates

### Gate 0 — Baseline and defect reproduction

Before changing implementation:

- Confirm the current branch and commit SHA.
- Confirm the current contents of the coding standard, merged plan, relevant specs, decisions, schemas and tests.
- Reproduce each confirmed defect with a failing test.
- Record any audit finding that cannot be reproduced as `NEEDS_VERIFICATION`, not as a proven defect.
- Resolve conflicting or missing requirements through the approved owner-decision process.

**Gate 0 passes when:** the remediation scope is traceable and each defect is either reproduced or explicitly marked for verification.

### Gate 1 — Foundational policy correctness

Complete B0, B2, B3, B4 and B5.

**Gate 1 passes when:** cancellation integrity, canonical paths, protected rules, repository identity and policy decisions are correct and tested independently of Android/GitHub side effects.

### Gate 2 — Approval and lifecycle correctness

Complete B6 and B1's foundational lifecycle behaviour; retain B7 serialization evidence.

**Gate 2 passes when:** approval, expiry, cancellation, dispatch eligibility and legal state transitions are bounded, deterministic and tested.

### Gate 3 — Durable state and idempotency

Complete B11, then B8.

**Gate 3 passes when:** actual metadata-only persistence is wired and duplicate submissions are safe across concurrency and the required restart boundary.

### Gate 4 — Uncertain outcome and resource safety

Complete B9 when C1 read-back is ready, and complete B10.

**Gate 4 passes when:** uncertain mutations are reconciled without blind replay and all approved resource limits/deadlines are enforced.

### Gate 5 — Standard 1 sign-off

For every B0–B11 item:

- Stage 1 is complete.
- Stage 2 is complete.
- Stage 3 is complete.
- Required tests pass.
- No unresolved TODO or placeholder remains on an operational path.
- Contract and dependency review is complete.
- The merged plan accurately records any remaining phase-acceptance dependency.

**Gate 5 passes when:** every item is either demonstrably `STANDARD_1_COMPLETE` or transparently blocked by an external dependency. A blocked item must not be reported as complete.

---

## 8. Recommended work order and dependency cautions

The practical sequence is:

1. B0 cancellation and state integrity.
2. B2 canonical path normalizer.
3. B3 protected paths and branch rules.
4. B4 allow-list/configuration semantics.
5. B5 policy engine.
6. B6 approval lifecycle and Android integration.
7. B1 pipeline integration, in dependency-aware increments.
8. B7 serialization regression verification.
9. B11 real persistence implementation.
10. B8 duplicate detection integration.
11. B9 read-back reconciliation after C1 is available.
12. B10 resource-limit alignment and enforcement.
13. Final cross-phase regression and Standard 1 sign-off.

This is not permission to bypass phase dependencies. In particular:

- B1 may be developed incrementally, but final integration depends on the collaborators it orchestrates.
- B8's durable behaviour depends on B11.
- B9 depends on C1's read-back contract/adapter and B11's metadata persistence.
- B10 values must be verified against the current approved Appendix D before being treated as implementation constants.
- Any unresolved owner decision must be raised before coding the affected behaviour.

---

## 9. Merged-plan corrections required

The Phase B status text in `docs/x31/merged-plan.md` should be revised so it does not imply that all B1–B11 scaffolds are already Standard 1 compliant.

Recommended wording:

> **Phase B status:** Initial scaffolds exist for the listed work items. Scaffold presence does not establish Standard 1 compliance. Each work item must independently demonstrate Stage 1 (happy-path logic), Stage 2 (state and data wired), and Stage 3 (error and edge-case handling), with tests and contract traceability. Items with placeholders, disconnected adapters, in-memory substitutes for required persistence, unresolved contract mismatches, or unimplemented acceptance behaviour remain `STANDARD_1_IN_PROGRESS`. Phase acceptance and Standard 2/3 work are tracked separately.

Also:

- Mark B0 as a required precondition and record its regression-test evidence.
- Mark B2/B3/B5/B6/B9/B10/B11 as requiring the specific remediation and verification above.
- Record B4/B8 as integration-incomplete until their persistence and acceptance tests pass.
- Preserve B7's reported passing test as historical evidence, but re-run it against the current baseline and integrated pipeline.
- Do not mark B1 closed until its lifecycle, failure, storage and collaborator wiring are tested.
- Keep C1/B9 dependency and owner-decision blockers explicit.

---

## 10. Completion checklist

Use this checklist during execution; check an item only when evidence exists.

### Foundational correctness

- [ ] B0 cancellation and unknown-outcome regression tests pass.
- [ ] B2 every A1/RTB-49 vector passes.
- [ ] B3 protection priority is monotonic and deterministic.
- [ ] B4 repository canonicalization and fail-closed configuration tests pass.
- [ ] B5 operation names, evaluation order and pathless-operation behaviour match the contracts.
- [ ] B6 bounded approval, timeout, stale-action and Android integration tests pass.

### Lifecycle and integration

- [ ] B1 every legal state edge and relevant failure path is tested.
- [ ] B1 uses the shared path normalizer and policy engine.
- [ ] B1 approval, serialization, duplicate detection and reconciliation are wired through ports.
- [ ] B7 concurrent same-key writes serialize and release correctly.
- [ ] B11 Room request metadata persistence is implemented and tested.
- [ ] B11 DataStore policy configuration persistence is implemented and tested.
- [ ] B11 prohibited data is absent from persisted records.

### Reliability and resource safety

- [ ] B8 duplicate replay returns the prior permitted outcome without a second mutation.
- [ ] B8 concurrent duplicate submissions cannot both dispatch.
- [ ] B9 C1 read-back integration is complete.
- [ ] B9 `SUCCEEDED`, `FAILED` and `MANUAL_REVIEW` mappings pass.
- [ ] B9 never blindly replays an uncertain mutation.
- [ ] B10 Appendix D numeric values are verified and consistently defined.
- [ ] B10 request, response, frame, concurrency and deadline limits are enforced.

### Governance and sign-off

- [ ] Every work item has contract traceability.
- [ ] Every confirmed defect has regression coverage.
- [ ] Relevant Gradle module tests pass on the reviewed commit.
- [ ] No operational TODO/placeholders remain.
- [ ] No prohibited module dependency has been introduced.
- [ ] Merged-plan statuses reflect demonstrated evidence.
- [ ] Standard 1 sign-off is recorded separately from phase acceptance and Standard 2/3.

---

## 11. Final recommendation

Treat this plan as the controlling remediation checklist for Phase B Standard 1. Execute it test-first, preserve the repository's contract boundaries, and update the merged plan only after evidence is available.

**Do not advance Phase B to Standard 2 as a whole until the Standard 1 gate is satisfied.** Where a work item is blocked by C1 or an owner decision, record the exact blocker and keep its status open rather than representing a scaffold as complete.

**No repository changes are made by this plan.** It is a review and execution document only.
