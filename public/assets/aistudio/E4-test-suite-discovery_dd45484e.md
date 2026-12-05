# E4 Discovery — Focused Test Suite Inventory and Plan

**Plan reference:** §9 "Deficiencies" item 1: *"Focused E4 tests are not visible
in the inspected relay module test tree."*
**Purpose:** Establish what exists, what does not, and what must be created
before any E4 test body is written.

## What the plan says

Plan §3 lists the inspected relay test tree as: `form.test.ts`, `mac.test.ts`,
`navigation.test.ts` (Worker side) plus `RelayFrameLimitsB10Test` (Android
side). No `ReplayGuardTest`, no `RelayEnvelopeMapperTest`, no E4-specific
file appears. Plan §9 confirms this gap.

## Confirmatory discovery tasks

Do these before opening any E4 test PR. Record each answer in the E4 evidence
bundle under a "Discovery closed" heading.

### D-E4-1. Locate any partial coverage

Search `bridge/relay/src/test/`, `bridge/core/src/test/`, and any adjacent
modules for:

- `ReplayGuard` usages in test code (may be tested indirectly)
- `RelayEnvelopeMapper` usages in test code
- `sequence` / `replay` / `expiry` assertions in existing tests
- `nav_command` / `nav_reply` payload parsing tests

If partial coverage exists, **convert the relevant item from CREATE to
ENHANCE** in that file. Do not duplicate. Record the file path in the E4
evidence bundle.

### D-E4-2. Confirm the framework

E4 depends on `RelayFrameLimitsB10Test` already existing — open it and read:

- JUnit 4 or JUnit 5?
- `kotlin.test` assertions or AssertJ or JUnit assertions?
- Any coroutine-test usage?
- Any MockK / Mockito / fake usage pattern?

E4 scaffolds assume JUnit 5 + `kotlin.test` + `kotlinx-coroutines-test`. If
the actual conventions differ, adjust imports and helpers in every E4 file.
Do not mix conventions across files.

### D-E4-3. Confirm `RelayEnvelopeMapper` testability

Item 2 requires asserting "parse was not called." This needs either:

- `RelayEnvelopeMapper` to be an `open class` or interface (spy-able), OR
- `RelayClient` to accept a parser via constructor injection (fake-able), OR
- a test seam (e.g., `@VisibleForTesting` factory) to swap the parser.

**If none of these is true, item 2 cannot be a pure test PR.** The
production class must be made testable — record this as a production
prerequisite and escalate. Do not weaken the assertion to "invalid MAC
produced an error" (that passes even if parse ran first).

### D-E4-4. Confirm `ReplayGuard` session reset model

Item 3 requires testing "reset on new session." Two plausible models:

- **Constructed per session:** each `RelayClient` handshake instantiates a
  fresh `ReplayGuard`. Test: construct new guard, assert initial sequence
  accepted.
- **Reset in place:** a single `ReplayGuard` has a `reset()` or
  `newSession(sessionId)` method. Test: call reset, assert initial sequence
  accepted again.

Confirm which. The test shape differs. Record the model in the evidence
bundle.

### D-E4-5. Confirm expiry semantics

Item 4 requires "exactly at now." Read `ReplayGuard.kt` and record:

- Is the check `now > expiresAt` (strict) or `now >= expiresAt` (inclusive)?
- Is `maxLifetime` a configured constant, or carried per-frame?
- Is `issuedAt` on the envelope a `Long` epoch millis, an ISO string, or
  something else?

The E8 plan flags that E8 uses `now > expiresAtMillis`; E4 may differ. Do
not assume symmetry.

### D-E4-6. Confirm adapter interface for item 7

Item 7 asserts a dropped frame "never reaches the adapter." But **the
adapter does not exist yet** (Phase F1 finding; the Path B adapter is
scaffolded separately). To write item 7 as a pure test, one of:

- An interface exists (`NavCommandConsumer` or similar) that the future
  adapter implements. Test uses a fake implementation.
- A test-local interface is defined in the E4 test file, and the future
  adapter is expected to implement it. Coordination required.
- The E4 test asserts against `RelayClient`'s emit/callback surface, and the
  adapter's absence means the test stops at "no emission" rather than "no
  adapter call."

Recommend the third — it keeps E4 independent of the adapter PR. Record
choice in the evidence bundle.

### D-E4-7. Confirm the O5/O6 decision record

Item 8 requires reconciling stale "draft/awaiting approval" language. Locate:

- `docs/x31/merged-plan.md` — sections referencing O5 and O6
- The signed owner-decision record cited as 29 November 2026 (plan §4.1)

Capture the exact file path and line numbers of stale references. Without
the decision record, item 8 cannot be executed correctly.

## Files to be created (subject to D-E4-1 adjustment)

| Plan item | Proposed test file | Approximate test count |
|---|---|---|
| 2 | `RelayMacOrderingTest.kt` | 6 |
| 3 | `ReplayGuardSequenceTest.kt` | 9 |
| 4 | `ReplayGuardExpiryTest.kt` | 8 |
| 5 | `RelayEnvelopeMapperStrictPairingTest.kt` | 7 |
| 6 | `RelayEnvelopeCorrelationTest.kt` | 6 |
| 7 | `RelayReplayAdapterBoundaryTest.kt` | 6 |

Total: 6 new files, ~42 new tests. No existing files modified.

## Shared helpers required

- `withMockRelay(...)` — likely already created by E3's `RelayClientTest`.
  Reuse; do not duplicate.
- `capturingLogger()` — asserts no secrets in log output. Likely created by
  E3. Reuse.
- `fakeEnvelope(...)` — builds a minimal valid `RelayEnvelope` for use across
  items 5, 6, 7. Create once in a shared `envelopeTestFixtures.kt`.
- `fakeReplayGuard(...)` — only if D-E4-4 reveals the guard is not
  constructible in isolation. Prefer real guard for items 3, 4.

## Exit criteria for this discovery doc

- [ ] D-E4-1 closed: no hidden E4 coverage exists, or targeted file identified
- [ ] D-E4-2 closed: framework confirmed, recorded
- [ ] D-E4-3 closed: mapper testability confirmed; production prerequisite
      escalated if not met
- [ ] D-E4-4 closed: session reset model confirmed
- [ ] D-E4-5 closed: expiry operator and types confirmed
- [ ] D-E4-6 closed: adapter boundary approach chosen
- [ ] D-E4-7 closed: O5/O6 decision record located
- [ ] All closures recorded in the E4 evidence bundle against the baseline
      commit SHA