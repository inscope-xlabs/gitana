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

---

## 5. Stage 4: Edit and update

| File | What changed |
|---|---|
| `app/src/main/kotlin/com/inscopexlabs/gitana/gitbridge/ui/navigation/BridgeNavHost.kt` | Wires `TaskScreen(onEditTask)` to `BridgeDestination.BBRANCH_SETUP` with `editTaskId`, clears `setupEditTaskId` on Close/Back/tab switch, and increments `taskReloadNonce` when `onProvisioned` returns so `TaskViewModel.reload()` loads revision 2 immediately |
| `bbranch/.../application/ProvisionedTaskRepository.kt` | Preserves every BTC 1.3 revision row in `contract_revisions` (`CON-7`), increments revision numbers (`1 -> 2 -> ...`), and updates `execution_attempts` (`contractRevision`, `contractDigest`) |
| `bbranch/.../provision/ContractProvisioner.kt`, `AgentHandoffPromptBuilder.kt`, `OperationJournal.kt` | Adds atomic single-commit `ContractProvisioner.update(...)` on the existing task branch (deleting removed inputs), issues handoff prompts stating the superseded contract digest is **VOID**, and enforces `TaskUpdatePreconditions` (refusing committed delivery, unfinished/unknown journal operations, moved remote head, or missing branch) |
| `bbranch/.../setup/TaskSetupContractBuilder.kt`, `TaskSetupViewModel.kt`, `TaskSetupScreen.kt`, `RepositoryStep.kt`, `TaskScreen.kt`, `TaskViewModel.kt` | Opens **Edit task** on a read-only-repository copy of frozen values without creating a local draft, shows **Update task** on Step 5 instead of **Provision task** or **Discard draft**, and offers **Copy as new task** on refusal |

---

## 6. Stage 5: Retire the no-wizard form

| File | What changed |
|---|---|
| `bbranch/.../ui/BuildBranchScreen.kt`, `bbranch/src/main/res/values/strings.xml` | Removes `BuildBranchInputSection` and `bbranch_legacy_form_toggle` so the home screen renders only the task list (`bbranch_home_list`) and pinned **Create task** CTA; routes taps on `HomeTaskKind.LEGACY` to `bbranch_legacy_task_screen` with **Close** / `BackHandler`, output collection, and confirmed branch deletion |
| `bbranch/.../ui/BuildBranchViewModel.kt` | Adds `HomeTaskKind.LEGACY` so an old saved `TaskRecordStore` task appears in `homeTasks` (deduplicated once migrated into `ProvisionedTaskRepository`) and stays listed with updated status across collect and branch deletion while keeping `workflow/` intact |
| `bbranch/.../setup/TaskTemplates.kt` | Retains `SINGLE_DOCUMENT` (`docs/result.md`, `markdown-basic`) covering the retired no-wizard single-output task workflow |

