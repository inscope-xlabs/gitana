# E4 Remediation Index — Frames and Replay Guard

**Parent plan:** `Phase_E_Standard_1_Remediation_Plan.md` §9
**Scope:** E4 only. Other E-packages have their own indexes.
**Status of this index:** Ready to drive E4 work. None of the outputs below
have been merged or run.

## Outputs in this package

| # | Output | Kind | Target file | Primary source exercised | Owner action |
|---|---|---|---|---|---|
| 1 | Test suite discovery + plan | **DISCOVERY DOC** | `docs/x31/remediation/E4-test-suite-discovery.md` | none (meta) | Close D-E4-1…D-E4-7 before any body written |
| 2 | MAC-before-parse ordering | **CREATE** | `bridge/relay/src/test/kotlin/.../RelayMacOrderingTest.kt` | `RelayClient.kt`, `RelayEnvelopeMapper.kt` | Depends on D-E4-3 (mapper testability) |
| 3 | Sequence window | **CREATE** | `.../ReplayGuardSequenceTest.kt` | `ReplayGuard.kt` | Depends on D-E4-4 (session reset model) |
| 4 | Expiry boundaries | **CREATE** | `.../ReplayGuardExpiryTest.kt` | `ReplayGuard.kt` | Depends on D-E4-5 (expiry operator) |
| 5 | Strict frame type/payload pairing | **CREATE** | `.../RelayEnvelopeMapperStrictPairingTest.kt` | `RelayEnvelopeMapper.kt` | Needs `envelopeTestFixtures.kt` |
| 6 | Wrong correlation / device / session | **CREATE** | `.../RelayEnvelopeCorrelationTest.kt` | `RelayEnvelopeMapper.kt`, `RelayClient.kt` | Needs pending-command harness |
| 7 | Drops non-fatal + never reach adapter | **CREATE** | `.../RelayReplayAdapterBoundaryTest.kt` | `RelayClient.kt` emit surface | Depends on D-E4-6 (adapter boundary approach) |
| 8 | O5/O6 wording reconciliation | **ENHANCE (docs)** | `docs/x31/merged-plan.md` | none (documentation) | Standalone PR; do not bundle with items 2–7 |

**Enhancement docs:** 1 (item 8, documentation only)
**New scaffolds:** 6 (items 2–7)
**Discovery doc:** 1 (item 1)
**Total:** 8

## Why all test items are CREATE (same reason as E3)

Plan §3 lists only `RelayFrameLimitsB10Test` in the relay test tree. No
`ReplayGuardTest`, no `RelayEnvelopeMapperTest` visible. E4 is greenfield
Kotlin test work — unless D-E4-1 discovers hidden coverage in
`bridge/core` or elsewhere, in which case items 3–6 may convert to ENHANCE
in place.

## Discovery tasks (block implementation)

All eight are inherited from Output 1's doc. Summary:

1. **D-E4-1** — search for partial E4 coverage in any test tree
2. **D-E4-2** — confirm framework (JUnit 4/5, assertion lib, coroutines-test)
3. **D-E4-3** — confirm `RelayEnvelopeMapper` testability (open/injectable)
4. **D-E4-4** — confirm `ReplayGuard` session reset model (construct vs reset)
5. **D-E4-5** — confirm expiry operator (`>` vs `>=`) and field types
6. **D-E4-6** — choose adapter boundary approach for item 7 (emit spy
   recommended over waiting for the adapter)
7. **D-E4-7** — locate the O5/O6 decision record for item 8

Do not write test bodies until all seven are recorded in the E4 evidence
bundle.

## Execution order

1. **Discovery tasks D-E4-1 … D-E4-7** — no test bodies until closed
2. **Item 8** (O5/O6 doc reconciliation) — independent of discovery; can land
   first as a documentation PR. Does not block test work.
3. **Item 5** (strict pairing) — smallest, purely mapper-local, no
   dependencies
