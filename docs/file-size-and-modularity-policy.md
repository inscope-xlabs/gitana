# Gitana Source File Size and Modularity Policy & Ruleset

Version 0.1 (draft) · 2027-01-01  
Status: Draft pending owner approval  
Related documents: `docs/Coding Standards.md`, `docs/agent-classes-and-routes.md`

Agentic instruction: when creating, modifying, or reviewing any hand-authored source file in this repository, evaluate the file against the `FSZ-*` ruleset below before adding code. If a file violates or would violate a rule, follow the split-before-extend requirement (`FSZ-004`) or record a formal waiver (`FSZ-010`). Pair this policy with the stage gates in `docs/Coding Standards.md` (Standard 2: Structural Quality and Standard 3: Maintainability and Hardening).

---

## 1. Purpose and Trigger

Oversized source files degrade both human maintainability and AI-agent execution:

- **Truncation during reads:** Agent file-reading tools truncate large files mid-content (forcing multiple partial reads and hiding distant declarations, invariants, and side effects).
- **Missed cross-section coupling:** When state models, validation, network calls, persistence, and formatting share one file, localized edits risk breaking unrelated workflows.
- **Slower, error-prone changes:** Larger diff surfaces increase merge conflicts, review fatigue, and regression risk.

### Triggering Baseline Example

During inspection on 2027-01-01, the following file exceeded standard readability and tool-ingestion limits:

| File | Lines | Size (bytes) | Constructor Dependencies | Observation |
|---|---:|---:|---:|---|
| `bbranch/src/main/kotlin/com/inscopexlabs/gitana/bbranch/setup/TaskSetupViewModel.kt` | 1,967 | 81,578 (~80 KB) | 18 | Truncated mid-file on initial agent read; combines UI state, draft mutations, credential handling, BTC 1.3 freezing, provisioning/updating, duplication, and review formatting |

---

## 2. Scope and Exemptions

### In Scope

All hand-authored source files across repository modules (`app/`, `bbranch/`, `bridge/`, `gitclient/`, `pcsd/`, `relay/`, `rorg/`, `task/`, `web/`, and `modules/`), including Kotlin (`.kt`), Gradle scripts (`.kts`), and equivalent application source files.

### Exempt (with justification)

- Generated source files (e.g., KSP/Room/protobuf outputs, build artifacts)
- Machine-managed schema snapshots (e.g., Room schema JSON files)
- Lockfiles, vendored third-party code, and static binary/media assets
- Reference specifications and indexes under `docs/`
- Test fixture payloads where splitting harms readability (test *logic* files remain subject to `FSZ-001` warning reviews)

Normative terms (`MUST`, `MUST NOT`, `SHOULD`, `MAY`) carry RFC-style obligation levels.

---

## 3. Ruleset (`FSZ-*`)

### Summary Thresholds

| Metric | Healthy Target | Warning (Review Trigger) | Hard Limit (New Files) |
|---|---:|---:|---:|
| General source file lines | ≤ 350 | 401–500 | 600 |
| General source file bytes | ≤ 16 KB | 25–40 KB | 40 KB (40,960 bytes) |
| `ViewModel` lines | ≤ 350 | 401–450 | 500 |
| `ViewModel` constructor parameters | ≤ 6 | 7–8 | 8 |
| Function lines (non-Composable) | ≤ 40 | 41–60 | 60 |
| Public/total functions per class | ≤ 12 | 13–20 | 20 |

Byte limits apply alongside line limits to catch files with unusually long lines that still trigger tool truncation.

### Normative Rules

- **`FSZ-001` — Source File Size Limits** (`MUST`)  
  New hand-authored source files `MUST NOT` exceed **600 lines** or **40 KB (40,960 bytes)**, whichever is reached first. Files exceeding **400 lines** or **25 KB** `SHOULD` trigger a decomposition review before merge.

- **`FSZ-002` — ViewModel Size and Dependency Budget** (`MUST`)  
  A `ViewModel` `SHOULD` remain a thin coordinator of ≤ 350 lines with ≤ 6 constructor dependencies, and `MUST NOT` exceed **500 lines** or **8 constructor dependencies** without an approved waiver (`FSZ-010`).

