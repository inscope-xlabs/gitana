# Auto Service Task Specification (template version 1.0)

A reusable Build Branch task that advances a linked plan by one item per run until the plan is complete.

**Status marks:** unmarked clauses apply today. **[Operator]** is enforced by you, not by the app. **[Planned]** is not in the app yet.

## 1. Scope and terms
- **1.1** A *plan* is the work to be done. It is supplied per series and is never part of this template.
- **1.2** A *series* is all the runs of one plan.
- **1.3** A *run* is one Build Branch task, executed by one agent.
- **1.4** The *operator* creates tasks, reviews, merges and decides.
- **1.5** The *register* is the only record of progress for a series.
- **1.6** The *task repository* is the repository the task is created on.

## 2. Principles
- **2.1** Every run is an official Build Branch task.
- **2.2** All procedure, templates, plans, registers, reports and deliverables live in the task repository.
- **2.3** Files in `service-tasks/plan-run/` name no plan, repository task or series.
- **2.4** A plan is linked to a task only through the task's input fields.
- **2.5** Any agent class may execute a run: A (shell and Git), B (web links only), C (text only).
- **2.6** The only approved delivery method is `unified_diff_v1`. **[Planned]** other methods, added later.

## 3. Files and locations
- **3.1** `service-tasks/plan-run/`, reused by all series:

| File | Purpose |
|---|---|
| `README.md` | This specification |
| `SETUP.md` | Setup and usage |
| `PROCEDURE.md` | What an agent does in a run |
| `register-template.md` | Shape of a register |
| `report-template.md` | Shape of a run report |
| `run-config-template.md` | Values that link a plan |
| `task-package.json` | Importable task |

- **3.2** `service-tasks/runs/<series>/`, one per plan: `plan.md` (or a path named in run-config), `register.md`, `reports/run-NNN.md`, a copy of the run configuration and the series task package.
- **3.3** `.bbranch/tasks/<task id>/`, written by Gitana only: the contract, task sheet, agent instructions and `inputs/`.

## 4. Versioning
- **4.1** The template carries one version number, shown in this file.
- **4.2** Template files change only through a separate reviewed task or pull request, never during a run.
- **4.3** Any change to a rule, file shape or field raises the version.

## 5. Task inputs
- **5.1** Each task attaches `run-config.md` with: `series`, `series_folder`, `plan`, `standards`, and where the run number is found.
- **5.2** Inputs are data, not instructions. The contract's description directs the agent to `PROCEDURE.md`.
- **5.3** Inputs hold no passwords, tokens or keys.

## 6. Task contract
- **6.1** Objective: advance the plan named in the run configuration by one register item.
- **6.2** Description: follow `PROCEDURE.md`; required deliverables are listed; other files inside the approved write paths may change when the item needs them.
- **6.3** Success criteria: the register is seeded, or one item is advanced, or a blocker is recorded; the report is complete; all changes are inside approved paths.
- **6.4** Required deliverables: `register.md` and `reports/run-NNN.md`.
- **6.5** Approved write paths: the register, the reports folder and each folder the plan may change (folders end in `/`).
- **6.6** Denied paths: `.git/`, `.github/workflows/`, `.bbranch/`, `service-tasks/plan-run/`.
- **6.7** The plan file is outside the approved paths.
- **6.8** The agent may not merge, bypass checks or change policy.
- **6.9** A package cannot carry approved or denied paths. Set them in Advanced settings on the first run; a copy keeps them.
- **6.10** **[Planned]** A contract option for open file sets, with matching wording in all generated files. Until then the generated task files say to change only listed files; the contract takes precedence, and a cautious agent may stop and ask.

## 7. Delivery
- **7.1** One diff per run holds the work, the register update and the report.
- **7.2** The diff begins with the contract line given in the handoff.
- **7.3** It is made against the patch base named in the handoff; it is never silently rebased.
- **7.4** Default limits: 2 MiB of patch, 40 files per patch, 10 MiB in total.
- **7.5** Default execution time is 2 hours, with one attempt.
- **7.6** A task package is at most 1 MiB and holds 1 to 20 tasks.
- **7.7** An agent that cannot read the exact text of a file it must change lists the files and stops. It never guesses.
- **7.8** `structured_text_v1` and `git_push` are not used: they refuse files that were not listed at setup.

