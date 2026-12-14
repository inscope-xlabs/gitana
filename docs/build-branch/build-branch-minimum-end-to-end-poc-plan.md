# Build Branch — Minimum End-to-End Proof of Concept Plan

> **Closed plan (D-08, 2026-12-13).** Do not start work from this document. The only implementation pathway is the
> [Build Branch unified pilot](../../bbranch/docs/pilot/README.md). Open items: [plan closure](../../bbranch/docs/pilot/plan-closure.md).
> Kept for reference.

**Hosting application:** `inscope-xlabs/gitana`  
**Android application module:** `:app`  
**Package root:** `com.inscopexlabs.gitana.bbranch`  
**Source root:** `app/src/main/kotlin/com/inscopexlabs/gitana/bbranch/`  
**Delivery mode:** `outputs_only`  
**Status:** Proposed POC plan

## 1. Objective

Build the smallest real, end-to-end Build Branch demonstration. From Gitana on an Android device, an operator creates a task, Gitana provisions a disposable GitHub branch and task workspace, the operator hands the task to an external AI agent, the agent commits a deliverable, Gitana retrieves and stores that deliverable locally, and the operator deletes the disposable branch.

The proof must use a real GitHub repository and a real external agent. A simulated agent response or manually created branch does not count.

## 2. Key integration decision

The Gitana repository already has an Android application module (`:app`), Kotlin/Compose and OkHttp dependencies, a separate `:task:contract` module, and an existing `TaskContract` / `GeneralTaskContract` model. Reuse the existing task contract where practical; do not introduce a parallel general-purpose task model.

For the absolute minimum POC, implement Build Branch as a feature package inside `:app`, not as a new Gradle subproject. This keeps all Android feature code under `app/src`, uses the existing app build and navigation, and preserves the requested package root. A dedicated Gradle module can be considered after the POC.

Do not couple this experiment to the existing bridge relay, session, approval, or credential flows. Build Branch gets its own narrowly scoped GitHub client and POC credential handling.

## 3. POC scope

### Included
- One private test repository, configured by the operator.
- One active task at a time.
- One disposable branch per task.
- A task instruction file committed to that branch.
- Manual handoff by copying a generated prompt.
- An external AI agent using its own GitHub authentication.
- Operator-triggered refresh to discover outputs.
- Retrieval of output files from the task's designated `outputs/` directory.
- Local storage of collected output in app-private storage.
- Explicit operator-triggered branch deletion after successful collection.
- A small Compose UI showing the lifecycle.

### Excluded
Automated agent dispatch; multiple concurrent tasks; pull-request delivery; merging; runtime sandboxing; backend services; webhooks; always-on monitoring; remote artifact archive; production credential brokerage; task decomposition; advanced audit, analytics, or policy engines; and the full v3 architecture.

Do not expand scope during implementation. Record useful follow-up ideas separately.

## 4. Proposed source layout

```text
app/src/main/kotlin/com/inscopexlabs/gitana/bbranch/
├── ui/
│   ├── BuildBranchScreen.kt
│   └── BuildBranchViewModel.kt
├── model/
│   ├── BuildBranchTask.kt
│   └── BuildBranchState.kt
├── github/
│   └── BBranchGitHubClient.kt
├── task/
│   └── AgentPromptBuilder.kt
├── storage/
│   └── ArtifactStore.kt
└── workflow/
    └── BuildBranchCoordinator.kt
```

This is a suggested organization, not a requirement to create empty abstractions. Use fewer files if that is simpler. Tests mirror the package under `app/src/test/kotlin/com/inscopexlabs/gitana/bbranch/`.

## 5. One demonstration scenario

Use a private, disposable GitHub repository with no valuable source code or secrets.

Example task: “Create a concise Markdown report describing the purpose of a sample project and save it as `result.md`.”

Gitana creates:

```text
branch: bbranch/<task-id>

.bbranch/
└── tasks/
    └── <task-id>/
        ├── task.json
        ├── TASK.md
        └── outputs/
            └── .gitkeep
```

The agent must commit its result to:

```text
.bbranch/tasks/<task-id>/outputs/result.md
```

