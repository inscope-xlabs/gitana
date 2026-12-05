# E7 Remediation Index — Commands and Drafts

**Parent plan:** `Phase_E_Standard_1_Remediation_Plan.md` §12
**Scope:** E7 only. Other E-packages have their own indexes.
**Status of this index:** Ready to drive E7 work. None of the outputs below
have been merged or run.

## Outputs in this package

| # | Output | Kind | Target file | Primary source exercised | Owner action |
|---|---|---|---|---|---|
| 1 | Test suite discovery + plan | **DISCOVERY DOC** | `docs/x31/remediation/E7-test-suite-discovery.md` | none (meta) | Close D-E7-1…D-E7-8 before any body written |
| 2 | Happy path per command + required fields per ToolOperation | **CREATE** | `bridge/core/src/test/kotlin/.../session/DraftCommandServiceHappyPathTest.kt` | `DraftCommandService.kt` | Depends on D-E7-3, D-E7-4 |
| 3 | Parser validation | **CREATE** | `.../DraftCommandServiceParserValidationTest.kt` | `DraftCommandService.kt` | Depends on D-E7-3, D-E7-4 |
| 4 | Mutation rollback / no side effect | **CREATE (+ PROBABLE PRODUCTION FIX)** | `.../DraftCommandServiceRollbackTest.kt` | `DraftCommandService.kt` | **Escalate if tests fail** — plan flags append rollback as likely defect |
| 5 | Per-session concurrency | **CREATE (+ PROBABLE PRODUCTION FIX)** | `.../DraftCommandServiceConcurrencyTest.kt` | `DraftCommandService.kt` | **Escalate if tests fail** — plan flags ConcurrentHashMap as insufficient |
| 6 | Commit integrity (digest + head/file recheck) | **CREATE** | `.../DraftCommandServiceCommitIntegrityTest.kt` | `DraftCommandService.kt` + `BridgeService.kt` | Depends on D-E7-5 |
| 7 | Sequence + budget + UTF-8 limits | **CREATE** | `.../DraftCommandServiceSequenceAndLimitsTest.kt` | `DraftCommandService.kt` | Depends on D-E7-4, D-E7-7 |
| 8 | Fail-closed composition: E9 gate + session lifecycle | **CREATE (+ PROBABLE PRODUCTION FIX)** | `app/src/test/.../DraftCommandServiceCompositionTest.kt` or `.../session/DraftCommandServiceCompositionTest.kt` | `BridgeGraph.kt` + `DraftCommandService.kt` | **Escalate if permissive default is used in production** — plan flags this explicitly |

**Enhancement docs:** 0
**New scaffolds:** 7 (items 2–8)
**Discovery doc:** 1 (item 1)
**Probable production fixes required:** 2 (items 4, 5) + 1 conditional (item 8)
**Total:** 9

## Why all CREATE

Plan §3 lists no E7-specific test file. Plan §12 bullet 1 confirms "Focused
E7 tests are not visible in the inspected test tree." E7 is greenfield.

## Why item 8 combines two plan bullets (8 and 9)

Plan §12 bullet 8 (agent-content default off in production) and bullet 9
(session termination drops drafts) are both **composition and lifecycle**
concerns rather than **command-execution** concerns. They test *how the
service is wired and terminated*, not *what commands do*. Combined into one
file because:

- Both assert about `DraftCommandService`'s relationship to `BridgeGraph`
- Both are fail-closed wiring assertions
- Both are exercised primarily through configuration and lifecycle events,
  not through command dispatch

If D-E7-6 and D-E7-8 reveal that these concerns live in distant files
(e.g., BridgeGraph in `app/`, session lifecycle in `bridge/core/`), split item
8 into two files: one in `app/src/test/` (gate injection), one in
`bridge/core/src/test/` (lifecycle). Record the split decision.

## Why items 4, 5, and 8 are marked "probable production fixes"

Plan §12 flags three specific defects:

- **Bullet 2** (item 4): *"`append` notes rollback is complex and may leave a
  mutated draft after refusal."* — likely to fail; escalate if so.
- **Bullet 3** (item 5): *"`ConcurrentHashMap` does not serialize mutations
  of each mutable per-session state."* — likely to fail; escalate if so.
- **Bullet 8** (item 8): *"The constructor default is permissive (`{ true }`);
  verify BridgeGraph always injects E9 qualification and no production path
  uses the permissive default."* — likely to fail; escalate if so.

Unlike E6 item 5 (confirmed no-op block), E7's three are the plan's **warnings** —
defects it expects the tests to catch. Each test PR for these items should
include an explicit "escalation path" note in its PR body: *"if this test
fails against current code, do not weaken the test — file the production fix
as a prerequisite PR."*

## Discovery tasks (block implementation)

All eight are inherited from Output 1. Summary:

1. **D-E7-1** — search for partial E7 coverage
2. **D-E7-2** — confirm framework (reuse E3–E6 if closed)
3. **D-E7-3** — confirm `DraftCommandService` surface
4. **D-E7-4** — confirm per-command state model (mutates? advances? consumes?)
5. **D-E7-5** — confirm preview → commit pipeline (digest, head, file)
6. **D-E7-6** — confirm `BridgeGraph` composition (is the permissive default used?)
7. **D-E7-7** — confirm sequence and budget model
8. **D-E7-8** — confirm session termination + B lifecycle reconciliation

