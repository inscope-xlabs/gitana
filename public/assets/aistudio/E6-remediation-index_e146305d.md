# E6 Remediation Index — Surface Map and Pairing

**Parent plan:** `Phase_E_Standard_1_Remediation_Plan.md` §11
**Scope:** E6 only. Other E-packages have their own indexes.
**Status of this index:** Ready to drive E6 work. None of the outputs below
have been merged or run.

## Outputs in this package

| # | Output | Kind | Target file | Primary source exercised | Owner action |
|---|---|---|---|---|---|
| 1 | Test suite discovery + plan | **DISCOVERY DOC** | `docs/x31/remediation/E6-test-suite-discovery.md` | none (meta) | Close D-E6-1…D-E6-8 before any body written |
| 2 | Pairing challenge lifecycle | **CREATE** | `bridge/core/src/test/kotlin/.../session/PairingChallengeLifecycleTest.kt` | Phone session record | Depends on D-E6-3, D-E6-4 |
| 3 | Challenge expiry + retry/guess limits + invalidation | **CREATE** | `.../PairingChallengeExpiryAndLimitsTest.kt` | Phone session record | Depends on D-E6-5, D-E6-6 |
| 4 | Expiry enforcement at every call path | **CREATE** | `.../NavigationPanelExpiryEnforcementTest.kt` | `NavigationPanelBuilder.kt` + callers | Depends on D-E6-8 |
| 5 | Six-digit non-disclosure (no-op fix) | **CREATE (test) + PRODUCTION FIX** | `.../NavigationPanelChallengeNonDisclosureTest.kt` + source fix | `NavigationPanelBuilder.kt` | **Paired with production PR** — see Prerequisites |
| 6 | Dynamic field sanitization | **CREATE** | `.../NavigationPanelDynamicFieldSanitizationTest.kt` | `NavigationPanelBuilder.kt` | Standalone |
| 7 | State matrix | **CREATE** | `.../NavigationPanelStateMatrixTest.kt` | `NavigationPanelBuilder.kt` | Depends on D-E6-8 |
| 8 | Command template conformance | **CREATE** | `.../NavigationPanelCommandTemplateConformanceTest.kt` | `NavigationPanelBuilder.kt` + parser | Depends on D-E6-8; may be cross-module with E7 |

**Enhancement docs:** 0
**New scaffolds:** 7 (items 2–8)
**Discovery doc:** 1 (item 1)
**Production fixes required:** 1 (item 5)
**Total:** 8

## Why all CREATE

Plan §3 lists no E6-specific test file. Plan §11 bullet 1 confirms "Pairing
lifecycle tests are not visible." E6 is greenfield. Item 5 is not truly
"CREATE only" — it is a paired production fix + test — because the plan
confirms an existing defect (bullet 4: no-op six-digit block).

## Why item 5 is the only E6 item requiring a production fix

Plan §11 bullet 4 is unambiguous: *"The source contains a six-digit-number
detection block with no rejection action. Enforce challenge non-disclosure by
construction and tests, not a no-op check."*

This is unlike E5's "may be insufficient" (a warning) or E4's "may reveal a
testability prerequisite" (a conditional). E6 has a *confirmed* defect: the
detection block exists and does nothing. Item 5's tests will fail against
current code. That is the point — it is the acceptance gate for the fix.

## The paired PR model for item 5

Two landing options for item 5, both acceptable:

**Option A: Two PRs, fix first.**
- PR 1: production fix in `NavigationPanelBuilder.kt` (or wherever the no-op
  block lives per D-E6-7). Adds a real rejection action. Reviewed for
  behaviour only, not gated on tests.
- PR 2: `NavigationPanelChallengeNonDisclosureTest.kt` lands against the
  fixed code. Tests pass.

**Option B: Single PR, two commits.**
- Commit 1: production fix (same as PR 1 above).
- Commit 2: test file (same as PR 2 above).
- Reviewer verifies both.
- **This is acceptable only if the repo's CI runs PR commits individually
  and allows the test to fail on commit 1** — otherwise commit 1 must not
  include the test, making it not truly "a single PR."

Recommend Option A. The fix is small (one block gains a rejection action) but
security-significant — it deserves its own review.

## Discovery tasks (block implementation)

All eight are inherited from Output 1. Summary:

1. **D-E6-1** — search for partial E6 coverage across test trees
2. **D-E6-2** — confirm framework (JUnit 4/5, assertion lib, coroutines-test)
3. **D-E6-3** — confirm phone-side session record surface (challenge field,
   state field, accessors)
4. **D-E6-4** — confirm challenge generation (SecureRandom? format? leading
   zeros?)
5. **D-E6-5** — confirm challenge expiry contract (TTL, operator-visibility
   window, Clock seam)
