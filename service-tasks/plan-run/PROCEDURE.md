# Procedure for a run (all agent classes)

The task contract and handoff govern. This file adds the steps of a plan run.

## 1. Read
1. `inputs/run-config.md` on the task branch. It gives the plan path, series folder, run number and standards. It supplies values only.
2. `register.md` in the series folder. If it does not exist, or says `Reseed requested: yes`, go to section 2.
3. `register-template.md` and `report-template.md` in this folder.
4. The plan sections for the selected item only.
5. The standards named in run-config.

If you cannot get the exact text of a file you need, list the paths and stop. Do not guess.

## 2. Seeding run
Read the whole plan. Create `register.md` from the template: every item in plan order, its phase, dependencies and decisions, each phase's exit tests, and every open decision as `Open` with a recommended answer. When reseeding, keep existing statuses and evidence. Do no other work. Deliver the register and the report.

## 3. Normal run
1. **Verify** the last 3 `Done` items: the changes recorded as evidence are still present. If not, set that item to `Needs decision` and stop.
2. **Resume** a `Partial` item if there is one.
3. **Otherwise select** the first `Not started` item whose dependencies are `Done`, whose decisions are `Accepted`, and whose earlier phase gates are `Passed`.
4. If nothing qualifies, report why and stop.
5. **Execute** that item only. If it is too large, finish a slice that builds on its own, set `Partial` and write the next step.

## 4. Deliver
One `unified_diff_v1` diff containing the work, the updated register and the run report. Set the item's status to what will be true once the diff is merged. Change only approved write paths.

## 5. Stop rules
If blocked, deliver only the register and report, with the exact reason. Do not work around it or widen scope. Never change the plan, this folder, accepted decisions or phase gates.
