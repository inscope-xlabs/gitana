# Issues Register

Open issues across the whole of [`merged-plan.md`](merged-plan.md), in every phase. The plan says what is to be built;
this register records what is known to be missing, deviating or unfinished.

## How to use it

- Add one row to the summary and one entry below it. IDs are `IR-nnn`, in order, and are never reused.
- **Type:** `Deviation` (differs from the specification), `Defect` (behaves wrongly) or `Outstanding work`.
- **Status:** `Open`, `Accepted` (the owner has accepted it for now) or `Closed`.
- Close an entry only when its closing condition is met; record the date and the pull request, and keep the entry.
- A **proposed path** is not a decision. Anything that needs the owner is listed under **Decision needed**.

## Summary

| ID | Issue | Phase | Type | Status | Raised |
|---|---|---|---|---|---|
| [IR-001](#ir-001-open-tcp-connections-are-not-capped) | Open TCP connections are not capped | D1 | Deviation | Accepted | 4 December 2026 |
| [IR-002](#ir-002-the-local-rate-limit-is-one-bucket-for-all-callers) | The local rate limit is one bucket for all callers | D1, D2, B10 | Deviation | Open | 4 December 2026 |
| [IR-003](#ir-003-standard-2-for-phase-d-is-not-started) | Standard 2 for Phase D is not started | D1 to D3 | Outstanding work | Open | 4 December 2026 |
| [IR-004](#ir-004-s5-is-not-yet-tested-through-either-transport-end-to-end) | S5 is not yet tested through either transport end to end | S5, D3, F1 | Outstanding work | Open | 4 December 2026 |

## Entries

### IR-001: Open TCP connections are not capped

- **Requirement:** `RTB-20` (the local listener enforces connection limits); test `RTB-T03`.
- **Current state:** concurrent HTTP requests are capped at 8 (`DV-RTB-LOCAL-HTTP-CONCURRENCY`). The Ktor CIO engine
  offers no maximum connection count, so open TCP connections are not capped.
- **Accepted by:** the owner's answer A to Q31 in
  [`owner-decisions-2026-11-28.md`](owner-decisions-2026-11-28.md); recorded as a partial deviation in specification
  §5.1 (`RTB-D25`).
- **Impact:** a process on the device can hold connections open without being limited by the request cap.
- **Proposed path:** Q31 option B, replace or wrap the server so that connections are capped, before the work leaves the
  proof-of-concept stage. First step: a short comparison of wrapping the listener with changing the engine.
- **Decision needed:** when to take option B, and approval for any new dependency it brings.
- **Closes when:** a connection limit has a value in Appendix D, is enforced and tested, and the deviation is removed
  from the specification.

### IR-002: The local rate limit is one bucket for all callers

- **Requirement:** `DV-RTB-RATE-LOCAL`: 30 requests per minute **per principal**, with a modest global ceiling of the
  same order. `local-transport.v1.json` also says per principal.
- **Current state:** `LocalServer.kt` uses a single `LocalRateLimiter`, so all callers share 30 requests per minute.
- **Impact:** one caller can use up the allowance of every other. The unauthenticated health route draws from the same
  bucket (the limit is applied after authentication, to exempt paths too), so any local process that can reach the
  listener can cause the authenticated agent to receive `429` without holding a credential.
- **Proposed path:** key buckets by the authenticated session (`RequestGuard.owner`), keep a separate global ceiling,
  stop health requests drawing from an agent's allowance (while still limiting them), and discard a session's bucket
  when the session ends. Tests: two principals are limited independently; health traffic does not starve an agent; the
  global ceiling still applies.
- **Decision needed:** the value of the global ceiling (the specification gives no number) and the limit for health
  requests.
- **Closes when:** the behaviour above is implemented and tested.

### IR-003: Standard 2 for Phase D is not started

- **Requirement:** Standard 2, Stages 4 and 5 of [`Coding Standards.md`](../Coding%20Standards.md). The plan's work
  order calls for Standard 2 for Phases B, C and D.
- **Current state:** D1 to D3 are recorded at Standard 1. They have tests, but no Standard 2 pass has been made.
- **Impact:** coroutine and lifecycle behaviour (listener start and stop, request cancellation and timeouts) and the
  testability of the Phase D files have not been assessed against the standard.
- **Proposed path:** two passes, one stage each, as the stage-gate rules require: Stage 4 for D1 to D3, then Stage 5.
  Doing IR-002 first avoids assessing a rate limiter that is about to change. Stage 4 starts from the D1 to D3
  Standard 1 audit merged in [pull request #54](https://github.com/inscope-xlabs/gitana/pull/54).
- **Decision needed:** how to schedule these passes against the Phase S Standard 2 priority the owner set on
  4 December 2026. The plan's implementation order lists Phase D before Phase S.
- **Closes when:** D1, D2 and D3 are recorded in the plan as Standard 2 complete with CI green.

### IR-004: S5 is not yet tested through either transport end to end

- **Requirement:** plan task S5: one test per rule on both paths, with the same gate on the Phase D local routes.
- **Current state:** the rule and lifecycle tests run the real gate and bridge service with the local and relay channels.
  The local HTTP route tests use `FakeAgentAuthenticator`, so no test sends an HTTP request through the real gate. No
  code consumes relay request frames yet, so there is no relay route to test.
- **Impact:** a wiring mistake between a transport and the gate would not be caught by the S5 tests.
- **Proposed path:** first, a `bridge:local` test that builds a real session and calls the routes with its bearer,
  covering a permitted read, an out-of-scope request and a revoked session. It can be done now. Then, when relay
  request handling is wired, run the same cases through it.
- **Decision needed:** none.
- **Closes when:** both transports have end-to-end tests against the real gate.
