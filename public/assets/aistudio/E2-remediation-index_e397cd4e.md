# E2 Remediation Index — Capability Routing

**Parent plan:** `Phase_E_Standard_1_Remediation_Plan.md` §7
**Scope:** E2 only. Other E-packages have their own indexes.
**Status of this index:** Ready to drive E2 work. None of the outputs below
have been merged or run.

## Outputs in this package

| # | Output | Kind | Target file | Owner action |
|---|---|---|---|---|
| 1 | MAC before registry mutation | **ENHANCE** | `relay/worker/test/mac.test.ts` | Add tests listed in `E2-enhance-mac-before-registry-mutation.md` |
| 2 | Expiry boundary | **ENHANCE** | `relay/worker/test/navigation.test.ts` | Add tests listed in `E2-enhance-expiry-boundary.md` |
| 3 | Malformed records fail closed | **ENHANCE** | `relay/worker/test/navigation.test.ts` | Add tests listed in `E2-enhance-malformed-records.md` |
| 4 | Capability→device binding | **CREATE** | `relay/worker/test/registry-binding.test.ts` | Implement bodies in scaffold |
| 5 | Replacement / revocation lifecycle | **CREATE** | `relay/worker/test/registry-lifecycle.test.ts` | Implement bodies; fake timers |
| 6 | No device contact on invalid | **CREATE** | `relay/worker/test/registry-no-device-contact.test.ts` | Implement bodies; build DO spy helper first |
| 7 | Rate / abuse limits | **CREATE** | `relay/worker/test/registry-rate-limit.test.ts` | Implement bodies; confirm per-bucket model |
| 8 | KV read/write failures | **CREATE** | `relay/worker/test/registry-kv-failure.test.ts` | Implement bodies; build KV fault-injection helper |

**Enhancement docs (1, 2, 3):** 3
**New scaffolds (4, 5, 6, 7, 8):** 5
**Total:** 8

## Discovery tasks (do before writing bodies)

These are not test files — they are read/decide tasks that block the tests:

1. **Locate existing registry coverage.** Plan §3 lists only
   `form.test.ts`, `mac.test.ts`, `navigation.test.ts`. No dedicated
   `registry.test.ts` is visible. Determine where registry parse/validate/
   expiry tests actually live. If they are inline in `navigation.test.ts` or
   `mac.test.ts`, the three ENHANCE docs target those files. If a registry
   test file exists elsewhere, move the enhancements there.
2. **Confirm the expiry comparison operator** in `registry.ts` — `>` or
   `>=` — before writing the "exactly at expiry" boundary case.
3. **Confirm the rate-limit key model** — per-device, per-IP, or both — before
   writing rate-limit tests.
4. **Confirm the KV binding name** (`env.KV` or otherwise) and whether the
   fail-injection helper can mock it inside `@cloudflare/vitest-pool-workers`.
5. **Confirm whether `mac.test.ts` has any integration scaffolding.** If it
   is unit-only, promote item 1 to a new file `registry-auth.test.ts` as noted
   in Output 1.

## Execution order

1. **Discovery tasks** above — no tests until they are recorded.
2. **Items 2 + 3** (expiry + malformed) — likely collocated; do together.
3. **Item 1** (MAC before mutation) — needs the registry write spy helper.
4. **Item 6** (no device contact) — needs the DO spy helper; broader than
   item 1's spy.
5. **Item 4** (binding) — uses the DO spy helper.
6. **Item 5** (lifecycle) — uses fake timers + DO spy helper.
7. **Item 7** (rate limits) — needs per-bucket model confirmed and fake
   timers.
8. **Item 8** (KV failure) — needs KV fault-injection helper; last because
   it wraps everything else.

## Cross-cutting production-code prerequisites (not test files)

- **Shared DO spy helper** — `relay/worker/test/helpers.ts`. Used by items 1,
  4, 6. Build once.
- **Shared registry write spy helper** — same file. Used by item 1.
- **Fake-timer convention** — establish `vi.useFakeTimers()` and
  `vi.setSystemTime(...)` helper for boundary tests; used by items 2, 5, 7.
- **KV fault-injection helper** — same file. Used by item 8.
- **No production-code changes are permitted in this PR.** If a test fails
  because production behaviour is wrong, that is a discovered defect —
  record it in the E2 evidence bundle and escalate. E2 test PRs must not
  modify `registry.ts`.

## Known gaps to record in the E2 evidence bundle

- Location of existing registry tests is not confirmed (plan §3 does not
  enumerate a `registry.test.ts`).
- Expiry comparison operator (`>` vs `>=`) in `registry.ts` not confirmed.
- Rate-limit key model (per-device / per-IP / both) not confirmed.
- KV binding name and fail-injection mechanism not confirmed against
  `vitest.config.ts` and `wrangler.toml`.
- Harness assumption (pool-workers) not confirmed.
- All 8 outputs are **specs or scaffolds — none have been run.**
  "Written" is not "passing"; the E2 exit criteria below are unaffected.

## E2 exit criteria (unchanged from parent plan §7)

- [ ] Registry lifecycle / error behaviour is tested
- [ ] Relay routes only by validated hash / device binding
- [ ] Invalid capabilities are refused without device contact
- [ ] All eight items above evidenced with passing tests
- [ ] **Standard 2 gate for E2 is separately closed before G1/G2** — this
      Standard 1 index does not close it; Standard 2 evidence is a distinct
      acceptance step recorded in `merged-plan.md`
- [ ] Exact CI evidence recorded against a commit SHA

## What this index does not do

- It does not authorise code changes to `registry.ts`, `index.ts`, or any
  Worker source. Only test files change.
- It does not include E1 or E3–E9 outputs.
- It does not close the E2 Standard 2 gate — that is a separate milestone.
- It does not promote any E2 status. E2 remains
  `STANDARD_1_IMPLEMENTED — ACCEPTANCE_PENDING` until the exit criteria above
  are evidenced.