# E1 Remediation Index — Worker Service

**Parent plan:** `Phase_E_Standard_1_Remediation_Plan.md` §6
**Scope:** E1 only. Other E-packages have their own indexes.
**Status of this index:** Ready to drive E1 work. None of the outputs below
have been merged or run.

## Outputs in this package

| # | Output | Kind | Target file | Owner action |
|---|---|---|---|---|
| 1 | Full public route matrix | **ENHANCE** | `relay/worker/test/navigation.test.ts` | Add tests listed in `E1-enhance-navigation-route-matrix.md` |
| 2 | DO lifecycle / frame failure matrix | **CREATE** | `relay/worker/test/durable-object-lifecycle.test.ts` | Implement bodies in scaffold |
| 3 | DO timeout | **CREATE** | `relay/worker/test/durable-object-timeout.test.ts` | Implement bodies; wire fake timers |
| 4 | WebSocket hibernation / eviction | **CREATE** | `relay/worker/test/websocket-hibernation.test.ts` | Confirm harness mechanism, then implement |
| 5 | Device authentication failure matrix | **ENHANCE** | `relay/worker/test/navigation.test.ts` | Add tests listed in `E1-enhance-navigation-device-auth.md` |
| 6 | Form validation edge cases | **ENHANCE** | `relay/worker/test/form.test.ts` | Add tests listed in `E1-enhance-form-validation.md` |
| 7 | Failure response shape / no-store / no leak | **CREATE** | `relay/worker/test/response-shape.test.ts` | Implement bodies |
| 8 | Privacy — no log / no persistence | **CREATE** | `relay/worker/test/privacy.test.ts` | Introduce logger seam in `src/`, then implement bodies |

**Enhancement docs (1, 5, 6):** 3
**New scaffolds (2, 3, 4, 7, 8):** 5
**Total:** 8

## Execution order

1. **Prerequisite (§E1 current-evidence gap):** confirm the test harness in
   `relay/worker/test/` (pool-workers vs `unstable_dev`). All scaffolds assume
   pool-workers; if different, rewrite imports only.
2. **Item 6** (form) — standalone, no dependencies.
3. **Item 1** (route matrix) — standalone; complements item 6.
4. **Item 5** (device auth) — needs a single DO-spy wrapper for the "no device
   contact" assertions; add once, reused by item 2.
5. **Item 7** (response shape) — needs the same error schema from `src/errors.ts`.
6. **Item 2** (DO lifecycle) — needs item 5's device-connect helper.
7. **Item 3** (DO timeout) — needs fake timer convention established here.
8. **Item 4** (hibernation) — needs DO eviction mechanism confirmed.
9. **Item 8** (privacy) — **blocked** until an injectable log sink exists in
   `src/`. Flag this in the E1 evidence bundle; do not weaken the test to grep
   `console`.

## Cross-cutting production-code prerequisites (not test files)

These are E1 **implementation** items the tests will force:

- **`src/logger.ts`** (new) — injectable log sink; required by item 8.
- **`src/limits.ts`** — export the delivery timeout constant; required by
  item 3's "test timeout == production timeout" guard.
- **DO device-connect helper** — extracted into `test/helpers.ts`; required by
  items 2, 4, 5.
- **Error schema** — `src/errors.ts` must remain the single source of truth;
  items 1 and 7 assert against it, not against a copy.

## Known gaps to record in the E1 evidence bundle

- Harness assumption (pool-workers) not yet confirmed against `vitest.config.ts`.
- DO eviction mechanism for hibernation testing not yet confirmed.
- Logger seam does not yet exist; item 8 is blocked until added.
- Timeout constant location not yet confirmed; item 3 guard depends on it.
- All 8 outputs are **scaffolds or enhancement specs — none have been run.**
  "Written" is not "passing"; the E1 exit criteria in the parent plan
  (typecheck + Vitest pass + CI evidence) are unaffected.

## E1 exit criteria (unchanged from parent plan §6)

- [ ] Worker typecheck clean
- [ ] Vitest green across `navigation.test.ts`, `form.test.ts`,
      `durable-object-lifecycle.test.ts`, `durable-object-timeout.test.ts`,
      `websocket-hibernation.test.ts`, `response-shape.test.ts`,
      `privacy.test.ts`
- [ ] Route × method × status matrix covered
- [ ] DO timeout / reconnect deterministic under fake timers
- [ ] No content / query / credential persistence proven by test
- [ ] Exact CI evidence recorded against a commit SHA

## What this index does not do

- It does not authorise code changes.
- It does not include E2–E9 outputs.
- It does not promote any E1 status. E1 remains
  `STANDARD_1_IMPLEMENTED — ACCEPTANCE_PENDING` until the exit criteria above
  are evidenced.