The app generates the task ID, branch name and paths. The agent does not choose them.

## 6. Implementation stages

### Stage 1 — Add the Build Branch screen
- Add the `bbranch` package under the stated app source root.
- Add a Build Branch entry to existing app navigation without disrupting current screens.
- Create a Compose screen with repository owner/name, task title, task objective and GitHub token inputs.
- Add a `Create task` action and a visible task status area.
- Expose screen state through a ViewModel.

**Acceptance:** Build Branch opens inside Gitana and accepts the minimum task details.

### Stage 2 — Provision the GitHub workspace
- Implement a small `BBranchGitHubClient` using the existing OkHttp dependency.
- Read the repository default branch and its current commit.
- Create `bbranch/<task-id>` from that commit.
- Create `task.json`, `TASK.md` and `outputs/.gitkeep` on that branch.
- Read back the branch and task file to verify creation.
- Display the branch name and GitHub link.

Use a fine-grained token restricted to the private test repository, with only the permissions required for repository metadata, contents and references. For this POC, keep the token in memory only. Never log it, write it to task files, or include it in the agent prompt. The external agent must use its own GitHub authentication.

**Acceptance:** The Android app creates a real branch and the task files are visible on GitHub.

### Stage 3 — Hand off to an external agent
Generate a copyable prompt containing:
- repository owner/name and exact branch;
- exact `TASK.md` path;
- objective and output requirements;
- exact permitted output directory and filename;
- instruction to commit and push to the task branch;
- instruction not to merge, delete the branch, alter the base branch, or write outside the task output directory.

Add `Copy agent instructions` and show `Waiting for agent`.

The prompt is an instruction, not an enforcement boundary. The POC does not claim that the agent is technically prevented from writing elsewhere; Gitana must independently validate output paths.

**Acceptance:** The operator can copy the complete prompt and give it to an external AI coding agent without manually editing it.

### Stage 4 — Discover and collect output
- Add `Refresh task`.
- Inspect the task branch for files under the exact task `outputs/` directory.
- Display discovered filenames and sizes.
- Accept only regular files beneath that exact output directory.
- Reject path traversal, unexpected paths, directories, and files larger than an initial 1 MiB limit.
- Download a selected output to a task-specific folder in app-private storage.
- Verify byte count and compute a SHA-256 digest.
- Show filename, size, local availability and digest.

An agent's status message or commit message is not proof of completion. A valid output successfully retrieved by Gitana is the evidence.

**Acceptance:** After the agent pushes `result.md`, refresh reveals it and collection stores it on the device.

### Stage 5 — Delete the disposable branch
- Keep deletion as an explicit operator action.
- Enable `Delete task branch` only after successful output collection, or after an explicit abandon action.
- Show the exact repository and branch before deletion.
- Delete only the branch recorded for this task.
- Verify that the branch reference no longer exists.
- Retain the collected file locally after branch deletion.
- Show `Collected — branch deleted` only after verifying both facts.

If collection fails, branch deletion remains disabled. A failed deletion must be shown as incomplete.

**Acceptance:** The branch disappears from GitHub while the collected file remains available in Gitana's app-private storage.

### Stage 6 — Run the full demonstration
1. Open Gitana and enter Build Branch.
2. Enter the private test repository and a simple task.
3. Create the task.
4. Confirm the branch and task files on GitHub.
5. Copy the generated agent prompt.
6. Give it to an external AI agent.
7. Let the agent commit and push `outputs/result.md` to the task branch.
8. Return to Gitana and refresh.
9. Collect the output.
10. Open or inspect the collected file from the app.
11. Delete the task branch.
12. Confirm the branch is gone on GitHub.
13. Confirm the collected output remains on the device.

**Acceptance:** All steps complete without manually creating the branch, editing GitHub files, or manually downloading the output.

## 7. Minimum lifecycle states

```text
DRAFT
  -> CREATING
  -> READY_FOR_AGENT
  -> WAITING_FOR_AGENT
  -> OUTPUT_AVAILABLE
  -> COLLECTED
  -> CLEANUP_PENDING
  -> COMPLETE
```

