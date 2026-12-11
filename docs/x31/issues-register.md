# Issues Register

Open issues across the whole of [`merged-plan.md`](merged-plan.md), in every phase. The plan says what is to be built;
this register records what is known to be missing, deviating or unfinished.

## How to use it

- Add one row to the summary and one entry below it. IDs are `IR-nnn`, in order, and are never reused.
- **Type:** `Deviation` (differs from the specification), `Defect` (behaves wrongly) or `Outstanding work`.
- **Status:** `Open`, `Accepted` (the owner has accepted it for now) or `Closed`.
- Close an entry only when its closing condition is met; record the date and the pull request, and keep the entry.
- A **proposed path** is not a decision. Anything that needs the owner is listed under **Decision needed**.

## Summary

| ID | Issue | Phase | Type | Status | Raised |
|---|---|---|---|---|---|
| [IR-001](#ir-001-open-tcp-connections-are-not-capped) | Open TCP connections are not capped | D1 | Deviation | Accepted | 4 December 2026 |
| [IR-002](#ir-002-the-local-rate-limit-is-one-bucket-for-all-callers) | The local rate limit is one bucket for all callers | D1, D2, B10 | Deviation | Open | 4 December 2026 |
| [IR-003](#ir-003-standard-2-for-phase-d-is-not-started) | Standard 2 for Phase D is not started | D1 to D3 | Outstanding work | Open | 4 December 2026 |
| [IR-004](#ir-004-s5-is-not-yet-tested-through-either-transport-end-to-end) | S5 is not yet tested through either transport end to end | S5, D3, F1 | Outstanding work | Open | 4 December 2026 |
| [IR-005](#ir-005-a-live-session-outlives-a-voided-plan-approval) | A live session outlives a voided plan approval | S2, S4, S5 | Outstanding work | Open | 4 December 2026 |
| [IR-006](#ir-006-the-plan-review-screen-omits-fields-the-approval-covers) | The plan review screen omits fields the approval covers | S2, F5 | Outstanding work | Closed | 4 December 2026 |
| [IR-007](#ir-007-formal-acceptance-testing-for-phase-s-is-pending) | Formal acceptance testing for Phase S is pending | S1 to S6 | Outstanding work | Open | 4 December 2026 |
| [IR-008](#ir-008-the-relay-refuses-the-identical-retry-before-the-phone-sees-it) | The relay refuses the identical retry before the phone sees it (fix merged 7 December 2026, CI green; awaiting a deployed-relay check) | E2, E8 | Defect | Open | 5 December 2026 |
| [IR-009](#ir-009-agent-written-content-cannot-be-enabled-in-the-app) | Agent-written content cannot be enabled in the app | E7, E9 | Outstanding work | Closed | 5 December 2026 |
| [IR-010](#ir-010-a-moved-head-or-file-is-not-checked-for-relay-writes) | A moved head or file is not checked for relay writes | E7 | Deviation | Open | 5 December 2026 |
| [IR-011](#ir-011-limits-of-the-relay-navigation-adapter) | Limits of the relay navigation adapter | E, G1, G2 | Outstanding work | Open | 5 December 2026 |
| [IR-012](#ir-012-the-approval-of-o5-and-o6-is-recorded-inconsistently) | The approval of O5 and O6 is recorded inconsistently | A11, E | Outstanding work | Open | 5 December 2026 |
| [IR-013](#ir-013-saved-resource-limits-are-not-applied) | Saved resource limits are not applied | F1 | Defect | Closed | 5 December 2026 |
| [IR-014](#ir-014-phase-f-work-still-open) | Phase F work still open (F5 line diff closed 9 December 2026; F4 suspending DAO closed 11 December 2026; F3 G5 device Keystore check open) | F3 | Outstanding work | Open | 5 December 2026 |

## Entries

### IR-001: Open TCP connections are not capped

- **Requirement:** `RTB-20` (the local listener enforces connection limits); test `RTB-T03`.
- **Current state:** concurrent HTTP requests are capped at 8 (`DV-RTB-LOCAL-HTTP-CONCURRENCY`). The Ktor CIO engine
  offers no maximum connection count, so open TCP connections are not capped.
- **Accepted by:** the owner's answer A to Q31 in
  [`owner-decisions-2026-11-28.md`](owner-decisions-2026-11-28.md); recorded as a partial deviation in specification
  §5.1 (`RTB-D25`).
- **Impact:** a process on the device can hold connections open without being limited by the request cap.
- **Proposed path:** Q31 option B, replace or wrap the server so that connections are capped, before the work leaves the
  proof-of-concept stage. First step: a short comparison of wrapping the listener with changing the engine.
- **Decision needed:** when to take option B, and approval for any new dependency it brings.
- **Closes when:** a connection limit has a value in Appendix D, is enforced and tested, and the deviation is removed
  from the specification.

### IR-002: The local rate limit is one bucket for all callers

- **Requirement:** `DV-RTB-RATE-LOCAL`: 30 requests per minute **per principal**, with a modest global ceiling of the
  same order. `local-transport.v1.json` also says per principal.
- **Current state:** `LocalServer.kt` uses a single `LocalRateLimiter`, so all callers share 30 requests per minute.
- **Impact:** one caller can use up the allowance of every other. The unauthenticated health route draws from the same
  bucket (the limit is applied after authentication, to exempt paths too), so any local process that can reach the
  listener can cause the authenticated agent to receive `429` without holding a credential.
- **Proposed path:** key buckets by the authenticated session (`RequestGuard.owner`), keep a separate global ceiling,
  stop health requests drawing from an agent's allowance (while still limiting them), and discard a session's bucket
  when the session ends. Tests: two principals are limited independently; health traffic does not starve an agent; the
  global ceiling still applies.
- **Decision needed:** the value of the global ceiling (the specification gives no number) and the limit for health
  requests.
- **Closes when:** the behaviour above is implemented and tested.

### IR-003: Standard 2 for Phase D is not started

- **Requirement:** Standard 2, Stages 4 and 5 of [`Coding Standards.md`](../Coding%20Standards.md). The plan's work
  order calls for Standard 2 for Phases B, C and D.
- **Current state:** D1 to D3 are recorded at Standard 1. They have tests, but no Standard 2 pass has been made.
- **Impact:** coroutine and lifecycle behaviour (listener start and stop, request cancellation and timeouts) and the
  testability of the Phase D files have not been assessed against the standard.
- **Proposed path:** two passes, one stage each, as the stage-gate rules require: Stage 4 for D1 to D3, then Stage 5.
  Doing IR-002 first avoids assessing a rate limiter that is about to change. Stage 4 starts from the D1 to D3
  Standard 1 audit merged in [pull request #54](https://github.com/inscope-xlabs/gitana/pull/54).
- **Decision needed:** how to schedule these passes against the Phase S Standard 2 priority the owner set on
  4 December 2026. The plan's implementation order lists Phase D before Phase S.
- **Closes when:** D1, D2 and D3 are recorded in the plan as Standard 2 complete with CI green.

### IR-004: S5 is not yet tested through either transport end to end

- **Requirement:** plan task S5: one test per rule on both paths, with the same gate on the Phase D local routes.
- **Current state:** the rule and lifecycle tests of [pull request #58](https://github.com/inscope-xlabs/gitana/pull/58) run the real gate and bridge service with the local and relay channels.
  The local HTTP route tests use `FakeAgentAuthenticator`, so no test sends an HTTP request through the real gate. No
  code consumes relay request frames. The relay navigation route (5 December 2026) uses the real gate in its tests.
- **Impact:** a wiring mistake between a transport and the gate would not be caught by the S5 tests.
- **Proposed path:** first, a `bridge:local` test that builds a real session and calls the routes with its bearer,
  covering a permitted read, an out-of-scope request and a revoked session. It can be done now. Then, when relay
  request handling is wired, run the same cases through it.
- **Decision needed:** none.
- **Closes when:** both transports have end-to-end tests against the real gate.

### IR-005: A live session outlives a voided plan approval

- **Requirement:** v2 §8.5 (`RTB-D19`): any plan or task revision change voids the approval. `RTB-D20`: the grant is
  immutable.
- **Current state:** the plan service refuses a voided approval, and bootstrap, session creation, pairing and resume
  check it. The access gate does not: an `ACTIVE` session keeps working under its grant after its task is revised or
  its plan is discarded. The current screens offer neither action during a session. Separately, one standing approval
  can lead to another session after the first ends, if the operator starts it and the task branch still holds only
  `TASK.md`.
- **Impact:** a future path that revises a task or discards a plan during a session would not stop the agent.
- **Proposed path:** end the session through S6 when its plan is discarded or its task revision is superseded, and
  discard the approval when a session ends, so that a new session needs a new approval.
- **Decision needed:** both behaviours. The specification does not say that voiding an approval ends a session, or
  that an approval is used up.
- **Closes when:** the owner has decided, and the decided behaviour is implemented and tested.

### IR-006: The plan review screen omits fields the approval covers

- **Requirement:** v2 §8.5 (`RTB-D19`): the operator approves the plan on the device; approval is bound to a digest of
  the whole plan.
- **Current state:** **Closed (9 December 2026).** `PlanView`, `GraphSessionFlowPort`, and `SessionFlowScreen` now
  surface `taskRevision`, ordered `steps`, and limits (`maxMutations`, `maxCommands`, `maxDraftBytes`) alongside
  repository, base/task branches, task directory, operations, readable paths, lifetime, relay channel, and SHA-256
  digest, verified by `SessionFlowViewModelTest`, `GraphSessionFlowPortTest`, and `SessionFlowScreenTest`.
- **Decision needed:** none.
- **Closes when:** every digested field is shown or derivable from what is shown, and tested.

### IR-007: Formal acceptance testing for Phase S is pending

- **Requirement:** the owner's acceptance of S1 to S6 (4 December 2026) does not waive subsequent acceptance testing,
  and Standard 2 acceptance requires objective, repeatable verification evidence.
- **Current state:** the plan records formal acceptance testing as pending. Automated tests for S5
  ([pull request #58](https://github.com/inscope-xlabs/gitana/pull/58)) and S2
  ([pull request #59](https://github.com/inscope-xlabs/gitana/pull/59)) are evidence towards it, not acceptance itself.
  Neither pull request makes a Standard 2 pass on S1, S3, S4 or S6.
- **Impact:** Phase S cannot be shown to meet its acceptance criteria, and G1 and G2 depend on it.
- **Proposed path:** for each task, list its acceptance criteria against the tests or device checks that show them,
  run them, and record the outcome in the plan. S5 and S2 can start once their pull requests are merged.
- **Decision needed:** who performs and records acceptance, and which checks must be made on a device.
- **Closes when:** an acceptance outcome is recorded for each of S1 to S6.

### IR-008: The relay refuses the identical retry before the phone sees it

- **Requirement:** plan task E8: a byte-identical retry within 90 seconds returns the reply cached on the phone.
- **Current state:** the phone caches the reply. The Worker keeps one active capability hash per device, so registering
  the next link removes the used one, and the relay refuses the retry itself.
- **Impact:** an agent whose fetch tool repeats a request, or loses a reply, cannot recover the new link. The operator
  has to start again.
- **Proposed path:** the Worker keeps the previous hash for 90 seconds, forwards a request on it to the phone, and
  drops it after that. The phone already decides between a retry and reuse. Tests in `relay/worker`.
- **Fix merged (7 December 2026, pull request #76, CI green):** `DeviceSession` keeps the replaced hash for
  `LIMITS.RETRY_GRACE_SECONDS` (90) through `gracePreviousCapability`, capped at the link's own expiry; one replaced link
  at a time (an older one is revoked at once); session end and `capability_revoke` remove both. Tests are in
  `relay/worker/test/registry-lifecycle.test.ts`. The Worker tests passed in CI (`Relay Worker Tests`, run
  47899168229).
- **Decision needed:** none left on the change itself. The owner approved it and its deployment on 7 December 2026
  (Q-E8-1 and Q-E8-6 in the [approval pack](remediation/E8-standard-2-approval-pack.md)); the deployment waits for the
  owner's account and secret (O7).
- **Closes when:** an identical retry returns the cached reply through a deployed relay.

### IR-009: Agent-written content cannot be enabled in the app

- **Requirement:** plan tasks E7 and E9: agent-written content is off by default and opted in per session, only for chat
  apps that pass E9; the sample task session opts in.
- **Current state:** **Closed (7 December 2026) via proposed path (a).** `SetupScreen` now includes the **Channels** tab
  (`ChannelQualificationSection`) where the operator records `PRB-01`..`PRB-28` outcomes per `(applicationId, plan, mode)` with
  all unprobed entries defaulting to `ProbeResult.INCONCLUSIVE` (`ChannelTier.NONE`, agent writes disabled). `SessionFlowScreen`
  / `GraphSessionFlowPort` lets the operator bind a relay session to a recorded channel (defaulting to read-only relay) and
  clears the session binding on termination. `BridgeGraph` keeps `write_file` and `create_pull_request` fail-closed unless bound to a
  Tier-C, implementation-qualified record. Live chat-application probes (`PRB-01`..`PRB-12`) remain unrun outside this environment
  and must be executed on a device against a deployed relay (`G5`) before promoting any real chat app to Tier C.
- **Evidence:** `SetupChannelQualificationTest`, `E9ChannelQualificationAndBindingTest`, `ChannelQualificationVerificationTest`
  (documented in [`remediation/E9-partial-verification.md`](remediation/E9-partial-verification.md)).
- **Closes when:** the decided route is implemented and tested.

### IR-010: A moved head or file is not checked for relay writes

- **Requirement:** plan task E7: `preview` records the current file and branch head; a moved head or file fails the write.
- **Current state:** `DraftCommandService` accepts a target-state port, but the app supplies none, and the relay adapter
  refuses `expected_file_sha`.
- **Impact:** a change made on the task branch between preview and dispatch is not detected by this check.
- **Proposed path:** supply the port from the GitHub adapter, and carry the recorded file SHA into the write request.
- **Decision needed:** none.
- **Closes when:** a test shows a moved head and a changed file each fail a relay write.

### IR-011: Limits of the relay navigation adapter

- **Requirement:** plan Phase E and tasks G1 and G2.
- **Current state:** long file content is cut off with no paging; a link lives 10 minutes and `status` does not renew it;
  ending a session does not tell the relay to drop its link (the phone refuses it); suspension after reuse raises no
  notification of its own; the adapter has not run against a deployed relay or a device.
- **Impact:** large files cannot be read in full, and a slow agent can lose its link.
- **Proposed path:** run G1 first and order the other points by what it shows.
- **Decision needed:** Cloudflare deployment and device operations for G1.
- **Closes when:** G1 has run and each point is fixed or accepted.

### IR-012: The approval of O5 and O6 is recorded inconsistently

- **Requirement:** plan task A11.
- **Current state:** [`merged-plan.md`](merged-plan.md) records O5 and O6 as approved on 29 November 2026. The header of
  [`proposals-o5-o6.md`](proposals-o5-o6.md) says "draft, not approved", and
  [`owner-decisions-2026-11-29.md`](owner-decisions-2026-11-29.md) says the fields are to be drafted for approval. The
  code on both sides follows the proposal.
- **Impact:** the relay frame fields may not be approved.
- **Proposed path:** the owner confirms the proposal, and the header is updated; or corrects the plan.
- **Decision needed:** whether O5 and O6 are approved as proposed.
- **Closes when:** the three documents agree.

### IR-013: Saved resource limits are not applied

- **Requirement:** plan task F1; resource limits are part of the operator's policy.
- **Current state:** **Closed (9 December 2026).** `BridgeGraph.resourceLimits` now delegates dynamically to the active `PolicyConfig`, and `BridgeService`, `ApprovalCoordinator`, `GitHubHttpClient`, `GitHubAdapter` (`RateLimitHandler`, `ReadFile`, `WriteFile`), `KtorListenerFactory` (`LocalRateLimiter`, `InFlightLimiter`, request/response size & timeout checks), `RelayClient` (`ReplayGuard`), and `RelayConnectionManager` query limits dynamically on use. Both `loadPolicyConfig()` on startup and `savePolicyConfig()` at runtime take effect immediately and persist across `BridgeGraph` restarts.
- **Decision needed:** none.
- **Closes when:** a saved limit takes effect as decided, with a test (`BridgeGraphResourceLimitsF1Test`, `GitHubResourceLimitsB10Test`).

### IR-014: Phase F work still open

- **Requirement:** plan tasks F3, F4 and F5.
- **Current state:** **F5 closed (9 December 2026):** `BranchFileDiff.kt`, `ApprovalSummary.kt`,
  `ApprovalCoordinator.kt`, `BridgeGraph.kt`, and `ApprovalsScreen.kt` now read the target branch file baseline and
  display a real unified line difference (`+added / -removed` metrics and semantic diff hunks, degrading safely to the
  submitted content preview when unavailable without blocking approval), verified by `ApprovalCoordinatorB6Test` and
  `ApprovalsScreenTest`. **F4 suspending DAO closed (11 December 2026):** `.allowMainThreadQueries()` was removed from
  `BridgeDatabase.open(...)`, `AuditDao`, `RoomAuditSink`, `AuditSinkPort`, `ValidatingAuditSink`, `AuditEmitter`,
  `GraphAuditPort`, and `AuditHistoryPort` were converted to `suspend` on injected `ioDispatcher` with explicit
  `CancellationException` propagation and off-main startup pruning in `BridgeGraph`, verified across `bridge:core`,
  `bridge:storage`, and `app` tests (`RoomAuditSinkStage4F4Test`, `RoomRequestStoreStage4B11Test`,
  `RequestStoreContractB11Test`, `BridgeGraphAuditF2Test`, `AuditViewModelTest`, `AuditScreenTest`). Remaining item is
  outside JVM verification: the F3 Keystore hardware encryption fix has not yet been confirmed on a physical device or
  emulator (`G5`, because JVM/Robolectric tests cannot exercise hardware Android Keystore).
- **Impact:** F3 hardware Keystore verification still waits on a physical device or emulator (`G5`).
- **Proposed path:** store and read a token through Android Keystore on a physical device during `G5`.
- **Decision needed:** who runs the device check.
- **Closes when:** the F3 device Keystore check passes during `G5` and is recorded in the plan.
