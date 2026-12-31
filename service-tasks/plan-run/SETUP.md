# Setup and usage

## 1. Once per repository
Commit `service-tasks/plan-run/` to the default branch.

## 2. Once per plan
1. Choose a short series name, for example `alpha`.
2. Commit the plan as `service-tasks/runs/<series>/plan.md`, or note the path of an existing plan.
3. Copy `run-config-template.md` and fill it in. Keep your copy at `service-tasks/runs/<series>/run-config.md`.
4. Copy `task-package.json` to the series folder. Replace `owner/name` and `SERIES`, and paste your run-config text into the input's `content`.

## 3. Each run
1. **First run:** import the series package in Build Branch. **Later runs:** open the previous run's task and tap **Copy as new task**, *before* its branch is deleted. Copying later leaves the inputs empty.
2. Set the run number: change `run-001` in the report deliverable.
3. **First run only,** in **Advanced settings**, set both lists. A package cannot carry them, but a copy does.

   Approved write paths (one per line):
   ```
   service-tasks/runs/<series>/register.md
   service-tasks/runs/<series>/reports/
   <each folder the plan may change, ending in />
   ```
   Denied paths (keep all of them):
   ```
   .git/
   .github/workflows/
   .bbranch/
   service-tasks/plan-run/
   ```
4. Check the transport is `unified_diff_v1`, then **Provision**.
5. Give the handoff to one agent. A text-only agent also needs the files in PROCEDURE section 1, pasted or through repository read access.
6. Paste the returned diff into the task and apply it.
7. Review the branch. Run your build, tests and lint.
8. If satisfied, merge the task branch into the default branch on GitHub **before** deleting it. If not, discard it.
9. Start the next run only after step 8.

## 4. First run of a series
The agent creates `register.md` from the plan and does no other work. Before merging, check the items, dependencies and exit tests against the plan. Then mark each open decision `Accepted`, editing the answer if you wish.

## 5. Unblocking and finishing
- **Blocked or Needs decision:** resolve it, edit the register on the default branch, and start another run.
- **Phase gate:** when a phase's items are `Done`, run its exit tests and set the gate to `Passed`.
- **Finished:** all items are `Done` and all gates `Passed`.
- **Plan changed:** set `Reseed requested: yes` in the register.

## 6. Rules and limits
- One run at a time.
- A merge is what records progress.
- Only `unified_diff_v1` can change files that were not listed at setup. In current code, `git_push` and `structured_text_v1` refuse them.
- The app's `TASK.md` and `AGENTS.md` say to change only listed files. The task description widens this to the approved paths. The contract takes precedence, but a cautious agent may stop and ask.
- Build Branch does not merge; you do that on GitHub.
- Merging also brings the run's `.bbranch/tasks/<task id>/` folder into the default branch.
