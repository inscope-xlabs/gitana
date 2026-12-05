# E6 Discovery — Surface Map and Pairing Test Suite Inventory and Plan

**Plan reference:** §11 "Deficiencies" bullet 1: *"Pairing lifecycle tests are
not visible in the inspected E-specific test tree."*
**Purpose:** Establish what exists, what does not, and what must be created
before any E6 test body is written. Unlike E3–E5, E6's discovery surface is
the phone-side session record and the panel builder — not the relay module.

## What the plan says

Plan §3 lists no E6 test file. Plan §11 confirms: "Pairing lifecycle tests
are not visible." Plan §11 also flags one *confirmed* production defect
(bullet 4: six-digit detection block is a no-op) — this is a discovery
certainty, not a discovery task.

## Confirmatory discovery tasks

Do these before opening any E6 test PR. Record each answer in the E6 evidence
bundle under a "Discovery closed" heading.

### D-E6-1. Locate any partial coverage

Search `bridge/core/src/test/`, `bridge/relay/src/test/`, and `app/src/test/`
for:

- `NavigationPanelBuilder` usages in test code
- `PairingChallenge` / `pairing` / `awaitingPairing` string literals
- `STATE` / `TASK` / `DRAFT` / `LAST` / `COMMANDS` block assertions
- Session state transition tests (locked → awaiting → active)
- Any test asserting a panel is NOT built for a given state
- Any test asserting challenge absence from panel output

If partial coverage exists, **convert the corresponding item from CREATE to
ENHANCE** in that file. Record path in the E6 evidence bundle.

### D-E6-2. Confirm the framework

Open `RelayFrameLimitsB10Test` (or whatever the closest bridge/core test is)
and record:

- JUnit 4 or JUnit 5?
- `kotlin.test` assertions or AssertJ or JUnit assertions?
- Coroutines-test usage?
- MockK / Mockito-Kotlin / hand-rolled fakes?

Adjust E6 scaffold imports to match. Do not mix conventions.

### D-E6-3. Confirm the phone-side session record surface

Read the session record class (in `bridge/core/.../session/`). Record:

- **Exact class name and file path**
- Where the pairing challenge is stored (field name, type — `String`? `CharSequence`? custom type?)
- Where the session state lives (enum? sealed class? string constant? field name?)
- What accessor returns the challenge for the operator surface
- What accessor clears the challenge on confirmation
- Whether the challenge is on the session record itself or on a nested `PairingState`

Items 2, 3, 4 all depend on this surface. Do not guess.

### D-E6-4. Confirm challenge generation and format

Read the generation code. Record:

- **SecureRandom source** — `SecureRandom()`, `SecureRandom.getInstanceStrong()`, Android `SecureRandom`?
- **Format** — six decimal digits (`%06d`), six-character base36, something else?
- **Leading zeros** — kept as `000123` or trimmed to `123`?
- **Entropy** — six decimal digits is ~19.9 bits; note the exact claim
- **Generation site** — on session creation? on demand? on operator request?

Items 2 and 5 depend on this. If generation does not use SecureRandom, that
is a production defect to escalate separately.

### D-E6-5. Confirm the challenge expiry contract

Record from the code and/or XGN reference:

- **TTL** — how long is the challenge valid? (source: constant name + value)
- **Operator-visibility window** — is it the same as TTL or shorter?
- **Expiry action** — clear the challenge, transition state, both?
- **Reissue semantics** — is a new challenge generated after expiry, or must
  the session restart?
- **Clock source** — where does "now" come from? Is there a `Clock` seam?

Item 3 depends on this. If there is no `Clock` seam, freshness boundary
tests become flaky — escalate as a testability prerequisite.

### D-E6-6. Confirm retry/guess limits

Record from the code and/or XGN reference:

- **Max attempts** — how many wrong guesses before invalidation?
- **Cooldown** — delay between attempts? exponential backoff?
- **Attempt counter location** — on the session record? in-memory? persisted?
- **Invalidation action** — clear challenge? suspend session? terminal?
- **Recovery** — after invalidation, can a new challenge be issued without
  session restart?
- **Is the limit per-challenge or per-session?**

Item 3 depends on this. The plan explicitly says "randomness alone is
insufficient" — the retry limit is what makes a 19.9-bit challenge
brute-force resistant. If the limit does not exist, that is a production
defect to escalate.

### D-E6-7. Locate the no-op six-digit detection block

Plan §11 bullet 4 is a **confirmed** defect. Locate the exact code:

- Which file, which line(s)?
- What does the "detection block" actually do today? (regex match?
  `containsMatchIn`? a helper function?)
- What is supposed to happen on match? (refuse panel construction? throw?
  replace the value with a placeholder?)
- Is the block reachable from every panel-construction path, or only one?

Item 5 is a paired production fix + test. The fix's target is this block.
Record the exact line numbers in the E6 evidence bundle so the fix PR and
test PR can cross-reference them.

### D-E6-8. Confirm the state machine and command template parser

Record:

- **State enum / sealed class** — exact name and values for locked,
  awaiting, active, paused, suspended, expired, terminal
- **Transition rules** — which states can reach which others
- **Command template source** — where are the command templates emitted by
  `NavigationPanelBuilder` defined?
- **Command parser source** — where is the parser that consumes those
  templates? (Probably in `DraftCommandService` per E7.)

Items 7 and 8 depend on this. If templates and parser live in different
modules, item 8 becomes a cross-module conformance test — record.

## Files to be created (subject to D-E6-1 adjustment)

| Plan item | Proposed test file | Approx test count |
|---|---|---|
| 2 | `PairingChallengeLifecycleTest.kt` | 7 |
| 3 | `PairingChallengeExpiryAndLimitsTest.kt` | 9 |
| 4 | `NavigationPanelExpiryEnforcementTest.kt` | 6 |
| 5 | `NavigationPanelChallengeNonDisclosureTest.kt` | 7 (+ fix) |
| 6 | `NavigationPanelDynamicFieldSanitizationTest.kt` | 8 |
| 7 | `NavigationPanelStateMatrixTest.kt` | 8 |
| 8 | `NavigationPanelCommandTemplateConformanceTest.kt` | 6 |

Total: 7 new files, ~51 new tests + one production fix.

## Shared helpers required

- `fakeSessionRecord(...)` — build a session with controllable state, pairing
  challenge, attempt counter. Items 2, 3, 4, 7 all need this.
- `fakeCommandTemplateRegistry(...)` — supply known templates for item 8's
  conformance test.
- `capturingLogger()` — reused from E3 if present.
- `fakeClock(...)` — for challenge expiry tests. If no `Clock` seam exists
  in the production session record, this is a testability prerequisite —
  see D-E6-5.

Do not duplicate E3/E4/E5 helpers. Cross-reference their indexes.

## Exit criteria for this discovery doc

- [ ] D-E6-1 closed: no hidden E6 coverage, or targeted file identified
- [ ] D-E6-2 closed: framework confirmed
- [ ] D-E6-3 closed: session record surface confirmed, recorded
- [ ] D-E6-4 closed: challenge generation confirmed (SecureRandom? format?
      leading zeros?)
- [ ] D-E6-5 closed: expiry contract + Clock seam status confirmed
- [ ] D-E6-6 closed: retry/guess limit confirmed (or absence escalated as
      defect)
- [ ] D-E6-7 closed: no-op block located, exact lines recorded
- [ ] D-E6-8 closed: state machine + template parser confirmed
- [ ] All closures recorded in the E6 evidence bundle against the baseline
      commit SHA