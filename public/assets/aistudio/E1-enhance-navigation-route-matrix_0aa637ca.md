# E1 Enhancement — Full Public Route Matrix and Error-Shape Coverage

**Target file:** `relay/worker/test/navigation.test.ts`
**Plan reference:** §6 "Deficiencies and verification required" item 1; §6 "Required tests" bullet 1.

## Current coverage (per plan §3 and §6)

`navigation.test.ts` currently exercises:

- `GET /health` liveness
- Unknown routes
- Method refusal (partial)
- Missing / unknown capability
- Missing / unknown device credential
- One connected navigation round trip (happy path)

This is a "small acceptance slice", not the full matrix required for Standard 1.

## What is missing

1. **Per-route status matrix.** Every declared route must be exercised for its full method set:
   - `GET /health`
   - `POST` (or whatever method) device-connect upgrade — including `GET`/`PUT`/`DELETE` refusals
   - `POST /navigate` — including `GET`/`PUT`/`DELETE` refusals and `OPTIONS`
2. **Exact status codes.** Each failure must assert the specific status (400, 401, 403, 404, 405, 413, 429, 503 — per `errors.ts`) not just "not 200".
3. **Exact error body shape.** Assert against the canonical error schema referenced in `relay/worker/src/errors.ts` — field names, no extraneous fields, stable shape across failure classes.
4. **Method-not-allowed headers.** Assert `Allow:` header contents where the contract requires them.
5. **Content-Type.** Assert `application/json` on all JSON responses and that non-JSON responses (if any) are consistent.
6. **No "success on wrong method" drift.** Method refusal must not fall through to a handler.

## Required enhancements

| Test name (proposed) | Route | Assertions |
|---|---|---|
| `health: GET returns 200 JSON` | `/health` | status 200, `content-type: application/json`, body shape |
| `health: POST returns 405 with Allow` | `/health` | status 405, `Allow: GET` |
| `device-connect: GET returns 405` | device route | status 405, `Allow` present |
| `device-connect: PUT/DELETE return 405` | device route | status 405 |
| `navigate: GET/PUT/DELETE return 405` | `/navigate` | status 405 |
| `navigate: OPTIONS behaviour matches contract` | `/navigate` | exact status per spec |
| `unknown route returns 404 with canonical error` | any | status 404 + schema |
| `failure responses carry exact status code` | each | status ∈ {400,401,403,404,405,413,429,503} per class |
| `failure responses match canonical error shape` | each | snapshot against `errors.ts` schema |
| `no method fall-through` | each | handler not invoked for wrong method (spy on handler if exposed) |

## Acceptance

- All rows above pass in Vitest.
- New cases appear in the CI report under `navigation.test.ts`.
- No regression of existing passing cases.
- Worker typecheck (`tsc --noEmit`) still clean.

## Notes / cautions

- Do **not** duplicate assertions that belong in `form.test.ts` (item 6) or `response-shape.test.ts` (item 7). This file owns **route × method × status**; those own **field-level validation** and **header/error-shape specifics** respectively.
- If any of these rows requires exposing a handler for spying, prefer an integration-level assertion (response shape) over refactoring production code.