Failures may occur at any operation. Show a visible error and a retry action when retry is safe. Do not report success until the corresponding GitHub or local file operation has been verified.

Persist only the minimum task record and collected-artifact metadata needed to survive app restarts. Do not persist the GitHub token. If an existing suitable store is unavailable, use a small local persistence implementation; do not build a general database layer for this experiment.

## 8. Minimum UI

One screen is sufficient. Show:
- repository and task title/objective;
- current state;
- branch name and GitHub link;
- `Create task`;
- `Copy agent instructions`;
- `Refresh task`;
- discovered output files;
- `Collect output`;
- `Open collected output`;
- `Delete task branch`;
- concise operation and error messages.

An operator unfamiliar with the source code must be able to tell where the task is, whether it is waiting for the agent, whether output has arrived, and whether cleanup is complete.

## 9. Minimum safety rules

1. Use a private, disposable test repository.
2. Use a fine-grained token limited to that repository.
3. Keep the app token in memory only and never pass it to the agent.
4. Let the agent authenticate independently.
5. Do not implement merge permission or automatic merging.
6. Never delete a branch after failed or unverified collection.
7. Validate and canonicalize paths before reading or saving output.
8. Enforce the file-size limit.
9. Do not execute downloaded files or treat their content as trusted instructions.
10. Never log credentials.
11. Do not describe a Git branch as a runtime sandbox. It is a disposable repository workspace, not execution isolation.

## 10. Minimum tests

- Task ID and branch name generation.
- Branch creation failure and safe retry behaviour.
- Duplicate create action does not silently create multiple branches.
- Generated prompt contains the correct repository, branch and output path.
- Output outside the designated directory is rejected.
- Path traversal is rejected.
- Oversized output is rejected.
- Failed download does not mark the task collected.
- Failed collection does not enable deletion.
- Deletion targets only the task's recorded branch.
- Failed deletion is shown as incomplete.
- Collected output remains available after branch deletion.

Use fake GitHub responses for unit tests. At least one manual integration run against the private test repository is mandatory.

## 11. Deliverables

1. Build Branch screen integrated into Gitana navigation.
2. Build Branch ViewModel and minimal state model.
3. Task creation and prompt generation.
4. GitHub client for branch creation, task-file creation, branch inspection, output retrieval and branch deletion.
5. Local artifact storage.
6. Focused unit tests.
7. `docs/bbranch/poc-runbook.md` with test-repository setup and exact demonstration steps.
8. A successful manual test record showing branch creation, external-agent output collection and branch deletion.

## 12. Suggested implementation order

| Order | Work | Observable result |
|---|---|---|
| 1 | Package, screen and navigation | Build Branch opens in Gitana |
| 2 | Task input and task record | Operator can define a task |
| 3 | GitHub client and branch provisioning | Real task branch appears |
| 4 | Task files and prompt builder | Agent prompt can be copied |
| 5 | Output discovery and retrieval | Agent output appears in Gitana |
| 6 | Local storage and verification | Output is retained on device |
| 7 | Explicit branch cleanup | Task branch is deleted |
| 8 | Focused tests and runbook | POC can be repeated reliably |

## 13. Definition of success

The POC succeeds when an operator can create a disposable GitHub task branch from the Android app, hand the task to an independently authenticated external AI agent, receive and retain the agent's committed output on the device, and then remove the disposable branch.

The central proof is:

**Android app → GitHub task branch → external AI agent → GitHub output commit → Android app collection → branch cleanup.**

## 14. Decisions deferred until after the demonstration

Only after observing the POC should we decide whether to add:
- a dedicated Gradle module;
- a formal Build Task Contract profile for Build Branch;
- an Agent Execution Interface and automated adapters;
- secure credential brokerage and token persistence;
- pull-request delivery;
- artifact manifests and remote archive storage;
- concurrent tasks, cancellation, retries and recovery;
- repository-side enforcement;
- background synchronization and event-driven updates;
- production threat modelling and security review.

The POC should answer one question first: **Does this repository-backed, agent-agnostic task lifecycle feel useful and natural when operated from the Android app?**
