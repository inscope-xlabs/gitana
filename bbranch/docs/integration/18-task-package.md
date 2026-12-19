# Integration guide — Task package import (Stage 6.2)

**Audience:** the Gitana AI agent that owns the host application.
**Scope:** wiring the task package import entry on the Build Branch home screen, the import screen, and single/multi-task post-import routing into the setup wizard or home list.

This document records the host and module changes made for Stage 6.2 of `bbranch/docs/pilot/task-package-plan.md` (following Stage 6.1 parser/renderer in `TaskPackage.kt`).

---

## 1. What changed outside `bbranch/`

| File | What it does |
|---|---|
| `app/src/main/kotlin/com/inscopexlabs/gitana/gitbridge/ui/navigation/BridgeNavHost.kt` | Adds `BridgeDestination.BBRANCH_IMPORT`, binds `taskPackageImportViewModel` via `buildBranchGraph.buildTaskPackageImportViewModel()`, opens `TaskPackageImportScreen` from `BuildBranchScreen(onStartImport)`, resets import state on **Close** / `BackHandler` / `nav_bbranch_tab`, routes `onImportedSingle(draftId)` to `BridgeDestination.BBRANCH_SETUP` (`setupDraftId = draftId`), and routes `onImportedMultiple` back to `BridgeDestination.BBRANCH` |

---

## 2. Module wiring in `bbranch/`

| File | What it does |
|---|---|
| `bbranch/.../di/BuildBranchGraph.kt` | Exposes `buildTaskPackageImportViewModel()` wired only to `drafts` (`TaskSetupDraftStore`), `identity`, `clipboard`, and `clipboardReader` (no GitHub port, contract provisioner, or provisioned task repository) |
| `bbranch/.../ui/BuildBranchScreen.kt` | Adds **Import** (`bbranch_import_package`) beside **Create task** (`bbranch_start_setup`) in the pinned home bottom bar without touching wizard step 5 (`ReviewStep.kt`) or the `TaskScreen` header |
| `bbranch/.../setup/TaskPackageImportViewModel.kt`, `TaskPackageImportScreen.kt` | Implements **Copy package prompt** (`TaskPackagePrompt.load()`), clipboard **Paste**, **Choose file** (`ActivityResultContracts.GetContent()`), **Clear**, and all-or-none draft persistence via `TaskPackage.parse(...)` and rollback on save failure |
| `bbranch/src/main/resources/bbranch-package-prompt.md`, `bbranch/src/main/res/values/strings.xml` | Stores the agent authoring prompt plus the `bbranch-task-package` v1 JSON example and Stage 6.2 UI strings |

---

## 3. Stage 6.3 export wiring

| File | What it does |
|---|---|
| `bbranch/.../setup/TaskPackageExporter.kt` | Converts a local `TaskSetupDraft` or provisioned `ProvisionedTaskRecord` into a validated `bbranch-task-package` v1 document without mutating any task, draft, or repository. Provisioned tasks export strictly from their frozen contract, read inputs from `$taskDirectory/inputs/${input.path}` (refusing and naming any unreadable or digest-mismatched input), and list omitted advanced overrides before export |
| `bbranch/.../setup/TaskPackageExportDialog.kt` | Shows an M3 dialog (`bbranch_export_dialog`) listing omitted overrides (`bbranch_export_overrides_warning`) before offering **Copy** (`bbranch_export_copy`) and **Share** (`bbranch_export_share`) |
| `bbranch/.../ui/BuildBranchViewModel.kt`, `BuildBranchScreen.kt` | Adds **Export task** (`bbranch_draft_export_<id>`) beside **Discard draft** on draft cards in the home list and surfaces export feedback via `bbranch_home_notice` |
| `bbranch/.../ui/task/TaskViewModel.kt`, `TaskScreen.kt` | Adds **Export task** (`bbranch_task_export`) in the **Details** tab actions section (leaving the header and wizard step 5 unchanged) |
| `bbranch/.../di/BuildBranchGraph.kt` | Passes `share` into `BuildBranchViewModel` and `identity` into `TaskViewModel` |

