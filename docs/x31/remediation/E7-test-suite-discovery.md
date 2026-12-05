# E7 Discovery — Commands and Drafts Test Suite Inventory and Plan

**Status:** Closed (all D-E7-1 through D-E7-8 verified against repository sources)

## Discovery Closed

- **D-E7-1 (Partial coverage search):** Searched `bridge/core/src/test/`, `bridge/relay/src/test/`, `bridge/contracts/src/test/`, and `app/src/test/` for `DraftCommandService` and `SessionDraft`. No E7-specific unit test suite exists in `bridge/core/src/test/` or `app/src/test/` (only E6's `NavigationPanelCommandTemplateConformanceTest` calls `DraftCommandService` for panel template conformance). All 7 E7 test files are **CREATE**.
- **D-E7-2 (Framework and location):** Reuses E3–E6 discovery: JUnit 4 (`org.junit.Test`, `org.junit.Assert.*`) + `kotlinx.coroutines.test.runTest` + `TestClock`. Core E7 suites (`Items 2–7`) live in `bridge/core/src/test/kotlin/com/inscopexlabs/gitana/gitbridge/core/session/`; `DraftCommandServiceCompositionTest` (`Item 8`) lives in `app/src/test/kotlin/com/inscopexlabs/gitana/gitbridge/di/` (Robolectric `@RunWith(AndroidJUnit4::class)`) so it inspects the real `BridgeGraph` DI root directly, alongside E9 gate and session-lifecycle assertions.
- **D-E7-3 (`DraftCommandService` surface):**
  - Constructor in `bridge/core/src/main/kotlin/com/inscopexlabs/gitana/gitbridge/core/session/DraftCommandService.kt`: `(clock: ClockPort, agentContentEnabled: (sessionId: String) -> Boolean, requiredFieldsFor: (ToolOperation) -> Set<String>, partIds: () -> String, targetStatePort: DraftTargetStatePort?, commitDispatcher: DraftCommitDispatcher?)`.
  - Defect found & fixed: default `agentContentEnabled` was `{ true }` (permissive); changed to fail-closed `{ false }`. Added `handleUrl(...)` / `parseUrlQuery(...)` with strict RFC 3986 percent-encoding, duplicate/unknown key detection, encoded & decoded UTF-8 byte limits, and 900-char URL cap.
  - Per-session state stored in `ConcurrentHashMap<String, SessionCommandState>` with per-session synchronization (`synchronized(state)`) to serialize all same-session commands without blocking distinct sessions.
- **D-E7-4 (Per-command state model):**
  - `new`, `set`, `append`, `replace`, `unset`, `commit`, `cancel`: mutate draft/request state, require `seq == nextSeq`, advance `nextSeq += 1` and `commandsAccepted += 1` only when accepted.
  - `preview`: requires `seq == nextSeq` when editable, captures digest + normalized path + branch head + file SHA, moves draft to `PREVIEWED`, leaves `nextSeq` unchanged (read-only for sequence).
  - `show`: validates `seq == nextSeq`, reads draft summary, leaves `nextSeq` unchanged.
  - `status`: ignores `seq`, reads status hint, leaves `nextSeq` unchanged.
  - Refused commands leave `nextSeq`, `commandsAccepted`, and `SessionDraft` bytes/state unchanged via pre-mutation snapshot rollback.
- **D-E7-5 (Preview → commit pipeline):**
  - `preview` captures `digest` (`SessionDraft.computeDigest`), normalized `previewPath`, `previewHeadSha`, and `previewFileSha` (via `DraftTargetStatePort` when supplied, or session grant baseline).
  - `commit` requires `PREVIEWED` state, recomputes `SessionDraft.computeDigest` over the live fields, verifies both `hash == draft.digest` and `recomputed == hash`, re-reads `DraftTargetStatePort` to refuse if branch head or file SHA moved since preview, marks `COMMITTED` + `unresolvedRequest = true`, and dispatches exact committed payload via `DraftCommitDispatcher` (no re-dispatch on retry).
- **D-E7-6 (`BridgeGraph.kt` composition):**
  - `BridgeGraph.kt` previously constructed `DraftCommandService(clock = clock)` using the permissive constructor default (`{ true }`).
  - Fixed: `BridgeGraph` now owns `channelQualificationService: ChannelQualificationService` and passes an explicit fail-closed E9 gate `{ sessionId -> isAgentContentQualified(sessionId) }` requiring `ChannelQualificationService.agentContentEnabled(...) == true` (tier C + implementation qualified).
  - `BridgeGraph` is constructible in `app` Robolectric unit tests (pattern in `BridgeGraphTransportsF1Test`).
- **D-E7-7 (Sequence and budget model):**
  - `nextSeq` starts at `1` per session; `Int.MAX_VALUE` overflow is refused fail-closed without wrap-around.
  - `MAX_COMMANDS_PER_SESSION = 512` enforced per session (persists across `commit`/`cancel` within the session); `MAX_DRAFT_BYTES = 65_536` (64 KB) and `MAX_ENCODED_DATA_PER_COMMAND = 2_048` (2 KB) measured in UTF-8 bytes; `MAX_URL_CHARS = 900`.
- **D-E7-8 (Session termination & B lifecycle reconciliation):**
  - `BridgeGraph` registers `DraftDropListener(draftCommandService)` and `UndispatchedRequestCanceller(bridgeService, serviceScope)` on `SessionService`.
  - Session revocation/expiry/suspension invokes `DraftCommandService.dropSession(sessionId)`, clearing uncommitted drafts without touching `BridgeService` committed/dispatched request tracking (which stays in `RoomRequestStore` / `OutcomeReconciler` per B lifecycle).
  - `DraftCommandService.cancel` refuses to cancel a `DraftState.COMMITTED` draft (`CommandRejection.STATE_INVALID`).