- **`FSZ-003` — Separation of State, Models, and Logic** (`MUST`)  
  UI state data classes, notice/status enums, failure types, and event definitions `MUST` live in dedicated model/state files separate from the `ViewModel` or `Screen` that consumes them. Pure mapping, validation, contract building, and text formatting `MUST` reside outside `ViewModel` classes.

- **`FSZ-004` — Split-Before-Extend** (`MUST`)  
  Before adding a new major workflow, external integration, or state concern to any file already above the warning threshold (**400 lines** / **25 KB**) or any `ViewModel` already at **8 constructor dependencies**, the author `MUST` first extract either the new capability or an existing cohesive responsibility into its own file.

- **`FSZ-005` — Grandfathered Files and Ratchet Rule** (`MUST`)  
  Pre-existing files exceeding hard limits `MUST` be recorded in a ratchet manifest with their baseline line count, byte count, and (for `ViewModel`s) constructor dependency count. Grandfathered files `MUST NOT` grow (net increase > 0 lines, bytes, or constructor dependencies requires a waiver under `FSZ-010`). Whenever a PR reduces a grandfathered file's size, the manifest baseline `MUST` be ratcheted downward in the same PR.

- **`FSZ-006` — Cohesive Vertical Slicing** (`MUST`)  
  Extractions `MUST` split code by cohesive domain responsibility (for example: `draft`, `credentials`, `provisioning`, `duplication`, `formatting`), `MUST NOT` split arbitrarily by line count, and `MUST NOT` create catch-all dumping grounds (such as `MiscUtils.kt`, `Helpers2.kt`, or `Part2.kt`).

- **`FSZ-007` — Class and Method Complexity** (`SHOULD` / `MUST` once Detekt is active)  
  Classes and methods `SHOULD` satisfy Detekt complexity rules (`LargeClass`, `LongMethod`, `LongParameterList`, `TooManyFunctions`, `CyclomaticComplexMethod`) configured per Section 5. Once enabled with a baseline, new violations `MUST` fail CI.

- **`FSZ-008` — Agent Intake and Safe-Edit Protocol** (`MUST`)  
  When an AI agent is assigned a file that exceeds the warning threshold (**400 lines** / **25 KB**) or is truncated by its reader tool, the agent `MUST`:
  1. Flag the file size and truncation risk at intake.
  2. Read all relevant sections before editing so distant state mutations or call sites are not missed.
  3. Recommend or perform targeted extraction (`FSZ-004`) rather than appending new responsibilities to the file.

- **`FSZ-009` — Non-Breaking Incremental Remediation** (`MUST`)  
  Breaking up a grandfathered file `MUST` be executed as a sequence of small, cohesive changes (**one responsibility per PR**). Each extraction `MUST` preserve existing public APIs and observable behavior unless a breaking change is explicitly scoped, and `MUST` pass relevant unit tests before advancing to the next extraction.

- **`FSZ-010` — Waivers and Exceptions** (`MUST`)  
  Any temporary exception to `FSZ-001`–`FSZ-005` or `FSZ-007` `MUST` be explicitly recorded with:
  - File path and violated rule ID(s)
  - Specific technical rationale why splitting is deferred
  - Hard ceiling during the waiver (lines, bytes, and/or dependencies)
  - Named owner approval
  - Expiration date or linked follow-up issue

  Silent or indefinite exemptions are not permitted.

---

## 4. Remedial Plan for `TaskSetupViewModel.kt`

Follow `FSZ-009`: execute one extraction per PR while keeping `TaskSetupViewModel`'s public interface stable until all extractions land.

### Extraction Sequence

