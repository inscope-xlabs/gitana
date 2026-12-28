# Android Kotlin Code-Level Standards

Agentic instruction: given a Kotlin Android file, classify it against the three standards below and complete **all stages of the requested standard**, in order, unless the instructions limit the scope or a required stop applies. A standard is not met until every stage inside it is complete. Do not skip standards.

## Scope and stopping

- **Requested standard:** complete every unmet stage up to the end of that standard, including unmet stages of earlier standards. If none is requested, use the standard of the first unmet stage.
- **Scoped instructions** (a named stage, mode, file section or task) take precedence. Do only that scope.
- **Do not stop between stages** to report or ask to continue. Re-classify after each stage and carry on.
- **Required stops:** an explicit instruction to stop; a mandatory approval, authorization or security gate; a decision only the owner can make; or a missing capability that prevents any further valid work.
- **Unavailable execution is not by itself a stop.** Continue authoring later stages, mark them *authored, unverified*, and record the handoff. Never report them as met.

## Classes and modes

Class describes operational access, not competence. See `docs/agent-classes-and-routes.md`.

| Mode | Work | Class C (diff patch & text output) | Class B (opens HTTPS GET links) | Class A (shell, Git, curl) |
|---|---|---|---|---|
| **Author** | Analysis, designs, source, patches, tests, documentation | Yes | Yes | Yes |
| **Research** | Fetch and cite technical evidence | No | Yes | Yes |
| **Execute** | Apply changes, build, run tests and checks | No | No | Yes |

- **Class C output** is a diff patch or text. Class C cannot apply or run either one.
- **Use a mode name to set or report scope**, for example "Stage 3, Research only". A mode limits the work; it grants no capability or permission.
- Label each contribution with its mode. Author output is a proposal, not execution evidence.
- An agent whose actual capabilities or authorization differ from its class MUST declare that before work, along with its limitations and handoff needs.

---

## Multi-class participation

Order is **C → B → A**. Each class takes every stage in scope as far as its modes allow, then hands off. The next class reviews stage by stage, fills gaps and corrects deficiencies, without redoing valid work. Absent classes are skipped. The last participating class consolidates.

| Stage | Class C | Class B | Class A |
|---|---|---|---|
| 1 Happy path | Initial logic and gaps | Evidence, improvements | Materialize; run primary path |
| 2 State and data | State/data models, integration | API/framework evidence | Integrate; run checks |
| 3 Errors and edges | Edge cases, handling, tests | Technical evidence, fixes | Apply; run tests |
| 4 Async and lifecycle | Risks, fixes, tests | Concurrency evidence | Apply; run lifecycle checks |
| 5 Tests | Tests, fixtures, coverage | Testing references, reports | Apply; run tests |
| 6 Polish | Docs, accessibility, localization | Convention evidence | Apply; run lint |
| 7 Production | Review, threats, checklists | Release/security evidence | Build; collect CI evidence |

---

## Standard 1: Functional Correctness
*The file does what it is supposed to do under real conditions: correct data flow, all states handled, failures covered.*

### Stage 1 — Happy-Path Logic
- Core behavior implemented with hard-coded or dummy data (`listOf(...)`, fake delays).
- No repository injection; no error handling; UI renders only the success path.
- `TODO()` permitted only for not-yet-reached subtasks.

### Stage 2 — State and Data Wired
- Real data source connected via a Repository (interface + implementation, Hilt/Koin injected).
- UI state exposed from ViewModel as `StateFlow<T>` (Compose) or `LiveData` (View system), using a sealed UI state type: `Loading | Success | Error | Empty`.
- State collected with `collectAsStateWithLifecycle` or `repeatOnLifecycle(Lifecycle.State.STARTED)`; never `observeForever`.
- User actions dispatched through ViewModel functions, not mutated in the UI layer.
- Loading and empty states rendered, even if crudely.

### Stage 3 — Error and Edge-Case Handling
- All failure modes handled: network errors, HTTP error codes, empty/null results, malformed input, missing runtime permissions.
- `try/catch` around suspend calls in the ViewModel (or a `Result`/`Either` wrapper); never crash on `HttpException` or `IOException`.
- User-visible feedback for every failure: Snackbar/toast or inline error state, with retry where applicable.
- Edge cases covered: empty lists, pagination end, stale/invalid IDs, process death (`SavedStateHandle` for nav args).

