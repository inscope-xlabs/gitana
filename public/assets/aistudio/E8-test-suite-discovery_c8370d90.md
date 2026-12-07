# E8 Discovery — Link Security Test Suite Inventory and Plan

**Plan reference:** §13 "Deficiencies and required tests" item 1:
*"Focused E8 tests are not visible in the inspected test tree."*
**Purpose:** Establish what exists, what does not, and what must be created
before any E8 test body is written. E8 is the second half of the Standard 2
pair (with E2) — discovery must also produce the Standard 2 evidence plan,
not only the test inventory.

## What the plan says

Plan §3 lists no E8 test file. Plan §13 confirms. `CapabilityRegistry` is
described in §13's "Current evidence" as issuing `cap_` + 22 base64url chars
(128-bit entropy), ten-minute lifetime, binding tuple of session / grant
digest / node / expected sequence / permitted commands, consuming fresh
links, caching replies for byte-identical retry within 90 seconds, treating
reuse as `LINK_REUSE` with suspension, and allowing bare current-link open
without consuming.

None of this is backed by a visible test.

## Confirmatory discovery tasks

Do these before opening any E8 test PR. Record each answer in the E8 evidence
bundle under a "Discovery closed" heading.

### D-E8-1. Locate any partial coverage

Search `bridge/core/src/test/`, `bridge/relay/src/test/`, `app/src/test/`
for:

- `CapabilityRegistry` usages in test code
- `cap_` string literals in test assertions
- `LINK_REUSE` string literals
- `bindingDigest` or `binding` field assertions
- 90-second retry window tests
- 10-minute lifetime tests

If partial coverage exists, **convert the corresponding item from CREATE to
ENHANCE** in that file. Record path in E8 evidence bundle.

### D-E8-2. Confirm the framework

Open the closest bridge/core test and record:

- JUnit 4 or JUnit 5?
- `kotlin.test` assertions or AssertJ or JUnit assertions?
- Coroutines-test usage?
- MockK / Mockito-Kotlin / hand-rolled fakes?

Reuse E3–E7 discovery if already closed.

### D-E8-3. Confirm `CapabilityRegistry` surface

Read `CapabilityRegistry.kt` and record:

- **Constructor signature** — every parameter
- **Storage** — `ConcurrentHashMap<Capability, Entry>`? `MutableMap`? Something else?
- **`Entry` fields** — session, grant digest, node, expected sequence, permitted commands, bindingDigest, reply cache, expiresAt, consumed flag?
- **Public methods** — `issue()`, `present()`, `invalidate()`, others?
- **`present()` return type** — sealed result? throws? enum + payload?
- **`present()` signature** — does it take the capability plus a fingerprint, or just the capability? If the fingerprint is derived internally, how?
- **Where is the retry cache stored** — on the Entry? separately?

Every item 2–8 depends on this surface. Do not guess.

### D-E8-4. Trace the `present()` execution path

Plan §13 item 2 says `present()` performs *"multiple read/check/mutate
steps."* Capture the exact sequence:

1. Read entry from map
2. Check expiry? (which comparison operator — see D-E8-5)
3. Check binding (every tuple member?)
4. Check consumed flag
5. Check retry cache (fingerprint match?)
6. If fresh: mark consumed, dispatch, populate cache
7. If cached: return cached reply
8. If reuse: return `LINK_REUSE`

Every concurrent access can interleave between steps. Item 2's test asserts
the invariant that must survive interleaving. Record the exact step order —
the test's "single-flight" assertion depends on where the race window is.

### D-E8-5. Confirm expiry semantics

Read `CapabilityRegistry.kt` and record:

- **`now > expiresAt`** or **`now >= expiresAt`**? Plan §13 bullet 6 flags the source as using `now > expiresAtMillis`.
- **What does the approved spec require?** Check the schema, XGN reference, or O5/O6 decision record. If the spec says inclusive (`>=`) and the code says exclusive (`>`), that is a defect to escalate.
- **Where is `now` sourced** — `Clock` seam, `System.currentTimeMillis()`, injected?

Item 5 depends on this. If no `Clock` seam exists, escalate as a testability prerequisite.

### D-E8-6. Trace the `LINK_REUSE` handling path

Plan §13 bullet 7: *"`LINK_REUSE` must actually suspend the session and alert
the operator, not merely return a flag no caller handles."*

This is the sharpest wiring check in E8. Trace:

- Where does `present()` return `LINK_REUSE`?
- Who calls `present()`?
- Does any caller inspect the `LINK_REUSE` result?
- If yes, does it suspend the session? (which class? which method?)
- Does it notify the operator? (which channel — UI? log? status?)
- If no — that is the defect. Record exact file:line for the escalation.

Item 6 depends entirely on this trace. If no caller handles `LINK_REUSE`,
item 6's test file will fail against current code and escalate a fix. If the
handler exists but is untested, item 6's test can land green.

### D-E8-7. Confirm the retry fingerprint algorithm

Plan §13 bullet 5: *"Exact retry fingerprint canonicalization must be
deterministic for method/path/query ordering, percent-encoding and duplicate
params."*

Read the fingerprint computation. Record:

- **What fields are hashed** — method? path? query? body? headers?
- **How are they ordered** — canonical sort? original order?
- **How is percent-encoding normalized** — decoded before hash? preserved?
- **How are duplicate params handled** — first? last? rejected?
- **Is the hash algorithm stable** — SHA-256? something else?

Item 4 (retry cache) depends on this. If the fingerprint is not
canonicalized (e.g., query params hashed in original order), two logically
identical retries will hash differently and the cache will miss. That is a
defect to escalate.

