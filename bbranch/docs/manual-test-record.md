# Build Branch — manual test record

The POC plan asks for a successful manual test record that shows the branch creation, the
collection of the output of the external agent and the deletion of the branch (POC plan,
section 11, deliverable 8).

Copy this table for every run. Keep the record with the build that was tested.

---

## Run

| Field | Value |
|---|---|
| Date and time | |
| Build (commit) | |
| Device and Android version | |
| Repository (`owner/name`) | |
| Token type and scope | fine-grained, contents read and write on that one repository |
| External agent (name and version) | |

## The lifecycle

| Step | Expected | Observed |
|---|---|---|
| **Create task** — the branch `bbranch/<taskId>` appears in the repository | the branch exists and the head commit is the one of the default branch | |
| **Create task** — `task.json`, `TASK.md` and `outputs/.gitkeep` are in the branch | the three files are readable on GitHub | |
| **Copy agent instructions** — the prompt names the repository, the branch and the output path | the clipboard holds the complete prompt | |
| The agent commits `outputs/result.md` | the commit is on the task branch, nothing was merged | |
| **Refresh task** — the output is discovered | the file is listed with its size | |
| **Collect output** — the file is stored on the device | the size and the SHA-256 are shown, the local path is shown | |
| **Open collected output** — the content is inspected | the content matches the committed file | |
| **Delete task branch** — the branch is gone | the branch is no longer listed on GitHub | |
| The collected file after the deletion | the file is still readable in the app | |

## The identifiers of the run

| Field | Value |
|---|---|
| Task id | |
| Execution id | |
| Branch | |
| Base commit | |
| Contract digest | |
| Commit of the agent | |
| Name of the collected file | |
| Size of the collected file | |
| SHA-256 of the collected file | |
| Moment of the deletion of the branch | |

## What was not done

List everything that was skipped in this run, so that the next run can close the gap.
