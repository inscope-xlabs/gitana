# E5 Remediation Index — Principal Mapping

**Parent plan:** `Phase_E_Standard_1_Remediation_Plan.md` §10
**Scope:** E5 only. Other E-packages have their own indexes.
**Status of this index:** Ready to drive E5 work. None of the outputs below
have been merged or run.

## Outputs in this package

| # | Output | Kind | Target file | Primary source exercised | Owner action |
|---|---|---|---|---|---|
| 1 | Test suite discovery + plan | **DISCOVERY DOC** | `docs/x31/remediation/E5-test-suite-discovery.md` | none (meta) | Close D-E5-1…D-E5-8 before any body written |
| 2 | Agent ID + asserted_by schema | **CREATE** | `bridge/relay/src/test/kotlin/.../RelayPrincipalSchemaValidationTest.kt` | `RelayPrincipalMapper.kt` | Depends on D-E5-3, D-E5-4 |
| 3 | Timestamp format + freshness | **CREATE** | `.../RelayPrincipalTimestampFreshnessTest.kt` | `RelayPrincipalMapper.kt` | Depends on D-E5-3, D-E5-4; may need Clock seam |
| 4 | Scopes shape | **CREATE** | `.../RelayPrincipalScopesShapeTest.kt` | `RelayPrincipalMapper.kt` | Depends on D-E5-4 |
| 5 | Same policy gate as local | **CREATE** (may convert to ENHANCE) | `.../RelayPrincipalPolicyGateTest.kt` or existing BridgeService policy suite | `BridgeService.kt` access gate | Depends on D-E5-5, D-E5-8 |
| 6 | Phone-owned identity fields | **CREATE** | `.../RelayPrincipalIdentityOwnershipTest.kt` | `RelayPrincipalMapper.kt`, phone session store | Depends on D-E5-6 |
| 7 | Forged/overbroad scopes cannot bypass | **CREATE** | `.../RelayPrincipalScopeBypassTest.kt` | `RelayPrincipalMapper.kt` + policy gate | Depends on D-E5-5, D-E5-4, D-E5-6 |
| 8 | Missing/malformed + navigation-assertion rejection | **CREATE** | `.../RelayPrincipalRejectionTest.kt` | `RelayPrincipalMapper.kt` | Standalone; no discovery dependency beyond surface |

**Enhancement docs:** 0
**New scaffolds:** 7 (items 2–8)
**Discovery doc:** 1 (item 1)
**Total:** 8

## Why all CREATE

Plan §3 lists no E5-specific test file. Plan §10 bullet 1 confirms this. E5
is greenfield. Item 5 may convert to ENHANCE if D-E5-8 finds existing
BridgeService policy tests that already parameterize over principal origin —
record that decision.

## Why the compound deficiency (bullet 2) became three files (items 2–4)

Plan §10 bullet 2 covers agent_id + asserted_by + timestamp + scopes in one
sentence, then adds: *"A non-blank timestamp check may be insufficient if the
contract requires parseability/freshness."* Splitting into three files:

- **Item 2 — schema conformance** (agent_id, asserted_by): "does the field
  match the schema?"
- **Item 3 — timestamp freshness** (format AND freshness): the plan's
  explicit warning case; may fail against current code, revealing a
  production defect
- **Item 4 — scopes shape** (structural + unknown scope names): "does the
  scopes field have the right shape?"

Three concerns, three failure modes, three files. If D-E5-4 finds the three
are driven by a single schema descriptor with no semantic difference, they
can be consolidated — record that decision rather than silently coalescing.

## Discovery tasks (block implementation)

All eight are inherited from Output 1. Summary:

1. **D-E5-1** — search for partial E5 coverage across all test trees
2. **D-E5-2** — confirm framework (JUnit 4/5, assertion lib, coroutines-test)
3. **D-E5-3** — confirm `RelayPrincipalMapper` surface (input, output, throw
   vs sealed, injectable)
4. **D-E5-4** — locate the exact schema snapshot (agent_id syntax/length,
   asserted_by values, timestamp format + freshness window, scopes shape).
   **This is the critical discovery** — items 2, 3, 4, 6, 7 all depend on it
5. **D-E5-5** — locate BridgeService policy gate entry point; confirm it's a
   single site or enumerate multiple
6. **D-E5-6** — confirm phone session state shape (session id, request id,
   timestamps)
7. **D-E5-7** — confirm `Principal` type shape
8. **D-E5-8** — decide item 5 CREATE vs ENHANCE

Do not write test bodies until all eight are recorded.

## Execution order

