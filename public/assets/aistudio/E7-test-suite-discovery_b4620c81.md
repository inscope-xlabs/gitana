# E7 Discovery — Commands and Drafts Test Suite Inventory and Plan

**Plan reference:** §12 "Deficiencies and required tests" bullet 1:
*"Focused E7 tests are not visible in the inspected test tree."*
**Purpose:** Establish what exists, what does not, and what must be created
before any E7 test body is written. E7 has the widest surface of any E-phase
so far: parser, execution, state, sequence, composition, lifecycle.

## What the plan says

Plan §3 lists no E7 test file. Plan §12 confirms. `DraftCommandService` is
the largest single class in the Phase E scope — 10 commands, per-session
state, byte limits, sequence, budget, preview/commit — so a missing test
suite is a bigger gap here than in prior phases.

## Confirmatory discovery tasks

Do these before opening any E7 test PR. Record each answer in the E7 evidence
bundle under a "Discovery closed" heading.

### D-E7-1. Locate any partial coverage

Search `bridge/core/src/test/`, `bridge/relay/src/test/`, `bridge/contracts/src/test/`,
`app/src/test/` for:

- `DraftCommandService` usages in test code
- `preview` / `commit` / `draft` string literals in assertions
- Sequence-number assertions
- 64 KB / 2 KB / 512 assertions
- Command operation tests (`new`, `set`, `append`, `replace`, `unset`)
- Agent-content gate tests

If partial coverage exists, **convert the corresponding item from CREATE to
ENHANCE** in that file. Record path in E7 evidence bundle.

### D-E7-2. Confirm the framework

Open the closest existing bridge/core test and record:

- JUnit 4 or JUnit 5?
- `kotlin.test` assertions or AssertJ or JUnit assertions?
- Coroutines-test usage?
- MockK / Mockito-Kotlin / hand-rolled fakes?

Adjust E7 scaffold imports to match. If E3–E6 discovery already closed this,
reuse their answer — do not re-derive.

### D-E7-3. Confirm `DraftCommandService` surface

Read `DraftCommandService.kt` and record:

- **Constructor signature** — every parameter, in order
- **Per-session state storage** — `ConcurrentHashMap<SessionId, DraftState>`? `MutableMap`? Something else?
- **Command dispatch** — one `execute(operation)` method, or per-command methods (`new(...)`, `set(...)`, etc.)?
- **Return type** — sealed `CommandResult`? `Result<T>`? Throws? Enum + payload?
- **Sequence storage** — per-session field, or separate sequence tracker?
- **Budget storage** — per-session counter, or shared budget?
- **Preview state storage** — what fields are captured at preview time?

Every item 2–8 depends on this surface. Do not guess.

### D-E7-4. Confirm the per-command state model

For each of the 10 commands (`new`, `set`, `append`, `replace`, `unset`,
`preview`, `show`, `commit`, `cancel`, `status`), record:

