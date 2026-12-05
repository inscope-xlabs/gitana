# E6 Discovery — Surface Map and Pairing Test Suite Inventory and Plan

**Status:** Closed (all D-E6-1 through D-E6-8 verified against repository sources)

## Discovery Closed

- **D-E6-1 (Partial coverage search):** Searched `bridge/core/src/test/`, `bridge/relay/src/test/`, and `app/src/test/` for `NavigationPanelBuilder`, `pairingChallenge`, `AWAITING_PIN`, and five-block panel assertions. No E6-specific test file exists in `bridge/core/src/test/`; UI wiring tests exist in `app/.../SessionFlowViewModelTest.kt` and `RelayLocalTransportIsolationTest.kt` (left intact). All 7 E6 test files are **CREATE**.
- **D-E6-2 (Framework and location):** `bridge/core` uses JUnit 4 (`org.junit.Test`, `org.junit.Assert.*`) with `kotlinx.coroutines.test.runTest` and `TestClock`. Target directory: `bridge/core/src/test/kotlin/com/inscopexlabs/gitana/gitbridge/core/session/`. Test names avoid colons (`:`) for DEX compatibility.
- **D-E6-3 (Phone-side session record surface):**
  - `SessionRecord` in `bridge/core/src/main/kotlin/com/inscopexlabs/gitana/gitbridge/core/session/SessionRepository.kt`.
  - Challenge stored in `private val challenge: String?` exposed via read-only getter `val pairingChallenge: String?`; `Session` carries no credential or challenge; `SessionRecord.toString()` emits only `id` and `state`.
  - Operator accessor: `SessionService.pairingChallengeForOperator(sessionId)` (only while `AWAITING_PIN` and unexpired).
  - Cleared on `confirmPairing`, expiry, end (`complete`/`revoke`), and max-attempt invalidation.
- **D-E6-4 (Challenge generation and format):**
  - `SessionService.newPairingChallenge()` uses `java.security.SecureRandom.nextInt(1_000_000).toString().padStart(6, '0')` (6 decimal digits, leading zeros preserved, ~19.9 bits entropy), generated at `open(...)` credential issuance when transitioning to `SessionState.AWAITING_PIN`.
  - Constructor seam `challengeRandom: SecureRandom = SecureRandom()` added to `SessionService` for deterministic `SecureRandom` testing.
- **D-E6-5 (Challenge expiry contract):**
  - TTL: `SessionService.DEFAULT_PAIRING_CHALLENGE_TTL_MILLIS = 300_000L` (5 minutes), bounded by `session.expiresAtMillis`.
  - Expiry boundary: `now >= challengeExpiresAtMillis || now < session.createdAtMillis` (consistent with `SessionService.isExpired`, `>=` operator expires at exact boundary).
  - Expiry action: transitions `AWAITING_PIN -> EXPIRED`, clears `pairingChallenge = null` and `credentialExpiresAtMillis = 0`, notifies `endListeners` and `pairingAlertListeners`; `pairingChallengeForOperator` returns `null`.
  - Clock seam: `ClockPort` (`TestClock` in tests) injected into `SessionService` and optionally into `NavigationPanelBuilder`.
- **D-E6-6 (Retry/guess limits and invalidation):**
  - Max attempts: `SessionService.DEFAULT_MAX_PAIRING_ATTEMPTS = 5` per challenge (`challengeAttemptsUsed` on `SessionRecord`), checked in `confirmPairing(sessionId, candidateChallenge)`.
  - Wrong guesses do not extend `challengeExpiresAtMillis` or `session.expiresAtMillis`.
  - At `Nth` wrong guess: challenge is invalidated (`pairingChallenge = null`, `challengeInvalidated = true`), state transitions `AWAITING_PIN -> SUSPENDED`, `PairingAlert` notifies the operator, and `Refused(ErrorCode.SESSION_SUSPENDED, ...)` is returned with a generic message.
  - Recovery: `SessionService.reissuePairingChallenge(sessionId)` issues a fresh challenge with reset `challengeAttemptsUsed = 0`.
- **D-E6-7 (No-op six-digit detection block):**
  - Located in `NavigationPanelBuilder.kt` lines 124–128 (`if (panel.contains(Regex("\\b\\d{6}\\b")) && resolved == SurfaceNode.LOCKED) { // comment only }`).
  - Replaced with real non-disclosure rejection (`PanelBuildResult.Rejected(..., PanelBuildRejection.INVALID_STATE)`) across all `SurfaceNode`s and all dynamic/template fields without echoing the challenge value and without false-positiving non-challenge 6-digit numbers or commit SHA hex fragments.
- **D-E6-8 (State machine and command template parser):**
  - `SessionState`: `CREATED`, `AWAITING_PIN`, `ACTIVE`, `SUSPENDED`, `COMPLETED(terminal=true)`, `EXPIRED(terminal=true)`, `REVOKED(terminal=true)`.
  - `SurfaceNode`: `LOCKED`, `HUB`, `DRAFT`, `PREVIEW`, `APPROVAL`, `RESULT`, `WAIT`.
  - Parser: `DraftCommandService.handle(...)` in `bridge/core/src/main/kotlin/com/inscopexlabs/gitana/gitbridge/core/session/DraftCommandService.kt` (commands: `new`, `set`, `append`, `replace`, `unset`, `preview`, `show`, `commit`, `cancel`, `status`), matching `RelayEnvelopeMapper.NAV_COMMANDS`.