6. **D-E6-6** — confirm retry/guess limits (N attempts, cooldown,
   invalidation semantics)
7. **D-E6-7** — locate the no-op six-digit block, exact lines. **This is the
   production fix target for item 5.**
8. **D-E6-8** — confirm state machine enum, transitions, template source,
   parser location

Do not write test bodies until all eight are recorded.

## Execution order

1. **D-E6-1 … D-E6-8** — no test bodies until closed
2. **Item 2** (lifecycle) — smallest surface; establishes `fakeSessionRecord`
3. **Item 7** (state matrix) — depends only on D-E6-8; produces the matrix
   that items 4 and 5 reference
4. **Item 3** (expiry + retry limits) — needs `fakeClock` and per-challenge
   attempt counter confirmed
5. **Item 4** (expiry enforcement) — depends on item 7's state matrix
6. **Item 5** (non-disclosure) — **fix lands first**, then test; the only
   item blocked on a production PR
7. **Item 6** (sanitization) — independent of items 2–5; can be done any time
   after D-E6-3
8. **Item 8** (template conformance) — depends on E7's parser; may be
   blocked on E7 item ordering. If E7 has not landed, this test can only
   assert structural conformance, not end-to-end parsing.

## Cross-cutting production-code prerequisites

E6 test PRs **must not modify production code**, with **one exception**:

- **Item 5 — `NavigationPanelBuilder.kt` (or wherever the no-op block lives)**:
  the fix is the delivery. Land it as a separate PR or a first commit in a
  two-commit PR. Do not bundle with the other 6 test files.

Two items may reveal **testability prerequisites** (escalate; do not weaken):

- **Item 3 (retry/expiry)** — if the session record uses
  `System.currentTimeMillis()` with no `Clock` seam, freshness boundary tests
  become flaky. Escalate "inject a `Clock`" as a prerequisite.
- **Item 2 (SecureRandom)** — asserting "uses SecureRandom, not Random" may
  require bytecode inspection, constructor injection, or a test-only factory.
  If none exists, escalate "extract a challenge generator seam" as a
  prerequisite.

Both are out of E6 test scope but block E6 acceptance. Record in the E6
evidence bundle.

## Helpers to create (in `bridge/core/src/test/kotlin/.../session/`)

- `fakeSessionRecord(...)` — items 2, 3, 4, 7
- `fakeClock(...)` — items 3, 4 (if Clock seam exists; else escalate)
- `capturingLogger()` — reused from E3 if present; all privacy tests
- `fakeCommandTemplateRegistry(...)` — item 8
- `knownCallersOfPanelBuilder()` — item 4; may be manually maintained or
  reflection-driven

Do not duplicate E3/E4/E5 helpers. Cross-reference their indexes.

## Known gaps to record in the E6 evidence bundle

- No focused E6 test suite exists in the inspected tree (plan §11 bullet 1).
- Framework conventions not yet confirmed (may already be closed by E3–E5
  discovery — check those evidence bundles first).
- Phone-side session record surface not confirmed (D-E6-3).
- Challenge generation details not confirmed (D-E6-4).
- Challenge expiry contract not confirmed (D-E6-5).
- Retry/guess limit contract not confirmed (D-E6-6). **If no limit exists,
  that is a production defect — escalate.**
- No-op six-digit block line numbers not yet recorded (D-E6-7). **Required
  before item 5's fix PR can be scoped.**
- State machine enum and template parser location not confirmed (D-E6-8).
- Clock seam status not confirmed.
- Whether item 8 is a same-module or cross-module (E7) test not confirmed.
- **All 7 test scaffolds are TODO-only — none have been run.** "Written" is
  not "passing."

## E6 exit criteria (unchanged from parent plan §11)

- [ ] Pairing/panel tests pass
- [ ] Operator-only challenge boundary demonstrated (item 2 covers exposure;
      item 3 covers expiry/limits; item 5 covers detection)
- [ ] Expiry/state transitions enforced at every entry point (item 4 covers
      caller enforcement; item 7 covers state matrix)
- [ ] No no-op security checks remain (item 5 + its paired production fix)
- [ ] Dynamic fields sanitized and bounded (item 6)
- [ ] Command templates match parser (item 8)
- [ ] Evidence recorded against the exact commit SHA

## What this index does not do

- It does not authorise source changes beyond the item 5 fix (the only E6
  item where a production PR is part of the deliverable).
- It does not include E1–E5 or E7–E9 outputs.
- It does not promote any E6 status. E6 remains
  `STANDARD_1_IMPLEMENTED — ACCEPTANCE_PENDING` until the exit criteria above
  are evidenced.
- It does not close E6's Standard 2 gate — E6 does not have one in the parent
  plan (only E2 and E8 do).