| Order | Responsibility to Extract | Current Location in `TaskSetupViewModel.kt` | Target Destination | Rules Closed |
|---:|---|---|---|---|
| 1 | UI state & outcome models (`SetupNotice`, `SetupFailure`, `TaskSetupUiState`) | Lines 68–186 | `TaskSetupUiState.kt` (or `TaskSetupModels.kt`) | `FSZ-003` |
| 2 | Split screen-scoped notices out of `SetupNotice` (e.g., workspace notices such as `PATCH_APPLIED`, `ARCHIVE_VERIFIED`, `BRANCH_DELETED`) | Inside `SetupNotice` (lines 68–135) | Screen-specific notice enums per feature | `FSZ-003`, `FSZ-006` |
| 3 | Pure draft, deliverable, success-criterion, input, and transport mutators | Lines 546–804 | `TaskSetupDraftEditor` (or pure extensions on `TaskSetupDraft`) | `FSZ-003`, `FSZ-002` |
| 4 | Review summary text formatting (`formatReviewSummary`) | Lines 1930–1956 | Standalone formatter or `TaskSetupContractBuilder` | `FSZ-003` |
| 5 | BTC 1.3 contract building & freezing (`buildContractFor`, `isBtc13`, `freezeAsBtc13`, `GIT_SHA`) | Lines 1637–1724 | `ContractFreezer` | `FSZ-002`, `FSZ-006` |
| 6 | Task duplication/copy workflows (`copyFromDraft`, `copyProvisionedTask`, `copyDossierTask`, `copyLegacyTask`, `copyAsNewTask`) | Lines 628–644, 1260–1347, 1371–1410 | `TaskCopyCoordinator` (or expand `TaskDuplicator`) | `FSZ-002`, `FSZ-006` |
| 7 | GitHub token persistence, connection check, and auth-failure handling (`onTokenChanged`, `saveToken`, `forgetSavedToken`, `testConnection`, `reportProviderFailure`, `findAuthenticationFailure`) | Lines 461–532, 805–861, 1888–1918 | `GitHubCredentialDelegate` / coordinator | `FSZ-002`, `FSZ-006` |
| 8 | Provisioning & contract-update orchestration (`provision`, `updateTask`, `persistNewlyProvisioned`, `loadFrozenInputs`) | Lines 871–1254, 1349–1365, 1726–1755 | `TaskProvisioningCoordinator` | `FSZ-002`, `FSZ-006` |

### Target End State

- `TaskSetupViewModel.kt` acts solely as a thin state/lifecycle coordinator: **≤ 350–400 lines** and **≤ 8 constructor dependencies**.
- Remove `TaskSetupViewModel.kt` from the ratchet manifest once it meets `FSZ-001` and `FSZ-002`.

---

## 5. Preventive Enforcement and CI Design

Currently, the root `build.gradle.kts` does not configure Detekt, and `.github/workflows/android-debug-apk.yml` runs lint with `continue-on-error` (per `docs/Coding Standards.md`, Stage 7). Prevention requires dedicated, inspectable checks:

### 5.1 Static Analysis (Detekt with Baseline)

Add Detekt at the root `build.gradle.kts` and maintain a committed `detekt-baseline.xml` so pre-existing findings are grandfathered while new violations fail fast.

| Detekt Rule | Suggested Threshold | Maps To |
|---|---:|---|
| `LargeClass` | 500 lines | `FSZ-001`, `FSZ-002`, `FSZ-007` |
| `LongMethod` | 60 lines (non-Composable) | `FSZ-007` |
| `LongParameterList` (constructors) | 8 parameters (ViewModels) | `FSZ-002`, `FSZ-007` |
| `TooManyFunctions` | 20 functions per class | `FSZ-007` |
| `CyclomaticComplexMethod` | 15 | `FSZ-007` |

### 5.2 CI File-Size Ratchet Check

Add a lightweight CI script and GitHub Actions workflow (separate from the non-blocking `continue-on-error` lint step in `android-debug-apk.yml`) that checks every in-scope source file on each PR:

1. **New file > 600 lines or > 40 KB:** Fail CI (`FSZ-001`).
2. **File in 401–600 lines or 25–40 KB:** Emit warning annotation in PR output (`FSZ-001`).
3. **Grandfathered file grows above manifest baseline (lines, bytes, or constructor params):** Fail CI unless a valid, unexpired waiver is present (`FSZ-005`, `FSZ-010`).
4. **Grandfathered file shrinks below manifest baseline:** Pass CI and remind/require lowering the baseline value in the same PR (`FSZ-005`).
5. **ViewModel constructor > 8 parameters (new or increased):** Fail CI (`FSZ-002`).

