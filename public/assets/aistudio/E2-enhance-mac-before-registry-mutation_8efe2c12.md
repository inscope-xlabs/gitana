# E2 Enhancement — MAC Authentication Before Registry Mutation

**Target file:** `relay/worker/test/mac.test.ts`
**Plan reference:** §7 "Deficiencies and required tests" item 1.

## Discovery note

If `mac.test.ts` is purely unit-level (MAC arithmetic / constant-time compare),
it likely has no integration scaffolding for the registry write path. In that
case, promote these cases to a new file
`relay/worker/test/registry-auth.test.ts` — the enhancement plan below is
identical; only the target file moves. Record the decision in the E2 evidence
bundle.

## Current coverage

Per plan §7: the Worker hashes the presented capability and stores the hash
with device ID and expiry. The phone is documented as the authoritative
capability owner. `mac.test.ts` exists but is not enumerated by the plan.

## What is missing

The plan requires proving **registration frames are authenticated by
phone-to-relay MAC before registry mutation**. That is an *ordering* property,
not a MAC-in-isolation property. Current coverage does not evidence it.

## Required enhancements

| Test name (proposed) | Assertion |
|---|---|
| `registration: valid MAC permits registry mutation` | registry store called exactly once after MAC verification |
| `registration: invalid MAC does not mutate registry` | spy on registry store; assert **zero** calls |
| `registration: missing MAC header rejected pre-mutation` | zero calls |
| `registration: MAC computed over wrong fields rejected pre-mutation` | zero calls |
| `registration: MAC over truncated payload rejected pre-mutation` | zero calls |
| `registration: expired registration frame rejected pre-mutation` | zero calls |
| `registration: replayed registration frame rejected pre-mutation` | zero calls |
| `registration: ordering — MAC verification completes before registry write` | instrument both; assert ordering |
| `registration: registry write failure after MAC verification does NOT return success` | fail-closed on KV write failure |
| `registration: successful registration stores only hash, deviceId, expiry` | key/value shape snapshot |

## Instrumentation requirement

The MAC-before-mutation assertions require a **spy on the registry write
path**. Add a single spy wrapper (a small helper in `test/helpers.ts`) and
reuse it across all tests in this document. Do not weaken the assertion to
"registry has a value after success" — that passes even if mutation happened
before MAC verification.

## Non-goals

- MAC arithmetic / constant-time comparison in isolation belongs in the
  existing mac.test.ts unit cases — do not duplicate.
- Capability→device binding after a successful mutation belongs to item 4
  (`registry-binding.test.ts`).
- Replacement / revocation lifecycle belongs to item 5.

## Acceptance

- All rows above pass.
- Registry write spy is used by the failure cases (not just success).
- Ordering assertion is explicit (both operations observed, order asserted).
- No change to production code — the assertion must hold against existing
  `registry.ts` behaviour. If it does not, that is a **production defect**
  discovered by this work; record it in the PR body and escalate rather than
  modify `registry.ts` inside an E2 test PR.