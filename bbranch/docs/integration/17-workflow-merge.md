# Integration guide — Pre-phase workflow merge (Stage 2: Task screen & shared text routing)

**Audience:** the Gitana AI agent that owns the host application.
**Scope:** routing between the guided setup wizard, provisioned task workspaces (`TaskScreen`), and Android share-target delivery intake.

This document records the host changes made for Stage 2 of `bbranch/docs/pilot/pre-phase-workflow-merge-plan.md`.

---

## 1. What changed outside `bbranch/`

| File | What it does |
|---|---|
| `app/src/main/kotlin/com/inscopexlabs/gitana/gitbridge/ui/navigation/BridgeNavHost.kt` | Adds `BridgeDestination.BBRANCH_TASK` carrying `activeTaskId`, navigates from `TaskSetupScreen(onProvisioned)` directly to `TaskScreen(taskId)`, clears `activeTaskId` when closing/navigating back, and routes incoming `sharedDeliveryText` |

---

## 2. Module wiring in `bbranch/`

| File | What it does |
|---|---|
| `bbranch/.../di/BuildBranchGraph.kt` | Adds `buildTaskViewModel(taskId, savedStateHandle)` backed by `provisionedTaskRepository` and shared delivery/patch/archive services |
| `bbranch/.../ui/task/TaskViewModel.kt` | Owns handoff, delivery intake, Tier A checks, archive collection, and confirmed branch deletion per `taskId` from `ProvisionedTaskRepository` and stored `frozenContractJson` |
| `bbranch/.../ui/task/TaskScreen.kt` | Renders header (title, repository, status label, one next-action button, Close) and three tabs (**Handoff**, **Delivery**, **Details**) |
| `bbranch/.../setup/steps/ReviewStep.kt`, `TaskSetupScreen.kt`, `TaskSetupViewModel.kt` | Cleans Step 5 to keep only problems, summary, **View contract**, **Back**, and **Provision task** (freeze BTC 1.3 then provision, clearing `publishedDigest` on any subsequent draft edit) |

---

## 3. Shared delivery text routing rule

When Android delivers `sharedDeliveryText` into `BridgeNavHost`:

1. If a provisioned task workspace is currently open (`destination == BridgeDestination.BBRANCH_TASK && !activeTaskId.isNullOrBlank()`), `pendingSharedText` is routed directly into that open `TaskViewModel.onSharedDeliveryText(text)`.
2. If no task workspace is currently open (including after a previously open task was closed via **Close** or **Back**), `BridgeNavHost` queries `buildBranchGraph.provisionedTaskRepository.listAll()` and opens the selection dialog (`bbranch_shared_picker_dialog`) asking the operator which provisioned task should receive the shared text.
3. Shared text is never applied silently to a previously closed task.

---

## 4. Stage 3: Home list and single entry

| File | What changed |
|---|---|
| `app/src/main/kotlin/com/inscopexlabs/gitana/gitbridge/ui/navigation/BridgeNavHost.kt` | Wires `BuildBranchScreen(onOpenTask)` to `BridgeDestination.BBRANCH_TASK`, wires `TaskSetupScreen(onClose)` to return to `BridgeDestination.BBRANCH` while flushing the active draft, and flushes/clears `setupDraftId` when pressing Back or switching away from `BBRANCH_SETUP` via `nav_bbranch_tab` |
| `bbranch/.../ui/BuildBranchViewModel.kt`, `BuildBranchScreen.kt`, `BuildBranchGraph.kt` | Exposes newest-first `homeTasks` combining local drafts (including published drafts never provisioned) and `ProvisionedTaskRepository` rows, pinned bottom **Create task** CTA, tap-to-open routing, confirmed **Discard draft** (local-only), and refreshes on screen entry |
| `bbranch/.../setup/TaskSetupViewModel.kt`, `TaskSetupScreen.kt` | Adds **Close** on all five wizard steps (`closeAndKeepDraft`) and confirmed **Discard draft** (`discardDraftAndClose`) |
