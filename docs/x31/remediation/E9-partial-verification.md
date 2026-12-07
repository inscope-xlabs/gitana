# E9 Partial Verification Record

**Date:** 7 December 2026
**Reference Specification:** `docs/xgn/XGN_CHANNEL_QUALIFICATION_PROBES.md` (`XGN-30`), `XGN-20 §12`
**Status:** `PARTIAL_VERIFICATION` — Local phone-side qualification, runtime implementation probes (`PRB-13`..`PRB-28` local subset), and `IR-009` operator UI/binding implemented and passing; live chat-application probes (`PRB-01`..`PRB-12`) remain **unrun (`INCONCLUSIVE`)**.

---

## 1. Scope Executed and Verified

### 1.1 `ChannelQualificationService` & XGN-30 Decision Matrix (`bridge:core`)
- **Test suite:** `bridge/core/src/test/kotlin/com/inscopexlabs/gitana/gitbridge/core/session/ChannelQualificationVerificationTest.kt` (7 tests, passing).
- **Verified behaviors:**
  - **Privacy / non-disclosure:** Capability strings (`cap_<22 chars>`), raw query parameters (`?cmd=...`), and long repository content payloads are stripped/redacted in both `ProbeObservation.notes` and `ProbeObservation.measured` values and bounded to `200` characters (`+ "…"`).
  - **Offline fail-fast:** When `isOffline()` returns `true`, all submitted observations are coerced to `ProbeResult.INCONCLUSIVE`, `measured` values are cleared, `applicationTier` resolves to `ChannelTier.NONE`, `agentContentEnabled` stays `false`, and `claimDelivery(...)` fails immediately with a reject reason (`"device offline; fail-fast"`).
  - **Concurrent delivery mutual exclusion:** Across 16 concurrent worker threads racing `claimDelivery(...)` for a single capability, strictly 1 thread receives `ConcurrentDeliveryResult.Forward`, `15` receive `ConcurrentDeliveryResult.Reject`, idempotent reclaim with the winning `claimId` succeeds, and releasing with an invalid `claimId` cannot clear the active lease.
  - **XGN-30 §4 Decision Matrix:** Exhaustive test coverage across rules `A1`–`A6` (`PRB-01`/`PRB-03` missing -> `NONE`; `PRB-12 execution != "none"` -> `NONE`; `PRB-12 consumption != "none"` or `PRB-11 != PASS` -> `A`; `PRB-04`/`05`/`07`/`09 != PASS` or `prompt_count > 3` or `max_url_chars < 250` -> `B`; all passing -> `C`) and implementation combination rules `B1`–`B5` (each of `PRB-13`..`PRB-28` non-`PASS` blocks `agentContentEnabled`).
  - **Exact tuple scoping:** Records are isolated strictly by `(applicationId, plan, mode)` with thread-safe storage and immutable snapshots (`listRecords()`).

### 1.2 Phone-Side Implementation Probe Subset (`XGN-30 §3.2`)
- **Test suite:** `bridge/core/src/test/kotlin/com/inscopexlabs/gitana/gitbridge/core/session/E9ImplementationProbesVerificationTest.kt` (4 tests, passing) alongside existing E2–E8 verification suites.
- **Per-probe classification (Local Phone / Worker Test Harness):**