### D-E8-8. Confirm session and grant lifecycle integration

Plan §13 bullet 9: *"Session end/revoke and grant changes must immediately
invalidate old capabilities."*

Record:

- Where is `CapabilityRegistry` notified of session end?
- Where is it notified of session revocation?
- Where is it notified of grant changes?
- Is notification synchronous or eventual?
- Does invalidation clear the retry cache too, or only mark consumed?

Item 8 depends on this. If notification does not exist for any of the three
triggers, that is a production defect to escalate.

### D-E8-9. Confirm format and entropy of issued capabilities

Plan §13 required-test bullet 1: *"Capability format, entropy and
uniqueness."* Current-evidence paragraph: `cap_` + 22 base64url chars,
128-bit entropy.

Read the issuance code and record:

- Exact prefix and character set
- Exact length
- Entropy source (`SecureRandom`? `Random`? UUID?)
- Any structure beyond random (checksum? metadata?)
- Number of bytes drawn before base64url encoding

Item 3 depends on this. If the source uses `Random` or `Math.random()`,
that is a **critical defect** to escalate — 128-bit entropy claims are
false. If it uses `SecureRandom`, the test can assert distribution and
uniqueness across N samples.

### D-E8-10. Confirm the bare current-link path

Plan §13 bullet 8: *"Bare current link must not consume; stale bare-link
behaviour must match contract."*

Record:

- What is a "bare current link" vs a consuming link?
- How does `present()` distinguish them? (query param? path segment?)
- What does the contract say a bare-link open does — return the
  pre-commit panel? return a status? refuse if stale?
- What does a stale bare-link do — refuse? redirect? return 410?

Item 7 depends on this. If the "bare" distinction is not implemented (only
consuming links exist), item 7's test cannot proceed — that is a discovery
outcome to record, not a test work blocker.

## Standard 2 evidence plan (separate from Standard 1)

E8 has a mandatory Standard 2 gate before G1/G2. The test suite items 2–8
prove Standard 1 correctness. Standard 2 evidence is distinct. Record in the
E8 evidence bundle what will be produced for the Standard 2 gate:

- **Real dependency wiring**: the `CapabilityRegistry` in production is
  composed via `BridgeGraph` with the real session-lifecycle notifier, real
  operator-alert channel, and real clock — not fakes.
- **Real invalidation propagation**: session-end, session-revoke, and
  grant-change events reach `CapabilityRegistry` through their real
  production paths (not direct test invocations).
- **Real `LINK_REUSE` handling**: an actual `LINK_REUSE` result triggers
  actual session suspension and actual operator alert in an end-to-end
  scenario.
- **Real relay interaction**: the capability values issued by this registry
  are the ones the Worker accepts, and the "capability never appears in
  relay" invariant holds across the real boundary.

Standard 2 evidence is not satisfied by items 2–8 alone. It requires at least
one integration test per bullet above, run against the real composition.

## Files to be created (subject to D-E8-1 adjustment)

| Plan item | Proposed test file | Approx test count |
|---|---|---|
| 2 | `CapabilityRegistryAtomicConsumptionTest.kt` | 6 |
| 3 | `CapabilityRegistryBindingIntegrityTest.kt` | 10 |
| 4 | `CapabilityRegistryRetryCacheTest.kt` | 10 |
| 5 | `CapabilityRegistryExpiryBoundaryTest.kt` | 6 |
| 6 | `CapabilityRegistryReuseSuspensionTest.kt` | 7 |
| 7 | `CapabilityRegistryBareLinkTest.kt` | 5 |
| 8 | `CapabilityRegistryInvalidationTest.kt` | 7 |

Total: 7 new files, ~51 new tests. Two probable production fixes
(items 2, 6).

## Shared helpers required

- `newRegistryUnderTest(...)` — construct with controllable session, clock,
  dispatch fake, operator-alert fake. Items 2–8 all need this.
- `fakeSession(...)`, `fakeGrant(...)`, `fakeBridgeService(...)` — dependency
  fakes.
- `fakeClock(...)` — reused from E3–E7.
- `capturingLogger()` — reused from E3.
- `capabilityBytes(...)` — parse a capability into prefix, payload, checksum
  if applicable. Items 3, 7.
- `retryFingerprint(...)` — construct a fingerprint for testing. Item 4.
- `dispatchSpy(...)` — capture BridgeService dispatch count. Items 2, 4, 6.
- `alertSpy(...)` — capture operator-alert emissions. Item 6.

Do not duplicate E3–E7 helpers. Cross-reference their indexes.

## Exit criteria for this discovery doc

- [ ] D-E8-1 closed: no hidden E8 coverage, or targeted file identified
- [ ] D-E8-2 closed: framework confirmed (reuse E3–E7 if closed)
- [ ] D-E8-3 closed: `CapabilityRegistry` surface confirmed
- [ ] D-E8-4 closed: `present()` execution path traced step by step
- [ ] D-E8-5 closed: expiry operator confirmed; spec alignment decided
- [ ] D-E8-6 closed: `LINK_REUSE` handler existence traced; escalation path
      recorded if absent
- [ ] D-E8-7 closed: retry fingerprint algorithm confirmed; canonicalization
      verified
- [ ] D-E8-8 closed: session/grant lifecycle notification confirmed
- [ ] D-E8-9 closed: format and entropy source confirmed; `SecureRandom` vs
      `Random` decided
- [ ] D-E8-10 closed: bare-link path confirmed
- [ ] Standard 2 evidence plan recorded in E8 evidence bundle
- [ ] All closures recorded against the baseline commit SHA