### 5.3 Ratchet Manifest Format

Store grandfathered entries in a versioned manifest (for example, `config/file-size-baseline.json`):

```json
{
  "schemaVersion": 1,
  "updatedAt": "2027-01-01",
  "thresholds": {
    "warnLines": 400,
    "maxNewFileLines": 600,
    "warnBytes": 25600,
    "maxNewFileBytes": 40960,
    "maxViewModelLines": 500,
    "maxViewModelConstructorParams": 8
  },
  "grandfathered": [
    {
      "path": "bbranch/src/main/kotlin/com/inscopexlabs/gitana/bbranch/setup/TaskSetupViewModel.kt",
      "maxLines": 1967,
      "maxBytes": 81578,
      "maxConstructorParams": 18,
      "recordedAt": "2027-01-01",
      "plan": "docs/file-size-and-modularity-policy.md#4-remedial-plan-for-tasksetupviewmodelkt"
    }
  ],
  "waivers": []
}
```

Populate the remaining modules' entries during Phase 1 rollout before enabling CI hard failures.

---

## 6. Agent Class Participation and Review Checklist

Consistent with `docs/Coding Standards.md` and `docs/agent-classes-and-routes.md`:

| Agent Class | Allowed Responsibilities for `FSZ-*` | Required Output / Handoff |
|---|---|---|
| **Class C** (text / diff patch) | Flag size/truncation risks, design cohesive splits, author extraction patches and baseline updates | Label output as *authored, unverified*; list target files and exact lines moved |
| **Class B** (HTTPS GET) | Verify Detekt/CI configuration documentation and rule behavior | Cite referenced technical docs alongside any proposed config change |
| **Class A** (shell, Git, curl) | Audit repo line/byte counts, apply extractions, run ratchet script, Detekt, build, and unit tests | Provide execution evidence (pass/fail logs, updated baseline counts) |

### PR Review Checklist

- [ ] No new in-scope file exceeds 600 lines or 40 KB (`FSZ-001`).
- [ ] Any modified file above 400 lines / 25 KB was split before adding a new responsibility, or carries a valid waiver (`FSZ-004`, `FSZ-010`).
- [ ] Modified `ViewModel`s stay within 500 lines and 8 constructor dependencies (`FSZ-002`).
- [ ] UI state types, enums, and pure business/formatting logic are not added inside `ViewModel` files (`FSZ-003`).
- [ ] Grandfathered files did not grow; any shrinkage is reflected in the ratchet manifest (`FSZ-005`).
- [ ] Extractions preserve cohesive domain boundaries (no catch-all utility files) and keep tests green (`FSZ-006`, `FSZ-009`).

---

## 7. Rollout Phases and Governance

1. **Phase 1 — Baseline & Policy Approval:** Owner approves this policy; Class A agent scans all in-scope modules to record all existing files exceeding Section 3 thresholds in `config/file-size-baseline.json`.
2. **Phase 2 — Automated Guardrails:** Add the CI file-size ratchet check and Detekt with `detekt-baseline.xml`. Initially run `FSZ-001`/`FSZ-005` warnings in parallel while verifying zero false positives on generated/exempt paths, then switch to blocking.
3. **Phase 3 — `TaskSetupViewModel.kt` Remediation:** Execute Section 4 extractions in order, one responsibility per PR, lowering the baseline after each PR until the file is removed from the manifest.
4. **Phase 4 — Ongoing Governance:** Review active waivers (`FSZ-010`) at least monthly. Threshold changes require owner approval and a version bump to this document.

---

*Note on verification:* Phase 0 guardrails are active as of 2027-01-01 via `scripts/check-file-sizes.py`, `config/file-size-baseline.json` (132 grandfathered entries across 789 scanned source files, including `TaskViewModel.kt` at 1,994 lines / 21 constructor params and `TaskSetupViewModel.kt` at 1,957 lines / 19 constructor params), and `.github/workflows/file-size-ratchet.yml`. Detekt plugin wiring in `build.gradle.kts` is deferred until compatibility with Kotlin `2.4.21` / AGP `9.1.1` is confirmed.
