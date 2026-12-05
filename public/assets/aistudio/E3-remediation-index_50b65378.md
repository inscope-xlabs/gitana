# E3 Remediation Index — Android Client and Connection

**Parent plan:** `Phase_E_Standard_1_Remediation_Plan.md` §8
**Scope:** E3 only. Other E-packages have their own indexes.
**Status of this index:** Ready to drive E3 work. None of the outputs below
have been merged or run.

## Outputs in this package

| # | Output | Kind | Target test file | Primary source file(s) exercised | Owner action |
|---|---|---|---|---|---|
| 1 | WSS handshake + session_hello | **CREATE** | `bridge/relay/src/test/kotlin/.../RelayClientTest.kt` | `RelayClient.kt` | Implement bodies; build `withMockRelay` helper |
| 2 | Handshake failure matrix | **CREATE** | `.../RelayClientHandshakeFailureTest.kt` | `RelayClient.kt` | Implement bodies; extend `withMockRelay` |
| 3 | Credential class separation | **CREATE** | `.../RelayCredentialSeparationTest.kt` | `RelayConfig.kt`, `RelaySessionCredentialIssuer.kt` | Implement bodies; build `fakeRelayConfig` helper |
| 4 | Reconnect + backoff bounds | **CREATE** | `.../RelayConnectionManagerReconnectTest.kt` | `RelayConnectionManager.kt` | Implement bodies; use virtual time |
| 5 | Cancellation / stale socket / no dup | **CREATE** | `.../RelayConnectionManagerConcurrencyTest.kt` | `RelayConnectionManager.kt` | Implement bodies |
| 6 | Disabled / unprovisioned no network | **CREATE** | `.../RelayDisabledModeTest.kt` | `RelayConnectionManager.kt`, `RelayConfig.kt` | Implement bodies |
| 7 | MAC key derivation parity | **CREATE** | `.../RelayMacKeyDerivationTest.kt` | `RelayClient.kt` vs `relay/worker/src/mac.ts` | Capture worker vectors first, then implement |
| 8 | Local transport isolation (graph) | **CREATE** | `.../RelayLocalTransportIsolationTest.kt` | `BridgeGraph.kt` composition | Implement bodies; may need `TestApplication` support |

**Enhancement docs:** 0
**New scaffolds:** 8
**Total:** 8

## Why all CREATE (unlike E1 and E2)

Plan §3 states: *"only `RelayFrameLimitsB10Test` was visible in the inspected
relay module test tree."* That test covers frame-limit arithmetic and does
not exercise any E3 concern. There is no existing suite to enhance — E3 is
greenfield Kotlin test work.

## Discovery tasks (block implementation)

These are read/decide tasks. Do not write test bodies until each is closed
and recorded in the E3 evidence bundle.

1. **Confirm test framework versions.** JUnit 5? JUnit 4? `kotlin.test`?
   `kotlinx-coroutines-test` version? AssertJ vs `kotlin.test` assertions?
   MockK vs Mockito-Kotlin vs hand-rolled fakes? Read
   `bridge/relay/build.gradle.kts` (or equivalent) and `gradle/libs.versions.toml`.
2. **Confirm OkHttp 5.4.0 MockWebServer package.** OkHttp 5 renamed
   `okhttp3.mockwebserver.MockWebServer` → `mockwebserver3.MockWebServer` for
   the new API, while keeping `okhttp3.mockwebserver` deprecated. Which is
   on the classpath? This decides the import in items 1, 2, 4, 6.
3. **Locate the Kotlin test tree path.** Derive the exact
   `src/test/kotlin/...` path from the first line of `RelayClient.kt` — do
   not invent.
4. **Confirm `RelayConfig` shape.** Does it have a `disabled` flag? A
   `provisioned` predicate? A missing-URL representation? Item 6's assertions
   depend on the exact surface.
5. **Confirm `RelaySessionCredentialIssuer` scope surface.** Is it a separate
   class or embedded in `RelayConfig`? Item 3's "issues only relay-scope
   credentials" assertion depends on the real return type.
