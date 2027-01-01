# Integration guide — Phase 5.2 (Task workspace, dossier flow & duplicate task)

**Audience:** the Gitana AI agent that owns the host application.
**Scope:** host routing and `bbranch` DI wiring for `P5.2` (`UI-1`..`UI-9`, `ADD-007`, `ADD-009`, `PIR-015`, `PIR-017`, `D-13`).

---

## 1. What changed outside `bbranch/`

| File | What it does |
|---|---|
| `app/src/main/kotlin/com/inscopexlabs/gitana/gitbridge/ui/navigation/BridgeNavHost.kt` | Adds `operatorCreateMode` and `ledgerReturnToOperator` (`rememberSaveable`); routes `BuildBranchScreen(onStartDossier)` into `BridgeDestination.BBRANCH_OPERATOR` in create mode; passes `transitionBoundary` and `credentialRecovery` into `V31ViewModel`; handles `onTaskFrozen` (switches `operatorTaskId` and VM key to the newly frozen task ID), `onDuplicateTask` (opens `BBRANCH_SETUP` with a clean duplicated draft), and `onOpenLedger` (returns to `BBRANCH_OPERATOR` on close/back). |

---

## 2. Module wiring in `bbranch/`

| File | What it does |
|---|---|
| `bbranch/.../di/BuildBranchGraph.kt` | Passes `credentialRecovery = credentialAwareRecoveryCoordinator` into `buildTaskViewModel`. |
| `bbranch/.../ui/workspace/WorkspaceModels.kt` | Defines all 9 §10.3 `WorkspaceSection` values, `visibleWorkspaceSections(profile)` (hides `ARTIFACTS` for `TaskProfile.DOSSIER`), `ActionOrigin`, `WorkspaceCommandMeta`, and `TokenWaitingBannerState.fromReport(report, taskIdFilter)`. |
| `bbranch/.../ui/workspace/TaskDuplicator.kt` | Implements `fromDraft` (copies limits, transport overrides, and approved/denied policy paths with fresh IDs), `fromProvisionedRecord`, `fromDossierContract` (BTC 1.2/1.3), and `fromLegacyTask`. |
| `bbranch/.../ui/workspace/WorkspaceComponents.kt` | Shared Material 3 workspace UI (`ActionOriginBadge`, `WorkspaceRecordBadge`, `WorkspaceSectionChipBar`, `WorkspaceSectionCard`, `TokenWaitingBanner`, `BranchSnapshotSummary`, `AttemptsSnapshotList`, `OperationsSnapshotList`, `LastCommandMetaLine`, `DossierCreateFreezeCard`, `DossierIssueResponseCard`, `DossierSubmitResponseSection` without an `agentVerified` checkbox per `UI-3`). |
| `bbranch/.../v31/workflow/V31ViewModel.kt`, `V31OperatorScreen.kt` | Adds optional `transitionBoundary` and `credentialRecovery` (preserving the 3-arg constructor/factory); adds `freeze(...)`, `selectSection(...)`, `WorkspaceCommandMeta`, `TokenWaitingBanner`, `DOSSIER` section chips, duplicate task, and open audit ledger actions. |
| `bbranch/.../setup/TaskSetupViewModel.kt` | Delegates `copyFromDraft` and `copyProvisionedTask` to `TaskDuplicator`; adds `copyDossierTask` (with `Json.parse` fallback when strict block YAML parsing fails) and `copyLegacyTask`. |
| `bbranch/.../ui/task/TaskViewModel.kt`, `TaskScreen.kt` | Adds optional `credentialRecovery`, `SavedStateHandle`-backed `selectedSection`, `lastCommandMeta`, `tokenWaiting`, `WorkspaceRecordBadge`, `ActionOriginBadge`, **Duplicate task** menu item, and `WorkspaceSectionChipBar(TaskProfile.SINGLE_BRANCH)` inside `DetailsTabContent` (default `null` keeps all sections composed). Loads `transitionBoundary.getSnapshot` asynchronously *after* publishing `loaded = true` to avoid Room transaction contention during startup recovery. |
| `bbranch/.../ui/BuildBranchScreen.kt` | Adds `onStartDossier` callback, **New dossier** header button (`bbranch_start_dossier`), and `TokenWaitingBanner` derived from `credentialResumeReport`. |

---

## 3. Navigation contracts

1. **Create dossier:** `BuildBranchScreen.onStartDossier` clears `operatorTaskId`, sets `operatorCreateMode = true`, and opens `BBRANCH_OPERATOR`.
2. **After freeze:** `V31OperatorScreen.onTaskFrozen(frozenTaskId)` switches `operatorTaskId` to `frozenTaskId`, turns off `operatorCreateMode`, and updates the ViewModel key so the workspace stays scoped to the frozen task ID.
3. **Open audit ledger from operator screen:** `onOpenLedger(taskId)` sets `ledgerReturnToOperator = true` before opening `BBRANCH_LEDGER`; closing or pressing Back returns directly to `BBRANCH_OPERATOR` for that task.
4. **Duplicate task:** Both `TaskScreen` and `V31OperatorScreen` invoke `onDuplicateTask`, creating a fresh draft without execution history and navigating to `BBRANCH_SETUP`.
