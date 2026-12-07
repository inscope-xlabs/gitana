# E8 Remediation Index — Link Security

**Parent plan:** `Phase_E_Standard_1_Remediation_Plan.md` §13
**Scope:** E8 only. Other E-packages have their own indexes.
**Status of this index:** Ready to drive E8 work. None of the outputs below
have been merged or run.

## Outputs in this package

| # | Output | Kind | Target file | Primary source exercised | Owner action |
|---|---|---|---|---|---|
| 1 | Test suite discovery + plan | **DISCOVERY DOC** | `docs/x31/remediation/E8-test-suite-discovery.md` | none (meta) | Close D-E8-1…D-E8-10 before any body written |
| 2 | Atomic consumption | **CREATE (+ PROBABLE PRODUCTION FIX)** | `bridge/core/src/test/kotlin/.../session/CapabilityRegistryAtomicConsumptionTest.kt` | `CapabilityRegistry.kt` | **Escalate if tests fail** — plan flags multi-step `present()` as non-atomic |
| 3 | Binding tuple + format/entropy/uniqueness | **CREATE** | `.../CapabilityRegistryBindingIntegrityTest.kt` | `CapabilityRegistry.kt` | Depends on D-E8-3, D-E8-9 |
| 4 | Retry cache bounds + fingerprint canonicalization | **CREATE** | `.../CapabilityRegistryRetryCacheTest.kt` | `CapabilityRegistry.kt` | Depends on D-E8-3, D-E8-7 |
| 5 | Expiry boundary semantics | **CREATE** | `.../CapabilityRegistryExpiryBoundaryTest.kt` | `CapabilityRegistry.kt` + spec | Depends on D-E8-5 |
| 6 | LINK_REUSE suspend + alert wiring | **CREATE (+ PROBABLE PRODUCTION FIX)** | `.../CapabilityRegistryReuseSuspensionTest.kt` | `CapabilityRegistry.kt` + caller wiring | **Escalate if tests fail** — plan flags flag-returned-no-handler |
| 7 | Bare current link + stale bare link | **CREATE** | `.../CapabilityRegistryBareLinkTest.kt` | `CapabilityRegistry.kt` | Depends on D-E8-10 |
| 8 | Session/grant lifecycle invalidation | **CREATE** | `.../CapabilityRegistryInvalidationTest.kt` | `CapabilityRegistry.kt` + session lifecycle | Depends on D-E8-8 |

**Enhancement docs:** 0
**New scaffolds:** 7 (items 2–8)
**Discovery doc:** 1 (item 1)
**Probable production fixes required:** 2 (items 2, 6)
**Total:** 8

## Why all CREATE

Plan §3 lists no E8-specific test file. Plan §13 bullet 1 confirms. E8 is
greenfield.

## Why item 3 folds in format/entropy/uniqueness

Plan §13 "Required tests" bullet 1 requires "Capability format, entropy and
uniqueness" — a distinct requirement not in the "Deficiencies" list. It is a
natural extension of binding integrity: before asking "does this capability
bind correctly?" we must ask "what is a valid capability?" So it lives in
item 3's file rather than as a ninth item. If D-E8-9 reveals format and
binding are in separate classes, split the file — record the split decision.

## Why item 4 combines §13 bullets 4 and 5

Cache bounds (size/lifetime/clearing) and fingerprint canonicalization
(method/path/query/encoding/duplicates) are two aspects of the same retry
cache mechanism. The reviewer concern "does the retry cache work correctly?"
is best answered by one file. E5 precedent shows this pattern. If D-E8-7
reveals the fingerprint algorithm and the cache bounds live in distinct
classes, split — record the split decision.

## Why items 2 and 6 are marked "probable production fixes"

Plan §13 flags two specific defects:

- **Bullet 2** (item 2): *"`present()` performs multiple read/check/mutate
  steps; prove caller serialization or implement atomic per-entry
  processing."* — likely to fail against current code; fix required.
- **Bullet 7** (item 6): *"`LINK_REUSE` must actually suspend the session and
  alert the operator, not merely return a flag no caller handles."* — likely
  to fail against current code; wiring fix required.

Unlike E7's three "may fail" items, E8's two are phrased with the plan
expecting failure. Budget for two production PRs.

## Discovery tasks (block implementation)

All ten are inherited from Output 1. Summary:

1. **D-E8-1** — search for partial E8 coverage
2. **D-E8-2** — confirm framework (reuse E3–E7 if closed)
3. **D-E8-3** — confirm `CapabilityRegistry` surface (storage, Entry fields, present signature)
4. **D-E8-4** — trace `present()` execution step-by-step (find the race window)
5. **D-E8-5** — confirm expiry operator + spec alignment
6. **D-E8-6** — trace `LINK_REUSE` handler existence
7. **D-E8-7** — confirm retry fingerprint algorithm
8. **D-E8-8** — confirm session/grant lifecycle notification
9. **D-E8-9** — confirm format and entropy source (SecureRandom?)
10. **D-E8-10** — confirm bare-link path

Do not write test bodies until all ten are recorded.

## Execution order

1. **D-E8-1 … D-E8-10** — no test bodies until closed
2. **Item 5** (expiry boundary) — smallest, mostly mechanical; establishes the Clock seam
3. **Item 3** (binding + format) — establishes capability fixtures used by every other file
4. **Item 8** (invalidation) — establishes the session lifecycle fakes; depends only on discovery, not on items 2/4/6
5. **Item 7** (bare link) — depends on binding fixtures from item 3
6. **Item 4** (retry cache) — depends on fingerprint from D-E8-7; larger surface
7. **Item 2** (atomic) — likely fails; escalate before proceeding to item 6 if fix required
8. **Item 6** (LINK_REUSE suspension) — likely fails; escalate; depends on items 2 and 4 being stabilised because the LINK_REUSE trigger is the atomic-consumption failure path

Items 2 and 6 should be **written early**, even if they fail. A red test that
documents a defect is a more valuable E8 artifact than a green test that
passed because the assertion was weakened.

## Cross-cutting production-code prerequisites