6. **Locate the MAC key derivation on both sides.**
   `relay/worker/src/mac.ts` and the corresponding Kotlin function in
   `RelayClient.kt` (or a helper). The worker function must be recorded as a
   test vector — item 7 is worthless without it.
7. **Confirm `BridgeGraph.kt` location and testability.** Can the graph be
   constructed in a JUnit test, or does it require `TestApplication`/Robolectric?
   Item 8 depends on this.
8. **Confirm coroutine dispatcher injection.** Does `RelayConnectionManager`
   accept a dispatcher for tests, or is one provided by a framework? Item 4's
   virtual-time tests require this.

## Execution order

1. **Discovery tasks 1–8** above. No test bodies until all eight are closed.
2. **Item 3** (credential separation) — smallest surface, unblocks the
   distinction between classes.
3. **Item 7** (MAC key parity) — needs worker vectors captured; done early
   because it constrains handshake behaviour in items 1, 2.
4. **Item 1** (WSS handshake) — first MockWebServer user; builds `withMockRelay`.
5. **Item 2** (handshake failures) — reuses `withMockRelay`.
6. **Item 6** (disabled mode) — builds `newManagerUnderTest`, simplest
   connection-manager test.
7. **Item 4** (reconnect/backoff) — builds virtual-time helper, escalates
   manager test complexity.
8. **Item 5** (concurrency) — highest concurrency complexity; done after 4
   because it depends on manager lifecycle.
9. **Item 8** (graph isolation) — depends on all upstream pieces; done last
   because it needs the whole composition.

## Cross-cutting production-code prerequisites

No production code may change in E3 test PRs. If a test fails, escalate as
a discovered defect. However, the following helpers must be **created in
`bridge/relay/src/test/kotlin/.../relayTestHelpers.kt`** (or per-file if the
project prefers):

- `withMockRelay(...)` — MockWebServer WSS harness (items 1, 2, 4, 6)
- `newClientUnderTest(...)` — RelayClient with fakes (items 1, 2)
- `newManagerUnderTest(...)` — RelayConnectionManager with virtual time (items 4, 5, 6)
- `fakeRelayConfig(...)` — RelayConfig with controlled credential fields (items 3, 6)
- `capturingLogger()` — asserts no secrets leak (every file's `privacy:` tests)
- `graphWithFailingRelay(FailureMode)` — BridgeGraph composition (item 8 only)

## Known gaps to record in the E3 evidence bundle

- Test framework versions not confirmed.
- OkHttp 5.4.0 MockWebServer package (`okhttp3.mockwebserver` vs
  `mockwebserver3`) not confirmed.
- Exact Kotlin test tree path not confirmed.
- `RelayConfig` disabled/provisioned surface not confirmed.
- `RelaySessionCredentialIssuer` scope surface not confirmed.
- MAC derivation not yet captured as worker test vectors.
- `BridgeGraph.kt` testability (Robolectric / TestApplication / plain JUnit)
  not confirmed.
- `RelayConnectionManager` dispatcher injection not confirmed.
- **All 8 outputs are scaffolds — none have been run.** "Written" is not
  "passing."

## E3 exit criteria (unchanged from parent plan §8)

- [ ] Client/connection tests pass
- [ ] Handshake and credential separation proven
- [ ] Relay failure does not affect local operation (graph-level assertion
      present and green)
- [ ] Disabled relay performs no network operation (zero socket, zero DNS,
      zero credential issue)
- [ ] MAC key derivation parity pinned to a captured worker vector
- [ ] No secrets in exceptions, logs, or UI status
- [ ] Evidence recorded against the exact commit SHA

## What this index does not do

- It does not authorise code changes to `RelayClient.kt`,
  `RelayConnectionManager.kt`, `RelayConfig.kt`, `RelaySessionCredentialIssuer.kt`,
  or `BridgeGraph.kt`. Only test files are created.
- It does not include E1, E2, or E4–E9 outputs.
- It does not promote any E3 status. E3 remains
  `STANDARD_1_IMPLEMENTED — ACCEPTANCE_PENDING` until the exit criteria above
  are evidenced.
- It does not close E3's Standard 2 gate — E3 does not have one in the parent
  plan (only E2 and E8 do).