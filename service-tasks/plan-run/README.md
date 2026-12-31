# Service task: Plan Run (template version 1.0)

A reusable Build Branch task that advances a plan by one item per run, until the plan is complete. Successive agents, of any class, can run it.

These files name no plan. A plan is linked to a run only through the task's input, `run-config.md`.

| File | Purpose |
|---|---|
| `SETUP.md` | Operator: set up and use the task |
| `PROCEDURE.md` | Agent: what to do in a run |
| `register-template.md` | Shape of a plan's progress register |
| `report-template.md` | Shape of each run report |
| `run-config-template.md` | The values that link one plan |
| `task-package.json` | Importable task |

Per-plan files live outside this folder, in `service-tasks/runs/<series>/`: `plan.md`, `register.md` and `reports/`. A *series* is all the runs of one plan.

Change this folder only through a separate, reviewed task, and raise the version number.