---

## Standard 2: Structural Quality
*The file is built to last: proper lifecycle and coroutine discipline, injected dependencies, testable design, and actual test coverage.*

### Stage 4 — Async and Lifecycle Correctness
- All coroutines launched in ViewModel `viewModelScope`; no `GlobalScope`, no `runBlocking` on the main thread.
- Flows collected with `WhileSubscribed(5_000)` / lifecycle-aware collectors; UI survives configuration change without unintended refetching.
- Long-running work moved to `WorkManager`; `SavedStateHandle` for process death.
- No leaks: no Activity/View references held in ViewModel; no `lifecycleScope` misuse for app-scoped work.
- Cancellation: in-flight requests cancelled on screen exit; debounce applied to search/text inputs.

### Stage 5 — Testability and Tests
- Constructor injection throughout; no `Application.appContext` globals, no static singletons.
- Interfaces for data sources; ViewModel testable with a fake repository, no Robolectric required for logic.
- Unit tests: ViewModel state transitions, repository mapping (success + failure), util/extension functions.
- UI tests: Compose `createComposeRule` or Espresso for critical flows.
- Dispatchers injected (`@Dispatcher(IO)` qualifiers); `runTest` + `UnconfinedTestDispatcher` in tests.
- No `TODO()` remaining; all tests green.

---

## Standard 3: Maintainability and Hardening
*The file is safe to ship and easy to live with: documentation, lint-clean, observability, no debug code, conventions followed.*

### Stage 6 — Polish
- KDoc on public classes/functions; parameters and thrown exceptions documented.
- Lint and ktlint/ktfmt clean; any `@Suppress` carries a justification comment.
- Accessibility: `contentDescription` set, touch targets ≥ 48dp, Compose semantics in place.
- Strings/resources externalized (no hard-coded UI strings); colors/dimens from theme.
- Team conventions: naming, module boundaries, import order per project style guide.

### Stage 7 — Production-Ready
CI evidence comes from the **Build Debug APK** workflow (`.github/workflows/android-debug-apk.yml`), run on the exact commit under review. The workflow does not block merges, so check the run itself.

| Check | Command or source | Pass condition |
|---|---|---|
| Build | `:app:assembleDebug` | Step succeeds |
| Unit and JVM UI tests | `testDebugUnitTest test` | Step succeeds |
| Lint | `:app:lintDebug` | Read the lint report: no unresolved findings in files in scope. A green job is **not** enough, because lint runs with `continue-on-error` |

Not covered by this workflow; each needs its own recorded evidence:

- **Lint outside `:app`, and ktlint/ktfmt:** run separately.
- **Instrumented (on-device) tests:** run on a device or emulator where critical flows need them.
- **Device states:** rotation, process death, offline, empty, error and permission-denied, verified on a device by the operator or a named tester.
- **Release build:** run **Build Release APK** (manual; it runs no tests) when a release is in scope.
- **Release hardening:** ProGuard/R8 keep rules, no plaintext HTTP (`networkSecurityConfig`), debug code gated by `BuildConfig.DEBUG`. `:app` currently sets `isMinifyEnabled = false`, so the R8 requirement is unmet until R8 is enabled or the owner records an exception.
- **Observability:** Timber (or agreed logger) for errors, no PII in logs; analytics where required.
- **Approval:** code reviewed and approved by the owner or a designated reviewer who did not author the change.

---

## Stage-gate rules for agents

1. At intake, report class, modes, current stage and target standard, then proceed without waiting.
2. Complete stages in order and re-classify after each one.
3. A stage is incomplete if any listed engineering requirement is unmet, even if the code runs.
4. Never regress a standard (e.g., do not introduce `GlobalScope` while working in Standard 2 or 3).
5. Keep authorship, materialization, execution and verification distinguishable. Proposals cannot replace execution, device or CI evidence.
6. A later class preserves valid prior work and identifies what it changed, added or verified.
7. Cite the requirement (e.g., "Standard 1, Stage 3: retry on network error") in commit messages or review comments when closing a gap.
8. At the end, report each stage as met, unverified or blocked, with outstanding handoffs.