1. **D-E5-1 … D-E5-8** — no test bodies until closed
2. **Item 8** (rejection) — depends only on mapper surface (D-E5-3); can
   land first and establishes the fail-closed baseline
3. **Item 2** (agent_id + asserted_by schema) — depends on D-E5-4 snapshot
4. **Item 4** (scopes shape) — same discovery input as item 2
5. **Item 3** (timestamp freshness) — done after 2 and 4 because it may
   require a Clock seam escalation and is the most likely to reveal a
   production defect
6. **Item 6** (phone-owned identity) — depends on D-E5-6; needs the
   session fake
7. **Item 5** (policy gate) — depends on D-E5-5 and D-E5-8; may be ENHANCE
8. **Item 7** (scope bypass) — integrates the policy gate from item 5 with
   the scope shapes from item 4; done last because it depends on both

## Cross-cutting production-code prerequisites

E5 test PRs **must not modify production code**. Three items may reveal
prerequisites that require a separate production PR:

- **D-E5-4 / item 3** — if `RelayPrincipalMapper`'s timestamp check is
  non-blank-only (as the plan warns), item 3's freshness tests will fail
  against current code. This is a **discovered production defect**. Escalate:
  "timestamp freshness must be implemented" as a prerequisite PR. Do not
  weaken the assertion to match the current weak check.
- **D-E5-3 / item 2–8** — if `RelayPrincipalMapper` is `final` and not
  injectable (no way to install a fake or spy), items 2–8 cannot assert
  "mapper rejected X before any downstream call." Escalate: "make mapper
  injectable" or "extract an interface" as a prerequisite PR.
- **D-E5-4 / item 3** — if no `Clock` seam exists, item 3's freshness
  boundary tests become flaky. Escalate: "inject a `Clock`" as a prerequisite
  PR.

All three are out of E5 test scope but block E5 acceptance. Record in the E5
evidence bundle.

## Helpers to create (in `bridge/relay/src/test/kotlin/.../`)

- `principalTestFixtures.kt` — `fakeAssertion(...)`, `fakePhoneSession(...)`.
  Items 2, 3, 4, 6, 7, 8.
- `capturingLogger()` — reused from E3 if present. All privacy tests.
- `withPolicySpy()` — items 5, 7. Build once.
- `withSpyMapper()` — not needed here (E4 item 2 owns it); reuse from E4 if
  present for item 5's "policy ran after map" assertions.

Do not duplicate E3/E4 helpers. Cross-reference their indexes.

## Known gaps to record in the E5 evidence bundle

- No focused E5 test suite exists in the inspected tree (plan §10 bullet 1).
- Framework conventions in `RelayFrameLimitsB10Test` not yet confirmed (may
  already be resolved by E3/E4 discovery — check those evidence bundles first).
- `RelayPrincipalMapper` surface not confirmed (D-E5-3).
- **Exact schema not yet captured** (D-E5-4). This is the single largest
  dependency for E5; without it items 2, 3, 4, 6, 7 cannot be written without
  inventing rules.
- BridgeService policy gate entry point not confirmed (D-E5-5).
- Phone session state shape not confirmed (D-E5-6).
- `Principal` type shape not confirmed (D-E5-7).
- Item 5 CREATE vs ENHANCE not decided (D-E5-8).
- Whether the timestamp check is non-blank-only (production defect candidate)
  not confirmed (D-E5-4).
- **All 7 test scaffolds are TODO-only — none have been run.** "Written" is
  not "passing."

## E5 exit criteria (unchanged from parent plan §10)

- [ ] Mapper tests pass
- [ ] Identity source and authorization separation demonstrated end to end
  (item 6 proves phone-owned; item 7 proves scopes cannot alter policy)
- [ ] Rejected cases fail **before** command/policy execution (items 2, 3, 4,
     8 each assert refusal before any downstream call)
- [ ] Mapped principal passes the same policy gate as local transport (item 5)
- [ ] No anonymous or default privileged principal fallback exists (item 8)
- [ ] Navigation frames carrying an assertion are rejected (item 8)
- [ ] Evidence recorded against the exact commit SHA

## What this index does not do

- It does not authorise code changes to `RelayPrincipalMapper.kt`,
  `BridgeService.kt`, or any other source. Only test files are created.
  Prerequisites from D-E5-3/D-E5-4 (Clock seam, timestamp freshness) are
  separate PRs.
- It does not include E1, E2, E3, E4, or E6–E9 outputs.
- It does not promote any E5 status. E5 remains
  `STANDARD_1_IMPLEMENTED — ACCEPTANCE_PENDING` until the exit criteria above
  are evidenced.
- It does not close E5's Standard 2 gate — E5 does not have one in the parent
  plan (only E2 and E8 do).