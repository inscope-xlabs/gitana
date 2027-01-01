# Register: service-task-upgrade

Plan: service-tasks/runs/service-task-upgrade/plan.md
Reseed requested: no

## Decisions (operator changes State)
| ID | Question | Recommended answer | State (Open / Accepted) |
|----|----------|--------------------|--------------------------|
| D1 | Deleting an unmerged branch | Allow only after an explicit second confirmation | Accepted |
| D2 | How is 'merged' determined? | A merged pull request whose head is the run's branch head | Accepted |
| D3 | How is the open file set recorded? | New contract version; absent means today's behaviour | Open |
| D4 | Merge method | Squash | Open |
| D5 | Merge when checks fail or are missing | Block on failure; allow with confirmation when the repository has no checks | Open |
| D6 | How does the app know a register change is legal? | Template fixes the table format; the app compares rows before and after | Open |
| D7 | Read access default | On for every new task, operator can turn it off | Open |

## Phase gates (operator changes State)
| Phase | Exit tests | State (Open / Passed) |
|-------|------------|------------------------|
| 1 | 1.1 and 1.2 tests pass | Passed |
| 2 | One series runs two runs with no retyping of settings | Open |
| 3 | A run is reviewed and merged entirely in the app; bad register changes are refused | Open |
| 4 | A real run on a device uses the provisioned documents, read access and progress view | Open |

## Items
Status: Not started, Partial, Done, Blocked, Needs decision

| ID | Phase | Title | Depends on | Decisions | Status | Evidence / next step / blocker | Updated |
|----|-------|-------|------------|-----------|--------|--------------------------------|---------|
| 1.1 | 1 | Keep inputs for copies | none | none | Done | Code and tests in the pull request from branch fix/bbranch-protect-work | 2026-12-31 |
| 1.2 | 1 | Protect unmerged work | none | D1, D2 | Done | Code and tests in the pull request from branch fix/bbranch-protect-work | 2026-12-31 |
| 2.1 | 2 | Service task type: model and storage | 1.1 | none | Done | Extended TaskTemplate with description, inputs, approvedWritePaths, deniedPaths; FileTemplateStore round-trips them; unit tests added | 2026-12-31 |
| 2.2 | 2 | Service task type: create and save in setup | 2.1 | none | Done | TaskSetupDraftEditor.withTemplate applies description, inputs, approved and denied paths from a saved type and TaskSetupSessionActions.saveAsTemplate stores them; copyFromDraft already carries the paths via TaskDuplicator; unit tests added in TaskSetupViewModelTest | 2027-01-01 |
| 2.3 | 2 | Contract flag for open file sets | none | D3 | Not started | | 2026-12-30 |
| 2.4 | 2 | Matching instructions for open file sets | 2.3 | none | Not started | | 2026-12-30 |
| 2.5 | 2 | Next run button | 1.1, 1.2, 2.3 | none | Not started | | 2026-12-30 |
| 3.1 | 3 | Open a pull request and show checks | 1.2 | none | Not started | | 2026-12-30 |
| 3.2 | 3 | Merge from the app | 3.1 | D4, D5 | Not started | | 2026-12-30 |
| 3.3 | 3 | Automatic register checks | 2.3 | D6 | Not started | | 2026-12-30 |
| 4.1 | 4 | Add template documents at provisioning | 2.2, 2.4 | none | Not started | | 2026-12-30 |
| 4.2 | 4 | Read access in the handoff | none | D7 | Not started | | 2026-12-30 |
| 4.3 | 4 | Progress on the task screen | 3.3 | none | Not started | | 2026-12-30 |
| 4.4 | 4 | Accept decisions with a tap | 4.3, 1.2 | none | Not started | | 2026-12-30 |