- Does it mutate draft state? (some don't — `show`, `status`, `preview` should be read-only)
- Does it advance sequence? (per plan §12 bullet 5: *accepted* commands advance once; refusals and read-only do not)
- Does it consume budget? (per plan §12 bullet 5: accepted commands only)
- Does it require a prior command (`commit` requires `preview`)?

Items 2, 4, 7 all depend on this per-command matrix.

### D-E7-5. Confirm preview → commit pipeline

Trace the exact path from `preview` to `commit`:

- What does `preview` capture? (digest? normalized path? branch head? file hash? timestamp?)
- What does `commit` recheck? (does it re-read branch head? does it re-read file? does it compare digest?)
- Where does `commit` dispatch to? (`BridgeService`? A direct repository client?)
- Is the dispatch atomic with the recheck, or are they separate calls?
- What happens if head moved between preview and commit? (refused? reconciled? silently succeeds?)

Items 6 and 8 depend on this. This is the *commit-integrity* anchor — if the pipeline doesn't re-check head, item 6's tests will fail, revealing a production defect.

### D-E7-6. Confirm `BridgeGraph.kt` production composition

Locate `BridgeGraph.kt` and record:

- How is `DraftCommandService` constructed in production?
- Which arguments are passed?
- **Specifically: what value is passed for the agent-content gate?** The plan says the constructor default is permissive (`{ true }`). Does any production path pass the permissive default, or is the real E9 qualification service always injected?
- Is `BridgeGraph` constructible in a JUnit test, or does it need `TestApplication`/Robolectric?

Item 8 depends entirely on this. If `BridgeGraph` cannot be constructed in a test, item 8's testability is a prerequisite to escalate.

### D-E7-7. Confirm sequence and budget model

Record:

- **Sequence start value** — 0? 1?
- **Sequence overflow behaviour** — wrap silently? refuse at max? throw?
- **512-command budget** — lifetime? per-draft? per-session?
- **Budget exhaustion behaviour** — refuse? suspend? terminal?
- **Reset on draft close** — does `commit` or `cancel` reset the budget, or does it persist per-session?

Item 7 depends on this. If sequence or budget storage is shared across sessions (rather than per-session), that is a defect to escalate.

### D-E7-8. Confirm session termination and B lifecycle

Record:

- **Session revocation path** — where is `DraftCommandService` notified?
- **Draft cleanup semantics** — drop immediately? async? on next access?
- **Committed request reconciliation** — per plan §12 bullet 9, committed requests "follow B lifecycle/reconciliation and cannot be silently discarded." What is B lifecycle? Where is reconciliation implemented?
- **Cancel-committed semantics** — per plan §12 required test "No command cancels a committed request." Where is this enforced? (State check? Command filter?)

Item 8 depends on this. If committed-request tracking does not exist, that is a production defect to escalate before item 8 can be honest.

## Files to be created (subject to D-E7-1 adjustment)

| Plan item | Proposed test file | Approx test count |
|---|---|---|
| 2 | `DraftCommandServiceHappyPathTest.kt` | 11 (10 commands + cross-command flow) |
| 3 | `DraftCommandServiceParserValidationTest.kt` | 12 |
| 4 | `DraftCommandServiceRollbackTest.kt` | 6 |
| 5 | `DraftCommandServiceConcurrencyTest.kt` | 6 |
| 6 | `DraftCommandServiceCommitIntegrityTest.kt` | 8 |
| 7 | `DraftCommandServiceSequenceAndLimitsTest.kt` | 10 |
| 8 | `DraftCommandServiceCompositionTest.kt` | 8 |

Total: 7 new files, ~61 new tests. Two probable production fixes (items 4, 8).

## Shared helpers required

- `newServiceUnderTest(...)` — construct `DraftCommandService` with controllable session, clock, budget, E9 gate. Items 2–8 all need this.
- `fakeSession(...)`, `fakeE9Qualification(...)`, `fakeBridgeService(...)` — dependency fakes.
- `fakeClock(...)` — for expiry tests (reused from E3–E6).
- `capturingLogger()` — reused from E3 if present.
- `draftByteSize(draft)` — helper to assert 64 KB / 2 KB in UTF-8 bytes. Items 3, 7.

Do not duplicate E3–E6 helpers. Cross-reference their indexes.

## Exit criteria for this discovery doc

- [ ] D-E7-1 closed: no hidden E7 coverage, or targeted file identified
- [ ] D-E7-2 closed: framework confirmed (reuse E3–E6 if closed)
- [ ] D-E7-3 closed: `DraftCommandService` surface confirmed
- [ ] D-E7-4 closed: per-command state model confirmed
- [ ] D-E7-5 closed: preview → commit pipeline traced
- [ ] D-E7-6 closed: `BridgeGraph.kt` composition confirmed (permissive default: used or not?)
- [ ] D-E7-7 closed: sequence and budget model confirmed
- [ ] D-E7-8 closed: session termination + B lifecycle reconciliation located
- [ ] All closures recorded in the E7 evidence bundle against the baseline
      commit SHA