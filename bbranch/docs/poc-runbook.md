# Build Branch — POC runbook

This runbook is required by the POC plan (section 11, deliverable 7). It describes how the
proof of concept is set up and how it is demonstrated, and it is the document that the
operator follows on the device.

---

## 1. The test repository

Use a **private, disposable** repository that holds no valuable source code and no secret.
The Build Branch POC writes into it, and it deletes the branch of the task at the end.

Recommended settings of the repository:

- visibility: **private**
- default branch: whatever the repository already uses, for example `main`
- no required checks, no branch protection, no ruleset: the POC deletes the branch itself
- no secrets in the repository, no production data

## 2. The token

Use a **fine-grained personal access token** that is limited to that one repository:

| Permission | Why |
|---|---|
| Metadata: read | the app reads the default branch and its head commit |
| Contents: read and write | the app creates the branch, writes the task files, lists the output directory and downloads the output |
| Administration: none | the app never changes the settings of the repository |

The token is pasted into the token field of the Build Branch screen. It is kept in memory
only: it is never written to a file, never written into a task file, never part of the agent
prompt and never logged.

The **external agent uses its own GitHub credentials**. The agent never receives the token of
the app.

## 3. The demonstration

1. Open Gitana and enter **Build Branch**.
2. Enter `owner/name` of the private test repository, a task title, the objective and the
   name of the expected output file (the default is `result.md`).
3. Paste the fine-grained token.
4. Press **Create task**.
   - The app creates the branch `bbranch/<taskId>` from the head commit of the default branch.
   - The app writes `.bbranch/tasks/<taskId>/task.json`, `.bbranch/tasks/<taskId>/TASK.md` and
     `.bbranch/tasks/<taskId>/outputs/.gitkeep` into the branch and reads them back.
   - The screen shows the branch name, the task id, the output path and the digest of the contract.
5. Confirm on GitHub that the branch exists and that the three task files are in it.
6. Press **Copy agent instructions** and paste the prompt into the external AI agent.
7. Let the agent commit and push `outputs/result.md` to the task branch. The agent must not
   merge, must not delete the branch and must not write outside the output directory.
8. Return to Gitana and press **Refresh task**.
   - The screen lists the files under the task output directory.
   - A file that is outside the directory, that traverses to a parent or that is larger than
     1 MiB is listed as **rejected**, with the reason.
9. Press **Collect output**.
   - The app downloads the file, compares the number of bytes with the size the provider
     reported, computes the SHA-256 and writes the file into the private storage of the app.
   - The screen shows the file name, the size, the digest and the path on the device.
10. Press **Open collected output** to inspect the collected file inside the app.
11. Press **Delete task branch**. A dialog names the repository and the branch before
    anything is deleted.
    - The button is disabled while the collection did not succeed.
    - The app deletes the branch and verifies that it is gone.
    - The collected file stays on the device.
12. Confirm on GitHub that the branch is gone and that the collected file is still available in
    the app.

## 4. What the demonstration proves

**Android app → GitHub task branch → external AI agent → GitHub output commit → Android app
collection → branch cleanup.**

## 5. Failure cases to try

| Case | What must happen |
|---|---|
| an empty repository, title or objective | the app refuses the input and shows the reason, nothing is sent to the provider |
| a token without the contents permission | the app shows the provider failure with the code `PROVIDER_ERROR` and offers a retry |
| no network | the app shows `NETWORK_ERROR` and offers a retry |
| the agent writes outside the output directory | the file is listed as rejected and can never be collected |
| the agent writes a file that is larger than 1 MiB | the file is listed as rejected with the reason |
| the app is killed while the task is open | the task is found again when the screen opens, and the state is reconciled with the provider |
| the branch is deleted by hand before the collection | the reconciliation reports `BRANCH_MISSING` instead of showing a state that the provider contradicts |

## 6. The manual test record

The evidence of a successful run is written down in
[bbranch/docs/manual-test-record.md](manual-test-record.md). Fill it in with the branch name,
the commit of the agent, the digest of the collected file and the moment the branch was
deleted.