E8 test PRs **must not modify production code**, with one exception: if
items 2 or 6 reveal defects, the fix is a separate PR (or a first commit in
a two-commit PR — see E6 item 5's paired-PR model for precedent).

Expected production prerequisites, if tests fail:

- **Item 2 fix** — `CapabilityRegistry.present()` must be atomic per entry.
  Options: per-entry `Mutex`, `ConcurrentHashMap.compute` for atomic
  read-check-write, or a per-session actor. The fix must also implement
  single-flight so a concurrent identical retry gets the cached reply, not
  LINK_REUSE. If that single-flight behaviour does not exist today, it is
  part of item 2's fix.
- **Item 6 fix** — a caller of `present()` must inspect the LINK_REUSE
  result and act on it. Options: caller in BridgeService, caller in the
  session middleware, or a wrapper that turns the flag into an event. The
  fix must also wire the operator-alert channel — not just add a method
  that nobody calls.

Each fix should be scoped as a standalone PR that item 2 or 6's test PR
depends on. Land the fix first; land the test against the fixed code; the
test PR's description links the fix PR.

## Testability prerequisites (escalate if not met)

- **Clock seam** — item 5's boundary tests need a `Clock` injectable into
  `CapabilityRegistry`. If the source uses `System.currentTimeMillis()`
  directly, escalate "inject a `Clock`" before item 5 can be deterministic.
- **Dispatch spy** — items 2, 4, 6 need to observe BridgeService dispatch
  count. If `CapabilityRegistry` calls BridgeService directly without an
  injectable seam, escalate "extract a dispatcher interface" before items
  2, 4, 6 can assert "exactly once."
- **Alert spy** — item 6 needs to observe operator-alert emission. If
  alerts are emitted via a class not injectable into `CapabilityRegistry`,
  escalate "extract an alert channel interface."

All three are out of E8 test scope but block E8 acceptance. Record in the
E8 evidence bundle.

## Standard 2 evidence (separate from Standard 1)

E8 is a **Standard 2 gate**. Plan §18 item 8: *"Keep Standard 2 priorities
for E2 and E8 before G1/G2."* The seven test files above prove **Standard 1**
correctness (happy path, wired, error handling). They do **NOT** close the
Standard 2 gate, which requires separate evidence:

- [ ] **Real dependency wiring**: `CapabilityRegistry` in production composed
      via `BridgeGraph` with the real session-lifecycle notifier, real
      operator-alert channel, and real clock — not fakes.
- [ ] **Real invalidation propagation**: session-end, session-revoke, and
      grant-change events reach `CapabilityRegistry` through their real
      production paths.
- [ ] **Real `LINK_REUSE` handling**: an actual `LINK_REUSE` result triggers
      actual session suspension and actual operator alert in an end-to-end
      scenario.
- [ ] **Real relay interaction**: the capability values issued by this
      registry are the ones the Worker accepts, and the "capability never
      appears in relay" invariant holds across the real boundary.
- [ ] **Concurrency in production composition**: the atomic-consumption
      invariant survives production threading, not just test dispatchers.

Standard 2 evidence is a separate milestone tracked in `merged-plan.md`. This
index does not close it.

## Cross-references to other E-packages

- **E2 (item 6, no-device-contact)**: E2 proves the Worker refuses invalid
  capabilities *before reaching the DO*. E8 proves the phone consumes valid
  capabilities atomically. Different layers; different tests. Both are
  Standard 2 gates.
- **E7 (item 6, commit integrity; item 8, no cancel-committed)**: E7 proves
  dispatch is idempotent per preview/commit; E8 item 4 proves the retry cache
  does not re-execute an already-dispatched mutation. Share the dispatch spy
  helper if both phases build one — coordinate landing order.
- **E6 (item 5, no-op block)**: E6 has a confirmed no-op detection block;
  E8 item 6 has a probable no-handler flag. Both are wiring gaps. If E6's
  fix establishes an "alert operator" channel, E8 item 6 can reuse it. If
  not, E8 may need to build its own.
- **E4 (item 2, MAC-before-parse; item 7, drops never reach adapter)**: E4's
  ordering assertions use the same "prove the side effect did not happen"
  pattern as E8 item 2's "prove dispatch did not happen twice." Share the
  spy/mock fixture pattern if useful.

## Helpers to create (in `bridge/core/src/test/kotlin/.../session/`)

- `newRegistryUnderTest(...)`, `newRegistryWithClock(...)` — items 2–8
- `fakeSession(...)`, `fakeGrant(...)`, `fakeBridgeService(...)` — items 2–8
- `fakeClock(...)` — reused from E3–E7
- `capturingLogger()` — reused from E3
- `dispatchSpy(...)` — items 2, 4, 6, 7
- `alertSpy(...)` — item 6
- `retryFingerprint(...)` — item 4
- `capabilityBytes(...)` — item 3

Do not duplicate E3–E7 helpers. Cross-reference their indexes.

## Known gaps to record in the E8 evidence bundle

- No focused E8 test suite exists in the inspected tree (plan §13 bullet 1).
- Framework conventions not yet confirmed (likely closed by E3–E7).
- `CapabilityRegistry` surface not confirmed (D-E8-3).
- `present()` execution path not traced (D-E8-4). **If the race window is
  wider than the plan assumed, item 2's fix scope grows.**
- Expiry operator and spec alignment not confirmed (D-E8-5). **If spec is
  inclusive and code is exclusive, that is a defect to escalate before
  item 5 can pass.**
- `LINK_REUSE` handler existence not confirmed (D-E8-6). **If no caller acts
  on the flag, that is a confirmed defect — the plan's warning is likely
  correct.**
- Retry fingerprint algorithm not confirmed (D-E8-7). **If not canonicalized,
  cache misses on equivalent retries — defect.**
- Session/grant lifecycle notification not confirmed (D-E8-8). **If any of
  the three triggers (session end, revoke, grant change) is not wired,
  that is a defect.**
- Entropy source not confirmed (D-E8-9). **If not SecureRandom, 128-bit
  entropy claim is false — critical defect.**
- Bare-link path not confirmed (D-E8-10).
- Standard 2 evidence plan recorded but not yet produced.
- **All 7 test scaffolds are TODO-only — none have been run.** "Written" is
  not "passing." Items 2 and 6 are expected to surface defects on first run.

## E8 exit criteria (unchanged from parent plan §13)

- [ ] Capability consumption is atomic (item 2)
- [ ] Binding/expiry/retry/reuse semantics pass (items 3, 4, 5, 7)
- [ ] Suspension/alert are connected (item 6)
- [ ] Session/grant invalidation is immediate (item 8)
- [ ] Format and entropy meet the 128-bit claim (item 3)
- [ ] Evidence recorded against the exact commit SHA
- [ ] **Standard 2 gate closed** — see "Standard 2 evidence" section above.
      This is separate from Standard 1 acceptance and is mandatory before
      G1/G2.

## What this index does not do

- It does not authorise source changes beyond the item 2 / 6 fixes (which
  are separate prerequisite PRs, not part of the E8 test PRs).
- It does not include E1–E7 or E9 outputs.
- It does not promote any E8 status. E8 remains
  `STANDARD_1_IMPLEMENTED — ACCEPTANCE_PENDING` until the exit criteria above
  are evidenced.
- It does not close E8's Standard 2 gate. That is a separate milestone.