| Probe Range | Scope / Subject | Local Status | Notes & Cross-References |
|---|---|---|---|
| `PRB-01` .. `PRB-12` | Real chat application fetch-tool probes (Tier A/B/C qualification) | **INCONCLUSIVE (Not run)** | Requires live chat applications, real device UI/taps, and deployed relay (`G5`). All unprobed channels fail closed to `NONE`. |
| `PRB-13` | Leaked capability confinement & instant stop on revoke | **PASS (local runtime)** | Proven across `RelayNavigationAdapter` + `CapabilityRevokeListener` (`E9ImplementationProbesVerificationTest`, `CapabilityRegistryCompositionS2Test`). |
| `PRB-14` | Capability short TTL (10m) expiry & state invariance | **PASS (local runtime)** | Advancing `TestClock` by `DEFAULT_LIFETIME_MILLIS` fails closed with `LINK_EXPIRED` and leaves drafts/`seq` untouched (`CapabilityRegistryExpiryBoundaryTest`). |
| `PRB-15` | Concurrent duplicate/differing capability presentations | **PASS (local runtime)** | Differing concurrent commands forward strictly 1 and return `LINK_CONSUMED`; identical retries deduplicate single-flight (`CapabilityRegistryAtomicConsumptionTest`, `ChannelQualificationService`). |
| `PRB-16` | Bare link open & `status` read non-consumption | **PASS (local runtime)** | Bare delivery / `cmd=status` leaves capability usable and `seq` unchanged (`CapabilityRegistryBareLinkTest`). |
| `PRB-17` | Session end / revoke drops open drafts immediately | **PASS (local runtime)** | `DraftDropListener` clears draft state synchronously on session termination (`DraftCommandServiceCompositionTest`). |
| `PRB-18` | Retry cache boundedness & Worker alignment | **PARTIAL (`IR-008`)** | Phone `CapabilityRegistry` 90s byte-identical retry cache passes locally (`CapabilityRegistryRetryCacheTest`); deployed Worker hash rotation tracking remains open under `IR-008`. |
| `PRB-19` | Token non-disclosure & reuse operator alert | **PASS (local runtime)** | Secrets/capabilities absent from error answers, panel text, and audit rows; `OperatorAlertPort` raises notification (`IR-011` suspension alert resolved in E8). |
| `PRB-20` | Path traversal / out-of-grant confinement & grant change | **PASS (local runtime)** | Traversal (`../../etc/passwd`) fails closed without GitHub dispatch; plan change invalidates capabilities via `BridgeGraph` listener (`CapabilityRegistryInvalidationTest`). |
| `PRB-21` | Strict URL & percent-encoding validation | **PASS (local runtime)** | Malformed `%ZZ` rejected as `VALIDATION_FAILED` with no `seq` advance (`DraftCommandServiceParserValidationTest`). |
| `PRB-22` | Payload & URL limit enforcement (`900` chars URL / `2 KB` data / `64 KB` draft) | **PASS (local runtime)** | Oversized URLs fail closed with `PAYLOAD_TOO_LARGE` and zero state mutation (`DraftCommandServiceSequenceAndLimitsTest`). |
| `PRB-23` | Session stop cancels undispatched requests | **PASS (local runtime)** | `UndispatchedRequestCanceller` + `DraftDropListener` verified across S6/E7 composition tests. |
| `PRB-24` | Tampered preview/commit digest integrity | **PASS (local runtime)** | Wrong digest returns `VALIDATION_FAILED` cleanly and never commits (`DraftCommandServiceCommitIntegrityTest`). |
| `PRB-25` | Target branch head / file SHA check on relay write | **PARTIAL (`IR-010`)** | `DraftCommandService` SHA check passes with injected `DraftTargetStatePort`; production `BridgeGraph` does not yet wire a live GitHub SHA reader into relay drafts (`IR-010`). |
| `PRB-26` | Bounded error envelopes / adapter limits | **PARTIAL (`IR-011`)** | Worker error envelopes and phone adapter answers stay bounded (`E1`/`E2` Worker suites, `RelayNavigationAdapterTest`); long file paging and `status` renewal remain open in `IR-011`. |
| `PRB-27` | Clean offline fail-fast (`DEVICE_OFFLINE` / local probes) | **PASS (local runtime)** | `ChannelQualificationService` offline gate and Worker `DEVICE_OFFLINE` (`E1` suite) fail fast without queueing. |
| `PRB-28` | No secrets, queries, or repo content in audit/logs | **PASS (local runtime)** | Proven in `ChannelQualificationVerificationTest`, `ValidatingAuditSink`, and E3–E8 non-disclosure tests; device logcat inspection stays part of `G5`. |

### 1.3 `IR-009` Operator Screen & Session Binding (`app`)
- **UI & DI changes:**
  - Added the **Channels** tab (`SetupScreen` -> `ChannelQualificationSection`) where the operator enters `(applicationId, plan, mode)` and records `PRB-01`..`PRB-28` outcomes. All unrecorded probes default strictly to `ProbeResult.INCONCLUSIVE` (`ChannelTier.NONE`, agent writes disabled).
  - Wired `GraphSetupPort` and `GraphSessionFlowPort` to `BridgeGraph.channelQualificationService` and `BridgeGraph.bindSessionChannel(...)`.
  - Updated `SessionFlowScreen` so relay sessions display recorded qualifications and default to **None (read-only relay)**, keeping `write_file` / `create_pull_request` fail-closed unless bound to a recorded Tier C + implementation-qualified channel.
- **App tests:** `SetupChannelQualificationTest` (2 tests) and `E9ChannelQualificationAndBindingTest` (3 tests), plus updated `BridgeNavHostLaunchTest`, all passing.

---

## 2. Verification Run Summary (7 December 2026)

| Suite | Result |
|---|---|
| `npm --prefix relay/worker run typecheck && npm --prefix relay/worker test` | 14 files, 242 tests passed (`0` failures) |
| `gradle :bridge:core:test` | 52 suites, 568 tests passed (`0` failures) |
| `gradle :bridge:relay:testDebugUnitTest` | 22 suites, 176 tests passed (`0` failures) |
| `gradle :app:testDebugUnitTest` | 15 suites, 80 tests passed (`0` failures) |

---

## 3. What Remains Blocked Outside This Environment

1. **Live chat-app probes (`PRB-01`..`PRB-12`):** Executing actual HTTP GET fetches from target chat applications against a deployed Cloudflare Worker relay + real device (`XGN-30 §3.1`, `G5`). No chat application is promoted to Tier C by this partial verification run.
2. **Related open issues:** `IR-008` (Worker 90s retry window alignment), `IR-010` (relay write target branch head / file SHA check), and `IR-011` (live deployed relay & paging/renewal limits).
