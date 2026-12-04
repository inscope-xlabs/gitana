# E2 Enhancement — Expiry Boundary and KV Eventual Consistency

**Target file:** `relay/worker/test/navigation.test.ts`
**Plan reference:** §7 "Deficiencies and required tests" item 2.

## Discovery note

If registry expiry tests currently live in a dedicated file (not surfaced in
the plan's §3 file list), move this enhancement there. Do not duplicate.

## Current coverage

Per plan §7: "Registry reads parse and validate records and check expiry."
The exact boundary semantics are not evidenced.

## What is missing

The plan requires explicit boundary triple coverage plus handling of KV's
eventual expiry, where KV TTL may outlive or expire before the application-
level expiry field.

1. **Boundary triple** at the millisecond level:
   - expired-at-now (depends on `>` vs `>=` in `registry.ts` — confirm before
     asserting)
   - just-before expiry (accepted)
   - just-after expiry (refused)
2. **KV TTL vs application expiry divergence**:
   - KV has expired but application expiry field says still valid (KV may
     return a stale read during propagation) — **application is authoritative**
   - KV still has the record but application expiry has passed — **refused**
   - KV read returns null but application metadata says still valid — must
     not resurrect the capability
3. **Clock discipline**:
   - use a fake clock; do not rely on wall-clock sleeps
   - assert with `vi.setSystemTime(...)` or an injected clock source

## Required enhancements (proposed test names)

| Test name | Class |
|---|---|
| `expiry: record valid just-before expiry accepted` | boundary |
| `expiry: record exactly at expiry — behaviour matches registry.ts semantics` | boundary |
| `expiry: record just-after expiry refused` | boundary |
| `expiry: application expiry authoritative over KV TTL` | divergence |
| `expiry: KV miss does not resurrect expired application record` | divergence |
| `expiry: KV hit with expired application record refused` | divergence |
| `expiry: missing expiry field refused` | malformed (overlaps item 3) |
| `expiry: expiry in far past refused without DO contact` | boundary + no-contact (overlaps item 6) |
| `expiry: expiry in far future accepted (until real max enforced elsewhere)` | boundary |
| `expiry: millisecond granularity — 1 ms before/at/after` | boundary |

## Semantics confirmation required

Before writing the "exactly at expiry" case, read `relay/worker/src/registry.ts`
and record the actual comparison operator. The E8 plan flags that E8 uses
`now > expiresAtMillis` — E2 may use a different operator. Do **not** assume
symmetry. Note the operator in the PR body.

## Non-goals

- Malformed record fields (wrong types, blanks) belong to item 3.
- No-device-contact on expiry belongs to item 6 — if item 6 duplicates an
  expiry-driven "no contact" case, keep one and cross-reference.

## Acceptance

- All rows above pass under fake clock.
- Comparison operator explicitly documented in a comment in the test file.
- No production-code change required; if a boundary fails, escalate as a
  discovered defect.