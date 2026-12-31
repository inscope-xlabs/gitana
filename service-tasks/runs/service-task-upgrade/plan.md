# Plan: Build Branch service task upgrade

Baseline: `main` at `f5361dd`. Delivery: **unified diff only**; other methods come later.

Paths are relative to `bbranch/src/main/kotlin/com/inscopexlabs/gitana/bbranch/` unless they start with a module folder; `resources/` means `bbranch/src/main/resources/`.

## Rules
- One item per run. Search for every existing reference before editing.
- Add or update unit tests with each item.
- Before merging, open a pull request and require **Build Debug APK** to pass. Also run it for each phase gate.
- Existing tasks, contracts and templates keep working.

## Decisions
| ID | Question | Recommended |
|----|----------|-------------|
| D1 | Deleting an unmerged branch | Allow only after an explicit second confirmation |
| D2 | How is 'merged' determined? | A merged pull request whose head is the run's branch head |
| D3 | How is the open file set recorded? | New contract version; absent means today's behaviour |
| D4 | Merge method | Squash |
| D5 | Merge when checks fail or are missing | Block on failure; allow with confirmation when the repository has no checks |
| D6 | How does the app know a register change is legal? | Template fixes the table format; the app compares rows before and after |
| D7 | Read access default | On for every new task, operator can turn it off |

## Phase 1: Protect work

### 1.1 Keep inputs for copies
- Depends on: none. Decisions: none.
- Work: Keep input contents on the device at provisioning. Copy as new task uses them, and refuses with a clear message if any input is missing.
- Files: `setup/TaskSetupViewModel.kt` (copyProvisionedTask, loadFrozenInputs), `application/ProvisionedTaskRepository.kt`, `data/database/`
- Done when: A copy made after branch deletion has identical inputs; a missing input refuses the copy. Old records still open.

### 1.2 Protect unmerged work
- Depends on: none. Decisions: D1, D2.
- Work: Before deleting a task branch, check that its work was merged.
- Files: `ui/task/TaskViewModel.kt` (deleteTaskBranch), `ui/task/TaskScreen.kt`, `github/`
- Done when: An unmerged branch is not deleted without the D1 confirmation; a merged one deletes as before.

**Exit test:** 1.1 and 1.2 tests pass.

## Phase 2: Service task type

### 2.1 Service task type: model and storage
- Depends on: 1.1. Decisions: none.
- Work: A saved type holding objective, description, success criteria, deliverables, inputs, approved and denied paths. Delivery is unified diff only.
- Files: `setup/TaskTemplates.kt`, `setup/TaskSetupModels.kt`
- Done when: Saving and reloading keeps every field; templates saved earlier still load.

### 2.2 Service task type: create and save in setup
- Depends on: 2.1. Decisions: none.
- Work: Choose, save and apply a service task type in the setup wizard.
- Files: `setup/TaskSetupViewModel.kt`, `setup/TaskSetupScreen.kt`, `setup/steps/`
- Done when: A task created from a saved type needs no retyping.

### 2.3 Contract flag for open file sets
- Depends on: none. Decisions: D3.
- Work: A contract option allowing any file within the approved paths, for unified diff only. Required deliverables stay required.
- Files: `contract/BuildTaskContract.kt`, `contract/ContractValidator.kt`, `delivery/patch/PatchAdmissionService.kt`, `setup/TaskSetupContractBuilder.kt`
- Done when: Old contracts keep their digests and behaviour; denied and out-of-scope paths are still refused.

### 2.4 Matching instructions for open file sets
- Depends on: 2.3. Decisions: none.
- Work: When the flag is set, the task sheet, agent instructions and handoff all say the same thing.
- Files: `provision/TaskFileRenderer.kt`, `provision/AgentHandoffPromptBuilder.kt`, `resources/bbranch-task-agents.md`
- Done when: No generated file says to change only listed files on a flagged task; unflagged output is unchanged.

### 2.5 Next run button
- Depends on: 1.1, 1.2, 2.3. Decisions: none.
- Work: One action that copies the task, raises the run number, checks the last run was merged, and opens review before provisioning.
- Files: `ui/task/TaskScreen.kt`, `ui/task/TaskViewModel.kt`, `setup/TaskSetupViewModel.kt`
- Done when: Refused while the previous run is unmerged; otherwise only the run number differs.

**Exit test:** One series runs two runs with no retyping of settings.

## Phase 3: Review and merge

### 3.1 Open a pull request and show checks
- Depends on: 1.2. Decisions: none.
- Work: From the task screen, open a pull request for the run and show check results.
- Files: `ui/task/`, `github/` (createPullRequest exists; reading checks is new)
- Done when: Pull request opened once only, even on retry; checks shown as passed, failed, running or none.

### 3.2 Merge from the app
- Depends on: 3.1. Decisions: D4, D5.
- Work: Merge the run's pull request after confirmation.
- Files: `ui/task/`, `github/`
- Done when: Merge follows D4 and D5 and never merges a head other than the one reviewed.

### 3.3 Automatic register checks
- Depends on: 2.3. Decisions: D6.
- Work: For service tasks, refuse a diff that advances more than one item, changes decisions or phase gates, or omits the report.
- Files: `delivery/patch/`
- Done when: Each violation is refused with a reason; a valid seeding, work and blocked delivery pass.

**Exit test:** A run is reviewed and merged entirely in the app; bad register changes are refused.

## Phase 4: Convenience

### 4.1 Add template documents at provisioning
- Depends on: 2.2, 2.4. Decisions: none.
- Work: The app writes the procedure and templates into the task folder and records their version.
- Files: `provision/ContractProvisioner.kt`, `provision/TaskFileRenderer.kt`, `resources/`
- Done when: A service task branch carries the documents and version; other tasks are unchanged.

### 4.2 Read access in the handoff
- Depends on: none. Decisions: D7.
- Work: Offer a RORG grant at provisioning and add its details to the unified diff handoff. A direct token never appears in the prompt.
- Files: `provision/AgentHandoffPromptBuilder.kt`, `rorg/`, `app/src/main/kotlin/com/inscopexlabs/gitana/gitbridge/rorg/`
- Done when: Handoff carries access details when enabled; without a gateway, provisioning still works and says so.

### 4.3 Progress on the task screen
- Depends on: 3.3. Decisions: none.
- Work: Show items done, next item, blockers and open decisions from the register. This item is read only.
- Files: `ui/task/`
- Done when: Matches the register; an unreadable register shows a plain message.

### 4.4 Accept decisions with a tap
- Depends on: 4.3, 1.2. Decisions: none.
- Work: Operator marks a decision Accepted or a gate Passed, committed to the default branch after confirmation.
- Files: `ui/task/`, `github/`
- Done when: Only the chosen State cell changes; a conflicting update is refused.

**Exit test:** A real run on a device uses the provisioned documents, read access and progress view.
