# Open PR task template

Open a pull request for a task you have validated, without using its task branch as the PR head.
It is an ordinary Build Branch task: you import it, provision it and hand it to an agent.

## Before first use

Merge this folder into your default branch. The task runs the script from the branch it starts on.
For another repository, copy `service-tasks/open-pr/` there and change `repository` in the package.

## Use it

1. **Validate the source task** in Build Branch and make sure its work is committed on its task branch.
2. **Copy the head SHA** of that branch (GitHub → the branch → latest commit → copy full SHA).
3. In Build Branch tap **Import** and choose `task-package.json`.
4. In the setup wizard, on the task step, remove the `run-config.md` input. Add it again with the same name and
   these lines filled in (copy `run-config-template.md`):

   | Key | Value |
   |---|---|
   | `source_branch` | The validated task's branch, `bbranch/task-<id>` |
   | `validated_head` | The SHA from step 2 |
   | `title` | PR title, for example `feat(rorg): page large files` |
   | `base_branch` | Where to merge, default `main` |
   | `draft` | `yes` (default) or `no` |
   | `exclude` | Files or folders to leave out, comma separated. Usually registers and run reports |

5. **Provision** and give the handoff to an agent that can run commands (class A).
6. Check the delivered `report.md`, open the PR link, review and merge on GitHub.

For the next PR, use **Copy as new task** and change the input.

## What goes into the PR

One commit on `pr/<task id>`, made from the latest base. It holds the files the source task changed that are
inside its own contract (deliverables and approved write paths), as they are at `validated_head`.
`.bbranch/` and excluded paths are left out. The task's commit history is not copied.

The script trusts your `validated_head`: it cannot see the validation result stored on your device.

## Self-healing

Run it again at any time. It reads the current state from GitHub and carries on.

| Situation | What happens |
|---|---|
| Network or GitHub error | Retries with increasing waits |
| Stopped after pushing, before opening the PR | The next run opens the PR |
| PR already open | Reports it; no duplicate |
| New commits validated | Rebuilds its own `pr/` branch and updates the PR |
| Someone added a commit to the `pr/` branch | Leaves it and uses `pr/<task id>-2` |
| Base moved | Applies the work on the new base |
| No token | Pushes the branch and gives you a link to finish |

## When it stops

| Status in the report | What you do |
|---|---|
| `BLOCKED_NOT_VALIDATED` | The branch moved. Validate again and update `validated_head` |
| `BLOCKED_OUT_OF_SCOPE` | Review the listed files; add them to `exclude` or fix the source task |
| `BLOCKED_MISSING_DELIVERABLE` | Finish the source task |
| `BLOCKED_CONFLICT` | Bring the task branch up to date with the base, validate, update the SHA |
| `BLOCKED_PR_CLOSED` | Reopen the PR on GitHub if closing it was a mistake |
| `BLOCKED_AGENT_CLASS` | Give the task to a class A agent |
| `BLOCKED_CONFIG`, `BLOCKED_NO_CONTRACT`, `BLOCKED_MISSING_BRANCH` | Correct `run-config.md` |

## Run it yourself

```bash
python3 service-tasks/open-pr/open_pr.py --config run-config.md --report report.md --dry-run
python3 -m unittest discover -s service-tasks/open-pr
```

Needs Python 3.8 or later and git. Nothing is installed.