4. **Item 3** (sequence) — depends on D-E4-4
5. **Item 4** (expiry) — depends on D-E4-5
6. **Item 6** (correlation) — needs the pending-command harness
7. **Item 2** (MAC-before-parse) — depends on D-E4-3; done after items 5–6
   because the spy/mock plumbing needs `RelayEnvelopeMapper` testability
   resolved first
8. **Item 7** (adapter boundary) — depends on D-E4-6 and integrates the
   sequence + expiry drop/refuse paths asserted in items 3–4

## Cross-cutting production-code prerequisites

E4 test PRs **must not modify production code**. If a test fails, escalate as
a discovered defect. However, two items may reveal a **testability
prerequisite** that requires a separate production PR:

- **D-E4-3** — if `RelayEnvelopeMapper` is `final` and not injectable, item 2
  cannot be a pure test PR. Escalate: "make mapper open, or inject it into
  `RelayClient` via constructor" as a prerequisite PR. Do not weaken item 2.
- **D-E4-5** — if `ReplayGuard` calls `System.currentTimeMillis()`
  directly (no `Clock` seam), item 4's boundary tests become flaky/slow.
  Escalate: "inject a `Clock`" as a prerequisite PR.

Both escalations, if triggered, are **out of E4 test scope** but **block E4
acceptance**. Record in the evidence bundle so the blocker is visible.

## Helpers to create (in `bridge/relay/src/test/kotlin/.../`)

- `envelopeTestFixtures.kt` — `validCommandJson()`, `validReplyJson()`,
  `validHelloJson()`, `withTypeField(json, type)` (items 5, 6)
- `capturingLogger()` — reused from E3 if present (all privacy tests)
- `withSpyMapper()` — item 2 only (see D-E4-3)
- `withPendingCommand()` — item 6 only
- `withEmitSpy()` / `withRefusalSpy()` — item 7 only (see D-E4-6)

Do not duplicate E3's helpers if they exist. Cross-reference the E3 index for
`withMockRelay`, `newClientUnderTest`, `newManagerUnderTest`,
`capturingLogger`.

## Known gaps to record in the E4 evidence bundle

- No focused E4 test suite exists in the inspected tree (parent plan §3).
- Framework conventions in `RelayFrameLimitsB10Test` not yet confirmed.
- `RelayEnvelopeMapper` testability not yet confirmed (D-E4-3).
- `ReplayGuard` session reset model not yet confirmed (D-E4-4).
- `ReplayGuard` expiry operator (`>` vs `>=`) and `Clock` injection not
  confirmed (D-E4-5).
- Adapter boundary approach not chosen (D-E4-6).
- O5/O6 decision record location not confirmed (D-E4-7).
- **All 6 test scaffolds are TODO-only — none have been run.** "Written" is
  not "passing."

## E4 exit criteria (unchanged from parent plan §9)

- [ ] Mapper/guard tests pass
- [ ] `RelayClient` enforces MAC → parse → replay → adapter order (item 2
      proves the ordering, item 7 proves the tail of the chain)
- [ ] Sequence, expiry, correlation and session rules match approved contracts
      (O5/O6 wording reconciled per item 8)
- [ ] O5/O6 documentation and code traceability are consistent
- [ ] Duplicate/expired drops are non-fatal and never reach the adapter
- [ ] Replay/window/lifetime violations are refused per contract
- [ ] Evidence recorded against the exact commit SHA

## What this index does not do

- It does not authorise code changes to `RelayClient.kt`,
  `RelayEnvelopeMapper.kt`, or `ReplayGuard.kt`. Only test files are created.
  If D-E4-3 or D-E4-5 triggers a production prerequisite, that is a separate
  PR.
- It does not include E1, E2, E3, or E5–E9 outputs.
- It does not promote any E4 status. E4 remains
  `STANDARD_1_IMPLEMENTED — ACCEPTANCE_PENDING` until the exit criteria above
  are evidenced.
- It does not close E4's Standard 2 gate — E4 does not have one in the parent
  plan (only E2 and E8 do).