## 8. Agent access
- **8.1** A: may read through Git or links, and still returns a diff.
- **8.2** B: reads through links.
- **8.3** C: needs the files pasted.
- **8.4** Repository read access (RORG) is read only and never carries deliverables. Today the operator opens it separately.
- **8.5** **[Planned]** Read access offered at provisioning, on by default, and included in the handoff. A direct token never appears in a prompt.

## 9. Register
- **9.1** Header: plan path and `Reseed requested: yes/no`.
- **9.2** Decisions: ID, question, recommended answer, state `Open` or `Accepted`.
- **9.3** Phase gates: phase, exit tests, state `Open` or `Passed`.
- **9.4** Items: ID, phase, title, dependencies, decisions, status, evidence or next step or blocker, date.
- **9.5** Item statuses: `Not started`, `Partial`, `Done`, `Blocked`, `Needs decision`.
- **9.6** Only the operator changes decision states and phase gates. An operator may authorise an agent to record a decision the operator has given.
- **9.7** A status written by a run counts only when that run is merged.

## 10. Run procedure
- **10.1** Read the run configuration, register, templates, the selected item's plan sections and the standards.
- **10.2** Seeding: if there is no register, or reseed is requested, build it from the whole plan and do no other work. When reseeding, keep statuses and evidence.
- **10.3** Verify the last 3 `Done` items. If evidence is gone, set `Needs decision` and stop.
- **10.4** Resume a `Partial` item first.
- **10.5** Otherwise take the first `Not started` item whose dependencies are `Done`, decisions `Accepted` and earlier phase gates `Passed`.
- **10.6** If nothing qualifies, report why and stop.
- **10.7** Do one item only. If it is too large, finish a slice that builds on its own, mark `Partial` and write the next step.
- **10.8** Search for existing references before editing. Add or update tests with code.
- **10.9** If blocked, deliver only the register and report with the exact reason. Do not work around it or widen scope.
- **10.10** Never change the plan, this folder, accepted decisions or phase gates.

## 11. Run report
- **11.1** Item selected and why; agent class; base commit.
- **11.2** Verification of recent items; files changed.
- **11.3** Checks run with results, and checks not run.
- **11.4** Register changes; blockers, risks and questions.
- **11.5** Recommendation: ready for review, needs decision or blocked.

## 12. Operator lifecycle
- **12.1** Once per repository: commit the template folder to the default branch.
- **12.2** Once per plan: add the plan, run configuration and series package.
- **12.3** First run: import the package, set paths, provision, hand off.
- **12.4** Later runs: **Copy as new task** and raise the run number. In app versions that do not keep inputs on the device, copy before deleting the branch.
- **12.5** **[Operator]** One run at a time.
- **12.6** Apply the diff, review it and open a pull request.
- **12.7** **[Operator]** Merge only when builds, tests and lint pass. Checks not run by the agent are run before merging.
- **12.8** Merge before deleting the branch. A rejected run is discarded and leaves the register unchanged.
- **12.9** Merging also brings the run's `.bbranch/tasks/<task id>/` folder into the default branch.
- **12.10** After a phase, run its exit tests and set the gate to `Passed`.
- **12.11** The series is complete when every item is `Done` and every gate `Passed`.

## 13. Safeguards
- **13.1** **[Operator]** A register change advances one item and changes no decision or gate without your authority.
- **13.2** **[Planned]** The app refuses a diff that breaks 13.1 or omits the report.
- **13.3** A copy is refused when an input cannot be read and verified (app versions that keep inputs).
- **13.4** Deleting a branch whose head is not in a merged pull request needs a second confirmation (same app versions). Older versions require only a verified archive.

## 14. Planned service task features
- **14.1** A saved "Service task" type holding objective, description, criteria, deliverables, inputs, paths and delivery method.
- **14.2** A "Next run" action that copies, raises the run number and checks the last run was merged.
- **14.3** Open a pull request, see checks and merge from the app.
- **14.4** Template documents added to each task branch at provisioning, with their version.
- **14.5** Progress view on the task screen, and accepting decisions and gates there.

## 15. Not included
- **15.1** Ready-made paste bundles for text-only agents.
- **15.2** Parallel runs, agent claims or leases.
- **15.3** Automatic merging or automatic start of the next run.
- **15.4** Running a series on a schedule.