Do not write test bodies until all eight are recorded.

## Execution order

1. **D-E7-1 … D-E7-8** — no test bodies until closed
2. **Item 2** (happy path) — establishes the foundational fakes; unblocks 3–7
3. **Item 3** (parser) — isolated from state; can land early
4. **Item 7** (sequence + limits) — depends on D-E7-7; may surface budget defects before item 5
5. **Item 4** (rollback) — likely fails; escalate before pursuing items 5–8 if a production fix is required
6. **Item 5** (concurrency) — likely fails; escalate alongside item 4 if both trigger fixes
7. **Item 6** (commit integrity) — depends on D-E7-5; may surface head-recheck defects
8. **Item 8** (composition) — likely fails at BridgeGraph; escalate if permissive default is used

The three probable-defect items (4, 5, 8) should be **written early even if
they fail**, because a failing test is E7's most valuable artifact — it
proves the defect exists and pins it against regression. Do not defer them
until the end hoping they pass.

## Cross-cutting production-code prerequisites

E7 test PRs **must not modify production code**, with one exception: if items
4, 5, or 8 reveal defects, the fix is a separate PR (or a first commit in a
two-commit PR — see E6 item 5's paired-PR model for precedent).

Expected production prerequisites, if tests fail:

- **Item 4 fix** — `DraftCommandService.append` rollback must be atomic; the
  plan says it "may leave a mutated draft." Fix: capture pre-state, mutate,
  on failure restore pre-state.
- **Item 5 fix** — `ConcurrentHashMap` per-session state is not serialized.
  Fix: per-session `Mutex`, or move to `ConcurrentHashMap.compute` with an
  atomic transform, or use per-session actor.
- **Item 8 fix** — `BridgeGraph` must inject a real E9 qualification service;
  no production path may use the 1-arg constructor default `{ true }`. Fix:
  make the agent-content gate a required constructor parameter with no
  default, or fail at construction if the default is used in a production
  classloader.

Each fix should be scoped as a standalone PR that item 4, 5, or 8's test PR
depends on. Land the fix first; land the test against the fixed code; the
test PR's description links the fix PR.

## Helpers to create (in `bridge/core/src/test/kotlin/.../session/`)

- `newServiceUnderTest(...)` — items 2–7 all need this
- `fakeSession(...)`, `fakeE9Qualification(...)`, `fakeBridgeService(...)` — items 2, 6, 8
- `fakeClock(...)` — reused from E3–E6
- `capturingLogger()` — reused from E3
- `draftByteSize(draft)` — items 3, 7
- `previewSnapshot(...)` — item 6
- `sequenceOf(...)`, `budgetRemaining(...)` — items 4, 5, 7

Do not duplicate E3–E6 helpers. Cross-reference their indexes.

## Known gaps to record in the E7 evidence bundle

- No focused E7 test suite exists in the inspected tree (plan §12 bullet 1).
- Framework conventions not yet confirmed (likely closed by E3–E6 — check
  their evidence bundles first).
- `DraftCommandService` surface not confirmed (D-E7-3).
- Per-command state model not confirmed (D-E7-4).
- Preview → commit pipeline not confirmed (D-E7-5). **If re-check does not
  exist, that is a defect to escalate.**
- `BridgeGraph` composition not confirmed (D-E7-6). **If permissive default
  is used in production, that is a defect.**
- Sequence and budget model not confirmed (D-E7-7).
- Session termination + B lifecycle reconciliation not confirmed (D-E7-8).
- **All 7 test scaffolds are TODO-only — none have been run.** "Written" is
  not "passing." Items 4, 5, and 8 are expected to surface defects on first
  run.

## E7 exit criteria (unchanged from parent plan §12)

- [ ] Draft operations are atomic and serialized per session (items 4, 5)
- [ ] Refused commands have no state side effects (item 4)
- [ ] Commit integrity is proven through the real request pipeline (item 6)
- [ ] E9 gate is injected fail-closed (item 8)
- [ ] Tests pass and command templates match parser behaviour (item 2 + E6
      item 8 — cross-reference; a template that parses cleanly here must
      also be a template E6 could emit)
- [ ] Every supported ToolOperation has a happy-path test (item 2)
- [ ] Parser refusals documented and matched (item 3)
- [ ] Sequence and budget discipline enforced (item 7)
- [ ] Session termination drops drafts; committed requests follow B lifecycle
      (item 8)
- [ ] Evidence recorded against the exact commit SHA

## What this index does not do

- It does not authorise source changes beyond the item 4 / 5 / 8 fixes
  (which are separate prerequisite PRs, not part of the E7 test PRs).
- It does not include E1–E6 or E8–E9 outputs.
- It does not promote any E7 status. E7 remains
  `STANDARD_1_IMPLEMENTED — ACCEPTANCE_PENDING` until the exit criteria above
  are evidenced.
- It does not close E7's Standard 2 gate — E7 does not have one in the parent
  plan (only E2 and E8 do).